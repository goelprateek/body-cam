package com.kriyanshtech.bodycam

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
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
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kriyanshtech.bodycam.capture.LightingScenario
import com.kriyanshtech.bodycam.databinding.ActivityMainBinding
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager
import com.kriyanshtech.bodycam.kiosk.KioskManager
import com.kriyanshtech.bodycam.kiosk.SecretTapDetector
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.kriyanshtech.bodycam.remote.RemoteTriggerReceiver

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.CAMERA] == true) {
            viewModel.refreshDeviceBaseline()
        }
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
    private var timerJob: Job? = null
    private var baselineDialog: AlertDialog? = null
    private var kioskAdminDialog: AlertDialog? = null
    private val kioskExitTapDetector = SecretTapDetector(
        requiredTaps = 7,
        clockMs = SystemClock::elapsedRealtime
    )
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

        onBackPressedDispatcher.addCallback(this) {
            val hardwareManager = DeviceHardwareManager.getInstance(this@MainActivity)
            if (!KioskManager.isKioskEnforced(this@MainActivity, hardwareManager)) {
                isEnabled = false
                try {
                    onBackPressedDispatcher.onBackPressed()
                } finally {
                    isEnabled = true
                }
            }
        }

        KioskManager.prepareWindowForKiosk(this, DeviceHardwareManager.getInstance(this))
        viewModel.bindPreview(binding.previewView)
        if (!KioskManager.isDeviceOwner(this)) {
            requestNeededPermissions()
        }
        bindActions()
        observeState()
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        KioskManager.isMainActivityResumed = true
        KioskManager.applyKioskOnResume(this, DeviceHardwareManager.getInstance(this)) {
            if (!isFinishing && !isDestroyed) {
                requestNeededPermissions()
            }
        }
    }

    override fun onPause() {
        KioskManager.isMainActivityResumed = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            KioskManager.reapplyImmersiveIfRequired(this, DeviceHardwareManager.getInstance(this))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        baselineDialog?.dismiss()
        baselineDialog = null
        kioskAdminDialog?.dismiss()
        kioskAdminDialog = null
        timerJob?.cancel()
        viewModel.unbindPreview()
        super.onDestroy()
    }

    private val remoteTriggerReceiver = RemoteTriggerReceiver(object : RemoteTriggerReceiver.Listener {
        override fun onRemoteStartTriggered(payload: RemoteTriggerReceiver.RemoteStartPayload) {
            handleRemoteStart(payload)
        }

        override fun onRemoteStopTriggered() {
            if (viewModel.uiState.value.isSessionActive) {
                viewModel.stopSession()
            }
        }
    })

    override fun onStart() {
        super.onStart()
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
        runCatching { unregisterReceiver(remoteTriggerReceiver) }
        super.onStop()
    }

    private fun handleHardwareRecordTrigger() {
        val state = viewModel.uiState.value
        if (state.isSessionActive) {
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
        if (payload.autoStart && !state.isSessionActive) {
            if (!hasAllPermissions()) {
                requestNeededPermissions()
                return
            }
            viewModel.startSession()
        }
    }

    private fun bindActions() {
        binding.usernameInput.doAfterTextChanged { editable ->
            val text = editable?.toString().orEmpty()
            if (viewModel.uiState.value.username != text) {
                viewModel.updateUsername(text)
            }
        }

        binding.passwordInput.doAfterTextChanged { editable ->
            val text = editable?.toString().orEmpty()
            if (viewModel.uiState.value.password != text) {
                viewModel.updatePassword(text)
            }
        }

        binding.loginButton.setOnClickListener {
            hideKeyboard()
            viewModel.login(
                username = binding.usernameInput.text?.toString().orEmpty(),
                password = binding.passwordInput.text?.toString().orEmpty()
            )
        }

        binding.passwordInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                if (binding.loginButton.isEnabled) {
                    binding.loginButton.performClick()
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }

        binding.btnDismissMessage.setOnClickListener {
            viewModel.clearMessage()
        }

        binding.btnSyncPendingUploads.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            viewModel.syncPendingUploadsNow()
        }

        binding.startSessionButton.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (binding.referenceNumberInput.text.isNullOrBlank()) {
                viewModel.updateReferenceNumber("") // Trigger error display
                binding.referenceNumberInput.requestFocus()
                return@setOnClickListener
            }
            if (!hasAllPermissions()) {
                requestNeededPermissions()
                return@setOnClickListener
            }
            hideKeyboard()
            viewModel.startSession()
        }

        binding.stopSessionButton.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            viewModel.stopSession()
        }

        binding.logoutButton.setOnClickListener {
            viewModel.logout()
        }

        binding.highQualityToggle.setOnCheckedChangeListener { _, isChecked ->
            if (viewModel.uiState.value.highQualityMode != isChecked) {
                viewModel.setHighQualityMode(isChecked)
            }
        }

        binding.lowLightToggle.setOnCheckedChangeListener { buttonView, isChecked ->
            if (viewModel.uiState.value.lowLightRequested != isChecked) {
                buttonView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                viewModel.setLowLightMode(isChecked)
            }
        }

        binding.lightingScenarioGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val scenario = when (checkedId) {
                R.id.chipScenarioDay -> LightingScenario.DAY
                R.id.chipScenarioNight -> LightingScenario.NIGHT
                R.id.chipScenarioGlare -> LightingScenario.GLARE
                R.id.chipScenarioMotion -> LightingScenario.MOTION
                else -> LightingScenario.UNSET
            }
            if (viewModel.uiState.value.lightingScenario != scenario) {
                viewModel.setLightingScenario(scenario)
            }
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
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            viewModel.flipCamera()
        }

        binding.btnHardwareLaser.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleLaser()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Laser unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.btnHardwareNightVision.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleNightVision()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "IR Night Vision unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.btnHardwareStrobe.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleStrobe()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Strobe unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.btnHardwareTorch.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleTorch()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Flashlight unavailable right now",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        binding.btnDeviceBaseline.setOnClickListener {
            showDeviceBaselineDialog()
        }
        binding.loginLogoContainer.setOnClickListener {
            handleAdminKioskTap()
        }
        binding.userAvatarInitials.setOnClickListener {
            handleAdminKioskTap()
        }
    }

    private fun handleAdminKioskTap() {
        val hardwareManager = DeviceHardwareManager.getInstance(this)
        if (!KioskManager.isKioskApplicable(this, hardwareManager)) {
            return
        }
        if (!kioskExitTapDetector.onTap()) {
            return
        }
        KioskManager.pauseKioskForAdmin(this, hardwareManager)
        showKioskAdminDialog(hardwareManager)
    }

    private fun showKioskAdminDialog(hardwareManager: DeviceHardwareManager) {
        if (isFinishing || isDestroyed) {
            return
        }
        kioskAdminDialog?.dismiss()
        kioskAdminDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.kiosk_admin_dialog_title)
            .setMessage(R.string.kiosk_admin_dialog_message)
            .setCancelable(false)
            .setPositiveButton(R.string.kiosk_admin_open_settings) { _, _ ->
                Toast.makeText(
                    this,
                    "Kiosk paused - tap 7 times again in BodyCam to resume",
                    Toast.LENGTH_LONG
                ).show()
                runCatching {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }.onFailure {
                    Toast.makeText(this, "Unable to open Android Settings", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(R.string.kiosk_admin_exit_android) { _, _ ->
                KioskManager.releasePersistentHomeAndExit(this, hardwareManager)
            }
            .setNegativeButton(R.string.kiosk_admin_resume) { _, _ ->
                KioskManager.resumeKiosk(this, hardwareManager)
            }
            .show()
    }

    private fun showDeviceBaselineDialog() {
        lifecycleScope.launch {
            val caps = viewModel.refreshDeviceBaselineAndAwait()
            if (isFinishing || isDestroyed) {
                return@launch
            }
            val hardwareManager = DeviceHardwareManager.getInstance(this@MainActivity)
            val diagnosticsText = viewModel.getOemDiagnostics().toReportText()
            val kioskText = KioskManager.getDiagnostics(this@MainActivity, hardwareManager).toReportText()
            val reportText = buildString {
                appendLine(caps?.toBaselineReportText() ?: getString(R.string.baseline_dialog_unavailable))
                appendLine()
                appendLine(diagnosticsText)
                appendLine()
                append(kioskText)
            }
            baselineDialog?.dismiss()
            baselineDialog = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.baseline_dialog_title)
                .setMessage(reportText)
                .setNegativeButton(R.string.baseline_dialog_close, null)
                .setPositiveButton(R.string.baseline_dialog_copy) { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("BodyCam W01 Baseline", reportText))
                    Toast.makeText(this@MainActivity, R.string.baseline_report_copied, Toast.LENGTH_SHORT).show()
                }
                .show()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        render(state)
                    }
                }
                launch {
                    viewModel.hardwareUiSignals.collect { signal ->
                        when (signal) {
                            MainViewModel.HardwareUiSignal.RequestHardwareRecordToggle -> handleHardwareRecordTrigger()
                            is MainViewModel.HardwareUiSignal.ShowFeedback -> {
                                Toast.makeText(this@MainActivity, signal.text, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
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

        binding.userAvatarInitials.text = state.user?.displayName?.let(::computeInitials) ?: "OP"
        binding.userSummary.text = state.user?.let {
            "${it.displayName} (${it.role})"
        } ?: "Not logged in"
        binding.sessionSummary.text = state.sessionSummary.ifBlank { "No active session" }
        binding.streamStatus.text = state.streamStatus
        binding.syncStatus.text = state.syncStatus
        binding.liveProfileStatus.text = state.liveProfileSummary
        val sessionActive = state.isSessionActive
        val hasLocalPending = state.pendingUploadCount > 0 || state.legacyOrphanUploadCount > 0
        binding.uploadQueueStatus.text = state.uploadQueueSummary
        binding.uploadQueueRow.visibility =
            if (hasLocalPending || sessionActive || state.actionInFlight) View.VISIBLE else View.GONE
        binding.btnSyncPendingUploads.apply {
            visibility = if (hasLocalPending) View.VISIBLE else View.GONE
            isEnabled = !state.syncInFlight && state.user != null
            text = if (state.syncInFlight) getString(R.string.action_syncing) else getString(R.string.action_sync_now)
        }
        binding.previewContainer.visibility = View.VISIBLE
        binding.previewPlaceholder.visibility = if (sessionActive) View.GONE else View.VISIBLE
        binding.sessionSummary.visibility = if (sessionActive) View.VISIBLE else View.GONE

        val overlayModePart = when {
            state.nightVisionActive -> "IR"
            state.lowLightRequested -> "LOW-LIGHT"
            else -> null
        }
        val overlayScenarioPart = if (state.lightingScenario != LightingScenario.UNSET) {
            state.lightingScenario.label.uppercase(Locale.getDefault())
        } else {
            null
        }
        val overlayLabel = listOfNotNull(overlayModePart, overlayScenarioPart).joinToString(" · ")
        if (overlayLabel.isNotBlank()) {
            binding.captureModeOverlayText.text = overlayLabel
            binding.captureModeOverlayPill.visibility = View.VISIBLE
        } else {
            binding.captureModeOverlayPill.visibility = View.GONE
        }

        // Interactive Recording UI
        if (sessionActive) {
            sessionStartTime = state.sessionStartedAtElapsedMs ?: if (sessionStartTime > 0L) sessionStartTime else SystemClock.elapsedRealtime()
            if (binding.recordingIndicator.visibility != View.VISIBLE) {
                binding.recordingIndicator.visibility = View.VISIBLE
                binding.blinkingDot.startAnimation(blinkAnimation)
                startTimer()
            }
        } else {
            timerJob?.cancel()
            timerJob = null
            sessionStartTime = 0L
            binding.recordingIndicator.visibility = View.GONE
            binding.blinkingDot.clearAnimation()
        }

        // Button States & Visibility
        if (sessionActive) {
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
        binding.progressBar.visibility = if (state.loginInFlight) View.VISIBLE else View.GONE
        binding.sessionProgressBar.visibility = if (state.actionInFlight) View.VISIBLE else View.GONE
        binding.messageBanner.visibility = if (state.user == null && !state.message.isNullOrBlank()) View.VISIBLE else View.GONE
        binding.messageBanner.text = state.message
        renderSessionMessageBanner(state.user != null, state.message)
        binding.loginStatusChip.text = if (state.user != null) "Authenticated" else "Sign in required"

        val statusDotColor = when {
            state.thermalThrottling || state.streamStatus.contains("fail", ignoreCase = true) -> R.color.danger
            state.isStreaming -> R.color.brand_primary
            state.isCapturing || state.actionInFlight || state.streamStatus.contains("connect", ignoreCase = true) -> R.color.warning
            else -> R.color.text_muted
        }
        binding.streamStatusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, statusDotColor))

        if (state.thermalThrottling) {
            binding.streamStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
        } else {
            binding.streamStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }

        binding.highQualityToggle.apply {
            if (isChecked != state.highQualityMode) {
                isChecked = state.highQualityMode
            }
            isEnabled = !sessionActive && !state.actionInFlight
        }

        binding.lowLightToggle.apply {
            if (isChecked != state.lowLightRequested) {
                isChecked = state.lowLightRequested
            }
            isEnabled = !state.actionInFlight
        }

        val lowLightSummaryText = buildString {
            append(state.lowLightStatusSummary)
            if (!state.lowLightFallbackReason.isNullOrBlank()) {
                append(" - ")
                append(state.lowLightFallbackReason)
            }
        }
        binding.lowLightStatusText.text = lowLightSummaryText
        val lowLightColorRes = when {
            !state.lowLightFallbackReason.isNullOrBlank() -> R.color.warning_text
            state.lowLightRequested || state.nightVisionActive -> R.color.banner_text
            else -> R.color.text_secondary
        }
        binding.lowLightStatusText.setTextColor(ContextCompat.getColor(this, lowLightColorRes))

        val targetChipId = when (state.lightingScenario) {
            LightingScenario.DAY -> R.id.chipScenarioDay
            LightingScenario.NIGHT -> R.id.chipScenarioNight
            LightingScenario.GLARE -> R.id.chipScenarioGlare
            LightingScenario.MOTION -> R.id.chipScenarioMotion
            LightingScenario.UNSET -> R.id.chipScenarioAuto
        }
        if (binding.lightingScenarioGroup.checkedChipId != targetChipId) {
            binding.lightingScenarioGroup.check(targetChipId)
        }

        binding.referenceNumberInput.isEnabled = !sessionActive && !state.actionInFlight
        binding.referenceNumberLayout.isEnabled = !sessionActive && !state.actionInFlight
        binding.referenceNumberLayout.error = state.referenceError

        binding.flipCameraIcon.apply {
            visibility = if (sessionActive && state.canFlipCamera) View.VISIBLE else View.GONE
            isEnabled = !state.cameraSwitchInFlight
            alpha = if (state.cameraSwitchInFlight) 0.5f else 1.0f
        }

        if (binding.loginLayout.visibility != (if (state.user == null) View.VISIBLE else View.GONE)) {
            binding.loginLayout.visibility = if (state.user == null) View.VISIBLE else View.GONE
        }
        if (binding.sessionLayout.visibility != (if (state.user != null) View.VISIBLE else View.GONE)) {
            binding.sessionLayout.visibility = if (state.user != null) View.VISIBLE else View.GONE
        }

        // Hardware quick controls state (preserving Material3 shape & corner radius)
        val oemAlpha = if (state.oemHardwareAvailable) 1.0f else 0.55f
        styleHardwareButton(
            button = binding.btnHardwareLaser,
            label = if (state.laserActive) "Laser: ON" else getString(R.string.hw_laser_btn),
            active = state.laserActive,
            activeBgColorRes = R.color.danger,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = binding.btnHardwareNightVision,
            label = if (state.nightVisionActive) "IR: ON" else getString(R.string.hw_nv_btn),
            active = state.nightVisionActive,
            activeBgColorRes = R.color.brand_primary,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = binding.btnHardwareStrobe,
            label = if (state.strobeActive) "Strobe: ON" else getString(R.string.hw_strobe_btn),
            active = state.strobeActive,
            activeBgColorRes = R.color.danger,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = binding.btnHardwareTorch,
            label = if (state.torchActive) "Torch: ON" else getString(R.string.hw_torch_btn),
            active = state.torchActive,
            activeBgColorRes = R.color.brand_primary_dark,
            alpha = 1.0f
        )
        if (!state.hardwareDeviceSn.isNullOrBlank()) {
            binding.hardwareSnText.text = "S/N: ${state.hardwareDeviceSn}"
            binding.hardwareSnText.visibility = View.VISIBLE
        } else {
            binding.hardwareSnText.visibility = View.GONE
        }
    }

    private fun styleHardwareButton(
        button: MaterialButton,
        label: String,
        active: Boolean,
        activeBgColorRes: Int,
        alpha: Float
    ) {
        button.text = label
        button.isSelected = active
        button.alpha = alpha
        if (active) {
            val activeBg = ContextCompat.getColor(this, activeBgColorRes)
            val inverse = ContextCompat.getColor(this, R.color.text_inverse)
            button.backgroundTintList = ColorStateList.valueOf(activeBg)
            button.strokeColor = ColorStateList.valueOf(activeBg)
            button.setTextColor(inverse)
            button.iconTint = ColorStateList.valueOf(inverse)
        } else {
            val softBg = ContextCompat.getColor(this, R.color.card_background_soft)
            val stroke = ContextCompat.getColor(this, R.color.surface_stroke)
            val primaryText = ContextCompat.getColor(this, R.color.text_primary)
            button.backgroundTintList = ColorStateList.valueOf(softBg)
            button.strokeColor = ColorStateList.valueOf(stroke)
            button.setTextColor(primaryText)
            button.iconTint = ColorStateList.valueOf(primaryText)
        }
    }

    private fun renderSessionMessageBanner(signedIn: Boolean, message: String?) {
        if (!signedIn || message.isNullOrBlank()) {
            binding.sessionMessageBanner.visibility = View.GONE
            return
        }
        binding.sessionMessageBanner.visibility = View.VISIBLE
        binding.sessionMessageText.text = message

        val lower = message.lowercase(Locale.getDefault())
        when {
            lower.contains("error") || lower.contains("failed") || lower.contains("expired") || lower.contains("unavailable") -> {
                binding.sessionMessageBanner.setBackgroundResource(R.drawable.banner_error_background)
                binding.sessionMessageText.setTextColor(ContextCompat.getColor(this, R.color.danger_text))
            }
            lower.contains("thermal") || lower.contains("fallback") || lower.contains("warning") -> {
                binding.sessionMessageBanner.setBackgroundResource(R.drawable.banner_warning_background)
                binding.sessionMessageText.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
            }
            else -> {
                binding.sessionMessageBanner.setBackgroundResource(R.drawable.banner_background)
                binding.sessionMessageText.setTextColor(ContextCompat.getColor(this, R.color.banner_text))
            }
        }
    }

    private fun computeInitials(displayName: String): String {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            parts.isEmpty() -> "OP"
            parts.size == 1 -> parts[0].take(2).uppercase(Locale.getDefault())
            else -> "${parts.first().first()}${parts.last().first()}".uppercase(Locale.getDefault())
        }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (binding.recordingIndicator.visibility == View.VISIBLE) {
                    val elapsed = (SystemClock.elapsedRealtime() - sessionStartTime).coerceAtLeast(0L)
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
        val target = currentFocus ?: binding.root
        imm?.hideSoftInputFromWindow(target.windowToken, 0)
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
        if (event == null || event.repeatCount == 0) {
            val handled = viewModel.handlePhysicalKeyEvent(
                keyCode = keyCode,
                keyName = KeyEvent.keyCodeToString(keyCode),
                scanCode = event?.scanCode ?: 0
            )
            if (handled) {
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
