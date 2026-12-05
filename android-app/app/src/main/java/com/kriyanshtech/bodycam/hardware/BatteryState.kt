package com.kriyanshtech.bodycam.hardware

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class BatteryAlertLevel {
    NORMAL,
    LOW,
    CRITICAL,
    REMOVED
}

data class BatteryStatus(
    val levelPercent: Int? = null,
    val isCharging: Boolean = false,
    val batteryRemoved: Boolean = false,
    val temperatureTenthsC: Int? = null
) {
    val alertLevel: BatteryAlertLevel
        get() = when {
            batteryRemoved -> BatteryAlertLevel.REMOVED
            !isCharging && levelPercent != null && levelPercent <= CRITICAL_BATTERY_THRESHOLD ->
                BatteryAlertLevel.CRITICAL
            !isCharging && levelPercent != null && levelPercent <= LOW_BATTERY_THRESHOLD ->
                BatteryAlertLevel.LOW
            else -> BatteryAlertLevel.NORMAL
        }

    val hudLabel: String
        get() = when {
            batteryRemoved -> "NO BAT"
            levelPercent == null -> "--%"
            else -> "${levelPercent}%"
        }

    val warningBannerText: String?
        get() = when (alertLevel) {
            BatteryAlertLevel.REMOVED ->
                "Main battery removed — running on backup power! Insert battery immediately."
            BatteryAlertLevel.CRITICAL ->
                "Critical battery (${levelPercent}%) — charge or swap battery immediately!"
            BatteryAlertLevel.LOW ->
                "Low battery (${levelPercent}%) — connect charger or prepare spare battery."
            BatteryAlertLevel.NORMAL -> null
        }

    val detailsSummary: String
        get() = when {
            batteryRemoved -> "Main Battery Removed (Backup Power)"
            levelPercent == null -> "Battery status unavailable"
            else -> buildString {
                append("${levelPercent}%")
                when {
                    isCharging -> append(" · Charging")
                    alertLevel == BatteryAlertLevel.CRITICAL -> append(" · Critical Battery")
                    alertLevel == BatteryAlertLevel.LOW -> append(" · Low Battery")
                    else -> append(" · Normal")
                }
                temperatureTenthsC?.takeIf { it > 0 }?.let { tenths ->
                    append(" · ${String.format(Locale.US, "%.1f", tenths / 10.0)}°C")
                }
            }
        }

    companion object {
        const val LOW_BATTERY_THRESHOLD = 20
        const val CRITICAL_BATTERY_THRESHOLD = 10
    }
}

object BatteryStateStore {
    private val _state = MutableStateFlow(BatteryStatus())
    val state: StateFlow<BatteryStatus> = _state.asStateFlow()

    @Volatile
    private var explicitBatteryRemoved: Boolean = false

    fun refreshFromContext(context: Context) {
        runCatching {
            val sticky = ContextCompat.registerReceiver(
                context,
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            updateFromBatteryChangedIntent(sticky)
        }
    }

    fun updateFromBatteryChangedIntent(intent: Intent?) {
        if (intent == null) {
            return
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
        val rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val tempTenthsC = if (rawTemp != Int.MIN_VALUE) rawTemp else null

        applyBatteryChangedValues(
            level = level,
            scale = scale,
            status = status,
            plugged = plugged,
            present = present,
            temperatureTenthsC = tempTenthsC
        )
    }

    internal fun applyBatteryChangedValues(
        level: Int,
        scale: Int,
        status: Int,
        plugged: Int,
        present: Boolean,
        temperatureTenthsC: Int? = null
    ) {
        val parsed = parseBatteryIntentValues(
            level = level,
            scale = scale,
            status = status,
            plugged = plugged,
            temperatureTenthsC = temperatureTenthsC
        )
        val current = _state.value
        val nextRemoved = explicitBatteryRemoved || !present

        _state.value = parsed.copy(
            levelPercent = parsed.levelPercent ?: current.levelPercent,
            batteryRemoved = nextRemoved,
            temperatureTenthsC = parsed.temperatureTenthsC ?: current.temperatureTenthsC
        )
    }

    fun onBatteryPlugBroadcast(inserted: Boolean) {
        explicitBatteryRemoved = !inserted
        val current = _state.value
        _state.value = current.copy(batteryRemoved = !inserted)
    }

    internal fun resetForTesting() {
        explicitBatteryRemoved = false
        _state.value = BatteryStatus()
    }

    fun parseBatteryIntentValues(
        level: Int,
        scale: Int,
        status: Int,
        plugged: Int,
        temperatureTenthsC: Int? = null
    ): BatteryStatus {
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            null
        }
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        return BatteryStatus(
            levelPercent = percent,
            isCharging = isCharging,
            batteryRemoved = false,
            temperatureTenthsC = temperatureTenthsC
        )
    }
}
