package com.kriyanshtech.bodycam.capture

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlin.math.roundToInt

enum class LowLightMode(val wireValue: String, val label: String) {
    STANDARD("standard", "Standard"),
    LOW_LIGHT_BOOST("low_light_boost", "Low-Light"),
    OEM_IR("oem_ir", "IR Night Vision")
}

enum class LowLightStrategy(val wireValue: String, val label: String) {
    NONE("none", "Standard AE"),
    CAMERA2_LOW_LIGHT_BOOST("camera2_low_light_boost", "Camera2 Boost"),
    EXPOSURE_COMPENSATION("exposure_compensation", "Exposure Boost"),
    TORCH_ASSIST("torch_assist", "Torch Assist"),
    OEM_IR("oem_ir", "OEM IR")
}

enum class LightingScenario(val wireValue: String, val label: String) {
    UNSET("unset", "Auto"),
    DAY("day", "Day"),
    NIGHT("night", "Night"),
    GLARE("glare", "Glare"),
    MOTION("motion", "Motion")
}

data class DeviceCameraCapabilities(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdkInt: Int,
    val buildFingerprint: String,
    val cameraXVersion: String,
    val cameraFacing: String,
    val hardwareLevel: String,
    val hasFlashUnit: Boolean,
    val lowLightBoostSupported: Boolean,
    val exposureCompensationSupported: Boolean,
    val exposureMinIndex: Int,
    val exposureMaxIndex: Int,
    val exposureStepEv: Double,
    val oemHardwareAvailable: Boolean,
    val oemDeviceSn: String?,
    val oemIrCapable: Boolean,
    val photosensitiveLevel: Int?,
    val preferredLowLightStrategy: LowLightStrategy
) {
    fun toBaselineMap(): Map<String, Any?> = linkedMapOf(
        "manufacturer" to manufacturer,
        "model" to model,
        "device" to device,
        "androidRelease" to androidRelease,
        "sdkInt" to sdkInt,
        "buildFingerprint" to buildFingerprint,
        "cameraXVersion" to cameraXVersion,
        "cameraFacing" to cameraFacing,
        "hardwareLevel" to hardwareLevel,
        "hasFlashUnit" to hasFlashUnit,
        "lowLightBoostSupported" to lowLightBoostSupported,
        "exposureCompensationSupported" to exposureCompensationSupported,
        "exposureMinIndex" to exposureMinIndex,
        "exposureMaxIndex" to exposureMaxIndex,
        "exposureStepEv" to exposureStepEv,
        "oemHardwareAvailable" to oemHardwareAvailable,
        "oemDeviceSn" to oemDeviceSn,
        "oemIrCapable" to oemIrCapable,
        "photosensitiveLevel" to photosensitiveLevel,
        "preferredLowLightStrategy" to preferredLowLightStrategy.wireValue
    )

    fun toBaselineReportText(): String = buildString {
        appendLine("Device: $manufacturer $model ($device)")
        appendLine("Android: $androidRelease (API $sdkInt)")
        appendLine("CameraX: $cameraXVersion | Lens: $cameraFacing")
        appendLine("Camera2 Level: $hardwareLevel")
        appendLine("Flash / Torch Unit: ${if (hasFlashUnit) "Yes" else "No"}")
        appendLine("Camera2 Low-Light Boost (API 35+): ${if (lowLightBoostSupported) "Supported" else "Not Supported"}")
        if (exposureCompensationSupported) {
            appendLine("Exposure Comp Range: $exposureMinIndex..$exposureMaxIndex (step ${"%.2f".format(exposureStepEv)} EV)")
        } else {
            appendLine("Exposure Comp Range: Unsupported")
        }
        appendLine("OEM MCS8 Hardware: ${if (oemHardwareAvailable) "Available" else "Not Detected"}")
        if (!oemDeviceSn.isNullOrBlank()) {
            appendLine("OEM Device S/N: $oemDeviceSn")
        }
        appendLine("OEM IR Night Vision: ${if (oemIrCapable) "Supported" else "Unavailable"}")
        photosensitiveLevel?.let {
            appendLine("Ambient Light Sensor: $it")
        }
        append("Preferred Low-Light Strategy: ${preferredLowLightStrategy.label}")
    }
}

data class LowLightResolution(
    val effectiveMode: LowLightMode,
    val strategy: LowLightStrategy,
    val targetExposureIndex: Int,
    val useCamera2LowLightBoost: Boolean,
    val fallbackReason: String?,
    val statusSummary: String
)

