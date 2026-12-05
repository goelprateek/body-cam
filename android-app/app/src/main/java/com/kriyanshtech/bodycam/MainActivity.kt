package com.kriyanshtech.bodycam

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kriyanshtech.bodycam.capture.LightingScenario
import com.kriyanshtech.bodycam.databinding.ActivityMainBinding
import com.kriyanshtech.bodycam.databinding.SheetAppSettingsBinding
import com.kriyanshtech.bodycam.databinding.SheetCameraSettingsBinding
import com.kriyanshtech.bodycam.hardware.BatteryAlertLevel
import com.kriyanshtech.bodycam.hardware.BatteryStateStore
import com.kriyanshtech.bodycam.hardware.BatteryStatus
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager
import com.kriyanshtech.bodycam.hardware.HardwareKeyWakeReceiver
import com.kriyanshtech.bodycam.hardware.VideoKeyAction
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
    private var cameraSettingsDialog: BottomSheetDialog? = null
    private var cameraSettingsBinding: SheetCameraSettingsBinding? = null
    private var appSettingsDialog: BottomSheetDialog? = null
    private var appSettingsBinding: SheetAppSettingsBinding? = null
    private var adminTapToast: Toast? = null
    private var pendingHardwareVideoAction: VideoKeyAction? = null
    private var isUpdatingCameraSheetUi = false
    private var lastAppliedLightBarsState: Boolean? = null
    private var lastRenderedSessionActive: Boolean = false
    private var lastRenderedBatteryAlert: BatteryAlertLevel = BatteryAlertLevel.NORMAL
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
    private val batteryBlinkAnimation by lazy {
        AlphaAnimation(1f, 0.35f).apply {
            duration = 550
            repeatMode = Animation.REVERSE
            repeatCount = Animation.INFINITE
        }
    }
    private val loginBatteryBlinkAnimation by lazy {
        AlphaAnimation(1f, 0.35f).apply {
            duration = 550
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
        setupWindowInsets()
        viewModel.bindPreview(binding.previewView)
        if (!KioskManager.isDeviceOwner(this)) {
            requestNeededPermissions()
        }
        bindActions()
        observeState()
        handleIncomingIntent(intent)
    }

    private fun setupWindowInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val density = resources.displayMetrics.density
        val baseTopHudPadding = (12 * density).toInt()
        val baseLoginBottomPadding = (32 * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.sessionTopHud.setPadding(
                binding.sessionTopHud.paddingLeft,
                systemBars.top + baseTopHudPadding,
                binding.sessionTopHud.paddingRight,
                binding.sessionTopHud.paddingBottom
            )
            binding.bottomOverlayColumn.setPadding(
                binding.bottomOverlayColumn.paddingLeft,
                binding.bottomOverlayColumn.paddingTop,
                binding.bottomOverlayColumn.paddingRight,
                maxOf(systemBars.bottom, ime.bottom)
            )
            binding.loginScrollContainer.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                maxOf(systemBars.bottom, ime.bottom) + baseLoginBottomPadding
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onResume() {
        super.onResume()
        KioskManager.isMainActivityResumed = true
        BatteryStateStore.refreshFromContext(this)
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
        adminTapToast?.cancel()
        adminTapToast = null
        binding.blinkingDot.clearAnimation()
        binding.batteryStatusPill.clearAnimation()
        binding.loginBatteryPill.clearAnimation()
        baselineDialog?.dismiss()
        baselineDialog = null
        kioskAdminDialog?.dismiss()
        kioskAdminDialog = null
        cameraSettingsDialog?.dismiss()
        cameraSettingsDialog = null
        cameraSettingsBinding = null
        appSettingsDialog?.dismiss()
        appSettingsDialog = null
        appSettingsBinding = null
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
        pendingHardwareVideoAction?.let { action ->
            pendingHardwareVideoAction = null
            binding.root.post {
                if (!isFinishing && !isDestroyed) {
                    viewModel.onExternalVideoKeyAction(action)
                }
            }
        }
    }

    override fun onStop() {
        runCatching { unregisterReceiver(remoteTriggerReceiver) }
        super.onStop()
    }

    private fun handleHardwareRecordTrigger(action: VideoKeyAction = VideoKeyAction.TOGGLE) {
        val state = viewModel.uiState.value
        if (state.actionInFlight) {
            return
        }
        if (action == VideoKeyAction.STOP) {
            if (state.isSessionActive) {
                viewModel.stopSession()
            }
            return
        }
        if (state.isSessionActive) {
            if (action == VideoKeyAction.TOGGLE) {
                viewModel.stopSession()
            } else {
                Toast.makeText(this, "Camera recording is already active", Toast.LENGTH_SHORT).show()
            }
            return
        }

        // Strict Check 1: User MUST be authenticated/logged in (keep camera standby until signed in)
        if (state.user == null) {
            dismissSettingsSheets()
            Toast.makeText(this, "Sign in required before opening camera", Toast.LENGTH_LONG).show()
            val loginTarget = if (binding.usernameInput.text.isNullOrBlank()) {
                binding.usernameInput
            } else {
                binding.passwordInput
            }
            showKeyboard(loginTarget)
            return
        }

        // Strict Check 2: Reference number MUST be manually filled by user before opening camera
        val refNumber = state.referenceNumber.trim()
        if (refNumber.isBlank()) {
            dismissSettingsSheets()
            viewModel.updateReferenceNumber("")
            Toast.makeText(this, "Enter Reference Number to start camera", Toast.LENGTH_LONG).show()
            ensureReferenceFieldVisible(binding.referenceNumberInput)
            showKeyboard(binding.referenceNumberInput)
            return
        }

        if (!hasAllPermissions()) {
            dismissSettingsSheets()
            Toast.makeText(this, "Grant camera & microphone permissions to start", Toast.LENGTH_LONG).show()
            requestNeededPermissions()
            return
        }

        dismissSettingsSheets()
        hideKeyboard()
        viewModel.startSession()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val videoAction = HardwareKeyWakeReceiver.parseVideoKeyAction(intent)
        if (videoAction != null) {
            intent?.removeExtra(HardwareKeyWakeReceiver.EXTRA_HARDWARE_VIDEO_ACTION)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                viewModel.onExternalVideoKeyAction(videoAction)
            } else {
                pendingHardwareVideoAction = videoAction
            }
        }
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

        binding.btnCameraSettings.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            showCameraSettingsSheet()
        }

        binding.btnAppSettings.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            showAppSettingsSheet()
        }

        binding.loginLogoContainer.setOnClickListener {
            handleAdminKioskTap()
        }
        binding.userAvatarInitials.setOnClickListener {
            handleAdminKioskTap()
        }
    }

    private fun dismissSettingsSheets() {
        cameraSettingsDialog?.dismiss()
        appSettingsDialog?.dismiss()
    }

    private fun configureKioskBottomSheet(dialog: BottomSheetDialog) {
        val hardwareManager = DeviceHardwareManager.getInstance(this)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                BottomSheetBehavior.from(sheet).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
            KioskManager.applyImmersiveToDialogWindow(dialog.window, this, hardwareManager)
        }
    }

    private fun showCameraSettingsSheet() {
        if (isFinishing || isDestroyed) {
            return
        }
        hideKeyboard()
        cameraSettingsDialog?.dismiss()
        val sheetBinding = SheetCameraSettingsBinding.inflate(layoutInflater)
        cameraSettingsBinding = sheetBinding

        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_BodyCam_BottomSheetDialog).apply {
            setContentView(sheetBinding.root)
            setOnDismissListener {
                if (cameraSettingsBinding === sheetBinding) {
                    cameraSettingsBinding = null
                    cameraSettingsDialog = null
                }
                KioskManager.reapplyImmersiveIfRequired(
                    this@MainActivity,
                    DeviceHardwareManager.getInstance(this@MainActivity)
                )
            }
        }
        cameraSettingsDialog = dialog
        configureKioskBottomSheet(dialog)

        sheetBinding.btnCloseCameraSettings.setOnClickListener {
            dialog.dismiss()
        }
        sheetBinding.highQualityToggle.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingCameraSheetUi && viewModel.uiState.value.highQualityMode != isChecked) {
                viewModel.setHighQualityMode(isChecked)
            }
        }
        sheetBinding.lowLightToggle.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!isUpdatingCameraSheetUi && viewModel.uiState.value.lowLightRequested != isChecked) {
                buttonView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                viewModel.setLowLightMode(isChecked)
            }
        }
        sheetBinding.eisToggle.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!isUpdatingCameraSheetUi && viewModel.uiState.value.eisEnabled != isChecked) {
                buttonView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                viewModel.setEisEnabled(isChecked)
            }
        }
        sheetBinding.lightingScenarioGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isUpdatingCameraSheetUi) {
                return@setOnCheckedStateChangeListener
            }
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
        sheetBinding.btnSheetFlipCamera.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            viewModel.flipCamera()
        }

        renderCameraSettingsSheet(viewModel.uiState.value)
        dialog.show()
    }

    private fun showAppSettingsSheet() {
        if (isFinishing || isDestroyed) {
            return
        }
        hideKeyboard()
        appSettingsDialog?.dismiss()
        val sheetBinding = SheetAppSettingsBinding.inflate(layoutInflater)
        appSettingsBinding = sheetBinding

        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_BodyCam_BottomSheetDialog).apply {
            setContentView(sheetBinding.root)
            setOnDismissListener {
                if (appSettingsBinding === sheetBinding) {
                    appSettingsBinding = null
                    appSettingsDialog = null
                }
                KioskManager.reapplyImmersiveIfRequired(
                    this@MainActivity,
                    DeviceHardwareManager.getInstance(this@MainActivity)
                )
            }
        }
        appSettingsDialog = dialog
        configureKioskBottomSheet(dialog)

        sheetBinding.btnCloseAppSettings.setOnClickListener {
            dialog.dismiss()
        }
        sheetBinding.logoutButton.setOnClickListener {
            dialog.dismiss()
            viewModel.logout()
        }
        sheetBinding.btnSyncPendingUploads.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            viewModel.syncPendingUploadsNow()
        }
        sheetBinding.btnHardwareLaser.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleLaser()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Laser unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        sheetBinding.btnHardwareNightVision.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleNightVision()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "IR Night Vision unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        sheetBinding.btnHardwareStrobe.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleStrobe()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Strobe unavailable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        sheetBinding.btnHardwareTorch.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!viewModel.toggleTorch()) {
                Toast.makeText(
                    this,
                    viewModel.uiState.value.message ?: "Flashlight unavailable right now",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        sheetBinding.btnDeviceBaseline.setOnClickListener {
            showDeviceBaselineDialog()
        }
        sheetBinding.sheetUserAvatar.setOnClickListener {
            handleAdminKioskTap()
        }
        sheetBinding.btnKioskMaintenance.setOnClickListener {
            dialog.dismiss()
            showKioskAdminDialog(DeviceHardwareManager.getInstance(this))
        }

        renderAppSettingsSheet(viewModel.uiState.value)
        dialog.show()
    }

    private fun handleAdminKioskTap() {
        val hardwareManager = DeviceHardwareManager.getInstance(this)
        if (!kioskExitTapDetector.onTap()) {
            val remaining = kioskExitTapDetector.remainingTaps()
            if (remaining in 1..3) {
                adminTapToast?.cancel()
                adminTapToast = Toast.makeText(
                    this,
                    "Tap $remaining more time${if (remaining == 1) "" else "s"} for Kiosk & Android Settings",
                    Toast.LENGTH_SHORT
                ).also { it.show() }
            }
            return
        }
        adminTapToast?.cancel()
        adminTapToast = null
        dismissSettingsSheets()
        KioskManager.pauseKioskForAdmin(this, hardwareManager)
        showKioskAdminDialog(hardwareManager)
    }

    private fun showKioskAdminDialog(hardwareManager: DeviceHardwareManager) {
        if (isFinishing || isDestroyed) {
            return
        }
        kioskAdminDialog?.dismiss()
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.kiosk_admin_dialog_title)
            .setMessage(R.string.kiosk_admin_dialog_message_short)
            .setCancelable(true)
            .setPositiveButton(R.string.kiosk_admin_open_settings) { _, _ ->
                Toast.makeText(
                    this,
                    "Opening Android Settings...",
                    Toast.LENGTH_SHORT
                ).show()
                KioskManager.openAndroidSettings(this, hardwareManager) {
                    Toast.makeText(this, "Unable to open Android Settings", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(R.string.kiosk_admin_exit_android) { _, _ ->
                KioskManager.releasePersistentHomeAndExit(this, hardwareManager)
            }

        if (KioskManager.isKioskApplicable(this, hardwareManager)) {
            builder.setNegativeButton(R.string.kiosk_admin_resume) { _, _ ->
                KioskManager.resumeKiosk(this, hardwareManager)
            }
        } else {
            builder.setNegativeButton(R.string.baseline_dialog_close, null)
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            KioskManager.applyImmersiveToDialogWindow(dialog.window, this, hardwareManager)
        }
        dialog.setOnDismissListener {
            KioskManager.reapplyImmersiveIfRequired(this, hardwareManager)
        }
        kioskAdminDialog = dialog
        dialog.show()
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
            val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.baseline_dialog_title)
                .setMessage(reportText)
                .setNegativeButton(R.string.baseline_dialog_close, null)
                .setPositiveButton(R.string.baseline_dialog_copy) { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("BodyCam W01 Baseline", reportText))
                    Toast.makeText(this@MainActivity, R.string.baseline_report_copied, Toast.LENGTH_SHORT).show()
                }
                .create()
            dialog.setOnShowListener {
                KioskManager.applyImmersiveToDialogWindow(dialog.window, this@MainActivity, hardwareManager)
            }
            dialog.setOnDismissListener {
                KioskManager.reapplyImmersiveIfRequired(this@MainActivity, hardwareManager)
            }
            baselineDialog = dialog
            dialog.show()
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
                            is MainViewModel.HardwareUiSignal.RequestHardwareVideoAction -> handleHardwareRecordTrigger(signal.action)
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

        val isSignedIn = state.user != null
        updateSystemBarAppearance(useLightBars = !isSignedIn)
        binding.userAvatarInitials.text = state.user?.displayName?.let(::computeInitials) ?: "OP"
        binding.sessionSummary.text = state.sessionSummary.ifBlank { "No active session" }
        binding.streamStatus.text = state.streamStatus
        val sessionActive = state.isSessionActive
        if (!lastRenderedSessionActive && sessionActive) {
            dismissSettingsSheets()
        }
        lastRenderedSessionActive = sessionActive
        val hasLocalPending = state.pendingUploadCount > 0 || state.legacyOrphanUploadCount > 0
        binding.pendingUploadsBadgeDot.visibility = if (hasLocalPending) View.VISIBLE else View.GONE

        binding.previewContainer.visibility = View.VISIBLE
        binding.previewPlaceholder.visibility = if (sessionActive) View.GONE else View.VISIBLE
        binding.idleReferenceContainer.visibility = if (sessionActive) View.GONE else View.VISIBLE
        binding.activeSessionRow.visibility = if (sessionActive) View.VISIBLE else View.GONE

        val overlayModePart = when {
            state.nightVisionActive -> "IR"
            state.lowLightRequested -> "LOW-LIGHT"
            else -> null
        }
        val overlayEisPart = if (state.eisEnabled && (sessionActive || state.lowLightRequested || state.nightVisionActive)) {
            "EIS"
        } else {
            null
        }
        val overlayScenarioPart = if (state.lightingScenario != LightingScenario.UNSET) {
            state.lightingScenario.label.uppercase(Locale.getDefault())
        } else {
            null
        }
        val overlayLabel = listOfNotNull(overlayModePart, overlayEisPart, overlayScenarioPart).joinToString(" · ")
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
            binding.startSessionButton.isEnabled = isSignedIn && !state.actionInFlight

            binding.startSessionButton.text = when {
                state.actionInFlight -> "Connecting..."
                !isSignedIn -> "Sign in to Stream"
                else -> getString(R.string.action_start_stream)
            }
        }

        binding.loginButton.isEnabled = !state.loginInFlight
        binding.progressBar.visibility = if (state.loginInFlight) View.VISIBLE else View.GONE
        binding.sessionProgressBar.visibility = if (state.actionInFlight) View.VISIBLE else View.GONE
        binding.messageBanner.visibility = if (!isSignedIn && !state.message.isNullOrBlank()) View.VISIBLE else View.GONE
        binding.messageBanner.text = state.message
        renderSessionMessageBanner(isSignedIn, state.message)

        val statusDotColor = when {
            state.thermalThrottling || state.streamStatus.contains("fail", ignoreCase = true) -> R.color.danger
            state.isStreaming -> R.color.brand_primary
            state.isCapturing || state.actionInFlight || state.streamStatus.contains("connect", ignoreCase = true) -> R.color.warning
            else -> R.color.text_muted
        }
        binding.streamStatusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, statusDotColor))
        binding.streamStatus.setTextColor(
            if (state.thermalThrottling) {
                Color.parseColor("#FF8A80")
            } else {
                ContextCompat.getColor(this, R.color.text_inverse)
            }
        )

        binding.referenceNumberInput.isEnabled = !sessionActive && !state.actionInFlight
        binding.referenceNumberLayout.isEnabled = !sessionActive && !state.actionInFlight
        binding.referenceNumberLayout.error = state.referenceError

        binding.flipCameraIcon.apply {
            visibility = if (sessionActive && state.canFlipCamera) View.VISIBLE else View.GONE
            isEnabled = !state.cameraSwitchInFlight
            alpha = if (state.cameraSwitchInFlight) 0.5f else 1.0f
        }

        val loginVisibility = if (!isSignedIn) View.VISIBLE else View.GONE
        if (binding.loginScrollContainer.visibility != loginVisibility) {
            binding.loginScrollContainer.visibility = loginVisibility
            if (!isSignedIn) {
                dismissSettingsSheets()
            }
        }
        val sessionVisibility = if (isSignedIn) View.VISIBLE else View.GONE
        if (binding.sessionLayout.visibility != sessionVisibility) {
            binding.sessionLayout.visibility = sessionVisibility
        }

        renderBatteryUi(state.batteryStatus)
        renderCameraSettingsSheet(state)
        renderAppSettingsSheet(state)
    }

    private fun renderBatteryUi(battery: BatteryStatus) {
        val iconRes = when {
            battery.alertLevel != BatteryAlertLevel.NORMAL -> R.drawable.ic_battery_alert
            battery.isCharging -> R.drawable.ic_battery_charging
            else -> R.drawable.ic_battery_std
        }
        val pillBgRes = when (battery.alertLevel) {
            BatteryAlertLevel.REMOVED,
            BatteryAlertLevel.CRITICAL -> R.drawable.battery_pill_danger
            BatteryAlertLevel.LOW -> R.drawable.battery_pill_warning
            BatteryAlertLevel.NORMAL -> R.drawable.preview_pill_background
        }
        val iconTintColor = when {
            battery.alertLevel != BatteryAlertLevel.NORMAL -> Color.WHITE
            battery.isCharging -> ContextCompat.getColor(this, R.color.brand_primary)
            else -> ContextCompat.getColor(this, R.color.brand_primary_soft)
        }

        // Top HUD Pill
        binding.batteryStatusText.text = battery.hudLabel
        binding.batteryStatusIcon.setImageResource(iconRes)
        binding.batteryStatusIcon.imageTintList = ColorStateList.valueOf(iconTintColor)
        binding.batteryStatusPill.setBackgroundResource(pillBgRes)

        // Login Screen Pill
        binding.loginBatteryText.text = if (battery.isCharging && !battery.batteryRemoved) {
            "${battery.hudLabel} ⚡"
        } else {
            battery.hudLabel
        }
        binding.loginBatteryIcon.setImageResource(iconRes)
        binding.loginBatteryIcon.imageTintList = ColorStateList.valueOf(iconTintColor)
        binding.loginBatteryPill.setBackgroundResource(pillBgRes)

        val warningText = battery.warningBannerText
        if (warningText != null) {
            binding.batteryWarningBanner.visibility = View.VISIBLE
            binding.batteryWarningText.text = warningText
            binding.loginBatteryWarningBanner.visibility = View.VISIBLE
            binding.loginBatteryWarningText.text = warningText

            if (battery.alertLevel == BatteryAlertLevel.CRITICAL || battery.alertLevel == BatteryAlertLevel.REMOVED) {
                binding.batteryWarningBanner.setBackgroundResource(R.drawable.battery_pill_danger)
                binding.loginBatteryWarningBanner.setBackgroundResource(R.drawable.banner_error_background)
                binding.loginBatteryWarningText.setTextColor(ContextCompat.getColor(this, R.color.danger_text))
                binding.loginBatteryWarningIcon.imageTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.danger_text))
                if (binding.batteryStatusPill.animation == null) {
                    binding.batteryStatusPill.startAnimation(batteryBlinkAnimation)
                }
                if (binding.loginBatteryPill.animation == null) {
                    binding.loginBatteryPill.startAnimation(loginBatteryBlinkAnimation)
                }
            } else {
                binding.batteryWarningBanner.setBackgroundResource(R.drawable.battery_pill_warning)
                binding.loginBatteryWarningBanner.setBackgroundResource(R.drawable.banner_warning_background)
                binding.loginBatteryWarningText.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
                binding.loginBatteryWarningIcon.imageTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.warning_text))
                if (binding.batteryStatusPill.animation != null) {
                    binding.batteryStatusPill.clearAnimation()
                }
                if (binding.loginBatteryPill.animation != null) {
                    binding.loginBatteryPill.clearAnimation()
                }
            }
        } else {
            binding.batteryWarningBanner.visibility = View.GONE
            binding.loginBatteryWarningBanner.visibility = View.GONE
            if (binding.batteryStatusPill.animation != null) {
                binding.batteryStatusPill.clearAnimation()
            }
            if (binding.loginBatteryPill.animation != null) {
                binding.loginBatteryPill.clearAnimation()
            }
        }

        if (battery.alertLevel != lastRenderedBatteryAlert) {
            val enteredUrgent = (battery.alertLevel == BatteryAlertLevel.CRITICAL ||
                battery.alertLevel == BatteryAlertLevel.REMOVED) &&
                lastRenderedBatteryAlert != BatteryAlertLevel.CRITICAL &&
                lastRenderedBatteryAlert != BatteryAlertLevel.REMOVED
            lastRenderedBatteryAlert = battery.alertLevel
            if (enteredUrgent) {
                binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    private fun renderCameraSettingsSheet(state: MainUiState) {
        val sheetBinding = cameraSettingsBinding ?: return
        val sessionActive = state.isSessionActive
        sheetBinding.liveProfileStatus.text = state.liveProfileSummary
        sheetBinding.highQualityLockedHint.visibility = if (sessionActive) View.VISIBLE else View.GONE

        isUpdatingCameraSheetUi = true
        try {
            sheetBinding.highQualityToggle.apply {
                if (isChecked != state.highQualityMode) {
                    isChecked = state.highQualityMode
                }
                isEnabled = !sessionActive && !state.actionInFlight
            }

            sheetBinding.lowLightToggle.apply {
                if (isChecked != state.lowLightRequested) {
                    isChecked = state.lowLightRequested
                }
                isEnabled = !state.actionInFlight
            }

            sheetBinding.eisToggle.apply {
                if (isChecked != state.eisEnabled) {
                    isChecked = state.eisEnabled
                }
                isEnabled = !state.actionInFlight
            }

            val targetChipId = when (state.lightingScenario) {
                LightingScenario.DAY -> R.id.chipScenarioDay
                LightingScenario.NIGHT -> R.id.chipScenarioNight
                LightingScenario.GLARE -> R.id.chipScenarioGlare
                LightingScenario.MOTION -> R.id.chipScenarioMotion
                LightingScenario.UNSET -> R.id.chipScenarioAuto
            }
            if (sheetBinding.lightingScenarioGroup.checkedChipId != targetChipId) {
                sheetBinding.lightingScenarioGroup.check(targetChipId)
            }
        } finally {
            isUpdatingCameraSheetUi = false
        }

        val lowLightSummaryText = buildString {
            append(state.lowLightStatusSummary)
            if (!state.lowLightFallbackReason.isNullOrBlank()) {
                append(" - ")
                append(state.lowLightFallbackReason)
            }
        }
        sheetBinding.lowLightStatusText.text = lowLightSummaryText
        val lowLightColorRes = when {
            !state.lowLightFallbackReason.isNullOrBlank() -> R.color.warning_text
            state.lowLightRequested || state.nightVisionActive -> R.color.banner_text
            else -> R.color.text_secondary
        }
        sheetBinding.lowLightStatusText.setTextColor(ContextCompat.getColor(this, lowLightColorRes))

        sheetBinding.eisStatusText.text = state.eisStatusSummary
        val eisColorRes = when {
            state.eisStatusSummary.contains("Unsupported", ignoreCase = true) -> R.color.warning_text
            state.eisEnabled -> R.color.banner_text
            else -> R.color.text_secondary
        }
        sheetBinding.eisStatusText.setTextColor(ContextCompat.getColor(this, eisColorRes))

        sheetBinding.cameraSwitchSection.visibility =
            if (sessionActive && state.canFlipCamera) View.VISIBLE else View.GONE
        sheetBinding.cameraFacingStatus.text = if (state.usingFrontCamera) {
            getString(R.string.camera_facing_front)
        } else {
            getString(R.string.camera_facing_back)
        }
        sheetBinding.btnSheetFlipCamera.isEnabled = !state.cameraSwitchInFlight
        sheetBinding.btnSheetFlipCamera.text = if (state.cameraSwitchInFlight) {
            getString(R.string.action_switching_camera)
        } else {
            getString(R.string.action_switch_camera)
        }
    }

    private fun renderAppSettingsSheet(state: MainUiState) {
        val sheetBinding = appSettingsBinding ?: return
        val hasLocalPending = state.pendingUploadCount > 0 || state.legacyOrphanUploadCount > 0

        sheetBinding.sheetUserAvatar.text = state.user?.displayName?.let(::computeInitials) ?: "OP"
        sheetBinding.userSummary.text = state.user?.let {
            "${it.displayName} (${it.role})"
        } ?: "Not logged in"
        sheetBinding.loginStatusChip.text = if (state.user != null) "Authenticated" else "Sign in required"
        sheetBinding.logoutButton.isEnabled = state.user != null && !state.actionInFlight

        sheetBinding.syncStatus.text = state.syncStatus
        sheetBinding.uploadQueueStatus.text = state.uploadQueueSummary
        sheetBinding.btnSyncPendingUploads.apply {
            visibility = if (hasLocalPending) View.VISIBLE else View.GONE
            isEnabled = !state.syncInFlight && state.user != null
            text = if (state.syncInFlight) getString(R.string.action_syncing) else getString(R.string.action_sync_now)
        }

        val oemAlpha = if (state.oemHardwareAvailable) 1.0f else 0.55f
        styleHardwareButton(
            button = sheetBinding.btnHardwareLaser,
            label = if (state.laserActive) "Laser: ON" else getString(R.string.hw_laser_btn),
            active = state.laserActive,
            activeBgColorRes = R.color.danger,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = sheetBinding.btnHardwareNightVision,
            label = if (state.nightVisionActive) "IR: ON" else getString(R.string.hw_nv_btn),
            active = state.nightVisionActive,
            activeBgColorRes = R.color.brand_primary,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = sheetBinding.btnHardwareStrobe,
            label = if (state.strobeActive) "Strobe: ON" else getString(R.string.hw_strobe_btn),
            active = state.strobeActive,
            activeBgColorRes = R.color.danger,
            alpha = oemAlpha
        )
        styleHardwareButton(
            button = sheetBinding.btnHardwareTorch,
            label = if (state.torchActive) "Torch: ON" else getString(R.string.hw_torch_btn),
            active = state.torchActive,
            activeBgColorRes = R.color.brand_primary_dark,
            alpha = 1.0f
        )
        if (!state.hardwareDeviceSn.isNullOrBlank()) {
            sheetBinding.hardwareSnText.text = "S/N: ${state.hardwareDeviceSn}"
            sheetBinding.hardwareSnText.visibility = View.VISIBLE
        } else {
            sheetBinding.hardwareSnText.visibility = View.GONE
        }

        val kioskDiag = KioskManager.getDiagnostics(this, DeviceHardwareManager.getInstance(this))
        sheetBinding.kioskStatusText.setText(
            when {
                kioskDiag.enforced -> R.string.kiosk_status_active
                kioskDiag.adminBypassActive -> R.string.kiosk_status_paused
                else -> R.string.kiosk_status_standard
            }
        )

        val battery = state.batteryStatus
        sheetBinding.batteryDetailStatus.text = battery.detailsSummary
        when (battery.alertLevel) {
            BatteryAlertLevel.REMOVED,
            BatteryAlertLevel.CRITICAL -> {
                sheetBinding.batteryDetailStatus.setBackgroundResource(R.drawable.banner_error_background)
                sheetBinding.batteryDetailStatus.setTextColor(ContextCompat.getColor(this, R.color.danger_text))
            }
            BatteryAlertLevel.LOW -> {
                sheetBinding.batteryDetailStatus.setBackgroundResource(R.drawable.banner_warning_background)
                sheetBinding.batteryDetailStatus.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
            }
            BatteryAlertLevel.NORMAL -> {
                sheetBinding.batteryDetailStatus.setBackgroundResource(R.drawable.banner_background)
                sheetBinding.batteryDetailStatus.setTextColor(ContextCompat.getColor(this, R.color.banner_text))
            }
        }
    }

    private fun updateSystemBarAppearance(useLightBars: Boolean) {
        if (lastAppliedLightBarsState == useLightBars) {
            return
        }
        lastAppliedLightBarsState = useLightBars
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = useLightBars
        controller.isAppearanceLightNavigationBars = useLightBars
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

    private fun showKeyboard(target: View) {
        target.post {
            target.requestFocus()
            WindowCompat.getInsetsController(window, target).show(WindowInsetsCompat.Type.ime())
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(target, 0)
        }
    }

    private fun ensureReferenceFieldVisible(target: View) {
        target.post { ViewCompat.requestApplyInsets(binding.root) }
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
