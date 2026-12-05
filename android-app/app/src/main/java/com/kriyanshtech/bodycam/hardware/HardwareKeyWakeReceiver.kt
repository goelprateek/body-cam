package com.kriyanshtech.bodycam.hardware

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.kriyanshtech.bodycam.MainActivity
import com.kriyanshtech.bodycam.kiosk.KioskManager

/**
 * Manifest-registered receiver for OEM hardware Video Key broadcasts so pressing the physical
 * Video key wakes/opens the app when backgrounded or not yet started and runs the guided
 * Login -> Reference Number -> Camera flow.
 */
class HardwareKeyWakeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        DeviceHardwareManager.getInstance(context).recordHardwareBroadcast(action)

        val event = DeviceButtonReceiver.eventForAction(action) as? HardwareButtonEvent.VideoKey
            ?: return

        if (KioskManager.isMainActivityResumed) {
            // Dynamic process-wide receiver in BodyCamApplication already dispatches this to HardwareEventBus.
            return
        }

        if (event.action == VideoKeyAction.STOP) {
            HardwareEventBus.emit(event)
            return
        }

        Log.i(TAG, "Hardware video key broadcast ($action) waking MainActivity with action=${event.action}")
        launchMainForVideoKey(context, event.action)
    }

    companion object {
        private const val TAG = "HardwareKeyWakeReceiver"
        private const val WAKE_DEDUPE_WINDOW_MS = 350L
        const val EXTRA_HARDWARE_VIDEO_ACTION = "com.kriyanshtech.bodycam.EXTRA_HARDWARE_VIDEO_ACTION"

        private val wakeLock = Any()
        private var lastWakeLaunchElapsedMs: Long = -WAKE_DEDUPE_WINDOW_MS

        fun parseVideoKeyAction(intent: Intent?): VideoKeyAction? {
            val raw = intent?.getStringExtra(EXTRA_HARDWARE_VIDEO_ACTION) ?: return null
            return runCatching { VideoKeyAction.valueOf(raw) }.getOrNull()
        }

        fun launchMainForVideoKey(context: Context, action: VideoKeyAction) {
            val now = SystemClock.elapsedRealtime()
            synchronized(wakeLock) {
                if (now - lastWakeLaunchElapsedMs < WAKE_DEDUPE_WINDOW_MS) {
                    return
                }
                lastWakeLaunchElapsedMs = now
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                putExtra(EXTRA_HARDWARE_VIDEO_ACTION, action.name)
            }
            runCatching {
                context.startActivity(launchIntent)
            }.onFailure { error ->
                Log.w(TAG, "Failed to launch MainActivity for video key (${error.javaClass.simpleName}): ${error.message}", error)
            }
        }
    }
}
