package com.kriyanshtech.bodycam.hardware

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.EnumMap

enum class VideoKeyAction {
    TOGGLE,
    START,
    STOP
}

enum class HardwareKeyGroup {
    VIDEO,
    AUDIO,
    SOS,
    FN,
    MARK,
    PIC,
    TORCH,
    EIS
}

sealed class HardwareButtonEvent {
    data class VideoKey(
        val isLongPress: Boolean,
        val action: VideoKeyAction = VideoKeyAction.TOGGLE
    ) : HardwareButtonEvent()
    data class AudioKey(val isLongPress: Boolean) : HardwareButtonEvent()
    data class SosKey(val isLongPress: Boolean) : HardwareButtonEvent()
    data class FnKey(val isLongPress: Boolean) : HardwareButtonEvent()
    data class MarkKey(val isLongPress: Boolean) : HardwareButtonEvent()
    data class PicKey(val isLongPress: Boolean) : HardwareButtonEvent()
    data class PttKey(val isDown: Boolean) : HardwareButtonEvent()
    data class BatteryPlugChanged(val inserted: Boolean) : HardwareButtonEvent()
    data object Shutdown : HardwareButtonEvent()
}

object HardwareEventBus {
    private val _events = MutableSharedFlow<HardwareButtonEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<HardwareButtonEvent> = _events.asSharedFlow()

    fun emit(event: HardwareButtonEvent) {
        _events.tryEmit(event)
    }
}

/**
 * Prevents double toggles when OEM firmware emits both a PRESS broadcast and LONG_PRESS broadcast
 * or both a hardware Intent broadcast and an Activity KeyEvent for the same button press.
 */
class HardwareButtonDebouncer(
    private val windowMs: Long = 350L,
    private val clockMs: () -> Long
) {
    private val lastHandledAtMs = EnumMap<HardwareKeyGroup, Long>(HardwareKeyGroup::class.java)

    @Synchronized
    fun shouldHandle(group: HardwareKeyGroup): Boolean {
        val now = clockMs()
        val previous = lastHandledAtMs[group]
        if (previous != null && (now - previous) < windowMs) {
            return false
        }
        lastHandledAtMs[group] = now
        return true
    }
}

/**
 * BroadcastReceiver for MCS8 OEM hardware button and power events.
 *
 * Captures physical button and system actions defined in the vendor specification:
 * - Video Key (PRESS / LONG_PRESS)
 * - Audio Record Key (PRESS / LONG_PRESS)
 * - SOS Key (PRESS / LONG_PRESS)
 * - Fn Key (PRESS / LONG_PRESS)
 * - M / Mark Key (PRESS / LONG_PRESS)
 * - PIC Key (PRESS / LONG_PRESS)
 * - PTT Key (DOWN / UP)
 * - Battery Insert / Remove (BATTERY_IN / BATTERY_OUT)
 * - System Shutdown (ACTION_SHUTDOWN)
 */
