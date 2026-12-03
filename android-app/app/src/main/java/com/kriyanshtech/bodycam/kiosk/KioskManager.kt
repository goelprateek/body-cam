package com.kriyanshtech.bodycam.kiosk

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kriyanshtech.bodycam.BuildConfig
import com.kriyanshtech.bodycam.MainActivity
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager

object KioskPolicy {
    fun isKioskApplicable(
        buildConfigEnabled: Boolean,
        isDeviceOwner: Boolean,
        isOemHardware: Boolean,
        isDefaultHome: Boolean,
        adminBypassActive: Boolean
    ): Boolean {
        return adminBypassActive || isDeviceOwner || (buildConfigEnabled && (isOemHardware || isDefaultHome))
    }

    fun shouldEnforceKiosk(
        buildConfigEnabled: Boolean,
        isDeviceOwner: Boolean,
        isOemHardware: Boolean,
        isDefaultHome: Boolean,
        adminBypassActive: Boolean
    ): Boolean {
        if (adminBypassActive) {
            return false
        }
        if (isDeviceOwner) {
            return true
        }
        return buildConfigEnabled && (isOemHardware || isDefaultHome)
    }
}

class SecretTapDetector(
    private val requiredTaps: Int = 7,
    private val maxTapGapMs: Long = 1_200L,
    private val clockMs: () -> Long
) {
    private var tapCount: Int = 0
    private var lastTapMs: Long? = null

    fun onTap(): Boolean {
        val now = clockMs()
        val prev = lastTapMs
        tapCount = if (prev != null && (now - prev) <= maxTapGapMs) {
            tapCount + 1
        } else {
            1
        }
        lastTapMs = now
        if (tapCount >= requiredTaps) {
            tapCount = 0
            lastTapMs = null
            return true
        }
        return false
    }
}

data class KioskDiagnostics(
    val flavorEnabled: Boolean,
    val deviceOwner: Boolean,
    val defaultHome: Boolean,
    val lockTaskActive: Boolean,
    val adminBypassActive: Boolean,
    val enforced: Boolean
) {
    fun toReportText(): String = buildString {
        appendLine("--- Kiosk & Launcher ---")
        appendLine("Flavor Kiosk Enabled: $flavorEnabled")
        appendLine("Device Owner Provisioned: $deviceOwner")
        appendLine("Default Home Launcher: $defaultHome")
        appendLine("Lock Task Active: $lockTaskActive")
        appendLine("Admin Bypass Active: $adminBypassActive")
        append("Kiosk Mode Enforced: $enforced")
    }
}

object KioskManager {

    private const val TAG = "KioskManager"

    @Volatile
    private var adminBypassActive: Boolean = false

    @Volatile
    private var deviceOwnerPolicyApplied: Boolean = false

    @Volatile
    private var oemKioskLocked: Boolean = false

