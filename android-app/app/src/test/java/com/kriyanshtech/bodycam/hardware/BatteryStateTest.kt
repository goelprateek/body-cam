package com.kriyanshtech.bodycam.hardware

import android.os.BatteryManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BatteryStateTest {

    @Before
    fun setUp() {
        BatteryStateStore.resetForTesting()
    }

    @After
    fun tearDown() {
        BatteryStateStore.resetForTesting()
    }

    @Test
    fun batteryAlertLevelsRespondToThresholdsChargingAndRemoval() {
        val normal = BatteryStatus(levelPercent = 64, isCharging = false, batteryRemoved = false)
        assertEquals(BatteryAlertLevel.NORMAL, normal.alertLevel)
        assertEquals("64%", normal.hudLabel)
        assertNull(normal.warningBannerText)

        val low = BatteryStatus(levelPercent = 20, isCharging = false, batteryRemoved = false)
        assertEquals(BatteryAlertLevel.LOW, low.alertLevel)
        assertEquals("20%", low.hudLabel)
        assertTrue(low.warningBannerText!!.contains("Low battery (20%)"))

        val critical = BatteryStatus(levelPercent = 10, isCharging = false, batteryRemoved = false)
        assertEquals(BatteryAlertLevel.CRITICAL, critical.alertLevel)
        assertTrue(critical.warningBannerText!!.contains("Critical battery (10%)"))

        val lowButCharging = BatteryStatus(levelPercent = 8, isCharging = true, batteryRemoved = false, temperatureTenthsC = 325)
        assertEquals(BatteryAlertLevel.NORMAL, lowButCharging.alertLevel)
        assertNull(lowButCharging.warningBannerText)
        assertTrue(lowButCharging.detailsSummary.contains("Charging"))
        assertTrue(lowButCharging.detailsSummary.contains("32.5"))

        val removed = BatteryStatus(levelPercent = 50, isCharging = false, batteryRemoved = true)
        assertEquals(BatteryAlertLevel.REMOVED, removed.alertLevel)
        assertEquals("NO BAT", removed.hudLabel)
        assertTrue(removed.warningBannerText!!.contains("Main battery removed"))
        assertTrue(removed.detailsSummary.contains("Backup Power"))
    }

    @Test
    fun parseBatteryIntentValuesComputesPercentageAndChargingState() {
        val parsedDischarging = BatteryStateStore.parseBatteryIntentValues(
            level = 36,
            scale = 200,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            temperatureTenthsC = 290
        )
        assertEquals(18, parsedDischarging.levelPercent)
        assertFalse(parsedDischarging.isCharging)
        assertEquals(BatteryAlertLevel.LOW, parsedDischarging.alertLevel)

        val parsedAcCharging = BatteryStateStore.parseBatteryIntentValues(
            level = 5,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_AC,
            temperatureTenthsC = 310
        )
        assertEquals(5, parsedAcCharging.levelPercent)
        assertTrue(parsedAcCharging.isCharging)
        assertEquals(BatteryAlertLevel.NORMAL, parsedAcCharging.alertLevel)
    }

    @Test
    fun batteryPlugBroadcastTransitionsBatteryRemovedFlag() {
        BatteryStateStore.onBatteryPlugBroadcast(inserted = false)
        val afterOut = BatteryStateStore.state.value
        assertTrue(afterOut.batteryRemoved)
        assertEquals(BatteryAlertLevel.REMOVED, afterOut.alertLevel)
        assertNotNull(afterOut.warningBannerText)

        BatteryStateStore.onBatteryPlugBroadcast(inserted = true)
        val afterIn = BatteryStateStore.state.value
        assertFalse(afterIn.batteryRemoved)
    }

    @Test
    fun batteryOutRemainsRemovedWhileUsbChargingUntilBatteryInArrives() {
        BatteryStateStore.onBatteryPlugBroadcast(inserted = false)
        BatteryStateStore.applyBatteryChangedValues(
            level = 45,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_USB,
            present = true,
            temperatureTenthsC = 305
        )
        val whileDockedWithoutBattery = BatteryStateStore.state.value
        assertTrue(whileDockedWithoutBattery.batteryRemoved)
        assertEquals(BatteryAlertLevel.REMOVED, whileDockedWithoutBattery.alertLevel)
        assertEquals("NO BAT", whileDockedWithoutBattery.hudLabel)

        BatteryStateStore.onBatteryPlugBroadcast(inserted = true)
        BatteryStateStore.applyBatteryChangedValues(
            level = 45,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_USB,
            present = true,
            temperatureTenthsC = 305
        )
        val afterBatteryInserted = BatteryStateStore.state.value
        assertFalse(afterBatteryInserted.batteryRemoved)
        assertEquals(BatteryAlertLevel.NORMAL, afterBatteryInserted.alertLevel)
        assertEquals("45%", afterBatteryInserted.hudLabel)
    }

    @Test
    fun extraPresentFalseRecoversWhenPresentReturnsWithoutExplicitBatteryOut() {
        BatteryStateStore.applyBatteryChangedValues(
            level = 80,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            present = false
        )
        assertTrue(BatteryStateStore.state.value.batteryRemoved)

        BatteryStateStore.applyBatteryChangedValues(
            level = 80,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            present = true
        )
        assertFalse(BatteryStateStore.state.value.batteryRemoved)
        assertEquals(BatteryAlertLevel.NORMAL, BatteryStateStore.state.value.alertLevel)
    }
}
