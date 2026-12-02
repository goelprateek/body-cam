package com.kriyanshtech.bodycam.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * Handles incoming remote triggers (from companion apps, dispatch terminals, or MDT).
 *
 * Supports both broadcast intents and activity launch intents/deep links:
 * - Action: com.kriyanshtech.bodycam.ACTION_REMOTE_START
 * - Action: com.kriyanshtech.bodycam.ACTION_REMOTE_STOP
 * - URI: bodycam://start?ref=INC-1234&autoStart=true
 */
class RemoteTriggerReceiver(
    private val listener: Listener
) : BroadcastReceiver() {

    interface Listener {
        fun onRemoteStartTriggered(payload: RemoteStartPayload)
        fun onRemoteStopTriggered()
    }

    data class RemoteStartPayload(
        val referenceNumber: String,
        val autoStart: Boolean = true
    )

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d(TAG, "Remote trigger received: $action")

        when (action) {
            ACTION_REMOTE_START -> {
                val payload = parsePayload(intent)
                if (payload != null) {
                    listener.onRemoteStartTriggered(payload)
                } else {
                    Log.w(TAG, "Remote start intent received with missing reference number")
                }
            }
            ACTION_REMOTE_STOP -> {
                listener.onRemoteStopTriggered()
            }
        }
    }

    companion object {
        private const val TAG = "RemoteTriggerReceiver"

        const val ACTION_REMOTE_START = "com.kriyanshtech.bodycam.ACTION_REMOTE_START"
        const val ACTION_REMOTE_STOP = "com.kriyanshtech.bodycam.ACTION_REMOTE_STOP"

        const val EXTRA_REFERENCE_NUMBER = "extra_reference_number"
        const val EXTRA_AUTO_START = "extra_auto_start"

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                addAction(ACTION_REMOTE_START)
                addAction(ACTION_REMOTE_STOP)
            }
        }

        fun parsePayload(intent: Intent?): RemoteStartPayload? {
            if (intent == null) return null

            val refFromExtras = intent.getStringExtra(EXTRA_REFERENCE_NUMBER)
                ?: intent.getStringExtra("referenceNumber")
                ?: intent.getStringExtra("ref")

            val refFromUri = intent.data?.getQueryParameter("ref")
                ?: intent.data?.getQueryParameter("referenceNumber")

            val referenceNumber = (refFromExtras ?: refFromUri)?.trim()
            if (referenceNumber.isNullOrBlank()) {
                return null
            }

            val autoStartFromExtras = intent.getBooleanExtra(
                EXTRA_AUTO_START,
                intent.getBooleanExtra("autoStart", true)
            )
            val autoStartFromUri = intent.data?.getQueryParameter("autoStart")?.toBooleanStrictOrNull()
            val autoStart = autoStartFromUri ?: autoStartFromExtras

            return RemoteStartPayload(
                referenceNumber = referenceNumber,
                autoStart = autoStart
            )
        }
    }
}
