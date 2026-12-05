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
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Window
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kriyanshtech.bodycam.BuildConfig
import com.kriyanshtech.bodycam.MainActivity
import com.kriyanshtech.bodycam.hardware.DeviceHardwareManager
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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

    fun remainingTaps(): Int = (requiredTaps - tapCount).coerceAtLeast(0)
}

data class KioskDiagnostics(
    val flavorEnabled: Boolean,
    val deviceOwner: Boolean,
    val defaultHome: Boolean,
    val lockTaskPermitted: Boolean,
    val lockTaskActive: Boolean,
    val adminBypassActive: Boolean,
    val enforced: Boolean,
    val lastPolicyError: String?
) {
    fun toReportText(): String = buildString {
        appendLine("--- Kiosk & Launcher ---")
        appendLine("Flavor Kiosk Enabled: $flavorEnabled")
        appendLine("Device Owner Provisioned: $deviceOwner")
        appendLine("Default Home Launcher: $defaultHome")
        appendLine("Lock Task Permitted: $lockTaskPermitted")
        appendLine("Lock Task Active: $lockTaskActive")
        appendLine("Admin Bypass Active: $adminBypassActive")
        appendLine("Kiosk Mode Enforced: $enforced")
        append("Last Policy Error: ${lastPolicyError ?: "None"}")
    }
}

object KioskManager {

    private const val TAG = "KioskManager"

    private val kioskExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    var isMainActivityResumed: Boolean = false

    @Volatile
    private var adminBypassActive: Boolean = false

    @Volatile
    private var deviceOwnerPolicyApplied: Boolean = false

    @Volatile
    private var oemKioskLocked: Boolean = false

    @Volatile
    private var immersiveBarsHidden: Boolean = false

    @Volatile
    private var lastPolicyError: String? = null

    fun runBackground(task: () -> Unit) {
        kioskExecutor.execute {
            runCatching(task).onFailure { error ->
                Log.w(TAG, "Background kiosk task failed (${error.javaClass.simpleName}): ${error.message}", error)
            }
        }
    }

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

    fun isLockTaskPermitted(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return runCatching { dpm.isLockTaskPermitted(context.packageName) }.getOrDefault(false)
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

    /**
     * Lightweight UI-only window preparation for Activity.onCreate().
     * Performs no DevicePolicyManager or OEM PolicyManager IPC on the main thread.
     */
    fun prepareWindowForKiosk(activity: Activity, hardwareManager: DeviceHardwareManager) {
        if (!isKioskEnforced(activity, hardwareManager)) {
            if (immersiveBarsHidden) {
                showSystemBars(activity)
            }
            return
        }
        hideSystemBars(activity)
        runCatching {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
    }

    /**
     * Applies full kiosk mode from Activity.onResume(), offloading DevicePolicyManager and OEM
     * PolicyManager IPC onto [kioskExecutor] before safely entering Lock Task mode on the UI thread.
     */
    fun applyKioskOnResume(
        activity: Activity,
        hardwareManager: DeviceHardwareManager,
        onDeviceOwnerPoliciesReady: (() -> Unit)? = null
    ): Boolean {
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
            oemKioskLocked = true
            runBackground {
                hardwareManager.setKioskMode(true)
            }
        }

        if (isDeviceOwner(activity)) {
            val needsProvision = !deviceOwnerPolicyApplied ||
                !isLockTaskPermitted(activity) ||
                !isDefaultHomeLauncher(activity)
            val activityRef = WeakReference(activity)
            if (needsProvision) {
                val appContext = activity.applicationContext
                runBackground {
                    provisionDeviceOwnerNow(appContext)
                    activityRef.get()?.let { targetActivity ->
                        targetActivity.window?.decorView?.post {
                            startLockTaskSafely(targetActivity)
                            onDeviceOwnerPoliciesReady?.invoke()
                        }
                    }
                }
            } else {
                activity.window?.decorView?.post {
                    activityRef.get()?.let { targetActivity ->
                        startLockTaskSafely(targetActivity)
                        onDeviceOwnerPoliciesReady?.invoke()
                    }
                }
            }
        }
        return true
    }

    /**
     * Lightweight UI-only focus handler for Activity.onWindowFocusChanged(true).
     */
    fun reapplyImmersiveIfRequired(activity: Activity, hardwareManager: DeviceHardwareManager) {
        if (isKioskEnforced(activity, hardwareManager)) {
            hideSystemBars(activity)
        } else if (immersiveBarsHidden) {
            showSystemBars(activity)
        }
    }

    /**
     * Keeps bottom sheets and modal dialogs full-screen immersive while kiosk lockdown is active.
     */
    fun applyImmersiveToDialogWindow(
        window: Window?,
        context: Context,
        hardwareManager: DeviceHardwareManager
    ) {
        if (window == null || !isKioskEnforced(context, hardwareManager)) {
            return
        }
        runCatching {
            hideSystemBarsForWindow(window)
        }
    }

    /**
     * Applies Device Owner policies with each DPM call isolated so one unsupported OEM restriction
     * never blocks LockTask whitelisting, Home pinning, or permission grants.
     * Should be called from a background thread ([kioskExecutor] or `goAsync()`).
     */
    fun provisionDeviceOwnerNow(context: Context) {
        if (!isDeviceOwner(context)) {
            return
        }
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return
        val admin = BodyCamDeviceAdminReceiver.getComponentName(context)
        val errors = mutableListOf<String>()

        runCatching {
            dpm.setLockTaskPackages(admin, arrayOf(context.packageName))
        }.onFailure { error ->
            recordStepError("setLockTaskPackages", error, errors)
        }

        runCatching {
            dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        }.onFailure { error ->
            recordStepError("setLockTaskFeatures", error, errors)
        }

        if (!isDefaultHomeLauncher(context)) {
            runCatching {
                val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(
                    admin,
                    homeFilter,
                    ComponentName(context, MainActivity::class.java)
                )
            }.onFailure { error ->
                recordStepError("addPersistentPreferredActivity", error, errors)
            }
        }

        runCatching {
            dpm.setPermissionPolicy(admin, DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT)
        }.onFailure { error ->
            recordStepError("setPermissionPolicy", error, errors)
        }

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
            if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
                runCatching {
                    dpm.setPermissionGrantState(
                        admin,
                        context.packageName,
                        permission,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                    )
                }.onFailure { error ->
                    recordStepError("setPermissionGrantState($permission)", error, errors)
                }
            }
        }

