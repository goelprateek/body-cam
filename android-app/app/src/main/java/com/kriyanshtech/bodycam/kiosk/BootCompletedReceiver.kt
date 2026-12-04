package com.kriyanshtech.bodycam.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kriyanshtech.bodycam.MainActivity

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (!KioskManager.shouldLaunchOnBoot(context)) {
            Log.d(TAG, "Ignoring $action because kiosk auto-launch is disabled for this build")
            return
        }
        if (KioskManager.isMainActivityResumed) {
            Log.d(TAG, "MainActivity already active on $action; skipping duplicate launch")
            return
        }
        Log.i(TAG, "Received $action; launching BodyCam in kiosk mode")
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching {
            context.startActivity(launchIntent)
        }.onFailure { error ->
            Log.w(TAG, "Failed to auto-launch MainActivity on $action (${error.javaClass.simpleName}): ${error.message}", error)
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}
