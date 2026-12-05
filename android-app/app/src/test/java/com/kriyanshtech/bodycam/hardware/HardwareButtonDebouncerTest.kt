package com.kriyanshtech.bodycam.hardware

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareButtonDebouncerTest {

    @Test
    fun debouncerSuppressesDuplicatesWithinWindowAndAllowsAfter() {
        var nowMs = 1_000L
        val debouncer = HardwareButtonDebouncer(windowMs = 350L, clockMs = { nowMs })

        assertTrue(debouncer.shouldHandle(HardwareKeyGroup.VIDEO))
        nowMs = 1_100L
        assertFalse(debouncer.shouldHandle(HardwareKeyGroup.VIDEO))
        assertTrue(debouncer.shouldHandle(HardwareKeyGroup.SOS))

        nowMs = 1_349L
        assertFalse(debouncer.shouldHandle(HardwareKeyGroup.VIDEO))

        nowMs = 1_350L
        assertTrue(debouncer.shouldHandle(HardwareKeyGroup.VIDEO))
    }

    @Test
    fun allOemSpecBroadcastActionsAreRegisteredAndMapped() {
        val expected = listOf(
            "android.intent.action.PRESS_VIDEO_KEY",
            "android.intent.action.LONG_PRESS_VIDEO_KEY",
            "android.intent.action.DOWN_VIDEO_KEY",
            "android.intent.action.UP_VIDEO_KEY",
            "android.intent.action.PRESS_RECORD_KEY",
            "android.intent.action.LONG_PRESS_RECORD_KEY",
            "android.intent.action.PRESS_SOS_KEY",
            "android.intent.action.LONG_PRESS_SOS_KEY",
            "android.intent.action.PRESS_FN_KEY",
            "android.intent.action.LONG_PRESS_FN_KEY",
            "android.intent.action.PRESS_MARK_KEY",
            "android.intent.action.LONG_PRESS_MARK_KEY",
            "android.intent.action.PRESS_PIC_KEY",
            "android.intent.action.LONG_PRESS_PIC_KEY",
            "android.intent.action.DOWN_PTT_KEY",
            "android.intent.action.UP_PTT_KEY",
            "android.intent.action.BATTERY_IN",
            "android.intent.action.BATTERY_OUT",
            Intent.ACTION_BATTERY_CHANGED,
            "android.intent.ACTION.BATTETY_CHANGED",
            Intent.ACTION_SHUTDOWN
        )

        assertEquals(21, DeviceButtonReceiver.ALL_ACTIONS.size)
        expected.forEach { action ->
            assertTrue("Missing action $action", DeviceButtonReceiver.ALL_ACTIONS.contains(action))
        }

        assertEquals(
            HardwareButtonEvent.VideoKey(isLongPress = false, action = VideoKeyAction.TOGGLE),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_PRESS_VIDEO_KEY)
        )
        assertEquals(
            HardwareButtonEvent.VideoKey(isLongPress = false, action = VideoKeyAction.START),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_DOWN_VIDEO_KEY)
        )
        assertEquals(
            HardwareButtonEvent.VideoKey(isLongPress = false, action = VideoKeyAction.STOP),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_UP_VIDEO_KEY)
        )
        assertEquals(
            HardwareButtonEvent.MarkKey(isLongPress = false),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_PRESS_MARK_KEY)
        )
        assertEquals(
            HardwareButtonEvent.MarkKey(isLongPress = true),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_LONG_PRESS_MARK_KEY)
        )
        assertEquals(
            HardwareButtonEvent.BatteryPlugChanged(inserted = true),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_BATTERY_IN)
        )
        assertEquals(
            HardwareButtonEvent.BatteryPlugChanged(inserted = false),
            DeviceButtonReceiver.eventForAction(DeviceButtonReceiver.ACTION_BATTERY_OUT)
        )
        assertEquals(
            HardwareButtonEvent.Shutdown,
            DeviceButtonReceiver.eventForAction(Intent.ACTION_SHUTDOWN)
        )
    }
}
