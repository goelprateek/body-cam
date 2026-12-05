package com.kriyanshtech.bodycam

import com.kriyanshtech.bodycam.capture.DeviceCameraCapabilities
import com.kriyanshtech.bodycam.capture.LightingScenario
import com.kriyanshtech.bodycam.hardware.BatteryStatus

data class MainUiState(
    val backendUrl: String = BuildConfig.DEFAULT_BACKEND_URL,
    val username: String = "worker1",
    val password: String = "worker123",
    val user: StoredUser? = null,
    val referenceNumber: String = "",
    val referenceError: String? = null,
    val loginInFlight: Boolean = false,
    val actionInFlight: Boolean = false,
    val isStreaming: Boolean = false,
    val isCapturing: Boolean = false,
    val sessionStartedAtElapsedMs: Long? = null,
    val sessionSummary: String = "",
    val streamStatus: String = "Idle",
    val syncStatus: String = "Waiting for login",
    val liveProfileSummary: String = "Live profile unavailable",
    val uploadQueueSummary: String = "Queue clear",
    val pendingUploadCount: Int = 0,
    val queuedUploadCount: Int = 0,
    val uploadingUploadCount: Int = 0,
    val legacyOrphanUploadCount: Int = 0,
    val syncInFlight: Boolean = false,
    val message: String? = null,
    val activeSessionId: String? = null,
    val highQualityMode: Boolean = false,
    val lowLightRequested: Boolean = false,
    val lowLightStatusSummary: String = "Low-Light: Standard",
    val lowLightFallbackReason: String? = null,
    val lightingScenario: LightingScenario = LightingScenario.UNSET,
    val deviceCapabilities: DeviceCameraCapabilities? = null,
    val usingFrontCamera: Boolean = false,
    val canFlipCamera: Boolean = false,
    val cameraSwitchInFlight: Boolean = false,
    val thermalThrottling: Boolean = false,
    val laserActive: Boolean = false,
    val nightVisionActive: Boolean = false,
    val strobeActive: Boolean = false,
    val torchActive: Boolean = false,
    val oemHardwareAvailable: Boolean = false,
    val hardwareDeviceSn: String? = null,
    val eisEnabled: Boolean = true,
    val eisStatusSummary: String = "EIS: Enabled (Standby)",
    val batteryStatus: BatteryStatus = BatteryStatus()
) {
    val isSessionActive: Boolean
        get() = isStreaming || isCapturing
}