    @Volatile
    private var immersiveBarsHidden: Boolean = false

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
    }

    fun isDefaultHomeLauncher(context: Context): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolved = runCatching {
            context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        return resolved?.activityInfo?.packageName == context.packageName
    }

    fun isLockTaskActive(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        return runCatching {
            am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        }.getOrDefault(false)
    }

    fun shouldLaunchOnBoot(context: Context): Boolean {
        return BuildConfig.KIOSK_MODE_ENABLED || isDeviceOwner(context)
    }

    fun isKioskApplicable(context: Context, hardwareManager: DeviceHardwareManager): Boolean {
        return KioskPolicy.isKioskApplicable(
            buildConfigEnabled = BuildConfig.KIOSK_MODE_ENABLED,
            isDeviceOwner = isDeviceOwner(context),
            isOemHardware = hardwareManager.isHardwareAvailable(),
            isDefaultHome = isDefaultHomeLauncher(context),
            adminBypassActive = adminBypassActive
        )
    }

    fun isKioskEnforced(context: Context, hardwareManager: DeviceHardwareManager): Boolean {
        return KioskPolicy.shouldEnforceKiosk(
            buildConfigEnabled = BuildConfig.KIOSK_MODE_ENABLED,
            isDeviceOwner = isDeviceOwner(context),
            isOemHardware = hardwareManager.isHardwareAvailable(),
            isDefaultHome = isDefaultHomeLauncher(context),
            adminBypassActive = adminBypassActive
        )
    }

    fun applyKioskIfRequired(activity: Activity, hardwareManager: DeviceHardwareManager): Boolean {
        if (!isKioskEnforced(activity, hardwareManager)) {
            if (immersiveBarsHidden) {
                showSystemBars(activity)
            }
            return false
        }

        hideSystemBars(activity)
        runCatching {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
        if (!oemKioskLocked) {
            hardwareManager.setKioskMode(true)
            oemKioskLocked = true
        }

        if (isDeviceOwner(activity)) {
            applyDeviceOwnerPolicies(activity)
            if (!isLockTaskActive(activity)) {
                runCatching {
                    activity.startLockTask()
                }.onFailure { error ->
                    Log.w(TAG, "Failed to start LockTask (${error.javaClass.simpleName}): ${error.message}", error)
                }
            }
        }
        return true
    }

    fun pauseKioskForAdmin(activity: Activity, hardwareManager: DeviceHardwareManager) {
        adminBypassActive = true
        deviceOwnerPolicyApplied = false
        oemKioskLocked = false
        runCatching {
            if (isLockTaskActive(activity)) {
                activity.stopLockTask()
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to stop LockTask (${error.javaClass.simpleName}): ${error.message}", error)
        }

        if (isDeviceOwner(activity)) {
            val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val admin = BodyCamDeviceAdminReceiver.getComponentName(activity)
            runCatching {
                dpm?.setStatusBarDisabled(admin, false)
            }.onFailure { error ->
                Log.w(TAG, "Failed to re-enable status bar (${error.javaClass.simpleName}): ${error.message}", error)
            }
            runCatching {
                dpm?.setKeyguardDisabled(admin, false)
            }.onFailure { error ->
                Log.w(TAG, "Failed to re-enable keyguard (${error.javaClass.simpleName}): ${error.message}", error)
            }
        }

        hardwareManager.setKioskMode(false)
        showSystemBars(activity)
    }

    fun releasePersistentHomeAndExit(activity: Activity, hardwareManager: DeviceHardwareManager) {
        pauseKioskForAdmin(activity, hardwareManager)
        if (isDeviceOwner(activity)) {
            val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val admin = BodyCamDeviceAdminReceiver.getComponentName(activity)
            runCatching {
                dpm?.clearPackagePersistentPreferredActivities(admin, activity.packageName)
            }.onFailure { error ->
                Log.w(TAG, "Failed to clear persistent Home (${error.javaClass.simpleName}): ${error.message}", error)
            }
        }
        val targetIntent = if (isDefaultHomeLauncher(activity)) {
            Intent(Settings.ACTION_HOME_SETTINGS)
        } else {
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val launched = runCatching {
            activity.startActivity(targetIntent)
        }.isSuccess
        if (!launched) {
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    fun resumeKiosk(activity: Activity, hardwareManager: DeviceHardwareManager) {
        adminBypassActive = false
        oemKioskLocked = false
        applyKioskIfRequired(activity, hardwareManager)
    }

    fun getDiagnostics(context: Context, hardwareManager: DeviceHardwareManager): KioskDiagnostics {
        val deviceOwner = isDeviceOwner(context)
        val defaultHome = isDefaultHomeLauncher(context)
        return KioskDiagnostics(
            flavorEnabled = BuildConfig.KIOSK_MODE_ENABLED,
            deviceOwner = deviceOwner,
            defaultHome = defaultHome,
            lockTaskActive = isLockTaskActive(context),
            adminBypassActive = adminBypassActive,
            enforced = isKioskEnforced(context, hardwareManager)
        )
    }

    private fun applyDeviceOwnerPolicies(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return
        val admin = BodyCamDeviceAdminReceiver.getComponentName(context)
        if (!deviceOwnerPolicyApplied) {
            val permissionsToGrant = mutableListOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionsToGrant.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionsToGrant.forEach { permission ->
                runCatching {
                    dpm.setPermissionGrantState(
                        admin,
                        context.packageName,
                        permission,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                    )
                }.onFailure { error ->
                    Log.w(TAG, "Failed to pre-grant $permission (${error.javaClass.simpleName}): ${error.message}", error)
                }
            }

            runCatching {
                dpm.setLockTaskPackages(admin, arrayOf(context.packageName))
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(
                    admin,
                    homeFilter,
                    ComponentName(context, MainActivity::class.java)
                )
                dpm.setStatusBarDisabled(admin, true)
                runCatching {
                    dpm.setKeyguardDisabled(admin, true)
                }.onFailure { keyguardError ->
                    Log.w(TAG, "Failed to disable keyguard (${keyguardError.javaClass.simpleName}): ${keyguardError.message}", keyguardError)
                }
                deviceOwnerPolicyApplied = true
            }.onFailure { error ->
                Log.w(TAG, "Failed to apply Device Owner policies (${error.javaClass.simpleName}): ${error.message}", error)
            }
        } else {
            runCatching {
                dpm.setStatusBarDisabled(admin, true)
            }
        }
    }

    private fun hideSystemBars(activity: Activity) {
        val window = activity.window ?: return
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        immersiveBarsHidden = true
    }

    private fun showSystemBars(activity: Activity) {
        val window = activity.window ?: return
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        immersiveBarsHidden = false
    }
}
