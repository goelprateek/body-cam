package com.kriyanshtech.bodycam.hardware

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * BroadcastReceiver for MCS8 OEM hardware button events.
 *
 * Captures physical button actions defined in the vendor specification:
 * - Video Key (PRESS / LONG_PRESS)
 * - Audio Record Key (PRESS / LONG_PRESS)
 * - SOS Key (PRESS / LONG_PRESS)
 * - Fn Key (PRESS / LONG_PRESS)
 * - PIC Key (PRESS)
 * - PTT Key (DOWN / UP)
 */
class DeviceButtonReceiver(
    private val listener: Listener
) : BroadcastReceiver() {

    interface Listener {
        fun onVideoKeyPressed(isLongPress: Boolean)
        fun onAudioKeyPressed(isLongPress: Boolean)
        fun onSosKeyPressed(isLongPress: Boolean)
        fun onFnKeyPressed(isLongPress: Boolean)
        fun onPicKeyPressed(isLongPress: Boolean)
        fun onPttKeyChanged(isDown: Boolean)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d(TAG, "Hardware button broadcast received: $action")

        when (action) {
            ACTION_PRESS_VIDEO_KEY -> listener.onVideoKeyPressed(isLongPress = false)
            ACTION_LONG_PRESS_VIDEO_KEY -> listener.onVideoKeyPressed(isLongPress = true)

            ACTION_PRESS_RECORD_KEY -> listener.onAudioKeyPressed(isLongPress = false)
            ACTION_LONG_PRESS_RECORD_KEY -> listener.onAudioKeyPressed(isLongPress = true)

            ACTION_PRESS_SOS_KEY -> listener.onSosKeyPressed(isLongPress = false)
            ACTION_LONG_PRESS_SOS_KEY -> listener.onSosKeyPressed(isLongPress = true)

            ACTION_PRESS_FN_KEY -> listener.onFnKeyPressed(isLongPress = false)
            ACTION_LONG_PRESS_FN_KEY -> listener.onFnKeyPressed(isLongPress = true)

            ACTION_PRESS_PIC_KEY -> listener.onPicKeyPressed(isLongPress = false)
            ACTION_LONG_PRESS_PIC_KEY -> listener.onPicKeyPressed(isLongPress = true)

            ACTION_DOWN_PTT_KEY -> listener.onPttKeyChanged(isDown = true)
            ACTION_UP_PTT_KEY -> listener.onPttKeyChanged(isDown = false)
        }
    }

    companion object {
        private const val TAG = "DeviceButtonReceiver"

        const val ACTION_PRESS_VIDEO_KEY = "android.intent.action.PRESS_VIDEO_KEY"
        const val ACTION_LONG_PRESS_VIDEO_KEY = "android.intent.action.LONG_PRESS_VIDEO_KEY"

        const val ACTION_PRESS_RECORD_KEY = "android.intent.action.PRESS_RECORD_KEY"
        const val ACTION_LONG_PRESS_RECORD_KEY = "android.intent.action.LONG_PRESS_RECORD_KEY"

        const val ACTION_PRESS_SOS_KEY = "android.intent.action.PRESS_SOS_KEY"
        const val ACTION_LONG_PRESS_SOS_KEY = "android.intent.action.LONG_PRESS_SOS_KEY"

        const val ACTION_PRESS_FN_KEY = "android.intent.action.PRESS_FN_KEY"
        const val ACTION_LONG_PRESS_FN_KEY = "android.intent.action.LONG_PRESS_FN_KEY"

        const val ACTION_PRESS_PIC_KEY = "android.intent.action.PRESS_PIC_KEY"
        const val ACTION_LONG_PRESS_PIC_KEY = "android.intent.action.LONG_PRESS_PIC_KEY"

        const val ACTION_DOWN_PTT_KEY = "android.intent.action.DOWN_PTT_KEY"
        const val ACTION_UP_PTT_KEY = "android.intent.action.UP_PTT_KEY"

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                addAction(ACTION_PRESS_VIDEO_KEY)
                addAction(ACTION_LONG_PRESS_VIDEO_KEY)
                addAction(ACTION_PRESS_RECORD_KEY)
                addAction(ACTION_LONG_PRESS_RECORD_KEY)
                addAction(ACTION_PRESS_SOS_KEY)
                addAction(ACTION_LONG_PRESS_SOS_KEY)
                addAction(ACTION_PRESS_FN_KEY)
                addAction(ACTION_LONG_PRESS_FN_KEY)
                addAction(ACTION_PRESS_PIC_KEY)
                addAction(ACTION_LONG_PRESS_PIC_KEY)
                addAction(ACTION_DOWN_PTT_KEY)
                addAction(ACTION_UP_PTT_KEY)
            }
        }
    }
}
