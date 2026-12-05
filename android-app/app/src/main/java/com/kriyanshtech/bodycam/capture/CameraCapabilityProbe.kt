package com.kriyanshtech.bodycam.capture

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import com.kriyanshtech.bodycam.await
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager

object CameraCapabilityProbe {

    private const val TAG = "CameraCapabilityProbe"
    private const val CAMERAX_VERSION = "1.6.2"

    @OptIn(ExperimentalCamera2Interop::class)
    fun probeFromCameraInfo(
        cameraInfo: CameraInfo,
        cameraFacing: String,
        hardwareManager: DeviceHardwareManager,
        appContext: Context? = null
    ): DeviceCameraCapabilities {
        val camera2Info = runCatching { Camera2CameraInfo.from(cameraInfo) }.getOrNull()
        val rawHwLevel = runCatching {
            camera2Info?.getCameraCharacteristic(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        }.getOrNull()
        val hardwareLevel = mapHardwareLevel(rawHwLevel)

        val aeModes = runCatching {
            camera2Info?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
        }.getOrNull()
        val lowLightBoostSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            aeModes?.contains(CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) == true

        val characteristics = if (appContext != null && camera2Info != null) {
            runCatching {
                val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                manager?.getCameraCharacteristics(camera2Info.cameraId)
            }.getOrNull()
        } else {
            null
        }

        val availableVideoStabModes = runCatching {
            characteristics?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?: camera2Info?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        }.getOrNull()
        val standardVideoStabilizationSupported = availableVideoStabModes?.any { mode ->
            mode == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    mode == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
        } == true

        val oemEisKeySupported = runCatching {
            characteristics?.availableCaptureRequestKeys
                ?.any { it.name == EisPolicyResolver.OEM_EIS_VENDOR_KEY }
        }.getOrNull() == true

        val hasFlashUnit = runCatching { cameraInfo.hasFlashUnit() }.getOrDefault(false)
        val exposureState = runCatching { cameraInfo.exposureState }.getOrNull()
        val exposureSupported = exposureState?.isExposureCompensationSupported == true
        val exposureMin = exposureState?.exposureCompensationRange?.lower ?: 0
        val exposureMax = exposureState?.exposureCompensationRange?.upper ?: 0
        val exposureStep = exposureState?.exposureCompensationStep?.toDouble() ?: 0.0

        val oemAvailable = hardwareManager.isHardwareAvailable()
        val oemSn = hardwareManager.getDeviceSerialNumber()
        val photosensitive = hardwareManager.getPhotosensitiveLevel()
        val oemIrCapable = oemAvailable

        val preferredStrategy = LowLightPolicyResolver.preferredStrategy(
            lowLightBoostSupported = lowLightBoostSupported,
            exposureCompensationSupported = exposureSupported,
            exposureMaxIndex = exposureMax,
            hasFlashUnit = hasFlashUnit,
            oemIrCapable = oemIrCapable
        )

        val capabilities = DeviceCameraCapabilities(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            cameraXVersion = CAMERAX_VERSION,
            cameraFacing = cameraFacing,
            hardwareLevel = hardwareLevel,
            hasFlashUnit = hasFlashUnit,
            lowLightBoostSupported = lowLightBoostSupported,
            exposureCompensationSupported = exposureSupported,
            exposureMinIndex = exposureMin,
            exposureMaxIndex = exposureMax,
            exposureStepEv = exposureStep,
            oemHardwareAvailable = oemAvailable,
            oemDeviceSn = oemSn,
            oemIrCapable = oemIrCapable,
            photosensitiveLevel = photosensitive,
            preferredLowLightStrategy = preferredStrategy,
            oemEisKeySupported = oemEisKeySupported,
            standardVideoStabilizationSupported = standardVideoStabilizationSupported
        )

        Log.i(
            TAG,
            "W01 Baseline: model=${capabilities.manufacturer} ${capabilities.model} sdk=${capabilities.sdkInt} " +
                "lens=${capabilities.cameraFacing} hwLevel=${capabilities.hardwareLevel} flash=${capabilities.hasFlashUnit} " +
                "lowLightBoost=${capabilities.lowLightBoostSupported} evRange=$exposureMin..$exposureMax " +
                "oem=${capabilities.oemHardwareAvailable} oemEisKey=${capabilities.oemEisKeySupported} " +
                "stdStab=${capabilities.standardVideoStabilizationSupported} preferred=${capabilities.preferredLowLightStrategy.wireValue}"
        )

        return capabilities
    }

    @OptIn(ExperimentalCamera2Interop::class)
    @Suppress("UNCHECKED_CAST")
    fun resolveOemEisCaptureKey(
        appContext: Context,
        cameraInfo: CameraInfo?
    ): CaptureRequest.Key<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null
        }
        val fromCharacteristics = if (cameraInfo != null) {
            runCatching {
                val camera2Info = Camera2CameraInfo.from(cameraInfo)
                val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                val characteristics = manager?.getCameraCharacteristics(camera2Info.cameraId)
                characteristics?.availableCaptureRequestKeys
                    ?.firstOrNull { it.name == EisPolicyResolver.OEM_EIS_VENDOR_KEY }
                    as? CaptureRequest.Key<Int>
            }.getOrNull()
        } else {
            null
        }
        return fromCharacteristics ?: runCatching {
            CaptureRequest.Key(EisPolicyResolver.OEM_EIS_VENDOR_KEY, Int::class.javaPrimitiveType!!)
        }.getOrNull()
    }

    suspend fun probeStandbyBackCamera(
        appContext: Context,
        hardwareManager: DeviceHardwareManager
    ): DeviceCameraCapabilities? {
        return runCatching {
            val provider = ProcessCameraProvider.getInstance(appContext).await()
            val backSelector = CameraSelector.Builder()
                .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                .build()
            val (cameraInfo, facingName) = when {
                provider.hasCamera(backSelector) ->
                    provider.getCameraInfo(backSelector) to "BACK"
                provider.availableCameraInfos.isNotEmpty() -> {
                    val info = provider.availableCameraInfos.first()
                    val facing = if (info.lensFacing == CameraSelector.LENS_FACING_FRONT) "FRONT" else "BACK"
                    info to facing
                }
                else -> return null
            }
            probeFromCameraInfo(cameraInfo, facingName, hardwareManager, appContext)
        }.onFailure { error ->
            Log.w(TAG, "Standby camera probe failed: ${error.message}")
        }.getOrNull()
    }

    private fun mapHardwareLevel(level: Int?): String {
        return when (level) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN"
        }
    }
}
