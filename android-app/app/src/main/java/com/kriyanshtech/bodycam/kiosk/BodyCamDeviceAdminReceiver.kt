package com.kriyanshtech.bodycam.kiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kriyanshtech.bodycam.MainActivity

class BodyCamDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i(TAG, "Device admin enabled for ${context.packageName}; provisioning kiosk policies")
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        KioskManager.runBackground {
            try {
                KioskManager.provisionDeviceOwnerNow(appContext)
                if (KioskManager.isDeviceOwner(appContext) && !KioskManager.isMainActivityResumed) {
                    val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                    }
                    runCatching {
                        appContext.startActivity(launchIntent)
                    }.onFailure { error ->
                        Log.w(TAG, "Unable to launch MainActivity after provisioning: ${error.message}")
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onLockTaskModeEntering(context: Context, intent: Intent, pkg: String) {
        super.onLockTaskModeEntering(context, intent, pkg)
        Log.i(TAG, "Entering lock task mode for package=$pkg")
    }

    override fun onLockTaskModeExiting(context: Context, intent: Intent) {
        super.onLockTaskModeExiting(context, intent)
        Log.i(TAG, "Exiting lock task mode")
    }

    companion object {
        private const val TAG = "BodyCamDeviceAdmin"

        fun getComponentName(context: Context): ComponentName =
            ComponentName(context, BodyCamDeviceAdminReceiver::class.java)
    }
}