        runCatching {
            dpm.setStatusBarDisabled(admin, true)
        }.onFailure { error ->
            recordStepError("setStatusBarDisabled(true)", error, errors)
        }

        runCatching {
            dpm.setKeyguardDisabled(admin, true)
        }.onFailure { error ->
            recordStepError("setKeyguardDisabled(true)", error, errors)
        }

        lastPolicyError = if (errors.isEmpty()) null else errors.joinToString("; ")
        deviceOwnerPolicyApplied = isLockTaskPermitted(context)
    }

    fun pauseKioskForAdmin(
        activity: Activity,
        hardwareManager: DeviceHardwareManager,
        onUnlocked: (() -> Unit)? = null
    ) {
        unlockAdminAndRun(
            activity = activity,
            hardwareManager = hardwareManager,
            clearPersistentHome = false,
            onUnlocked = onUnlocked
        )
    }

    fun openAndroidSettings(
        activity: Activity,
        hardwareManager: DeviceHardwareManager,
        onFailure: (() -> Unit)? = null
    ) {
        val appContext = activity.applicationContext
        val activityRef = WeakReference(activity)
        pauseKioskForAdmin(activity, hardwareManager) {
            val targetActivity = activityRef.get()
            if (targetActivity != null) {
                runCatching { targetActivity.stopLockTask() }
            }
            Log.i(TAG, "Opening Android Settings (lockTaskActive=${isLockTaskActive(appContext)})")
            val launchContext = targetActivity ?: appContext
            val primaryIntent = Intent(Settings.ACTION_SETTINGS).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            val launched = runCatching {
                launchContext.startActivity(primaryIntent)
            }.onFailure { error ->
                Log.w(TAG, "Primary Settings intent failed (${error.javaClass.simpleName}): ${error.message}", error)
            }.isSuccess
            if (!launched) {
                val fallbackIntent = appContext.packageManager
                    .getLaunchIntentForPackage("com.android.settings")
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val fallbackLaunched = fallbackIntent != null && runCatching {
                    launchContext.startActivity(fallbackIntent)
                }.onFailure { error ->
                    Log.w(TAG, "Fallback Settings launch failed (${error.javaClass.simpleName}): ${error.message}", error)
                }.isSuccess
                if (!fallbackLaunched) {
                    onFailure?.invoke()
                }
            }
        }
    }

    fun releasePersistentHomeAndExit(activity: Activity, hardwareManager: DeviceHardwareManager) {
        val appContext = activity.applicationContext
        val activityRef = WeakReference(activity)
        unlockAdminAndRun(
            activity = activity,
            hardwareManager = hardwareManager,
            clearPersistentHome = true
        ) {
            val targetActivity = activityRef.get()
            if (targetActivity != null) {
                runCatching { targetActivity.stopLockTask() }
            }
            val launchContext = targetActivity ?: appContext
            val targetIntent = if (isDefaultHomeLauncher(appContext)) {
                Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val launched = runCatching {
                launchContext.startActivity(targetIntent)
            }.isSuccess
            if (!launched) {
                runCatching {
                    launchContext.startActivity(
                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    private fun unlockAdminAndRun(
        activity: Activity,
        hardwareManager: DeviceHardwareManager,
        clearPersistentHome: Boolean,
        onUnlocked: (() -> Unit)?
    ) {
        adminBypassActive = true
        deviceOwnerPolicyApplied = false
        oemKioskLocked = false
        runCatching {
            activity.stopLockTask()
        }.onFailure { error ->
            Log.w(TAG, "stopLockTask skipped/failed (${error.javaClass.simpleName}): ${error.message}")
        }

        showSystemBars(activity)
        val appContext = activity.applicationContext
        val deviceOwner = isDeviceOwner(appContext)
        val activityRef = WeakReference(activity)
        runBackground {
            if (deviceOwner) {
                val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                val admin = BodyCamDeviceAdminReceiver.getComponentName(appContext)
                runCatching {
                    dpm?.setLockTaskPackages(admin, emptyArray())
                }.onFailure { error ->
                    Log.w(TAG, "Failed to clear LockTask packages (${error.javaClass.simpleName}): ${error.message}", error)
                }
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
                if (clearPersistentHome) {
                    runCatching {
                        dpm?.clearPackagePersistentPreferredActivities(admin, appContext.packageName)
                    }.onFailure { error ->
                        Log.w(TAG, "Failed to clear persistent Home (${error.javaClass.simpleName}): ${error.message}", error)
                    }
                }
            }
            hardwareManager.setKioskMode(false)

            if (onUnlocked != null) {
                Handler(Looper.getMainLooper()).postDelayed({
                    val targetActivity = activityRef.get()
                    if (targetActivity == null || (!targetActivity.isFinishing && !targetActivity.isDestroyed)) {
                        onUnlocked()
                    }
                }, 150L)
            }
        }
    }

    fun resumeKiosk(activity: Activity, hardwareManager: DeviceHardwareManager) {
        adminBypassActive = false
        oemKioskLocked = false
        deviceOwnerPolicyApplied = false
        applyKioskOnResume(activity, hardwareManager)
    }

    fun getDiagnostics(context: Context, hardwareManager: DeviceHardwareManager): KioskDiagnostics {
        val deviceOwner = isDeviceOwner(context)
        val defaultHome = isDefaultHomeLauncher(context)
        return KioskDiagnostics(
            flavorEnabled = BuildConfig.KIOSK_MODE_ENABLED,
            deviceOwner = deviceOwner,
            defaultHome = defaultHome,
            lockTaskPermitted = isLockTaskPermitted(context),
            lockTaskActive = isLockTaskActive(context),
            adminBypassActive = adminBypassActive,
            enforced = isKioskEnforced(context, hardwareManager),
            lastPolicyError = lastPolicyError
        )
    }

    private fun startLockTaskSafely(activity: Activity) {
        if (adminBypassActive || activity.isFinishing || activity.isDestroyed || !isMainActivityResumed) {
            return
        }
        if (!isLockTaskPermitted(activity) || isLockTaskActive(activity)) {
            return
        }
        runCatching {
            activity.startLockTask()
        }.onFailure { error ->
            val msg = "startLockTask: ${error.javaClass.simpleName}: ${error.message}"
            lastPolicyError = msg
            Log.w(TAG, "Failed to start LockTask ($msg)", error)
        }
    }

    private fun recordStepError(step: String, error: Throwable, errors: MutableList<String>) {
        val detail = "$step=${error.javaClass.simpleName}: ${error.message ?: "failed"}"
        errors.add(detail)
        Log.w(TAG, "Device Owner step failed: $detail", error)
    }

    private fun hideSystemBars(activity: Activity) {
        val window = activity.window ?: return
        hideSystemBarsForWindow(window)
        immersiveBarsHidden = true
    }

    private fun hideSystemBarsForWindow(window: Window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun showSystemBars(activity: Activity) {
        val window = activity.window ?: return
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        immersiveBarsHidden = false
    }
}
