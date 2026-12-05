package com.kriyanshtech.bodycam

import com.kriyanshtech.bodycam.capture.DeviceCameraCapabilities
import com.kriyanshtech.bodycam.capture.LightingScenario

data class CaptureRuntimeState(
    val isStreaming: Boolean = false,
    val isCapturing: Boolean = false,
    val sessionStartedAtElapsedMs: Long? = null,
    val streamStatus: String = "Idle",
    val syncStatus: String = "Waiting for session start",
    val liveProfileSummary: String = "Live profile unavailable",
    val uploadQueueSummary: String = "Queue clear",
    val pendingUploadCount: Int = 0,
    val queuedUploadCount: Int = 0,
    val uploadingUploadCount: Int = 0,
    val legacyOrphanUploadCount: Int = 0,
    val lastError: String? = null,
    val usingFrontCamera: Boolean = false,
    val canFlipCamera: Boolean = false,
    val cameraSwitchInFlight: Boolean = false,
    val thermalThrottling: Boolean = false,
    val sessionId: String? = null,
    val lowLightRequested: Boolean = false,
    val lowLightModeLabel: String = "Standard",
    val lowLightStrategyLabel: String = "Standard AE",
    val lowLightStatusSummary: String = "Low-Light: Standard",
    val lowLightFallbackReason: String? = null,
    val cameraXTorchActive: Boolean = false,
    val lightingScenario: LightingScenario = LightingScenario.UNSET,
    val deviceCapabilities: DeviceCameraCapabilities? = null,
    val eisEnabled: Boolean = true,
    val eisStatusSummary: String = "EIS: Enabled (Standby)"
)

data class ActiveSessionConfig(
    val backendUrl: String,
    val liveKitUrl: String,
    val token: String,
    val authToken: String,
    val sessionId: String
)
