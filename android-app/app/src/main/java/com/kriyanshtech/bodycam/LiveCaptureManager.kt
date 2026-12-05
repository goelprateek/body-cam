package com.kriyanshtech.bodycam

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import com.kriyanshtech.bodycam.capture.CameraCapabilityProbe
import com.kriyanshtech.bodycam.capture.DeviceCameraCapabilities
import com.kriyanshtech.bodycam.capture.EisPolicyResolver
import com.kriyanshtech.bodycam.capture.EisResolution
import com.kriyanshtech.bodycam.capture.LightingScenario
import com.kriyanshtech.bodycam.capture.LowLightPolicyResolver
import com.kriyanshtech.bodycam.capture.LowLightResolution
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.video.BitmapFrameCapturer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class LiveCaptureManager(
    private val appContext: Context,
    private val captureLifecycleOwner: LifecycleOwner
) {
    private enum class CameraFacing(val lensFacing: Int) {
        BACK(CameraSelector.LENS_FACING_BACK),
        FRONT(CameraSelector.LENS_FACING_FRONT)
    }

    private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val operationMutex = Mutex()
    private val workManager = WorkManager.getInstance(appContext)
    private val _state = MutableStateFlow(CaptureRuntimeState())
    private val hardwareManager = DeviceHardwareManager.getInstance(appContext)
    private val liveKitFrameBacklog = ArrayDeque<Bitmap>()
    @Volatile
    private var activeSegmentFilePath: String? = null
    @Volatile
    private var cachedQueuedUploads: Int = 0
    @Volatile
    private var cachedUploadingUploads: Int = 0

    private var previewView: PreviewView? = null
    private var room: Room? = null
    private var audioSwitchHandler: AudioSwitchHandler? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var previewUseCase: Preview? = null
    private var analysisUseCase: ImageAnalysis? = null
    private var activeRecording: Recording? = null
    private var localVideoTrack: LocalVideoTrack? = null
    private var videoCapturer: BitmapFrameCapturer? = null
    @Volatile
    private var isTrackStarted = false
    private var activeConfig: ActiveSessionConfig? = null
    private var currentHighQuality = false
    private var lowLightRequested = false
    private var boostRuntimeFailed = false
    private var eisRequested = true
    private var oemEisRuntimeFailed = false
    private var resolvedOemEisKey: CaptureRequest.Key<Int>? = null
    private var oemNightVisionActive = false
    private var externalTorchActive = false
    private var cameraXTorchActive = false
    private var torchSource = "none"
    private var lightingScenario = LightingScenario.UNSET
    private var deviceCapabilities: DeviceCameraCapabilities? = null
    private var activeLowLightResolution: LowLightResolution =
        LowLightPolicyResolver.resolve(lowLightRequested = false, oemNightVisionActive = false, capabilities = null)
    private var activeEisResolution: EisResolution =
        EisPolicyResolver.resolve(eisRequested = true, capabilities = null)
    private var currentCameraFacing = CameraFacing.BACK
    private var pendingCameraFacing: CameraFacing? = null
    private var isSwitchingCamera = false
    private var stopRequested = false
    private var activeSegmentStartedAtMs = 0L
    private var activeSegmentHasData = false
    private var delayedStopPending = false
    private var sessionRecordingStartedAtMs = 0L
    private var nextSegmentSequence = 0
    private var activeSegmentSequence = 0
    private var activeSegmentCapturedAt: Instant? = null
    private var activeSegmentStartedAt: Instant? = null
    private var activeSegmentSessionElapsedStartMs = 0L
    private var segmentRestartPendingForRotation = false
    private var profileRebindPending = false
    private var liveStreamProfile = STANDARD_LIVE_PROFILE
    private var pendingLiveStreamProfile = STANDARD_LIVE_PROFILE
    private var latestDownstreamKbps: Int? = null
    private var latestUpstreamKbps: Int? = null
    private var latestNetworkLabel: String = "unknown network"
    private var currentTargetRotation = Surface.ROTATION_0
    private val orientationListener = object : OrientationEventListener(appContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) {
                return
            }
            updateTargetRotation(orientationToSurfaceRotation(orientation))
        }
    }

    var onStopSafeToRelease: (() -> Unit)? = null

    val state: StateFlow<CaptureRuntimeState> = _state.asStateFlow()

    init {
        observeUploadQueue()
    }

    private val segmentStopper = Runnable {
        activeRecording?.stop()
    }

    private val delayedRecordingStopper = Runnable {
        delayedStopPending = false
        activeRecording?.stop()
    }

    fun bindPreview(previewView: PreviewView) {
        this.previewView = previewView
        updateTargetRotation(previewView.display?.rotation ?: currentTargetRotation)
        enableOrientationTracking()
        mainHandler.post {
            previewUseCase?.setSurfaceProvider(previewView.surfaceProvider)
        }
    }

    fun unbindPreview() {
        this.previewView = null
        disableOrientationTracking()
        mainHandler.post {
            previewUseCase?.setSurfaceProvider(null)
        }
    }

    fun release() {
        unregisterThermalListener()
        stopImmediate()
        disableOrientationTracking()
        cameraExecutor.shutdown()
        captureScope.cancel()
    }

    fun stopSession() {
        captureScope.launch {
            operationMutex.withLock {
                if (stopRequested) return@withLock
                stopRequested = true
                isTrackStarted = false
                mainHandler.removeCallbacks(segmentStopper)
                _state.value = _state.value.copy(
                    isStreaming = false,
                    isCapturing = false,
                    streamStatus = "Stopping",
                    syncStatus = if (activeRecording != null) {
                        "Finalizing current segment"
                    } else {
                        "Capture stopped; waiting for queued uploads"
                    },
                    cameraSwitchInFlight = false
                )

                val recording = activeRecording
                if (recording != null) {
                    stopActiveRecordingSafely()
                } else {
                    teardownCapturePipeline()
                    completeGracefulStop()
                    notifyStopSafeToReleaseIfIdle()
                }
            }
        }
    }

    fun stopImmediate() {
        captureScope.launch {
            operationMutex.withLock {
                stopImmediateInternal()
            }
        }
    }

    private fun stopImmediateInternal() {
        stopRequested = false
        isTrackStarted = false
        mainHandler.removeCallbacks(segmentStopper)
        mainHandler.removeCallbacks(delayedRecordingStopper)
        activeRecording?.stop()
        activeRecording = null
        activeSegmentFilePath = null
        teardownCapturePipeline()

        _state.value = _state.value.copy(
            isStreaming = false,
            isCapturing = false,
            sessionStartedAtElapsedMs = null,
            streamStatus = "Stopped",
            syncStatus = "Capture idle",
            lastError = null,
            usingFrontCamera = false,
            canFlipCamera = false,
            cameraSwitchInFlight = false,
            thermalThrottling = false,
            sessionId = null,
            cameraXTorchActive = false
        )
        publishUploadQueueState()
    }

    private fun teardownCapturePipeline() {
        if (cameraXTorchActive) {
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
        }
        boundCamera = null
        boostRuntimeFailed = false
        oemEisRuntimeFailed = false
        resolvedOemEisKey = null
        cameraXTorchActive = false
        activeSegmentFilePath = null
        if (torchSource == "camerax") {
            torchSource = if (externalTorchActive) "oem" else "none"
        }
        localVideoTrack?.stopCapture()
        localVideoTrack?.stop()
        localVideoTrack = null
        room?.disconnect()
        runCatching { room?.release() }
        room = null
        runCatching { audioSwitchHandler?.stop() }
        audioSwitchHandler = null
        videoCapturer = null
        unregisterAdaptiveCallbacks()
        recycleQueuedLiveKitFrames()
        cameraProvider?.unbindAll()
        cameraProvider = null
        previewUseCase = null
        analysisUseCase = null
        activeConfig = null
        currentHighQuality = false
        currentCameraFacing = CameraFacing.BACK
        pendingCameraFacing = null
        isSwitchingCamera = false
        activeSegmentStartedAtMs = 0L
        activeSegmentHasData = false
        delayedStopPending = false
        sessionRecordingStartedAtMs = 0L
        nextSegmentSequence = 0
        segmentRestartPendingForRotation = false
        profileRebindPending = false
        liveStreamProfile = STANDARD_LIVE_PROFILE
        pendingLiveStreamProfile = STANDARD_LIVE_PROFILE
        latestDownstreamKbps = null
        latestUpstreamKbps = null
        latestNetworkLabel = "unknown network"
        resetActiveSegmentTracking()
        activeLowLightResolution = LowLightPolicyResolver.resolve(
            lowLightRequested = lowLightRequested,
            oemNightVisionActive = oemNightVisionActive,
            capabilities = deviceCapabilities
        )
        activeEisResolution = EisPolicyResolver.resolve(
            eisRequested = eisRequested,
            capabilities = deviceCapabilities
        )
    }

    fun start(config: ActiveSessionConfig, highQuality: Boolean = false) {
        val preview = previewView ?: throw IllegalStateException("Preview view not bound")
        
        captureScope.launch {
            operationMutex.withLock {
                if (_state.value.isStreaming || _state.value.isCapturing || stopRequested) return@withLock
                
                activeConfig = config
                currentHighQuality = highQuality
                liveStreamProfile = profileFor(highQuality)
                pendingLiveStreamProfile = liveStreamProfile
                pendingCameraFacing = null
                isSwitchingCamera = false
                stopRequested = false
                sessionRecordingStartedAtMs = SystemClock.elapsedRealtime()
                nextSegmentSequence = 0
                resetActiveSegmentTracking()
                
                try {
                    _state.value = _state.value.copy(
                        isStreaming = false,
                        isCapturing = false,
                        sessionStartedAtElapsedMs = sessionRecordingStartedAtMs,
                        streamStatus = "Starting",
                        syncStatus = "Initializing local camera...",
                        lastError = null,
                        sessionId = config.sessionId
                    )

                    // 1. Initialize local camera and recording FIRST
                    bindCamera(captureLifecycleOwner, preview, highQuality)
                    startSegmentRecording()
                    
                    _state.value = _state.value.copy(
                        isCapturing = true,
                        sessionStartedAtElapsedMs = sessionRecordingStartedAtMs,
                        syncStatus = "Local recording started; connecting to server..."
                    )

                    // 2. Initialize LiveKit Room with loudspeaker-preferred routing for bodycam voice playback
                    val handler = createBodycamAudioHandler()
                    audioSwitchHandler = handler
                    val currentRoom = LiveKit.create(
                        appContext = appContext,
                        overrides = LiveKitOverrides(
                            audioOptions = AudioOptions(
                                audioOutputType = AudioType.CallAudioType(),
                                audioHandler = handler
                            )
                        )
                    )
                    room = currentRoom
                    launchRoomEvents(currentRoom)

                    // 3. Connect to server
                    _state.value = _state.value.copy(streamStatus = "Connecting")
                    val wsUrl = normalizeLiveKitUrl(config.liveKitUrl, config.backendUrl)
                    android.util.Log.i(
                        "LiveCaptureManager",
                        "Connecting to LiveKit rawUrl=${config.liveKitUrl} normalizedUrl=$wsUrl backendUrl=${config.backendUrl}"
                    )
                    currentRoom.connect(wsUrl, config.token)
                    ensureBodycamSpeakerRouting("room_connected")

                    // 4. Setup and publish video track
                    val localParticipant = currentRoom.localParticipant
                    val frameCapturer = BitmapFrameCapturer()
                    videoCapturer = frameCapturer
                    
                    _state.value = _state.value.copy(streamStatus = "Publishing")
                    val track = localParticipant.createVideoTrack(
                        name = "bodycam-camera",
                        capturer = frameCapturer
                    )
                    track.startCapture()
                    localVideoTrack = track
                    isTrackStarted = true
                    
                    localParticipant.publishVideoTrack(track)
                    
                    try {
                        localParticipant.setMicrophoneEnabled(true)
                    } catch (e: Exception) {
                        android.util.Log.e("LiveCaptureManager", "Failed to enable microphone", e)
                    }

                    _state.value = _state.value.copy(
                        isStreaming = true,
                        isCapturing = true,
                        sessionStartedAtElapsedMs = sessionRecordingStartedAtMs,
                        streamStatus = "Live and publishing",
                        syncStatus = "Streaming + Local recording",
                        liveProfileSummary = liveStreamProfile.summary,
                        usingFrontCamera = currentCameraFacing == CameraFacing.FRONT,
                        canFlipCamera = hasAlternateCamera(),
                        cameraSwitchInFlight = false,
                        sessionId = config.sessionId
                    )
                } catch (exception: Exception) {
                    android.util.Log.e("LiveCaptureManager", "Failed to start capture pipeline", exception)
                    
                    if (activeRecording != null) {
                        _state.value = _state.value.copy(
                            isStreaming = false,
                            isCapturing = true,
                            sessionStartedAtElapsedMs = sessionRecordingStartedAtMs,
                            canFlipCamera = hasAlternateCamera(),
                            streamStatus = "Recording Locally (Offline)",
                            syncStatus = "LiveKit unavailable; saving 10s segments locally",
                            lastError = exception.message ?: "Network or LiveKit failure"
                        )
                    } else {
                        stopImmediateInternal()
                        _state.value = _state.value.copy(
                            isStreaming = false,
                            isCapturing = false,
                            sessionStartedAtElapsedMs = null,
                            streamStatus = "Failed",
                            syncStatus = "Capture stopped",
                            lastError = exception.message ?: "Unknown start failure",
                            sessionId = null
                        )
                    }
                }
            }
        }
    }

    fun flipCamera() {
        if ((!_state.value.isStreaming && !_state.value.isCapturing) || isSwitchingCamera) {
            return
        }
        val targetFacing = alternateCameraFacing() ?: run {
            _state.value = _state.value.copy(syncStatus = "This device does not have another camera to switch to")
            return
        }
        pendingCameraFacing = targetFacing
        isSwitchingCamera = true
        _state.value = _state.value.copy(
            cameraSwitchInFlight = true,
            syncStatus = "Switching camera while keeping session ${activeConfig?.sessionId?.take(8) ?: ""}"
        )
        val recording = activeRecording
        if (recording != null) {
            stopActiveRecordingSafely()
        } else {
            switchCameraAndResume(targetFacing)
        }
    }

    private var lastThermalStatus: Int = -1
    private var thermalListener: android.os.PowerManager.OnThermalStatusChangedListener? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNetworkState()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshNetworkState(networkCapabilities)
        }

        override fun onLost(network: Network) {
            refreshNetworkState()
        }
    }

    private suspend fun bindCamera(owner: LifecycleOwner, previewView: PreviewView, highQuality: Boolean) {
        val provider = ProcessCameraProvider.getInstance(appContext).await()
        cameraProvider = provider
        registerAdaptiveCallbacksIfNeeded()
        val configuredProfile = if (profileRebindPending) {
            pendingLiveStreamProfile
        } else {
            profileFor(highQuality)
        }
        liveStreamProfile = configuredProfile
        pendingLiveStreamProfile = configuredProfile
        applyAdaptiveLiveProfile("camera bind")

        // Monitor thermal state if available (API 29+)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (thermalListener == null && powerManager != null) {
                val listener = android.os.PowerManager.OnThermalStatusChangedListener { status ->
                    if (status != lastThermalStatus) {
                        lastThermalStatus = status
                        val statusName = when (status) {
                            android.os.PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
                            android.os.PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
                            android.os.PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
                            android.os.PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
                            android.os.PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
                            android.os.PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
                            else -> "NONE"
                        }
                        android.util.Log.w("LiveCaptureManager", "Thermal status changed: $statusName ($status)")
                        if (status >= android.os.PowerManager.THERMAL_STATUS_SEVERE) {
                            _state.value = _state.value.copy(
                                syncStatus = "Thermal warning: $statusName. Device may throttle.",
                                thermalThrottling = true
                            )
                        } else {
                            _state.value = _state.value.copy(thermalThrottling = false)
                        }
                        applyAdaptiveLiveProfile("thermal status")
                    }
                }
                thermalListener = listener
                powerManager.addThermalStatusListener(ContextCompat.getMainExecutor(appContext), listener)
            }
        }

        val preferredFacing = pendingCameraFacing ?: currentCameraFacing
        val cameraSelector = selectCamera(provider, preferredFacing)
        val targetRotation = previewView.display?.rotation ?: currentTargetRotation
        updateTargetRotation(targetRotation)

        val previewBuilder = Preview.Builder()
        configureCamera2Interop(previewBuilder)
        val preview = previewBuilder.build().also {
            it.targetRotation = targetRotation
            it.surfaceProvider = previewView.surfaceProvider
        }
        previewUseCase = preview

        // Keep the existing local segment recording choices intact while the shared live
        // analyzer path runs at the repo's safer 720p profile.
        val targetQuality = if (highQuality) Quality.FHD else Quality.SD
        android.util.Log.d("LiveCaptureManager", "Configuring recording with quality: $targetQuality")
        
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(targetQuality, FallbackStrategy.lowerQualityOrHigherThan(targetQuality)))
            .build()
        val capture = VideoCapture.withOutput(recorder).also {
            it.targetRotation = targetRotation
        }
        videoCapture = capture
        
        val analysisBuilder = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            liveStreamProfile.analysisResolution,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
            )
        configureCamera2Interop(analysisBuilder)
        val analysis = analysisBuilder.build()
            .also {
                it.targetRotation = targetRotation
            }
        analysisUseCase = analysis
            
        var lastFrameTime = 0L
        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
            val currentTime = SystemClock.elapsedRealtime()
            if (currentTime - lastFrameTime < liveStreamProfile.frameIntervalMs) {
                imageProxy.close()
                return@setAnalyzer
            }
            lastFrameTime = currentTime

            imageProxy.use { proxy ->
                val currentCapturer = videoCapturer
                // Use isTrackStarted as the primary guard for pushing frames
                if (currentCapturer == null || !isTrackStarted) {
                    return@use
                }

                try {
                    val bitmap = proxy.toBitmapCompatible()
                    val finalBitmap = transformBitmapForStreaming(
                        bitmap = bitmap,
                        rotationDegrees = proxy.imageInfo.rotationDegrees,
                        mirrorHorizontally = currentCameraFacing == CameraFacing.FRONT
                    )
                    
                    if (isTrackStarted) {
                        // Keep a small backlog of recent frames alive while LiveKit's
                        // native video thread finishes consuming them.
                        retainLiveKitFrame(finalBitmap)
                        currentCapturer.pushBitmap(finalBitmap, 0)
                    } else if (!finalBitmap.isRecycled) {
                        finalBitmap.recycle()
                    }
                } catch (e: Exception) {
                    android.util.Log.v("LiveCaptureManager", "Frame push failed: ${e.message}")
                }
            }
        }

        val useCaseGroup = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(capture)
            .addUseCase(analysis)
            .build()

        try {
            provider.unbindAll()
            boundCamera = provider.bindToLifecycle(
                owner,
                cameraSelector,
                useCaseGroup
            )
            android.util.Log.i("LiveCaptureManager", "Successfully bound camera use cases (Preview + VideoCapture + ImageAnalysis)")
        } catch (e: Exception) {
            android.util.Log.e("LiveCaptureManager", "Failed to bind UseCaseGroup (full pipeline), attempting fallback without ImageAnalysis", e)
            try {
                val fallbackGroup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(capture)
                    .build()
                provider.unbindAll()
                boundCamera = provider.bindToLifecycle(
                    owner,
                    cameraSelector,
                    fallbackGroup
                )
                android.util.Log.i("LiveCaptureManager", "Successfully bound fallback camera use cases (Preview + VideoCapture)")
                _state.value = _state.value.copy(
                    isStreaming = false,
                    streamStatus = "Streaming disabled (HW limit)",
                    syncStatus = "Recording only"
                )
            } catch (e2: Exception) {
                boundCamera = null
                android.util.Log.e("LiveCaptureManager", "Fatal: Failed to bind even basic recording", e2)
                throw e2
            }
        }

        currentCameraFacing = resolvedFacing(provider, preferredFacing)
        pendingCameraFacing = null
        val resolvedFacingName = if (currentCameraFacing == CameraFacing.FRONT) "FRONT" else "BACK"
        boundCamera?.let { camera ->
            deviceCapabilities = CameraCapabilityProbe.probeFromCameraInfo(
                cameraInfo = camera.cameraInfo,
                cameraFacing = resolvedFacingName,
                hardwareManager = hardwareManager,
                appContext = appContext
            )
            resolvedOemEisKey = CameraCapabilityProbe.resolveOemEisCaptureKey(appContext, camera.cameraInfo)
            if (cameraXTorchActive) {
                if (camera.cameraInfo.hasFlashUnit()) {
                    runCatching { camera.cameraControl.enableTorch(true) }
                } else {
                    cameraXTorchActive = false
                    torchSource = if (externalTorchActive) "oem" else "none"
                }
            }
        }
        boostRuntimeFailed = false
        oemEisRuntimeFailed = false
        applyCameraControlPolicies("camera bind")
        _state.value = _state.value.copy(
            liveProfileSummary = liveStreamProfile.summary,
            usingFrontCamera = currentCameraFacing == CameraFacing.FRONT,
            canFlipCamera = hasAlternateCamera(provider),
            cameraXTorchActive = cameraXTorchActive,
            deviceCapabilities = deviceCapabilities
        )
    }

    fun setLowLightEnabled(enabled: Boolean) {
        lowLightRequested = enabled
        boostRuntimeFailed = false
        applyCameraControlPolicies("user toggle")
    }

    fun setEisEnabled(enabled: Boolean) {
        eisRequested = enabled
        oemEisRuntimeFailed = false
        applyCameraControlPolicies("eis toggle")
    }

    fun setLightingScenario(scenario: LightingScenario) {
        lightingScenario = scenario
        _state.value = _state.value.copy(lightingScenario = scenario)
    }

    fun syncHardwareState(nightVisionActive: Boolean, oemTorchActive: Boolean) {
        val nvChanged = oemNightVisionActive != nightVisionActive
        oemNightVisionActive = nightVisionActive
        externalTorchActive = oemTorchActive
        if (oemTorchActive) {
            torchSource = "oem"
        } else if (!cameraXTorchActive) {
            torchSource = "none"
        }
        if (nvChanged) {
            applyCameraControlPolicies("oem ir toggle")
        }
    }

    fun setCameraXTorch(enabled: Boolean): Boolean {
        val camera = boundCamera ?: return false
        if (!camera.cameraInfo.hasFlashUnit()) {
            return false
        }
        return runCatching {
            camera.cameraControl.enableTorch(enabled)
            cameraXTorchActive = enabled
            torchSource = when {
                enabled -> "camerax"
                externalTorchActive -> "oem"
                else -> "none"
            }
            _state.value = _state.value.copy(cameraXTorchActive = enabled)
            true
        }.getOrElse { error ->
            android.util.Log.w("LiveCaptureManager", "CameraX torch toggle failed: ${error.message}")
            false
        }
    }

    suspend fun refreshStandbyCapabilities(): DeviceCameraCapabilities? {
        val probed = boundCamera?.let { camera ->
            val facingName = if (currentCameraFacing == CameraFacing.FRONT) "FRONT" else "BACK"
            resolvedOemEisKey = CameraCapabilityProbe.resolveOemEisCaptureKey(appContext, camera.cameraInfo)
            CameraCapabilityProbe.probeFromCameraInfo(camera.cameraInfo, facingName, hardwareManager, appContext)
        } ?: CameraCapabilityProbe.probeStandbyBackCamera(appContext, hardwareManager)
        if (probed != null) {
            deviceCapabilities = probed
            applyCameraControlPolicies("capability probe")
        }
        return probed
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyCameraControlPolicies(reason: String) {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = lowLightRequested,
            oemNightVisionActive = oemNightVisionActive,
            capabilities = deviceCapabilities,
            boostRuntimeFailed = boostRuntimeFailed
        )
        activeLowLightResolution = resolution

        val eisResolution = EisPolicyResolver.resolve(
            eisRequested = eisRequested,
            capabilities = deviceCapabilities,
            oemEisRuntimeFailed = oemEisRuntimeFailed
        )
        activeEisResolution = eisResolution

        val camera = boundCamera
        if (camera != null) {
            val targetAeMode = if (
                resolution.useCamera2LowLightBoost &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
            ) {
                CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
            } else {
                CaptureRequest.CONTROL_AE_MODE_ON
            }
            val targetStabMode = if (eisResolution.applyStandardVideoStabilization) {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            }
            val oemEisKey = if (eisResolution.applyOemPixsmartKey && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolvedOemEisKey ?: CameraCapabilityProbe.resolveOemEisCaptureKey(appContext, camera.cameraInfo)
                    ?.also { resolvedOemEisKey = it }
            } else {
                null
            }
            val oemEisValue = if (eisResolution.enabled) 1 else 0

            runCatching {
                val optionsBuilder = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, targetAeMode)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, targetStabMode)
                if (oemEisKey != null) {
                    optionsBuilder.setCaptureRequestOption(oemEisKey, oemEisValue)
                }
                val options = optionsBuilder.build()
                val future = Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options)
                future.addListener(
                    {
                        try {
                            future.get()
                        } catch (error: Exception) {
                            val cause = (error as? ExecutionException)?.cause ?: error
                            if (
                                error is CancellationException ||
                                cause is CancellationException ||
                                cause is CameraControl.OperationCanceledException ||
                                boundCamera !== camera
                            ) {
                                android.util.Log.d(
                                    "LiveCaptureManager",
                                    "Camera2 policy update cancelled during $reason"
                                )
                                return@addListener
                            }
                            android.util.Log.w(
                                "LiveCaptureManager",
                                "Camera2 options failed during $reason (ae=$targetAeMode stab=$targetStabMode oemEis=$oemEisValue): ${cause.message}"
                            )
                            if (oemEisKey != null && !oemEisRuntimeFailed) {
                                oemEisRuntimeFailed = true
                                applyCameraControlPolicies("oem eis runtime fallback")
                            } else if (resolution.useCamera2LowLightBoost && !boostRuntimeFailed) {
                                boostRuntimeFailed = true
                                applyCameraControlPolicies("boost runtime fallback")
                            }
                        }
                    },
                    ContextCompat.getMainExecutor(appContext)
                )
            }.onFailure { error ->
                android.util.Log.w("LiveCaptureManager", "Unable to apply Camera2 options: ${error.message}")
                if (oemEisKey != null && !oemEisRuntimeFailed) {
                    oemEisRuntimeFailed = true
                    applyCameraControlPolicies("oem eis runtime fallback")
                    return
                }
                if (resolution.useCamera2LowLightBoost && !boostRuntimeFailed) {
                    boostRuntimeFailed = true
                    applyCameraControlPolicies("boost runtime fallback")
                    return
                }
            }

            if (camera.cameraInfo.exposureState.isExposureCompensationSupported) {
                runCatching {
                    camera.cameraControl.setExposureCompensationIndex(resolution.targetExposureIndex)
                }.onFailure { error ->
                    android.util.Log.w("LiveCaptureManager", "Exposure compensation update failed: ${error.message}")
                }
            }
        }

        android.util.Log.i(
            "LiveCaptureManager",
            "Camera policies applied ($reason): lowLight=${resolution.effectiveMode.wireValue}/${resolution.strategy.wireValue} " +
                "ev=${resolution.targetExposureIndex} eis=${eisResolution.enabled}/${eisResolution.strategy.wireValue}"
        )

        _state.value = _state.value.copy(
            lowLightRequested = lowLightRequested,
            lowLightModeLabel = resolution.effectiveMode.label,
            lowLightStrategyLabel = resolution.strategy.label,
            lowLightStatusSummary = resolution.statusSummary,
            lowLightFallbackReason = resolution.fallbackReason,
            lightingScenario = lightingScenario,
            deviceCapabilities = deviceCapabilities,
            eisEnabled = eisRequested,
            eisStatusSummary = eisResolution.statusSummary
        )
    }

    private fun createBodycamAudioHandler(): AudioSwitchHandler {
        return AudioSwitchHandler(appContext).apply {
            preferredDeviceList = listOf(
                AudioDevice.BluetoothHeadset::class.java,
                AudioDevice.WiredHeadset::class.java,
                AudioDevice.Speakerphone::class.java,
                AudioDevice.Earpiece::class.java
            )
            audioMode = AudioManager.MODE_IN_COMMUNICATION
            manageAudioFocus = true
            forceHandleAudioRouting = true
        }
    }

    private fun ensureBodycamSpeakerRouting(reason: String) {
        val handler = audioSwitchHandler ?: return
        runCatching {
            val available = handler.availableAudioDevices
            val selected = handler.selectedAudioDevice
            val speaker = available.filterIsInstance<AudioDevice.Speakerphone>().firstOrNull()
            val shouldPreferSpeaker =
                selected !is AudioDevice.BluetoothHeadset && selected !is AudioDevice.WiredHeadset
            if (shouldPreferSpeaker && speaker != null && selected !is AudioDevice.Speakerphone) {
                handler.selectDevice(speaker)
            }
            android.util.Log.i(
                "LiveCaptureManager",
                "Audio routing check ($reason): selected=${handler.selectedAudioDevice?.name ?: "none"} available=${available.joinToString { it.name }}"
            )
        }.onFailure { error ->
            android.util.Log.w("LiveCaptureManager", "Failed to enforce speaker audio routing ($reason): ${error.message}")
        }
    }

    private fun launchRoomEvents(currentRoom: Room) {
        captureScope.launch {
            currentRoom.events.collect { event ->
                when (event) {
                    is RoomEvent.Reconnecting -> {
                        _state.value = _state.value.copy(streamStatus = "Reconnecting")
                    }

                    is RoomEvent.Reconnected -> {
                        _state.value = _state.value.copy(streamStatus = "Reconnected")
                        ensureBodycamSpeakerRouting("room_reconnected")
                    }

                    is RoomEvent.TrackSubscribed -> {
                        val track = event.track
                        if (track is RemoteAudioTrack) {
                            track.enabled = true
                            runCatching { track.setVolume(1.0) }
                            ensureBodycamSpeakerRouting("remote_audio_subscribed")
                            android.util.Log.i(
                                "LiveCaptureManager",
                                "Subscribed to remote audio track participant=${event.participant.name ?: event.participant.identity} sid=${event.publication.sid}"
                            )
                        }
                    }

                    is RoomEvent.TrackUnsubscribed -> {
                        if (event.track is RemoteAudioTrack) {
                            android.util.Log.i(
                                "LiveCaptureManager",
                                "Remote audio track unsubscribed participant=${event.participant.name ?: event.participant.identity}"
                            )
                        }
                    }

                    is RoomEvent.Disconnected -> {
                        isTrackStarted = false
                        localVideoTrack?.stopCapture()
                        localVideoTrack?.stop()
                        localVideoTrack = null
                        room = null
                        runCatching { audioSwitchHandler?.stop() }
                        audioSwitchHandler = null
                        videoCapturer = null
                        _state.value = _state.value.copy(
                            isStreaming = false,
                            streamStatus = "Disconnected",
                            syncStatus = event.error?.message ?: "Room disconnected; local recording continues"
                        )
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun startSegmentRecording() {
        val capture = videoCapture ?: return
        val config = activeConfig ?: return
        val segmentsDir = PendingUploadStore.segmentsDir(appContext)
        val outputFile = File(segmentsDir, "segment-${System.currentTimeMillis()}.mp4")
        activeSegmentFilePath = outputFile.absolutePath
        val outputOptions = FileOutputOptions.Builder(outputFile).build()
        var pendingRecording = capture.output.prepareRecording(appContext, outputOptions)
        activeSegmentSequence = nextSegmentSequence
        activeSegmentStartedAt = Instant.now()
        activeSegmentCapturedAt = activeSegmentStartedAt
        activeSegmentSessionElapsedStartMs = sessionElapsedNowMs()

        try {
            pendingRecording = pendingRecording.withAudioEnabled()
        } catch (_: SecurityException) {
            _state.value = _state.value.copy(syncStatus = "Local recording continuing without microphone track")
        }

        activeRecording = pendingRecording.start(ContextCompat.getMainExecutor(appContext)) { event ->
            handleRecordingEvent(config, outputFile, event)
        }
        android.util.Log.d("LiveCaptureManager", "Local segment recording started: ${outputFile.name}")
        activeSegmentStartedAtMs = SystemClock.elapsedRealtime()
        activeSegmentHasData = false
        delayedStopPending = false
        mainHandler.postDelayed(segmentStopper, SEGMENT_DURATION_MS)
    }

    private fun handleRecordingEvent(
        config: ActiveSessionConfig,
        file: File,
        event: VideoRecordEvent
    ) {
        when (event) {
            is VideoRecordEvent.Start -> {
                _state.value = _state.value.copy(syncStatus = "Recording segment ${file.name}")
            }

            is VideoRecordEvent.Status -> {
                if (!activeSegmentHasData) {
                    activeSegmentHasData = event.recordingStats.numBytesRecorded > 0L ||
                            event.recordingStats.recordedDurationNanos > 0L
                }
            }

            is VideoRecordEvent.Finalize -> {
                mainHandler.removeCallbacks(segmentStopper)
                mainHandler.removeCallbacks(delayedRecordingStopper)
                delayedStopPending = false
                activeRecording = null
                activeSegmentFilePath = null
                
                val duration = nanosToSeconds(event.recordingStats.recordedDurationNanos)
                val size = file.length()
                val noValidDataOnExpectedStop = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA &&
                        (stopRequested || pendingCameraFacing != null || isSwitchingCamera)
                
                if (!event.hasError() && file.exists() && duration >= MIN_UPLOAD_DURATION_SEC && size > 1024) {
                    android.util.Log.d("LiveCaptureManager", "Segment finalized: ${file.name}, duration: $duration s, size: $size bytes")
                    val segmentEndedAt = Instant.now()
                    val sessionElapsedEndMs = sessionElapsedNowMs(activeSegmentSessionElapsedStartMs + (duration * 1000L))
                    enqueueUpload(
                        config = config,
                        file = file,
                        durationSeconds = duration,
                        segmentSequence = activeSegmentSequence,
                        capturedAt = activeSegmentCapturedAt,
                        segmentStartedAt = activeSegmentStartedAt,
                        segmentEndedAt = segmentEndedAt,
                        sessionElapsedStartMs = activeSegmentSessionElapsedStartMs,
                        sessionElapsedEndMs = sessionElapsedEndMs
                    )
                    nextSegmentSequence += 1
                } else {
                    if (event.hasError() && !noValidDataOnExpectedStop) {
                        android.util.Log.e("LiveCaptureManager", "Segment finalize error: ${event.error}, cause: ${event.cause?.message}")
                        _state.value = _state.value.copy(
                            syncStatus = "Segment finalize error: ${event.cause?.message ?: event.error}"
                        )
                    } else if (noValidDataOnExpectedStop) {
                        android.util.Log.w(
                            "LiveCaptureManager",
                            "Discarding segment ${file.name} because stop/switch happened before first data frame was produced"
                        )
                    } else {
                        android.util.Log.d("LiveCaptureManager", "Discarding short or empty segment: ${file.name}, duration: ${duration}s, size: $size")
                    }
                    if (!file.delete()) {
                        android.util.Log.w("LiveCaptureManager", "Failed to delete discarded segment file ${file.absolutePath}")
                    }
                }

                val shouldRebindForProfile = profileRebindPending
                activeSegmentStartedAtMs = 0L
                activeSegmentHasData = false
                segmentRestartPendingForRotation = false
                resetActiveSegmentTracking()

                if (pendingCameraFacing != null) {
                    switchCameraAndResume(pendingCameraFacing!!)
                } else if (shouldRebindForProfile) {
                    rebindCapturePipelineForLiveProfile()
                } else if ((_state.value.isStreaming || _state.value.isCapturing) && !stopRequested && activeConfig != null) {
                    startSegmentRecording()
                } else if (stopRequested) {
                    teardownCapturePipeline()
                    completeGracefulStop()
                    notifyStopSafeToReleaseIfIdle()
                }
            }

            else -> Unit
        }
    }

    private fun enqueueUpload(
        config: ActiveSessionConfig,
        file: File,
        durationSeconds: Int,
        segmentSequence: Int,
        capturedAt: Instant?,
        segmentStartedAt: Instant?,
        segmentEndedAt: Instant,
        sessionElapsedStartMs: Long,
        sessionElapsedEndMs: Long
    ) {
        val clipFacing = if (currentCameraFacing == CameraFacing.FRONT) "FRONT" else "BACK"
        val captureTelemetryJson = LowLightPolicyResolver.buildCaptureTelemetryJson(
            resolution = activeLowLightResolution,
            lowLightRequested = lowLightRequested,
            capabilities = deviceCapabilities,
            torchActive = cameraXTorchActive || externalTorchActive,
            torchSource = torchSource,
            nightVisionActive = oemNightVisionActive,
            photosensitiveLevel = hardwareManager.getPhotosensitiveLevel(),
            lightingScenario = lightingScenario,
            eisEnabled = eisRequested,
            eisStrategy = activeEisResolution.strategy
        )
        android.util.Log.i(
            "LiveCaptureManager",
            "Queueing segment upload sessionId=${config.sessionId} sequence=$segmentSequence durationSeconds=$durationSeconds sessionElapsedStartMs=$sessionElapsedStartMs sessionElapsedEndMs=$sessionElapsedEndMs file=${file.name}"
        )
        val manifest = PendingUploadManifest(
            sessionId = config.sessionId,
            backendUrl = config.backendUrl,
            filePath = file.absolutePath,
            durationSeconds = durationSeconds,
            cameraFacing = clipFacing,
            capturedAt = (capturedAt ?: segmentStartedAt ?: segmentEndedAt).toString(),
            segmentSequence = segmentSequence,
            segmentStartedAt = segmentStartedAt?.toString(),
            segmentEndedAt = segmentEndedAt.toString(),
            sessionElapsedStartMs = sessionElapsedStartMs,
            sessionElapsedEndMs = sessionElapsedEndMs,
            highQuality = currentHighQuality,
            captureTelemetryJson = captureTelemetryJson
        )
        PendingUploadStore.writeManifest(file, manifest)
        enqueueManifestWork(
            manifest = manifest,
            segmentFile = file,
            fallbackAuthToken = config.authToken,
            replaceExisting = false
        )
        publishUploadQueueState("Queued ${file.name}")
    }

    private fun enqueueManifestWork(
        manifest: PendingUploadManifest,
        segmentFile: File,
        fallbackAuthToken: String?,
        replaceExisting: Boolean
    ) {
        val inputData = PendingUploadStore.buildWorkInputData(
            manifest = manifest,
            segmentFile = segmentFile,
            fallbackAuthToken = fallbackAuthToken
        )
        val request = OneTimeWorkRequestBuilder<UploadRecordingWorker>()
            .setInputData(inputData)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(PendingUploadStore.UPLOAD_WORK_TAG)
            .build()

        workManager.enqueueUniqueWork(
            PendingUploadStore.uniqueWorkName(manifest.sessionId, manifest.segmentSequence),
            if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun reconcilePendingUploads(
        replaceExisting: Boolean = false,
        fallbackAuthToken: String? = null
    ): PendingSegmentsScan {
        val scan = PendingUploadStore.scanSegmentsDir(
            segmentsDir = PendingUploadStore.segmentsDir(appContext),
            activeRecordingPath = activeSegmentFilePath
        )
        for (entry in scan.manifests) {
            enqueueManifestWork(
                manifest = entry.manifest,
                segmentFile = entry.segmentFile,
                fallbackAuthToken = fallbackAuthToken,
                replaceExisting = replaceExisting
            )
        }
        publishUploadQueueState(legacyOrphanCountOverride = scan.legacyOrphanFiles.size)
        android.util.Log.i(
            "LiveCaptureManager",
            "Reconciled pending uploads manifests=${scan.manifests.size} legacyOrphans=${scan.legacyOrphanFiles.size} totalBytes=${scan.totalBytes} replaceExisting=$replaceExisting"
        )
        return scan
    }

    suspend fun recoverLegacyOrphanRecordings(
        backendUrl: String,
        authToken: String,
        user: StoredUser,
        repository: BackendRepository
    ): Int {
        val initialScan = PendingUploadStore.scanSegmentsDir(
            segmentsDir = PendingUploadStore.segmentsDir(appContext),
            activeRecordingPath = activeSegmentFilePath
        )
        if (initialScan.legacyOrphanFiles.isEmpty()) {
            reconcilePendingUploads(replaceExisting = true, fallbackAuthToken = authToken)
            return 0
        }

        val recoveryLabel = "RECOVERY-${
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.US)
                .withZone(ZoneOffset.UTC)
                .format(Instant.now())
        }"
        val sessionResp = repository.createWorkerSession(backendUrl, authToken, user, recoveryLabel)
        var elapsedCursorMs = 0L
        var recoveredCount = 0

        for ((seq, file) in initialScan.legacyOrphanFiles.withIndex()) {
            val durationSec = withContext(Dispatchers.IO) { readVideoDurationSeconds(file) }
            val capturedAt = Instant.ofEpochMilli(file.lastModified())
            val segmentEndedAt = capturedAt.plusSeconds(durationSec.toLong())
            val telemetryJson = LowLightPolicyResolver.buildCaptureTelemetryJson(
                resolution = activeLowLightResolution,
                lowLightRequested = false,
                capabilities = deviceCapabilities,
                torchActive = false,
                torchSource = "none",
                nightVisionActive = false,
                photosensitiveLevel = null,
                lightingScenario = LightingScenario.UNSET
            )
            val manifest = PendingUploadManifest(
                sessionId = sessionResp.id,
                backendUrl = backendUrl,
                filePath = file.absolutePath,
                durationSeconds = durationSec,
                cameraFacing = "BACK",
                capturedAt = capturedAt.toString(),
                segmentSequence = seq,
                segmentStartedAt = capturedAt.toString(),
                segmentEndedAt = segmentEndedAt.toString(),
                sessionElapsedStartMs = elapsedCursorMs,
                sessionElapsedEndMs = elapsedCursorMs + (durationSec * 1000L),
                highQuality = false,
                captureTelemetryJson = telemetryJson
            )
            PendingUploadStore.writeManifest(file, manifest)
            enqueueManifestWork(
                manifest = manifest,
                segmentFile = file,
                fallbackAuthToken = authToken,
                replaceExisting = true
            )
            elapsedCursorMs += durationSec * 1000L
            recoveredCount++
        }

        runCatching {
            repository.endSession(backendUrl, authToken, sessionResp.id)
        }.onFailure { error ->
            android.util.Log.w("LiveCaptureManager", "Unable to close recovery session ${sessionResp.id}: ${error.message}")
        }

        reconcilePendingUploads(replaceExisting = false, fallbackAuthToken = authToken)
        return recoveredCount
    }

    private fun readVideoDurationSeconds(file: File): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 10_000L
            (durationMs / 1000.0).roundToInt().coerceAtLeast(1)
        } catch (_: Exception) {
            10
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun observeUploadQueue() {
        captureScope.launch {
            workManager.getWorkInfosByTagFlow(PendingUploadStore.UPLOAD_WORK_TAG).collect { workInfos ->
                val activeStates = workInfos.filter { !it.state.isFinished }
                val queued = activeStates.count {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                }
                val running = activeStates.count { it.state == WorkInfo.State.RUNNING }
                cachedQueuedUploads = queued
                cachedUploadingUploads = running
                val scan = withContext(Dispatchers.IO) {
                    PendingUploadStore.scanSegmentsDir(
                        segmentsDir = PendingUploadStore.segmentsDir(appContext),
                        activeRecordingPath = activeSegmentFilePath
                    )
                }
                updateUploadQueueState(
                    queuedUploads = queued,
                    uploadingUploads = running,
                    legacyOrphans = scan.legacyOrphanFiles.size,
                    manifestCount = scan.manifests.size
                )
                if (activeStates.isEmpty() && scan.manifests.isEmpty()) {
                    notifyStopSafeToReleaseIfIdle()
                }
            }
        }
    }

    private fun resetActiveSegmentTracking() {
        activeSegmentSequence = 0
        activeSegmentCapturedAt = null
        activeSegmentStartedAt = null
        activeSegmentSessionElapsedStartMs = 0L
    }

    private fun completeGracefulStop() {
        stopRequested = false
        val pendingCount = _state.value.pendingUploadCount
        _state.value = _state.value.copy(
            isStreaming = false,
            isCapturing = false,
            sessionStartedAtElapsedMs = null,
            streamStatus = "Stopped",
            syncStatus = if (pendingCount == 0) {
                "Capture stopped"
            } else {
                "Capture stopped; $pendingCount upload(s) continuing in background"
            },
            sessionId = null,
            lastError = null,
            usingFrontCamera = false,
            canFlipCamera = false,
            cameraSwitchInFlight = false,
            thermalThrottling = false
        )
    }

    private fun publishUploadQueueState(
        syncStatusOverride: String? = null,
        legacyOrphanCountOverride: Int? = null
    ) {
        val queued = cachedQueuedUploads
        val running = cachedUploadingUploads
        val scan = if (legacyOrphanCountOverride == null) {
            PendingUploadStore.scanSegmentsDir(
                segmentsDir = PendingUploadStore.segmentsDir(appContext),
                activeRecordingPath = activeSegmentFilePath
            )
        } else {
            null
        }
        val legacyOrphans = legacyOrphanCountOverride ?: scan?.legacyOrphanFiles?.size ?: _state.value.legacyOrphanUploadCount
        val manifestCount = scan?.manifests?.size ?: _state.value.pendingUploadCount
        updateUploadQueueState(
            queuedUploads = queued,
            uploadingUploads = running,
            legacyOrphans = legacyOrphans,
            manifestCount = manifestCount,
            syncStatusOverride = syncStatusOverride
        )
    }

    private fun updateUploadQueueState(
        queuedUploads: Int,
        uploadingUploads: Int,
        legacyOrphans: Int,
        manifestCount: Int,
        syncStatusOverride: String? = null
    ) {
        val pendingUploads = maxOf(queuedUploads + uploadingUploads, manifestCount)
        val queueSummary = when {
            pendingUploads > 0 && legacyOrphans > 0 ->
                "Queue: $pendingUploads pending ($uploadingUploads uploading) + $legacyOrphans unqueued"
            pendingUploads > 0 ->
                "Queue: $pendingUploads pending ($queuedUploads queued, $uploadingUploads uploading)"
            legacyOrphans > 0 ->
                "$legacyOrphans local clip(s) awaiting sync"
            else -> "Queue clear"
        }
        _state.value = _state.value.copy(
            syncStatus = syncStatusOverride ?: _state.value.syncStatus,
            uploadQueueSummary = queueSummary,
            pendingUploadCount = pendingUploads,
            queuedUploadCount = queuedUploads,
            uploadingUploadCount = uploadingUploads,
            legacyOrphanUploadCount = legacyOrphans
        )
    }

    private fun sessionElapsedNowMs(fallbackMs: Long = 0L): Long {
        return if (sessionRecordingStartedAtMs > 0L) {
            SystemClock.elapsedRealtime() - sessionRecordingStartedAtMs
        } else {
            fallbackMs
        }
    }

    private fun notifyStopSafeToReleaseIfIdle() {
        if (activeRecording == null && _state.value.pendingUploadCount == 0 && activeConfig == null) {
            _state.value = _state.value.copy(syncStatus = "Capture idle")
            onStopSafeToRelease?.invoke()
        }
    }

    private fun stopActiveRecordingSafely() {
        val recording = activeRecording ?: return
        if (activeSegmentHasData) {
            recording.stop()
            return
        }

        val elapsedMs = SystemClock.elapsedRealtime() - activeSegmentStartedAtMs
        val remainingDelayMs = MIN_SEGMENT_STOP_DELAY_MS - elapsedMs
        if (remainingDelayMs <= 0L) {
            recording.stop()
            return
        }

        if (!delayedStopPending) {
            delayedStopPending = true
            _state.value = _state.value.copy(syncStatus = "Waiting for camera warm-up before finalizing segment")
            mainHandler.postDelayed(delayedRecordingStopper, remainingDelayMs)
        }
    }

    private fun transformBitmapForStreaming(
        bitmap: Bitmap,
        rotationDegrees: Int,
        mirrorHorizontally: Boolean
    ): Bitmap {
        if (rotationDegrees == 0 && !mirrorHorizontally) {
            return bitmap
        }

        val matrix = android.graphics.Matrix().apply {
            if (rotationDegrees != 0) {
                postRotate(rotationDegrees.toFloat())
            }
            if (mirrorHorizontally) {
                postScale(-1f, 1f)
            }
        }
        val transformed = android.graphics.Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            matrix,
            true
        )
        if (transformed != bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return transformed.ensureArgb8888()
    }

    private fun requestSegmentRestartForRotationChange() {
        captureScope.launch {
            operationMutex.withLock {
                if (
                    segmentRestartPendingForRotation ||
                    activeRecording == null ||
                    (!_state.value.isStreaming && !_state.value.isCapturing) ||
                    stopRequested ||
                    pendingCameraFacing != null ||
                    isSwitchingCamera
                ) {
                    return@withLock
                }

                segmentRestartPendingForRotation = true
                _state.value = _state.value.copy(
                    syncStatus = "Rotating capture for the new device orientation"
                )
                stopActiveRecordingSafely()
            }
        }
    }

    private fun normalizeLiveKitUrl(liveKitUrl: String, backendUrl: String): String {
        val trimmedLiveKitUrl = liveKitUrl.trim()
        if (trimmedLiveKitUrl.isBlank()) {
            throw IllegalStateException("LiveKit URL is blank")
        }

        val liveKitUri = trimmedLiveKitUrl.toUriOrNull()
        val backendUri = backendUrl.trim().toUriOrNull()
        val fallbackHost = backendUri?.host?.takeIf { it.isNotBlank() }
        val liveKitHost = liveKitUri?.host?.lowercase()
        val liveKitScheme = liveKitUri?.scheme?.lowercase()
        val needsHostRewrite = liveKitHost in LOOPBACK_HOSTS && !fallbackHost.isNullOrBlank()

        val normalizedScheme = when (liveKitScheme) {
            "ws", "wss" -> liveKitScheme
            "http" -> "ws"
            "https" -> "wss"
            null -> if (backendUri?.scheme.equals("https", ignoreCase = true)) "wss" else "ws"
            else -> liveKitScheme
        }

        return if (liveKitUri != null) {
            val builder = liveKitUri.buildUpon().scheme(normalizedScheme)
            if (needsHostRewrite) {
                val rewrittenHost = requireNotNull(fallbackHost)
                builder.encodedAuthority(
                    buildAuthority(
                        host = rewrittenHost,
                        port = liveKitUri.port,
                        userInfo = liveKitUri.encodedUserInfo
                    )
                )
            }
            builder.build().toString()
        } else {
            val rawAuthority = trimmedLiveKitUrl.removePrefix("//").removePrefix("/")
            val rewrittenAuthority = if (!fallbackHost.isNullOrBlank()) {
                LOOPBACK_PREFIX_REGEX.replaceFirst(rawAuthority, fallbackHost)
            } else {
                rawAuthority
            }
            "$normalizedScheme://$rewrittenAuthority"
        }
    }

    private fun String.toUriOrNull(): Uri? =
        runCatching { Uri.parse(this) }.getOrNull()?.takeIf { !it.toString().isBlank() }

    private fun buildAuthority(host: String, port: Int, userInfo: String?): String {
        val authorityHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
        val hostWithPort = if (port >= 0) "$authorityHost:$port" else authorityHost
        return if (userInfo.isNullOrBlank()) hostWithPort else "$userInfo@$hostWithPort"
    }

    private fun switchCameraAndResume(targetFacing: CameraFacing) {
        val preview = previewView ?: return
        
        if ((!_state.value.isStreaming && !_state.value.isCapturing) || stopRequested) {
            isSwitchingCamera = false
            pendingCameraFacing = null
            return
        }

        pendingCameraFacing = targetFacing
        captureScope.launch {
            runCatching {
                bindCamera(captureLifecycleOwner, preview, currentHighQuality)
            }.onSuccess {
                isSwitchingCamera = false
                _state.value = _state.value.copy(
                    cameraSwitchInFlight = false,
                    syncStatus = "Switched camera; continuing same session ${activeConfig?.sessionId?.take(8) ?: ""}"
                )
                if ((_state.value.isStreaming || _state.value.isCapturing) && !stopRequested) {
                    startSegmentRecording()
                }
            }.onFailure { exception ->
                isSwitchingCamera = false
                pendingCameraFacing = null
                _state.value = _state.value.copy(
                    cameraSwitchInFlight = false,
                    syncStatus = "Camera switch failed",
                    lastError = exception.message ?: "Unable to switch camera"
                )
                if ((_state.value.isStreaming || _state.value.isCapturing) && !stopRequested && activeRecording == null) {
                    startSegmentRecording()
                }
            }
        }
    }

    private fun selectCamera(provider: ProcessCameraProvider, preferredFacing: CameraFacing): CameraSelector {
        val preferredSelector = selectorFor(preferredFacing)
        if (provider.hasCamera(preferredSelector)) {
            android.util.Log.d("LiveCaptureManager", "Using ${preferredFacing.name} camera")
            return preferredSelector
        }
        val alternateFacing = alternateOf(preferredFacing)
        val alternateSelector = selectorFor(alternateFacing)
        if (provider.hasCamera(alternateSelector)) {
            android.util.Log.d("LiveCaptureManager", "Preferred camera unavailable; falling back to ${alternateFacing.name}")
            return alternateSelector
        }
        val availableCameras = provider.availableCameraInfos
        if (availableCameras.isNotEmpty()) {
            android.util.Log.d("LiveCaptureManager", "Falling back to first available camera: ${availableCameras[0]}")
            return availableCameras[0].cameraSelector
        }
        throw IllegalStateException("No available camera found")
    }

    private fun configureCamera2Interop(builder: Preview.Builder) {
        applyCommonCamera2Options(Camera2Interop.Extender(builder))
    }

    private fun configureCamera2Interop(builder: ImageAnalysis.Builder) {
        applyCommonCamera2Options(Camera2Interop.Extender(builder))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyCommonCamera2Options(extender: Camera2Interop.Extender<*>) {
        extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_AF_MODE,
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        )
        extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_MODE,
            CaptureRequest.CONTROL_AE_MODE_ON
        )
        extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_AWB_MODE,
            CaptureRequest.CONTROL_AWB_MODE_AUTO
        )
        extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (eisRequested && deviceCapabilities?.standardVideoStabilizationSupported == true) {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            }
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            deviceCapabilities?.oemEisKeySupported == true &&
            !oemEisRuntimeFailed
        ) {
            val oemEisKey = resolvedOemEisKey
                ?: CameraCapabilityProbe.resolveOemEisCaptureKey(appContext, boundCamera?.cameraInfo)
            if (oemEisKey != null) {
                runCatching {
                    extender.setCaptureRequestOption(oemEisKey, if (eisRequested) 1 else 0)
                }.onFailure { error ->
                    oemEisRuntimeFailed = true
                    android.util.Log.w("LiveCaptureManager", "Camera2Interop OEM EIS option rejected: ${error.message}")
                }
            }
        }
    }

    private fun registerAdaptiveCallbacksIfNeeded() {
        if (connectivityManager == null) {
            connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }
        if (!networkCallbackRegistered) {
            runCatching {
                connectivityManager?.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }.onFailure {
                android.util.Log.w("LiveCaptureManager", "Unable to register network callback", it)
            }
        }
        refreshNetworkState()
    }

    private fun unregisterThermalListener() {
        val listener = thermalListener ?: return
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            runCatching {
                powerManager?.removeThermalStatusListener(listener)
            }.onFailure {
                android.util.Log.w("LiveCaptureManager", "Unable to unregister thermal listener", it)
            }
        }
        thermalListener = null
        lastThermalStatus = -1
    }

    private fun unregisterAdaptiveCallbacks() {
        if (networkCallbackRegistered) {
            runCatching {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            }.onFailure {
                android.util.Log.w("LiveCaptureManager", "Unable to unregister network callback", it)
            }
            networkCallbackRegistered = false
        }
    }

    private fun refreshNetworkState(capabilitiesOverride: NetworkCapabilities? = null) {
        val connectivity = connectivityManager
            ?: appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        connectivityManager = connectivity
        val capabilities = capabilitiesOverride ?: connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        latestDownstreamKbps = capabilities?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }
        latestUpstreamKbps = capabilities?.linkUpstreamBandwidthKbps?.takeIf { it > 0 }
        latestNetworkLabel = when {
            capabilities == null -> "network unavailable"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "network"
        }
        applyAdaptiveLiveProfile("network change")
    }

    private fun applyAdaptiveLiveProfile(reason: String) {
        val targetProfile = determineAdaptiveProfile()
        if (targetProfile == liveStreamProfile && targetProfile == pendingLiveStreamProfile) {
            _state.value = _state.value.copy(liveProfileSummary = targetProfile.summary)
            return
        }

        pendingLiveStreamProfile = targetProfile
        if (targetProfile.analysisResolution != liveStreamProfile.analysisResolution) {
            requestCapturePipelineRebindForProfileChange(targetProfile, reason)
        } else {
            liveStreamProfile = targetProfile
            _state.value = _state.value.copy(liveProfileSummary = targetProfile.summary)
        }
    }

    private fun determineAdaptiveProfile(): LiveStreamProfile {
        val preferredProfile = profileFor(currentHighQuality)
        val downstreamKbps = latestDownstreamKbps
        val severeThermal = lastThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE
        val moderateThermal = lastThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE

        return when {
            severeThermal -> LOW_BANDWIDTH_LIVE_PROFILE.withReason("thermal protection")
            downstreamKbps != null && downstreamKbps < 1_500 -> LOW_BANDWIDTH_LIVE_PROFILE.withReason("low $latestNetworkLabel bandwidth")
            downstreamKbps != null && downstreamKbps < 2_500 -> STANDARD_LIVE_PROFILE.withReason("$latestNetworkLabel constrained")
            moderateThermal && preferredProfile == HIGH_QUALITY_LIVE_PROFILE ->
                STANDARD_LIVE_PROFILE.withReason("thermal balancing")
            else -> preferredProfile.withReason("stable $latestNetworkLabel")
        }
    }

    private fun requestCapturePipelineRebindForProfileChange(targetProfile: LiveStreamProfile, reason: String) {
        captureScope.launch {
            operationMutex.withLock {
                pendingLiveStreamProfile = targetProfile
                if (
                    profileRebindPending ||
                    activeRecording == null ||
                    (!_state.value.isStreaming && !_state.value.isCapturing) ||
                    stopRequested ||
                    pendingCameraFacing != null ||
                    isSwitchingCamera
                ) {
                    _state.value = _state.value.copy(liveProfileSummary = targetProfile.summary)
                    return@withLock
                }

                profileRebindPending = true
                _state.value = _state.value.copy(
                    syncStatus = "Adapting live profile for $reason",
                    liveProfileSummary = targetProfile.summary
                )
                stopActiveRecordingSafely()
            }
        }
    }

    private fun rebindCapturePipelineForLiveProfile() {
        val preview = previewView ?: run {
            profileRebindPending = false
            liveStreamProfile = pendingLiveStreamProfile
            return
        }
        captureScope.launch {
            runCatching {
                bindCamera(captureLifecycleOwner, preview, currentHighQuality)
            }.onSuccess {
                profileRebindPending = false
                _state.value = _state.value.copy(
                    syncStatus = "Live profile adapted",
                    liveProfileSummary = liveStreamProfile.summary
                )
                if ((_state.value.isStreaming || _state.value.isCapturing) && !stopRequested) {
                    startSegmentRecording()
                }
            }.onFailure { exception ->
                profileRebindPending = false
                liveStreamProfile = STANDARD_LIVE_PROFILE
                pendingLiveStreamProfile = STANDARD_LIVE_PROFILE
                _state.value = _state.value.copy(
                    syncStatus = "Live profile adaptation failed",
                    lastError = exception.message ?: "Unable to adapt live profile",
                    liveProfileSummary = liveStreamProfile.summary
                )
                if ((_state.value.isStreaming || _state.value.isCapturing) && !stopRequested && activeRecording == null) {
                    startSegmentRecording()
                }
            }
        }
    }

    private fun profileFor(highQuality: Boolean): LiveStreamProfile {
        return if (highQuality) HIGH_QUALITY_LIVE_PROFILE else STANDARD_LIVE_PROFILE
    }

    private fun selectorFor(facing: CameraFacing): CameraSelector {
        return CameraSelector.Builder().requireLensFacing(facing.lensFacing).build()
    }

    private fun alternateCameraFacing(): CameraFacing? {
        val provider = cameraProvider ?: return null
        return alternateCameraFacing(provider)
    }

    private fun alternateCameraFacing(provider: ProcessCameraProvider): CameraFacing? {
        val alternateFacing = alternateOf(currentCameraFacing)
        return if (provider.hasCamera(selectorFor(alternateFacing))) alternateFacing else null
    }

    private fun hasAlternateCamera(provider: ProcessCameraProvider? = cameraProvider): Boolean {
        return provider?.let { alternateCameraFacing(it) != null } ?: false
    }

    private fun alternateOf(facing: CameraFacing): CameraFacing {
        return if (facing == CameraFacing.BACK) CameraFacing.FRONT else CameraFacing.BACK
    }

    private fun resolvedFacing(provider: ProcessCameraProvider, preferredFacing: CameraFacing): CameraFacing {
        return if (provider.hasCamera(selectorFor(preferredFacing))) {
            preferredFacing
        } else {
            alternateOf(preferredFacing)
        }
    }

    private fun enableOrientationTracking() {
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
    }

    private fun disableOrientationTracking() {
        orientationListener.disable()
    }

    private fun updateTargetRotation(rotation: Int) {
        if (rotation !in setOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)) {
            return
        }
        if (currentTargetRotation == rotation) {
            return
        }

        currentTargetRotation = rotation
        previewUseCase?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
        analysisUseCase?.targetRotation = rotation
        requestSegmentRestartForRotationChange()
    }

    private fun orientationToSurfaceRotation(orientation: Int): Int {
        return when (orientation) {
            in 45..134 -> Surface.ROTATION_270
            in 135..224 -> Surface.ROTATION_180
            in 225..314 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
    }

    private fun nanosToSeconds(recordedDurationNanos: Long): Int {
        return (recordedDurationNanos / 1_000_000_000L).toInt()
    }

    private fun retainLiveKitFrame(bitmap: Bitmap) {
        liveKitFrameBacklog += bitmap
        while (liveKitFrameBacklog.size > LIVEKIT_FRAME_BACKLOG_LIMIT) {
            val staleBitmap = liveKitFrameBacklog.removeFirst()
            if (!staleBitmap.isRecycled && staleBitmap != bitmap) {
                staleBitmap.recycle()
            }
        }
    }

    private fun recycleQueuedLiveKitFrames() {
        while (liveKitFrameBacklog.isNotEmpty()) {
            val bitmap = liveKitFrameBacklog.removeFirst()
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    companion object {
        private const val SEGMENT_DURATION_MS = 10_000L
        private const val MIN_UPLOAD_DURATION_SEC = 2
        private const val MIN_SEGMENT_STOP_DELAY_MS = 1200L
        private const val LIVEKIT_FRAME_BACKLOG_LIMIT = 3
        private val STANDARD_LIVE_PROFILE = LiveStreamProfile(
            analysisResolution = Size(1280, 720),
            frameIntervalMs = 67L,
            summary = "Live profile: 720p / 15 FPS balanced"
        )
        private val HIGH_QUALITY_LIVE_PROFILE = LiveStreamProfile(
            analysisResolution = Size(1280, 720),
            frameIntervalMs = 42L,
            summary = "Live profile: 720p / 24 FPS high quality"
        )
        private val LOW_BANDWIDTH_LIVE_PROFILE = LiveStreamProfile(
            analysisResolution = Size(640, 480),
            frameIntervalMs = 100L,
            summary = "Live profile: 480p / 10 FPS constrained"
        )
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")
        private val LOOPBACK_PREFIX_REGEX = Regex("^(localhost|127\\.0\\.0\\.1|10\\.0\\.2\\.2)")
    }

    private data class LiveStreamProfile(
        val analysisResolution: Size,
        val frameIntervalMs: Long,
        val summary: String
    ) {
        fun withReason(reason: String): LiveStreamProfile {
            return copy(summary = "$summary ($reason)")
        }
    }
}
