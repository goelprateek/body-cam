package com.kriyanshtech.bodycam.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowLightPolicyResolverTest {

    private fun sampleCapabilities(
        lowLightBoostSupported: Boolean = false,
        exposureSupported: Boolean = true,
        exposureMaxIndex: Int = 6,
        hasFlashUnit: Boolean = true,
        oemAvailable: Boolean = false,
        oemIrCapable: Boolean = false
    ) = DeviceCameraCapabilities(
        manufacturer = "TestOEM",
        model = "BodyCam-X1",
        device = "x1",
        androidRelease = "15",
        sdkInt = 35,
        buildFingerprint = "test/fingerprint",
        cameraXVersion = "1.6.2",
        cameraFacing = "BACK",
        hardwareLevel = "FULL",
        hasFlashUnit = hasFlashUnit,
        lowLightBoostSupported = lowLightBoostSupported,
        exposureCompensationSupported = exposureSupported,
        exposureMinIndex = if (exposureSupported) -exposureMaxIndex else 0,
        exposureMaxIndex = if (exposureSupported) exposureMaxIndex else 0,
        exposureStepEv = 0.33,
        oemHardwareAvailable = oemAvailable,
        oemDeviceSn = if (oemAvailable) "SN12345" else null,
        oemIrCapable = oemIrCapable,
        photosensitiveLevel = 12,
        preferredLowLightStrategy = LowLightPolicyResolver.preferredStrategy(
            lowLightBoostSupported = lowLightBoostSupported,
            exposureCompensationSupported = exposureSupported,
            exposureMaxIndex = exposureMaxIndex,
            hasFlashUnit = hasFlashUnit,
            oemIrCapable = oemIrCapable
        )
    )

    @Test
    fun standardModeSelectsNoneWithZeroExposure() {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = false,
            oemNightVisionActive = false,
            capabilities = sampleCapabilities(lowLightBoostSupported = true)
        )

        assertEquals(LowLightMode.STANDARD, resolution.effectiveMode)
        assertEquals(LowLightStrategy.NONE, resolution.strategy)
        assertEquals(0, resolution.targetExposureIndex)
        assertFalse(resolution.useCamera2LowLightBoost)
        assertNull(resolution.fallbackReason)
    }

    @Test
    fun lowLightRequestedUsesCamera2BoostWhenSupported() {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = sampleCapabilities(lowLightBoostSupported = true)
        )

        assertEquals(LowLightMode.LOW_LIGHT_BOOST, resolution.effectiveMode)
        assertEquals(LowLightStrategy.CAMERA2_LOW_LIGHT_BOOST, resolution.strategy)
        assertEquals(0, resolution.targetExposureIndex)
        assertTrue(resolution.useCamera2LowLightBoost)
        assertNull(resolution.fallbackReason)
    }

    @Test
    fun lowLightFallsBackToClampedExposureCompensationWhenBoostUnavailableOrFailed() {
        val unsupportedResolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = sampleCapabilities(lowLightBoostSupported = false, exposureMaxIndex = 12)
        )

        assertEquals(LowLightMode.LOW_LIGHT_BOOST, unsupportedResolution.effectiveMode)
        assertEquals(LowLightStrategy.EXPOSURE_COMPENSATION, unsupportedResolution.strategy)
        assertEquals(4, unsupportedResolution.targetExposureIndex)
        assertFalse(unsupportedResolution.useCamera2LowLightBoost)
        assertNotNull(unsupportedResolution.fallbackReason)

        val runtimeFailedResolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = sampleCapabilities(lowLightBoostSupported = true, exposureMaxIndex = 6),
            boostRuntimeFailed = true
        )

        assertEquals(LowLightStrategy.EXPOSURE_COMPENSATION, runtimeFailedResolution.strategy)
        assertEquals(3, runtimeFailedResolution.targetExposureIndex)
        assertTrue(runtimeFailedResolution.fallbackReason!!.contains("failed at runtime"))
    }

    @Test
    fun lowLightFallsBackToTorchAssistWhenBoostAndExposureUnavailable() {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = sampleCapabilities(
                lowLightBoostSupported = false,
                exposureSupported = false,
                exposureMaxIndex = 0,
                hasFlashUnit = true
            )
        )

        assertEquals(LowLightMode.LOW_LIGHT_BOOST, resolution.effectiveMode)
        assertEquals(LowLightStrategy.TORCH_ASSIST, resolution.strategy)
        assertEquals(0, resolution.targetExposureIndex)
        assertNotNull(resolution.fallbackReason)
    }

    @Test
    fun oemNightVisionTakesPrecedenceOverLowLightBoost() {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = true,
            capabilities = sampleCapabilities(lowLightBoostSupported = true, oemAvailable = true, oemIrCapable = true)
        )

        assertEquals(LowLightMode.OEM_IR, resolution.effectiveMode)
        assertEquals(LowLightStrategy.OEM_IR, resolution.strategy)
        assertEquals(0, resolution.targetExposureIndex)
        assertFalse(resolution.useCamera2LowLightBoost)
    }

    @Test
    fun telemetryJsonRoundTripsToPureCollectionsAndPreservesFields() {
        val capabilities = sampleCapabilities(lowLightBoostSupported = false, exposureMaxIndex = 6)
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = capabilities
        )

        val json = LowLightPolicyResolver.buildCaptureTelemetryJson(
            resolution = resolution,
            lowLightRequested = true,
            capabilities = capabilities,
            torchActive = true,
            torchSource = "camerax",
            nightVisionActive = false,
            photosensitiveLevel = 18,
            lightingScenario = LightingScenario.NIGHT
        )

        val parsed = LowLightPolicyResolver.parseCaptureTelemetryJson(json)
        assertEquals("low_light_boost", parsed["captureMode"])
        assertEquals("exposure_compensation", parsed["lowLightStrategy"])
        assertEquals(true, parsed["lowLightRequested"])
        assertEquals(true, parsed["torchActive"])
        assertEquals("camerax", parsed["torchSource"])
        assertEquals("night", parsed["lightingScenario"])
        assertTrue(parsed["deviceBaseline"] is Map<*, *>)

        val baseline = parsed["deviceBaseline"] as Map<*, *>
        assertEquals("TestOEM", baseline["manufacturer"])
        assertEquals("BodyCam-X1", baseline["model"])
        assertEquals("1.6.2", baseline["cameraXVersion"])
    }

    @Test
    fun resolveWithNullCapabilitiesReturnsSafeAwaitingState() {
        val resolution = LowLightPolicyResolver.resolve(
            lowLightRequested = true,
            oemNightVisionActive = false,
            capabilities = null
        )

        assertEquals(LowLightMode.LOW_LIGHT_BOOST, resolution.effectiveMode)
        assertEquals(LowLightStrategy.NONE, resolution.strategy)
        assertEquals(0, resolution.targetExposureIndex)
        assertEquals("Low-Light: Awaiting camera probe", resolution.statusSummary)
        assertNotNull(resolution.fallbackReason)
    }

    @Test
    fun parseCaptureTelemetryJsonHandlesNullAndMalformedInputSafely() {
        assertTrue(LowLightPolicyResolver.parseCaptureTelemetryJson(null).isEmpty())
        assertTrue(LowLightPolicyResolver.parseCaptureTelemetryJson("").isEmpty())
        assertTrue(LowLightPolicyResolver.parseCaptureTelemetryJson("{not-valid-json").isEmpty())
    }

    @Test
    fun baselineReportTextIncludesDeviceCameraAndStrategyDetails() {
        val report = sampleCapabilities(lowLightBoostSupported = false, exposureMaxIndex = 6)
            .toBaselineReportText()

        assertTrue(report.contains("TestOEM BodyCam-X1"))
        assertTrue(report.contains("API 35"))
        assertTrue(report.contains("Camera2 Level: FULL"))
        assertTrue(report.contains("Preferred Low-Light Strategy: Exposure Boost"))
    }
}
