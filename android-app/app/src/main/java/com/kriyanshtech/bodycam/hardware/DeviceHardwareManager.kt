package com.kriyanshtech.bodycam.hardware

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

data class OemHardwareDiagnostics(
    val classPresent: Boolean,
    val classLoaderName: String?,
    val methodProbes: Map<String, String>,
    val declaredMethods: List<String>,
    val lastControlOutcome: String?,
    val lastBroadcast: String?,
    val lastKeyEvent: String?
) {
    fun toReportText(): String = buildString {
        appendLine("--- OEM MCS8 Diagnostics ---")
        if (classPresent) {
            appendLine("PolicyManager Class: Present (${classLoaderName ?: "unknown"})")
        } else {
            appendLine("PolicyManager Class: Not Found")
        }
        methodProbes.forEach { (name, result) ->
            appendLine("$name: $result")
        }
        appendLine("Last Control: ${lastControlOutcome ?: "None yet"}")
        appendLine("Last Broadcast: ${lastBroadcast ?: "None yet"}")
        appendLine("Last KeyEvent: ${lastKeyEvent ?: "None yet"}")
        if (declaredMethods.isNotEmpty()) {
            append("ROM PolicyManager Methods (${declaredMethods.size}): ")
            append(declaredMethods.joinToString(", "))
        } else {
            append("ROM PolicyManager Methods: Unavailable")
        }
    }
}

/**
 * Service to manage body-worn camera hardware controls (Laser, IR Night Vision,
 * Warning Strobe, Torch, Pilot LED, Kiosk Lock, and Device Telemetry) via the MCS8 PolicyManager.
 *
 * Shared across the process via [getInstance] so UI, foreground service, and hardware broadcast
 * triggers observe consistent state.
 */
