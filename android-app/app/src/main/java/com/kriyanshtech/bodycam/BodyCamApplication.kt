package com.kriyanshtech.bodycam

import android.app.Application
import android.util.Log
import androidx.core.content.ContextCompat
import com.kriyanshtech.bodycam.hardware.DeviceButtonReceiver
import com.kriyanshtech.bodycam.hardware.HardwareButtonEvent
import com.kriyanshtech.bodycam.hardware.HardwareEventBus

class BodyCamApplication : Application() {

    private val hardwareButtonReceiver = DeviceButtonReceiver(object : DeviceButtonReceiver.Listener {
        override fun onVideoKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.VideoKey(isLongPress))
        }

        override fun onAudioKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.AudioKey(isLongPress))
        }

        override fun onSosKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.SosKey(isLongPress))
        }

        override fun onFnKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.FnKey(isLongPress))
        }

        override fun onMarkKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.MarkKey(isLongPress))
        }

        override fun onPicKeyPressed(isLongPress: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.PicKey(isLongPress))
        }

        override fun onPttKeyChanged(isDown: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.PttKey(isDown))
        }

        override fun onBatteryPlugChanged(inserted: Boolean) {
            HardwareEventBus.emit(HardwareButtonEvent.BatteryPlugChanged(inserted))
        }

        override fun onShutdownRequested() {
            HardwareEventBus.emit(HardwareButtonEvent.Shutdown)
        }
    })

    override fun onCreate() {
        super.onCreate()
        runCatching {
            ContextCompat.registerReceiver(
                this,
                hardwareButtonReceiver,
                DeviceButtonReceiver.createIntentFilter(),
                ContextCompat.RECEIVER_EXPORTED
            )
            Log.i(TAG, "Registered process-wide OEM DeviceButtonReceiver (${DeviceButtonReceiver.ALL_ACTIONS.size} actions)")
        }.onFailure { error ->
            Log.e(TAG, "Failed to register process-wide DeviceButtonReceiver (${error.javaClass.simpleName}): ${error.message}", error)
        }
    }

    companion object {
        private const val TAG = "BodyCamApplication"
    }
}