object LowLightPolicyResolver {

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java
    )
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = moshi.adapter(mapType)

    fun preferredStrategy(
        lowLightBoostSupported: Boolean,
        exposureCompensationSupported: Boolean,
        exposureMaxIndex: Int,
        hasFlashUnit: Boolean,
        oemIrCapable: Boolean
    ): LowLightStrategy {
        return when {
            lowLightBoostSupported -> LowLightStrategy.CAMERA2_LOW_LIGHT_BOOST
            exposureCompensationSupported && exposureMaxIndex > 0 -> LowLightStrategy.EXPOSURE_COMPENSATION
            hasFlashUnit -> LowLightStrategy.TORCH_ASSIST
            oemIrCapable -> LowLightStrategy.OEM_IR
            else -> LowLightStrategy.NONE
        }
    }

    fun resolve(
        lowLightRequested: Boolean,
        oemNightVisionActive: Boolean,
        capabilities: DeviceCameraCapabilities?,
        boostRuntimeFailed: Boolean = false
    ): LowLightResolution {
        if (oemNightVisionActive) {
            return LowLightResolution(
                effectiveMode = LowLightMode.OEM_IR,
                strategy = LowLightStrategy.OEM_IR,
                targetExposureIndex = 0,
                useCamera2LowLightBoost = false,
                fallbackReason = null,
                statusSummary = "IR Night Vision active"
            )
        }

        if (!lowLightRequested) {
            return LowLightResolution(
                effectiveMode = LowLightMode.STANDARD,
                strategy = LowLightStrategy.NONE,
                targetExposureIndex = 0,
                useCamera2LowLightBoost = false,
                fallbackReason = null,
                statusSummary = "Low-Light: Standard"
            )
        }

        if (capabilities == null) {
            return LowLightResolution(
                effectiveMode = LowLightMode.LOW_LIGHT_BOOST,
                strategy = LowLightStrategy.NONE,
                targetExposureIndex = 0,
                useCamera2LowLightBoost = false,
                fallbackReason = "Camera capabilities not probed yet",
                statusSummary = "Low-Light: Awaiting camera probe"
            )
        }

        if (capabilities.lowLightBoostSupported && !boostRuntimeFailed) {
            return LowLightResolution(
                effectiveMode = LowLightMode.LOW_LIGHT_BOOST,
                strategy = LowLightStrategy.CAMERA2_LOW_LIGHT_BOOST,
                targetExposureIndex = 0,
                useCamera2LowLightBoost = true,
                fallbackReason = null,
                statusSummary = "Low-Light: Camera2 boost active"
            )
        }

        if (capabilities.exposureCompensationSupported && capabilities.exposureMaxIndex > 0) {
            val targetIndex = (capabilities.exposureMaxIndex * 0.5)
                .roundToInt()
                .coerceIn(1, minOf(capabilities.exposureMaxIndex, 4))
            val reason = if (boostRuntimeFailed) {
                "Camera2 low-light boost failed at runtime; fell back to exposure boost (+$targetIndex)"
            } else {
                "Camera2 low-light boost unavailable; using exposure boost (+$targetIndex)"
            }
            return LowLightResolution(
                effectiveMode = LowLightMode.LOW_LIGHT_BOOST,
                strategy = LowLightStrategy.EXPOSURE_COMPENSATION,
                targetExposureIndex = targetIndex,
                useCamera2LowLightBoost = false,
                fallbackReason = reason,
                statusSummary = "Low-Light: Exposure fallback (+$targetIndex)"
            )
        }

        if (capabilities.hasFlashUnit) {
            return LowLightResolution(
                effectiveMode = LowLightMode.LOW_LIGHT_BOOST,
                strategy = LowLightStrategy.TORCH_ASSIST,
                targetExposureIndex = 0,
                useCamera2LowLightBoost = false,
                fallbackReason = "Boost and exposure range unavailable; use Flashlight or OEM IR",
                statusSummary = "Low-Light: Torch assist fallback"
            )
        }

        return LowLightResolution(
            effectiveMode = LowLightMode.LOW_LIGHT_BOOST,
            strategy = LowLightStrategy.NONE,
            targetExposureIndex = 0,
            useCamera2LowLightBoost = false,
            fallbackReason = "Device camera lacks boost, exposure range, and flash",
            statusSummary = "Low-Light: Unsupported on this sensor"
        )
    }

    fun buildCaptureTelemetryJson(
        resolution: LowLightResolution,
        lowLightRequested: Boolean,
        capabilities: DeviceCameraCapabilities?,
        torchActive: Boolean,
        torchSource: String,
        nightVisionActive: Boolean,
        photosensitiveLevel: Int?,
        lightingScenario: LightingScenario
    ): String {
        val payload = linkedMapOf<String, Any?>(
            "captureMode" to resolution.effectiveMode.wireValue,
            "lowLightRequested" to lowLightRequested,
            "lowLightStrategy" to resolution.strategy.wireValue,
            "lowLightFallbackReason" to resolution.fallbackReason,
            "lowLightBoostSupported" to (capabilities?.lowLightBoostSupported ?: false),
            "lowLightBoostActive" to (resolution.strategy == LowLightStrategy.CAMERA2_LOW_LIGHT_BOOST),
            "exposureCompensationIndex" to resolution.targetExposureIndex,
            "torchActive" to torchActive,
            "torchSource" to torchSource,
            "nightVisionActive" to nightVisionActive,
            "photosensitiveLevel" to photosensitiveLevel,
            "lightingScenario" to lightingScenario.wireValue,
            "deviceBaseline" to capabilities?.toBaselineMap()
        )
        return mapAdapter.toJson(payload)
    }

    fun parseCaptureTelemetryJson(json: String?): Map<String, Any?> {
        if (json.isNullOrBlank()) {
            return emptyMap()
        }
        return runCatching {
            mapAdapter.fromJson(json).orEmpty()
        }.getOrElse { emptyMap() }
    }
}
