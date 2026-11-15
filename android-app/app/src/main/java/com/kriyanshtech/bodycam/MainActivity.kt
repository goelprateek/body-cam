package com.kriyanshtech.bodycam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import java.util.Locale
import java.util.concurrent.TimeUnit
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kriyanshtech.bodycam.databinding.ActivityMainBinding
import kotlinx.coroutines.launch
import com.kriyanshtech.bodycam.hardware.DeviceButtonReceiver
import com.kriyanshtech.bodycam.remote.RemoteTriggerReceiver

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val denied = grants.entries.filterNot { it.value }
        if (denied.isNotEmpty()) {
            Toast.makeText(
                this,
                "Camera and microphone permissions are required to stream",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private var sessionStartTime: Long = 0L
    private val blinkAnimation by lazy {
        AlphaAnimation(1f, 0f).apply {
            duration = 500
            repeatMode = Animation.REVERSE
            repeatCount = Animation.INFINITE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        viewModel.bindPreview(binding.previewView)
        requestNeededPermissions()
        bindActions()
        observeState()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        viewModel.unbindPreview()
        super.onDestroy()
    }

    private val buttonReceiver = DeviceButtonReceiver(object : DeviceButtonReceiver.Listener {
        override fun onVideoKeyPressed(isLongPress: Boolean) {
            handleHardwareRecordTrigger()
        }

        override fun onAudioKeyPressed(isLongPress: Boolean) {
            viewModel.toggleNightVision()
        }

        override fun onSosKeyPressed(isLongPress: Boolean) {
            viewModel.toggleStrobe()
            Toast.makeText(this@MainActivity, "Emergency SOS Strobe Toggled", Toast.LENGTH_SHORT).show()
        }

        override fun onFnKeyPressed(isLongPress: Boolean) {
            viewModel.toggleLaser()
        }

        override fun onPicKeyPressed(isLongPress: Boolean) {
            Toast.makeText(this@MainActivity, "Snapshot key pressed", Toast.LENGTH_SHORT).show()
        }

        override fun onPttKeyChanged(isDown: Boolean) {
            // Push-to-talk handler
        }
    })

    private val remoteTriggerReceiver = RemoteTriggerReceiver(object : RemoteTriggerReceiver.Listener {
        override fun onRemoteStartTriggered(payload: RemoteTriggerReceiver.RemoteStartPayload) {
            handleRemoteStart(payload)
        }

        override fun onRemoteStopTriggered() {
            if (viewModel.uiState.value.isStreaming) {
                viewModel.stopSession()
            }
        }
    })

    override fun onStart() {
        super.onStart()
        runCatching {
            ContextCompat.registerReceiver(
                this,
                buttonReceiver,
                DeviceButtonReceiver.createIntentFilter(),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                remoteTriggerReceiver,
                RemoteTriggerReceiver.createIntentFilter(),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
    }

    override fun onStop() {
        runCatching { unregisterReceiver(buttonReceiver) }
        runCatching { unregisterReceiver(remoteTriggerReceiver) }
        super.onStop()
    }

    private fun handleHardwareRecordTrigger() {
        val state = viewModel.uiState.value
        if (state.isStreaming) {
            viewModel.stopSession()
            return
        }

        // Strict Check 1: User MUST be authenticated/logged in
        if (state.user == null) {
            Toast.makeText(this, "Please sign in before starting a recording session", Toast.LENGTH_LONG).show()
            binding.usernameInput.requestFocus()
            return
        }

        // Strict Check 2: Reference number MUST be manually filled by user (no auto-fill)
        val refNumber = state.referenceNumber.trim()
        if (refNumber.isBlank()) {
            Toast.makeText(this, "Reference number is required. Please enter it manually.", Toast.LENGTH_LONG).show()
            binding.referenceNumberInput.requestFocus()
            ensureReferenceFieldVisible(binding.referenceNumberInput)
            return
        }

        if (!hasAllPermissions()) {
            requestNeededPermissions()
            return
        }

        viewModel.startSession()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val payload = RemoteTriggerReceiver.parsePayload(intent) ?: return
        handleRemoteStart(payload)
    }

    private fun handleRemoteStart(payload: RemoteTriggerReceiver.RemoteStartPayload) {
        val state = viewModel.uiState.value

        // Strict Check: User MUST be signed in
        if (state.user == null) {
            Toast.makeText(
                this,
                "Remote trigger received for '${payload.referenceNumber}', but camera is not signed in.",
                Toast.LENGTH_LONG
            ).show()
            binding.usernameInput.requestFocus()
            return
        }

        // Populate the reference number sent from external device
        viewModel.updateReferenceNumber(payload.referenceNumber)
        binding.referenceNumberInput.setText(payload.referenceNumber)
        binding.referenceNumberInput.setSelection(payload.referenceNumber.length)

        Toast.makeText(
            this,
            "Remote reference loaded: ${payload.referenceNumber}",
            Toast.LENGTH_SHORT
        ).show()

        // Auto-start recording if requested and not already streaming
        if (payload.autoStart && !state.isStreaming) {
            if (!hasAllPermissions()) {
                requestNeededPermissions()
                return
            }
            viewModel.startSession()
        }
    }

    private fun bindActions() {
        binding.loginButton.setOnClickListener {
            viewModel.login(
                username = binding.usernameInput.text?.toString().orEmpty(),
                password = binding.passwordInput.text?.toString().orEmpty()
            )
        }

        binding.startSessionButton.setOnClickListener {
            if (binding.referenceNumberInput.text.isNullOrBlank()) {
                viewModel.updateReferenceNumber("") // Trigger error display
                binding.referenceNumberInput.requestFocus()
                return@setOnClickListener
            }
            if (!hasAllPermissions()) {
                requestNeededPermissions()
                return@setOnClickListener
            }
            viewModel.startSession()
        }

        binding.stopSessionButton.setOnClickListener {
            viewModel.stopSession()
        }

        binding.logoutButton.setOnClickListener {
            viewModel.logout()
        }

        binding.highQualityToggle.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setHighQualityMode(isChecked)
        }

        binding.referenceNumberInput.doAfterTextChanged { editable ->
            val text = editable?.toString().orEmpty()
            if (viewModel.uiState.value.referenceNumber != text) {
                viewModel.updateReferenceNumber(text)
            }
        }

        binding.referenceNumberInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                if (binding.startSessionButton.isEnabled) {
                    hideKeyboard()
                    binding.startSessionButton.performClick()
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }

        binding.referenceNumberInput.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                ensureReferenceFieldVisible(v)
            }
        }

        binding.referenceNumberInput.setOnClickListener { v ->
            ensureReferenceFieldVisible(v)
        }

        binding.flipCameraIcon.setOnClickListener {
            viewModel.flipCamera()
        }

        binding.btnHardwareLaser.setOnClickListener {
            viewModel.toggleLaser()
        }
        binding.btnHardwareNightVision.setOnClickListener {
            viewModel.toggleNightVision()
        }
        binding.btnHardwareStrobe.setOnClickListener {
            viewModel.toggleStrobe()
        }
        binding.btnHardwareTorch.setOnClickListener {
            viewModel.toggleTorch()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    render(state)
                }
            }
        }
    }

    private fun render(state: MainUiState) {
        if (binding.usernameInput.text?.toString() != state.username) {
            binding.usernameInput.setText(state.username)
        }
        if (binding.passwordInput.text?.toString() != state.password) {
            binding.passwordInput.setText(state.password)
        }
        if (binding.referenceNumberInput.text?.toString() != state.referenceNumber) {
            binding.referenceNumberInput.setText(state.referenceNumber)
            binding.referenceNumberInput.setSelection(binding.referenceNumberInput.text?.length ?: 0)
        }

        binding.userSummary.text = state.user?.let {
            "${it.displayName} (${it.role})"
        } ?: "Not logged in"
        binding.sessionSummary.text = state.sessionSummary.ifBlank { "No active session" }
        binding.streamStatus.text = state.streamStatus
        binding.syncStatus.text = state.syncStatus
        binding.liveProfileStatus.text = state.liveProfileSummary
        binding.uploadQueueStatus.text = state.uploadQueueSummary
        binding.uploadQueueStatus.visibility =
            if (state.pendingUploadCount > 0 || state.isStreaming || state.actionInFlight) View.VISIBLE else View.GONE
        binding.previewContainer.visibility = View.VISIBLE
        binding.previewPlaceholder.visibility = if (state.isStreaming) View.GONE else View.VISIBLE
        binding.sessionSummary.visibility = if (state.isStreaming) View.VISIBLE else View.GONE

        // Interactive Recording UI
        if (state.isStreaming) {
            if (binding.recordingIndicator.visibility != View.VISIBLE) {
                binding.recordingIndicator.visibility = View.VISIBLE
                binding.blinkingDot.startAnimation(blinkAnimation)
                sessionStartTime = System.currentTimeMillis()
                startTimer()
            }
        } else {
            binding.recordingIndicator.visibility = View.GONE
            binding.blinkingDot.clearAnimation()
        }

        // Button States & Visibility
        if (state.isStreaming) {
            binding.startSessionButton.visibility = View.GONE
            binding.stopSessionButton.visibility = View.VISIBLE
            binding.stopSessionButton.isEnabled = !state.actionInFlight
            binding.stopSessionButton.text = if (state.actionInFlight) "Ending Session..." else getString(R.string.action_stop)
        } else {
            binding.startSessionButton.visibility = View.VISIBLE
            binding.stopSessionButton.visibility = View.GONE
            binding.startSessionButton.isEnabled = state.user != null && !state.actionInFlight
            
            binding.startSessionButton.text = when {
                state.actionInFlight -> "Connecting..."
                state.user == null -> "Sign in to Stream"
                else -> getString(R.string.action_start_stream)
            }
        }

        binding.loginButton.isEnabled = !state.loginInFlight
        binding.logoutButton.isEnabled = state.user != null && !state.actionInFlight
        binding.progressBar.visibility = if (state.loginInFlight || state.actionInFlight) View.VISIBLE else View.GONE
        binding.messageBanner.visibility = if (state.message.isNullOrBlank()) View.GONE else View.VISIBLE
        binding.messageBanner.text = state.message
        binding.loginStatusChip.text = if (state.user != null) "Authenticated" else "Sign in required"
        
        if (state.thermalThrottling) {
            binding.streamStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
        } else {
            binding.streamStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }

        binding.highQualityToggle.apply {
            if (isChecked != state.highQualityMode) {
                isChecked = state.highQualityMode
            }
            isEnabled = !state.isStreaming && !state.actionInFlight
        }

        binding.referenceNumberInput.isEnabled = !state.isStreaming && !state.actionInFlight
        binding.referenceNumberLayout.isEnabled = !state.isStreaming && !state.actionInFlight
        binding.referenceNumberLayout.error = state.referenceError

        binding.flipCameraIcon.apply {
            visibility = if (state.isStreaming && state.canFlipCamera) View.VISIBLE else View.GONE
            isEnabled = !state.cameraSwitchInFlight
            alpha = if (state.cameraSwitchInFlight) 0.5f else 1.0f
        }

        if (binding.loginLayout.visibility != (if (state.user == null) View.VISIBLE else View.GONE)) {
            binding.loginLayout.visibility = if (state.user == null) View.VISIBLE else View.GONE
        }
        if (binding.sessionLayout.visibility != (if (state.user != null) View.VISIBLE else View.GONE)) {
            binding.sessionLayout.visibility = if (state.user != null) View.VISIBLE else View.GONE
        }

        // Hardware quick controls state
        binding.btnHardwareLaser.apply {
            text = if (state.laserActive) "Laser: ON" else "Laser"
            isSelected = state.laserActive
            if (state.laserActive) {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.danger))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_inverse))
            } else {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, android.R.color.transparent))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
        }
        binding.btnHardwareNightVision.apply {
            text = if (state.nightVisionActive) "IR: ON" else "Night Vision"
            isSelected = state.nightVisionActive
            if (state.nightVisionActive) {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.brand_primary))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_inverse))
            } else {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, android.R.color.transparent))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
        }
        binding.btnHardwareStrobe.apply {
            text = if (state.strobeActive) "Strobe: ON" else "Strobe"
            isSelected = state.strobeActive
            if (state.strobeActive) {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.danger))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_inverse))
            } else {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, android.R.color.transparent))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
        }
        binding.btnHardwareTorch.apply {
            text = if (state.torchActive) "Torch: ON" else "Flashlight"
            isSelected = state.torchActive
            if (state.torchActive) {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.brand_primary_dark))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_inverse))
            } else {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, android.R.color.transparent))
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
        }
        if (!state.hardwareDeviceSn.isNullOrBlank()) {
            binding.hardwareSnText.text = "S/N: ${state.hardwareDeviceSn}"
            binding.hardwareSnText.visibility = View.VISIBLE
        } else {
            binding.hardwareSnText.visibility = View.GONE
        }
    }

    private fun startTimer() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (binding.recordingIndicator.visibility == View.VISIBLE) {
                    val elapsed = System.currentTimeMillis() - sessionStartTime
                    val hours = TimeUnit.MILLISECONDS.toHours(elapsed)
                    val minutes = TimeUnit.MILLISECONDS.toMinutes(elapsed) % 60
                    val seconds = TimeUnit.MILLISECONDS.toSeconds(elapsed) % 60
                    
                    binding.recordingTimer.text = if (hours > 0) {
                        String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
                    } else {
                        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
                    }
                    kotlinx.coroutines.delay(1000)
                }
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.referenceNumberInput.windowToken, 0)
    }

    private fun ensureReferenceFieldVisible(target: View) {
        val extraBottomSpace = (96 * resources.displayMetrics.density).toInt()

        fun requestVisible() {
            val rect = Rect()
            target.getDrawingRect(rect)
            binding.root.offsetDescendantRectToMyCoords(target, rect)
            rect.top -= target.paddingTop
            rect.bottom += extraBottomSpace
            binding.root.requestChildRectangleOnScreen(target, rect, true)
        }

        target.post { requestVisible() }
        target.postDelayed({ requestVisible() }, 250)
    }

    private fun hasAllPermissions(): Boolean {
        val permissions = listOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        return permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestNeededPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val denied = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_DENIED
        }
        
        if (denied.isNotEmpty()) {
            permissionLauncher.launch(denied.toTypedArray())
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_BUTTON_1 -> {
                if (event?.repeatCount == 0) {
                    handleHardwareRecordTrigger()
                }
                return true
            }
            KeyEvent.KEYCODE_F1,
            KeyEvent.KEYCODE_BUTTON_2 -> {
                if (event?.repeatCount == 0) {
                    viewModel.toggleLaser()
                }
                return true
            }
            KeyEvent.KEYCODE_F2,
            KeyEvent.KEYCODE_BUTTON_3,
            KeyEvent.KEYCODE_EXPLORER -> {
                if (event?.repeatCount == 0) {
                    viewModel.toggleNightVision()
                }
                return true
            }
            KeyEvent.KEYCODE_F3,
            KeyEvent.KEYCODE_BUTTON_4 -> {
                if (event?.repeatCount == 0) {
                    viewModel.toggleStrobe()
                }
                return true
            }
            KeyEvent.KEYCODE_FOCUS,
            KeyEvent.KEYCODE_CALL -> {
                if (event?.repeatCount == 0) {
                    viewModel.toggleTorch()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)

    }
}
