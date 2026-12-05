package com.kriyanshtech.bodycam.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHardwareManagerTest {

    private class FakeMcs8PolicyClient(
        var classPresent: Boolean = true,
        var loaderName: String? = "BootClassLoader",
        var declaredMethods: List<String> = listOf("void irLedEnable(boolean)", "void laserLightEnabled(boolean)")
    ) : Mcs8PolicyClient {
        var throwOnGetDeviceSn: Throwable? = null
        var throwOnIrCutEnable: Throwable? = null
        var throwOnLaser: Throwable? = null
        var throwOnStrobe: Throwable? = null
        var throwOnFlash: Throwable? = null
        var throwOnPilotLamp: Throwable? = null
        var throwOnStatusBarDrop: Throwable? = null
        var throwOnNotificationBar: Throwable? = null

        var snValue: String? = "SN-TEST-001"
        var imeiValue: String? = "350000000000001"
        var initialIrLedState: Boolean = false
        var irCutStatusValue: Boolean = false
        var photosensitiveValue: Int = 42
        var externalSdPath: String? = "/storage/sdcard1"
        var statusBarDropEnabled: Boolean = true
        var notificationBarEnabled: Boolean = true
        var airplaneModeEnabled: Boolean = false
        var usbDiskEnabled: Boolean = false
        var rebootResult: Boolean = true
        var shutdownResult: Boolean = true

        val calls = mutableListOf<String>()

        override fun isClassPresent(): Boolean = classPresent
        override fun classLoaderName(): String? = loaderName
        override fun listDeclaredMethodSignatures(): List<String> = declaredMethods

        override fun getDeviceSn(): String? {
            throwOnGetDeviceSn?.let { throw it }
            return snValue
        }

        override fun getDeviceImei(): String? = imeiValue

        override fun getIrLedState(): Boolean = initialIrLedState

        override fun irLedEnable(open: Boolean) {
            calls.add("irLedEnable($open)")
        }

        override fun irCutEnable(open: Boolean) {
            calls.add("irCutEnable($open)")
            throwOnIrCutEnable?.let { throw it }
        }

        override fun getIrCutStatus(): Boolean = irCutStatusValue

        override fun laserLightEnabled(open: Boolean) {
            calls.add("laserLightEnabled($open)")
            throwOnLaser?.let { throw it }
        }

        override fun strobeLightEnable(open: Boolean) {
            calls.add("strobeLightEnable($open)")
            throwOnStrobe?.let { throw it }
        }

        override fun openFlash(open: Boolean) {
            calls.add("openFlash($open)")
            throwOnFlash?.let { throw it }
        }

        override fun pilotLampOpen(open: Boolean) {
            calls.add("pilotLampOpen($open)")
            throwOnPilotLamp?.let { throw it }
        }

        override fun redLightEnable(open: Boolean) {
            calls.add("redLightEnable($open)")
        }

        override fun greenLightEnable(open: Boolean) {
            calls.add("greenLightEnable($open)")
        }

        override fun blueLightEnable(open: Boolean) {
            calls.add("blueLightEnable($open)")
        }

        override fun getPhotosensitive(): Int = photosensitiveValue

        override fun getExternalSDCard(): String? = externalSdPath

        override fun getStatusBarDropEnable(): Boolean = statusBarDropEnabled

        override fun setStatusBarDropEnable(enable: Boolean) {
            calls.add("setStatusBarDropEnable($enable)")
            throwOnStatusBarDrop?.let { throw it }
            statusBarDropEnabled = enable
        }

        override fun getNotificationBarEnable(): Boolean = notificationBarEnabled

        override fun setNotificationBarEnable(enable: Boolean) {
            calls.add("setNotificationBarEnable($enable)")
            throwOnNotificationBar?.let { throw it }
            notificationBarEnabled = enable
        }

        override fun getAirplaneModeState(): Boolean = airplaneModeEnabled

        override fun openAirplaneMode(open: Boolean) {
            calls.add("openAirplaneMode($open)")
            airplaneModeEnabled = open
        }

        override fun getUsbDiskStatus(): Boolean = usbDiskEnabled

        override fun openUsbDisk(open: Boolean) {
            calls.add("openUsbDisk($open)")
            usbDiskEnabled = open
        }

        override fun rebootDevice(): Boolean {
            calls.add("rebootDevice()")
            return rebootResult
        }

        override fun shutdownDevice(): Boolean {
            calls.add("shutdownDevice()")
            return shutdownResult
        }
    }

    private fun createManager(client: FakeMcs8PolicyClient): DeviceHardwareManager {
        return DeviceHardwareManager(
            client = client,
            logWarn = { _, _ -> },
            logDebug = { _ -> }
        )
    }

    @Test
    fun hardwareAvailabilityDependsOnClassPresenceNotDeviceSn() {
        val client = FakeMcs8PolicyClient(classPresent = true).apply {
            throwOnGetDeviceSn = SecurityException("READ_PRIVILEGED_PHONE_STATE denied")
        }
        val manager = createManager(client)

        assertTrue(manager.isHardwareAvailable())
        assertTrue(manager.toggleLaser())
        assertTrue(manager.laserActive.value)
        assertTrue(manager.toggleStrobe())
        assertTrue(manager.strobeActive.value)
        assertTrue(manager.toggleTorch())
        assertTrue(manager.torchActive.value)
    }

    @Test
    fun nightVisionSucceedsEvenWhenOptionalIrCutThrows() {
        val client = FakeMcs8PolicyClient(classPresent = true).apply {
            throwOnIrCutEnable = UnsupportedOperationException("No motorized IR cut")
        }
        val manager = createManager(client)

        assertTrue(manager.toggleNightVision())
        assertTrue(manager.nightVisionActive.value)
        assertNull(manager.lastControlErrorMessage())
        val outcome = manager.probeDiagnostics().lastControlOutcome
        assertNotNull(outcome)
        assertTrue(outcome!!.contains("irCut skipped: UnsupportedOperationException"))
        assertEquals(listOf("irLedEnable(true)", "irCutEnable(true)"), client.calls)
    }

    @Test
    fun failingControlLogsExceptionAndDoesNotFlipState() {
        val client = FakeMcs8PolicyClient(classPresent = true).apply {
            throwOnGetDeviceSn = SecurityException("denied")
            throwOnLaser = NoSuchMethodError("void mcs8.mdm.PolicyManager.laserLightEnabled(boolean)")
        }
        val manager = createManager(client)

        assertFalse(manager.toggleLaser())
        assertFalse(manager.laserActive.value)

        val diag = manager.probeDiagnostics()
        assertNotNull(diag.lastControlOutcome)
        assertTrue(diag.lastControlOutcome!!.contains("NoSuchMethodError"))
        assertEquals("ERR: SecurityException: READ_PRIVILEGED_PHONE_STATE denied".take(20), diag.methodProbes["getDeviceSn"]?.take(20))
        assertTrue(diag.methodProbes["getDeviceSn"]!!.startsWith("ERR: SecurityException: denied"))
    }

    @Test
    fun setPilotLampLeavesStateUnchangedWhenPolicyCallThrows() {
        val client = FakeMcs8PolicyClient(classPresent = true).apply {
            throwOnPilotLamp = RuntimeException("pilot hardware fault")
        }
        val manager = createManager(client)

        assertFalse(manager.setPilotLamp(true))
        assertFalse(manager.pilotLampActive.value)
    }

    @Test
    fun turnOffAllPeripheralsContinuesAcrossFailures() {
        val client = FakeMcs8PolicyClient(classPresent = true)
        val manager = createManager(client)

        assertTrue(manager.toggleLaser())
        assertTrue(manager.toggleNightVision())
        assertTrue(manager.toggleStrobe())
        assertTrue(manager.toggleTorch())
        assertTrue(manager.setPilotLamp(true))
        client.calls.clear()

        client.throwOnLaser = RuntimeException("laser busy")
        client.throwOnIrCutEnable = UnsupportedOperationException("no ircut")
        client.throwOnStrobe = IllegalStateException("strobe locked")

        manager.turnOffAllPeripherals()

        assertTrue(client.calls.contains("laserLightEnabled(false)"))
        assertTrue(client.calls.contains("irLedEnable(false)"))
        assertTrue(client.calls.contains("irCutEnable(false)"))
        assertTrue(client.calls.contains("strobeLightEnable(false)"))
        assertTrue(client.calls.contains("openFlash(false)"))
        assertTrue(client.calls.contains("pilotLampOpen(false)"))
        assertTrue(client.calls.contains("redLightEnable(false)"))
        assertTrue(client.calls.contains("greenLightEnable(false)"))
        assertTrue(client.calls.contains("blueLightEnable(false)"))
        assertFalse(manager.laserActive.value)
        assertFalse(manager.nightVisionActive.value)
        assertFalse(manager.strobeActive.value)
        assertFalse(manager.torchActive.value)
        assertFalse(manager.pilotLampActive.value)
    }

    @Test
    fun probeDiagnosticsRecordsBroadcastKeyEventAndReportText() {
        val client = FakeMcs8PolicyClient(classPresent = true)
        val manager = createManager(client)

        manager.recordHardwareBroadcast(DeviceButtonReceiver.ACTION_PRESS_MARK_KEY)
        manager.recordHardwareKeyEvent(131, "KEYCODE_F1", 59)

        val diag = manager.probeDiagnostics()
        assertTrue(diag.classPresent)
        assertEquals("BootClassLoader", diag.classLoaderName)
        assertEquals("OK: SN-TEST-001", diag.methodProbes["getDeviceSn"])
        assertEquals("OK: 42", diag.methodProbes["getPhotosensitive"])
        assertTrue(diag.lastBroadcast!!.startsWith(DeviceButtonReceiver.ACTION_PRESS_MARK_KEY))
        assertTrue(diag.lastKeyEvent!!.contains("KEYCODE_F1"))

        val report = diag.toReportText()
        assertTrue(report.contains("PolicyManager Class: Present (BootClassLoader)"))
        assertTrue(report.contains("ROM PolicyManager Methods (2)"))
        assertTrue(report.contains("Last Broadcast: android.intent.action.PRESS_MARK_KEY"))
        assertTrue(report.contains("Last KeyEvent: KEYCODE_F1 (131, scan=59)"))
    }

    @Test
    fun setKioskModeLocksStatusAndNotificationBarsIndependently() {
        val client = FakeMcs8PolicyClient(classPresent = true).apply {
            throwOnStatusBarDrop = SecurityException("status bar drop restricted")
        }
        val manager = createManager(client)

        assertTrue(manager.setKioskMode(true))
        assertFalse(client.notificationBarEnabled)
        assertTrue(client.calls.contains("setStatusBarDropEnable(false)"))
        assertTrue(client.calls.contains("setNotificationBarEnable(false)"))

        client.throwOnNotificationBar = RuntimeException("notification bar fault")
        assertFalse(manager.setKioskMode(false))
        assertNotNull(manager.lastControlErrorMessage())
    }

    @Test
    fun setSignalLedTogglesRedGreenBlueIndependently() {
        val client = FakeMcs8PolicyClient(classPresent = true)
        val manager = createManager(client)

        manager.setSignalLed(red = true, green = false, blue = false)

        assertTrue(client.calls.contains("redLightEnable(true)"))
        assertTrue(client.calls.contains("greenLightEnable(false)"))
        assertTrue(client.calls.contains("blueLightEnable(false)"))
    }
}