class DeviceButtonReceiver(
    private val listener: Listener
) : BroadcastReceiver() {

    interface Listener {
        fun onVideoKeyPressed(isLongPress: Boolean, action: VideoKeyAction = VideoKeyAction.TOGGLE)
        fun onAudioKeyPressed(isLongPress: Boolean)
        fun onSosKeyPressed(isLongPress: Boolean)
        fun onFnKeyPressed(isLongPress: Boolean)
        fun onMarkKeyPressed(isLongPress: Boolean)
        fun onPicKeyPressed(isLongPress: Boolean)
        fun onPttKeyChanged(isDown: Boolean)
        fun onBatteryPlugChanged(inserted: Boolean)
        fun onShutdownRequested()
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == ACTION_BATTERY_CHANGED || action == ACTION_OEM_BATTERY_CHANGED) {
            BatteryStateStore.updateFromBatteryChangedIntent(intent)
            return
        }

        Log.d(TAG, "Hardware broadcast received: $action")
        DeviceHardwareManager.getInstance(context).recordHardwareBroadcast(action)

        val event = eventForAction(action) ?: return
        when (event) {
            is HardwareButtonEvent.VideoKey -> listener.onVideoKeyPressed(event.isLongPress, event.action)
            is HardwareButtonEvent.AudioKey -> listener.onAudioKeyPressed(event.isLongPress)
            is HardwareButtonEvent.SosKey -> listener.onSosKeyPressed(event.isLongPress)
            is HardwareButtonEvent.FnKey -> listener.onFnKeyPressed(event.isLongPress)
            is HardwareButtonEvent.MarkKey -> listener.onMarkKeyPressed(event.isLongPress)
            is HardwareButtonEvent.PicKey -> listener.onPicKeyPressed(event.isLongPress)
            is HardwareButtonEvent.PttKey -> listener.onPttKeyChanged(event.isDown)
            is HardwareButtonEvent.BatteryPlugChanged -> {
                BatteryStateStore.onBatteryPlugBroadcast(event.inserted)
                listener.onBatteryPlugChanged(event.inserted)
            }
            HardwareButtonEvent.Shutdown -> listener.onShutdownRequested()
        }
    }

    companion object {
        private const val TAG = "DeviceButtonReceiver"

        const val ACTION_PRESS_VIDEO_KEY = "android.intent.action.PRESS_VIDEO_KEY"
        const val ACTION_LONG_PRESS_VIDEO_KEY = "android.intent.action.LONG_PRESS_VIDEO_KEY"
        const val ACTION_DOWN_VIDEO_KEY = "android.intent.action.DOWN_VIDEO_KEY"
        const val ACTION_UP_VIDEO_KEY = "android.intent.action.UP_VIDEO_KEY"

        const val ACTION_PRESS_RECORD_KEY = "android.intent.action.PRESS_RECORD_KEY"
        const val ACTION_LONG_PRESS_RECORD_KEY = "android.intent.action.LONG_PRESS_RECORD_KEY"

        const val ACTION_PRESS_SOS_KEY = "android.intent.action.PRESS_SOS_KEY"
        const val ACTION_LONG_PRESS_SOS_KEY = "android.intent.action.LONG_PRESS_SOS_KEY"

        const val ACTION_PRESS_FN_KEY = "android.intent.action.PRESS_FN_KEY"
        const val ACTION_LONG_PRESS_FN_KEY = "android.intent.action.LONG_PRESS_FN_KEY"

        const val ACTION_PRESS_MARK_KEY = "android.intent.action.PRESS_MARK_KEY"
        const val ACTION_LONG_PRESS_MARK_KEY = "android.intent.action.LONG_PRESS_MARK_KEY"

        const val ACTION_PRESS_PIC_KEY = "android.intent.action.PRESS_PIC_KEY"
        const val ACTION_LONG_PRESS_PIC_KEY = "android.intent.action.LONG_PRESS_PIC_KEY"

        const val ACTION_DOWN_PTT_KEY = "android.intent.action.DOWN_PTT_KEY"
        const val ACTION_UP_PTT_KEY = "android.intent.action.UP_PTT_KEY"

        const val ACTION_BATTERY_IN = "android.intent.action.BATTERY_IN"
        const val ACTION_BATTERY_OUT = "android.intent.action.BATTERY_OUT"
        const val ACTION_BATTERY_CHANGED = Intent.ACTION_BATTERY_CHANGED
        const val ACTION_OEM_BATTERY_CHANGED = "android.intent.ACTION.BATTETY_CHANGED"
        const val ACTION_SHUTDOWN = Intent.ACTION_SHUTDOWN

        val ALL_ACTIONS: List<String> = listOf(
            ACTION_PRESS_VIDEO_KEY,
            ACTION_LONG_PRESS_VIDEO_KEY,
            ACTION_DOWN_VIDEO_KEY,
            ACTION_UP_VIDEO_KEY,
            ACTION_PRESS_RECORD_KEY,
            ACTION_LONG_PRESS_RECORD_KEY,
            ACTION_PRESS_SOS_KEY,
            ACTION_LONG_PRESS_SOS_KEY,
            ACTION_PRESS_FN_KEY,
            ACTION_LONG_PRESS_FN_KEY,
            ACTION_PRESS_MARK_KEY,
            ACTION_LONG_PRESS_MARK_KEY,
            ACTION_PRESS_PIC_KEY,
            ACTION_LONG_PRESS_PIC_KEY,
            ACTION_DOWN_PTT_KEY,
            ACTION_UP_PTT_KEY,
            ACTION_BATTERY_IN,
            ACTION_BATTERY_OUT,
            ACTION_BATTERY_CHANGED,
            ACTION_OEM_BATTERY_CHANGED,
            ACTION_SHUTDOWN
        )

        fun eventForAction(action: String): HardwareButtonEvent? = when (action) {
            ACTION_PRESS_VIDEO_KEY -> HardwareButtonEvent.VideoKey(
                isLongPress = false,
                action = VideoKeyAction.TOGGLE
            )
            ACTION_LONG_PRESS_VIDEO_KEY -> HardwareButtonEvent.VideoKey(
                isLongPress = true,
                action = VideoKeyAction.TOGGLE
            )
            ACTION_DOWN_VIDEO_KEY -> HardwareButtonEvent.VideoKey(
                isLongPress = false,
                action = VideoKeyAction.START
            )
            ACTION_UP_VIDEO_KEY -> HardwareButtonEvent.VideoKey(
                isLongPress = false,
                action = VideoKeyAction.STOP
            )
            ACTION_PRESS_RECORD_KEY -> HardwareButtonEvent.AudioKey(isLongPress = false)
            ACTION_LONG_PRESS_RECORD_KEY -> HardwareButtonEvent.AudioKey(isLongPress = true)
            ACTION_PRESS_SOS_KEY -> HardwareButtonEvent.SosKey(isLongPress = false)
            ACTION_LONG_PRESS_SOS_KEY -> HardwareButtonEvent.SosKey(isLongPress = true)
            ACTION_PRESS_FN_KEY -> HardwareButtonEvent.FnKey(isLongPress = false)
            ACTION_LONG_PRESS_FN_KEY -> HardwareButtonEvent.FnKey(isLongPress = true)
            ACTION_PRESS_MARK_KEY -> HardwareButtonEvent.MarkKey(isLongPress = false)
            ACTION_LONG_PRESS_MARK_KEY -> HardwareButtonEvent.MarkKey(isLongPress = true)
            ACTION_PRESS_PIC_KEY -> HardwareButtonEvent.PicKey(isLongPress = false)
            ACTION_LONG_PRESS_PIC_KEY -> HardwareButtonEvent.PicKey(isLongPress = true)
            ACTION_DOWN_PTT_KEY -> HardwareButtonEvent.PttKey(isDown = true)
            ACTION_UP_PTT_KEY -> HardwareButtonEvent.PttKey(isDown = false)
            ACTION_BATTERY_IN -> HardwareButtonEvent.BatteryPlugChanged(inserted = true)
            ACTION_BATTERY_OUT -> HardwareButtonEvent.BatteryPlugChanged(inserted = false)
            ACTION_SHUTDOWN -> HardwareButtonEvent.Shutdown
            else -> null
        }

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
                ALL_ACTIONS.forEach { addAction(it) }
            }
        }
    }
}