class DeviceHardwareManager internal constructor(
    private val client: Mcs8PolicyClient,
    private val logWarn: (String, Throwable?) -> Unit = { msg, err -> Log.w(TAG, msg, err) },
    private val logDebug: (String) -> Unit = { msg -> Log.d(TAG, msg) }
) {

    private val _laserActive = MutableStateFlow(false)
    val laserActive: StateFlow<Boolean> = _laserActive.asStateFlow()

    private val _nightVisionActive = MutableStateFlow(false)
    val nightVisionActive: StateFlow<Boolean> = _nightVisionActive.asStateFlow()

    private val _strobeActive = MutableStateFlow(false)
    val strobeActive: StateFlow<Boolean> = _strobeActive.asStateFlow()

    private val _torchActive = MutableStateFlow(false)
    val torchActive: StateFlow<Boolean> = _torchActive.asStateFlow()

    private val _pilotLampActive = MutableStateFlow(false)
    val pilotLampActive: StateFlow<Boolean> = _pilotLampActive.asStateFlow()

    @Volatile
    private var lastControlOutcome: String? = null

    @Volatile
    private var lastControlError: String? = null

    @Volatile
    private var lastBroadcast: String? = null

    @Volatile
    private var lastKeyEvent: String? = null

    init {
        if (client.isClassPresent()) {
            runCatching { client.getIrLedState() }
                .onSuccess { active -> _nightVisionActive.value = active }
        }
    }

    /**
     * Check if OEM PolicyManager hardware class is available in the device runtime.
     */
    fun isHardwareAvailable(): Boolean = client.isClassPresent()

    fun lastControlErrorMessage(): String? = lastControlError

    fun recordHardwareBroadcast(action: String) {
        lastBroadcast = "$action @ ${Instant.now()}"
        logDebug("Recorded OEM broadcast: $lastBroadcast")
    }

    fun recordHardwareKeyEvent(keyCode: Int, keyName: String, scanCode: Int) {
        lastKeyEvent = "$keyName ($keyCode, scan=$scanCode) @ ${Instant.now()}"
        logDebug("Recorded hardware key event: $lastKeyEvent")
    }

    /**
     * Toggles laser pointer targeting light.
     */
    fun toggleLaser(): Boolean {
        val nextState = !_laserActive.value
        return runCatching {
            client.laserLightEnabled(nextState)
            _laserActive.value = nextState
            recordControlSuccess("laserLightEnabled($nextState)")
            logDebug("Laser state toggled to: $nextState")
            true
        }.getOrElse { error ->
            recordControlFailure("toggle laser", "laserLightEnabled($nextState)", error)
            false
        }
    }

    /**
     * Toggles infrared night vision (IR LEDs + optional motorized IR-Cut filter).
     */
    fun toggleNightVision(): Boolean {
        val nextState = !_nightVisionActive.value
        return runCatching {
            client.irLedEnable(nextState)
            _nightVisionActive.value = nextState
            recordControlSuccess("irLedEnable($nextState)")
            runCatching {
                client.irCutEnable(nextState)
            }.onFailure { irCutError ->
                lastControlOutcome = "${lastControlOutcome} (irCut skipped: ${irCutError.javaClass.simpleName})"
                logWarn(
                    "Optional irCutEnable($nextState) skipped/unsupported (${irCutError.javaClass.simpleName}): ${irCutError.message}",
                    irCutError
                )
            }
            logDebug("Night Vision state toggled to: $nextState")
            true
        }.getOrElse { error ->
            recordControlFailure("toggle night vision", "irLedEnable($nextState)", error)
            false
        }
    }

    /**
     * Toggles emergency warning strobe light (Red/Blue flasher).
     */
    fun toggleStrobe(): Boolean {
        val nextState = !_strobeActive.value
        return runCatching {
            client.strobeLightEnable(nextState)
            _strobeActive.value = nextState
            recordControlSuccess("strobeLightEnable($nextState)")
            logDebug("Strobe state toggled to: $nextState")
            true
        }.getOrElse { error ->
            recordControlFailure("toggle strobe", "strobeLightEnable($nextState)", error)
            false
        }
    }

    /**
     * Explicitly sets OEM white flash/torch illumination to [enabled].
     */
    fun setTorch(enabled: Boolean): Boolean {
        return runCatching {
            client.openFlash(enabled)
            _torchActive.value = enabled
            recordControlSuccess("openFlash($enabled)")
            logDebug("OEM torch set to: $enabled")
            true
        }.getOrElse { error ->
            recordControlFailure("set torch", "openFlash($enabled)", error)
            false
        }
    }

    /**
     * Toggles camera flash / LED torch illumination via OEM interface.
     */
    fun toggleTorch(): Boolean = setTorch(!_torchActive.value)

    /**
     * Sets pilot status lamp (recording indicator LED on bodycam).
     */
    fun setPilotLamp(enabled: Boolean): Boolean {
        return runCatching {
            client.pilotLampOpen(enabled)
            _pilotLampActive.value = enabled
            recordControlSuccess("pilotLampOpen($enabled)")
            true
        }.getOrElse { error ->
            recordControlFailure("set pilot lamp", "pilotLampOpen($enabled)", error)
            false
        }
    }

    /**
     * Reads device serial number reported by the MCS8 hardware platform.
     */
    fun getDeviceSerialNumber(): String? {
        return runCatching {
            client.getDeviceSn()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads device IMEI.
     */
    fun getDeviceImei(): String? {
        return runCatching {
            client.getDeviceImei()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads external SD Card mount path.
     */
    fun getExternalSdCardPath(): String? {
        return runCatching {
            client.getExternalSDCard()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads photosensitive ambient light sensor level.
     */
    fun getPhotosensitiveLevel(): Int? {
        return runCatching {
            client.getPhotosensitive()
        }.getOrNull()
    }

    /**
     * Controls tri-color Signal LED indicator on OEM bodycam hardware.
     */
    fun setSignalLed(red: Boolean = false, green: Boolean = false, blue: Boolean = false) {
        if (!client.isClassPresent()) {
            return
        }
        runCatching { client.redLightEnable(red) }
            .onFailure { logWarn("redLightEnable($red) failed: ${it.message}", it) }
        runCatching { client.greenLightEnable(green) }
            .onFailure { logWarn("greenLightEnable($green) failed: ${it.message}", it) }
        runCatching { client.blueLightEnable(blue) }
            .onFailure { logWarn("blueLightEnable($blue) failed: ${it.message}", it) }
    }

    /**
     * Safely reboots the OEM hardware terminal if supported.
     */
    fun rebootDevice(): Boolean {
        return runCatching {
            client.rebootDevice()
        }.getOrElse { error ->
            recordControlFailure("reboot device", "rebootDevice()", error)
            false
        }
    }

    /**
     * Controls status bar pull-down & notification bar lockdown (kiosk mode).
     * Isolates both calls independently and succeeds if at least one OEM control succeeds.
     * @param enabled true to lock down (disable status drop & notification bar), false to re-enable
     */
    fun setKioskMode(enabled: Boolean): Boolean {
        val barEnabled = !enabled
        val dropOutcome = runCatching { client.setStatusBarDropEnable(barEnabled) }
        val notifOutcome = runCatching { client.setNotificationBarEnable(barEnabled) }

        val dropSuccess = dropOutcome.isSuccess
        val notifSuccess = notifOutcome.isSuccess

        if (dropSuccess && notifSuccess) {
            recordControlSuccess("setKioskMode(enabled=$enabled -> statusDrop=$barEnabled, notifBar=$barEnabled)")
            return true
        }

        val errors = buildList {
            dropOutcome.exceptionOrNull()?.let { add("statusDrop: ${formatException(it)}") }
            notifOutcome.exceptionOrNull()?.let { add("notifBar: ${formatException(it)}") }
        }.joinToString("; ")

        if (dropSuccess || notifSuccess) {
            lastControlOutcome = "setKioskMode(enabled=$enabled) -> partial OK ($errors)"
            lastControlError = null
            logWarn("Partial kiosk mode update ($errors)", dropOutcome.exceptionOrNull() ?: notifOutcome.exceptionOrNull())
            return true
        }

        val firstError = dropOutcome.exceptionOrNull() ?: notifOutcome.exceptionOrNull()
            ?: IllegalStateException("Kiosk bar controls unavailable")
        lastControlOutcome = "setKioskMode(enabled=$enabled) -> $errors"
        lastControlError = errors
        logWarn("Failed to update kiosk status/notification bar lock ($errors)", firstError)
        return false
    }

    /**
     * Resets/turns off all hardware illumination (safe cleanup on session end, shutdown, or exit).
     * Each peripheral is isolated so one unsupported/throwing method never blocks the others.
     */
    fun turnOffAllPeripherals() {
        if (client.isClassPresent()) {
            val shutdownCalls = listOf<Pair<String, () -> Unit>>(
                "laserLightEnabled(false)" to { client.laserLightEnabled(false) },
                "irLedEnable(false)" to { client.irLedEnable(false) },
                "irCutEnable(false)" to { client.irCutEnable(false) },
                "strobeLightEnable(false)" to { client.strobeLightEnable(false) },
                "openFlash(false)" to { client.openFlash(false) },
                "pilotLampOpen(false)" to { client.pilotLampOpen(false) },
                "redLightEnable(false)" to { client.redLightEnable(false) },
                "greenLightEnable(false)" to { client.greenLightEnable(false) },
                "blueLightEnable(false)" to { client.blueLightEnable(false) }
            )
            shutdownCalls.forEach { (op, call) ->
                runCatching { call() }
                    .onFailure { error ->
                        logWarn("Cleanup $op failed (${error.javaClass.simpleName}): ${error.message}", error)
                    }
            }
        }
        _laserActive.value = false
        _nightVisionActive.value = false
        _strobeActive.value = false
        _torchActive.value = false
        _pilotLampActive.value = false
    }

    /**
     * Probes every non-destructive PolicyManager getter and returns detailed diagnostics.
     */
    fun probeDiagnostics(): OemHardwareDiagnostics {
        val present = client.isClassPresent()
        val loader = if (present) client.classLoaderName() else null
        val methods = if (present) client.listDeclaredMethodSignatures() else emptyList()
        val probes = linkedMapOf<String, String>()
        if (present) {
            probes["getDeviceSn"] = probeCall { client.getDeviceSn() }
            probes["getDeviceImei"] = probeCall { client.getDeviceImei() }
            probes["getIrLedState"] = probeCall { client.getIrLedState() }
            probes["getIrCutStatus"] = probeCall { client.getIrCutStatus() }
            probes["getPhotosensitive"] = probeCall { client.getPhotosensitive() }
            probes["getExternalSDCard"] = probeCall { client.getExternalSDCard() }
            probes["getStatusBarDropEnable"] = probeCall { client.getStatusBarDropEnable() }
            probes["getNotificationBarEnable"] = probeCall { client.getNotificationBarEnable() }
            probes["getAirplaneModeState"] = probeCall { client.getAirplaneModeState() }
            probes["getUsbDiskStatus"] = probeCall { client.getUsbDiskStatus() }
        }
        return OemHardwareDiagnostics(
            classPresent = present,
            classLoaderName = loader,
            methodProbes = probes,
            declaredMethods = methods,
            lastControlOutcome = lastControlOutcome,
            lastBroadcast = lastBroadcast,
            lastKeyEvent = lastKeyEvent
        )
    }

    private inline fun probeCall(block: () -> Any?): String {
        return runCatching { block() }.fold(
            onSuccess = { value -> "OK: ${value ?: "<null>"}" },
            onFailure = { error -> formatException(error) }
        )
    }

    private fun recordControlSuccess(operation: String) {
        lastControlOutcome = "$operation -> OK"
        lastControlError = null
    }

    private fun recordControlFailure(actionDescription: String, operation: String, error: Throwable) {
        val summary = formatException(error)
        lastControlOutcome = "$operation -> $summary"
        lastControlError = summary
        logWarn("Failed to $actionDescription ($summary)", error)
    }

    private fun formatException(error: Throwable): String {
        val msg = error.message?.takeIf { it.isNotBlank() }
        return if (msg != null) {
            "ERR: ${error.javaClass.simpleName}: $msg"
        } else {
            "ERR: ${error.javaClass.simpleName}"
        }
    }

    companion object {
        private const val TAG = "DeviceHardwareManager"

        @Volatile
        private var instance: DeviceHardwareManager? = null

        fun getInstance(context: Context): DeviceHardwareManager {
            return instance ?: synchronized(this) {
                instance ?: DeviceHardwareManager(client = SystemMcs8PolicyClient).also { created ->
                    instance = created
                }
            }
        }
    }
}
