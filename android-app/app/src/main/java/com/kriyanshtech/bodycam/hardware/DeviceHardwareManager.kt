package com.kriyanshtech.bodycam.hardware

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import mcs8.mdm.PolicyManager

/**
 * Service to manage body-worn camera hardware controls (Laser, IR Night Vision,
 * Warning Strobe, Torch, and Device Telemetry) via the MCS8 PolicyManager.
 *
 * All hardware calls are guarded against platform mismatches (e.g., standard phones or emulators).
 */
class DeviceHardwareManager(private val context: Context) {

    private val tag = "DeviceHardwareManager"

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

    /**
     * Check if OEM PolicyManager hardware interfaces are active on this device.
     */
    fun isHardwareAvailable(): Boolean {
        return runCatching {
            PolicyManager.getDeviceSn() != null
        }.isSuccess
    }

    /**
     * Toggles laser pointer targeting light.
     */
    fun toggleLaser(): Boolean {
        val nextState = !_laserActive.value
        return runCatching {
            PolicyManager.laserLightEnabled(nextState)
            _laserActive.value = nextState
            Log.d(tag, "Laser state toggled to: $nextState")
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to toggle laser (may not be running on MCS8 bodycam): ${error.message}")
            // Still toggle UI state for emulation/testing if needed
            _laserActive.value = nextState
            false
        }
    }

    /**
     * Toggles infrared night vision (IR LEDs + Motorized IR-Cut filter).
     */
    fun toggleNightVision(): Boolean {
        val nextState = !_nightVisionActive.value
        return runCatching {
            PolicyManager.irLedEnable(nextState)
            PolicyManager.irCutEnable(nextState)
            _nightVisionActive.value = nextState
            Log.d(tag, "Night Vision state toggled to: $nextState")
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to toggle night vision: ${error.message}")
            _nightVisionActive.value = nextState
            false
        }
    }

    /**
     * Toggles emergency warning strobe light (Red/Blue flasher).
     */
    fun toggleStrobe(): Boolean {
        val nextState = !_strobeActive.value
        return runCatching {
            PolicyManager.strobeLightEnable(nextState)
            _strobeActive.value = nextState
            Log.d(tag, "Strobe state toggled to: $nextState")
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to toggle strobe: ${error.message}")
            _strobeActive.value = nextState
            false
        }
    }

    /**
     * Toggles camera flash / LED torch illumination.
     */
    fun toggleTorch(): Boolean {
        val nextState = !_torchActive.value
        return runCatching {
            PolicyManager.openFlash(nextState)
            _torchActive.value = nextState
            Log.d(tag, "Torch state toggled to: $nextState")
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to toggle torch: ${error.message}")
            _torchActive.value = nextState
            false
        }
    }

    /**
     * Sets pilot status lamp (recording indicator LED on bodycam).
     */
    fun setPilotLamp(enabled: Boolean): Boolean {
        return runCatching {
            PolicyManager.pilotLampOpen(enabled)
            _pilotLampActive.value = enabled
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to set pilot lamp: ${error.message}")
            _pilotLampActive.value = enabled
            false
        }
    }

    /**
     * Reads device serial number reported by the MCS8 hardware platform.
     */
    fun getDeviceSerialNumber(): String? {
        return runCatching {
            PolicyManager.getDeviceSn()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads device IMEI.
     */
    fun getDeviceImei(): String? {
        return runCatching {
            PolicyManager.getDeviceImei()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads external SD Card mount path.
     */
    fun getExternalSdCardPath(): String? {
        return runCatching {
            PolicyManager.getExternalSDCard()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reads photosensitive ambient light sensor level.
     */
    fun getPhotosensitiveLevel(): Int? {
        return runCatching {
            PolicyManager.getPhotosensitive()
        }.getOrNull()
    }

    /**
     * Controls status bar pull-down lockdown (kiosk mode).
     * @param enabled true to lock down (disable drop), false to allow normal drop
     */
    fun setKioskMode(enabled: Boolean): Boolean {
        return runCatching {
            PolicyManager.setStatusBarDropEnable(!enabled)
            true
        }.getOrElse { error ->
            Log.w(tag, "Failed to update kiosk status bar lock: ${error.message}")
            false
        }
    }

    /**
     * Resets/turns off all hardware illumination (safe cleanup on session end or activity destroy).
     */
    fun turnOffAllPeripherals() {
        runCatching {
            if (_laserActive.value) PolicyManager.laserLightEnabled(false)
            if (_nightVisionActive.value) {
                PolicyManager.irLedEnable(false)
                PolicyManager.irCutEnable(false)
            }
            if (_strobeActive.value) PolicyManager.strobeLightEnable(false)
            if (_torchActive.value) PolicyManager.openFlash(false)
            if (_pilotLampActive.value) PolicyManager.pilotLampOpen(false)
        }
        _laserActive.value = false
        _nightVisionActive.value = false
        _strobeActive.value = false
        _torchActive.value = false
        _pilotLampActive.value = false
    }
}
