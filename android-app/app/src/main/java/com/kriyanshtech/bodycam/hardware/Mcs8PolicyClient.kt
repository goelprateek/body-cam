package com.kriyanshtech.bodycam.hardware

import mcs8.mdm.PolicyManager
import java.lang.reflect.InvocationTargetException

interface Mcs8PolicyClient {
    fun isClassPresent(): Boolean
    fun classLoaderName(): String?
    fun listDeclaredMethodSignatures(): List<String>

    fun getDeviceSn(): String?
    fun getDeviceImei(): String?
    fun getIrLedState(): Boolean
    fun irLedEnable(open: Boolean)
    fun irCutEnable(open: Boolean)
    fun getIrCutStatus(): Boolean
    fun laserLightEnabled(open: Boolean)
    fun strobeLightEnable(open: Boolean)
    fun openFlash(open: Boolean)
    fun pilotLampOpen(open: Boolean)
    fun redLightEnable(open: Boolean)
    fun greenLightEnable(open: Boolean)
    fun blueLightEnable(open: Boolean)
    fun getPhotosensitive(): Int
    fun getExternalSDCard(): String?
    fun getStatusBarDropEnable(): Boolean
    fun setStatusBarDropEnable(enable: Boolean)
    fun getNotificationBarEnable(): Boolean
    fun setNotificationBarEnable(enable: Boolean)
    fun getAirplaneModeState(): Boolean
    fun openAirplaneMode(open: Boolean)
    fun getUsbDiskStatus(): Boolean
    fun openUsbDisk(open: Boolean)
    fun rebootDevice(): Boolean
    fun shutdownDevice(): Boolean
}

/**
 * Isolates direct static references to compileOnly `mcs8.mdm.PolicyManager`
 * so ART does not fail verification of outer classes on non-MCS8 devices.
 */
internal object Mcs8PolicyDirectBridge {
    fun getDeviceSn(): String? = PolicyManager.getDeviceSn()
    fun getDeviceImei(): String? = PolicyManager.getDeviceImei()
    fun getIrLedState(): Boolean = PolicyManager.getIrLedState()
    fun irLedEnable(open: Boolean) = PolicyManager.irLedEnable(open)
    fun irCutEnable(open: Boolean) = PolicyManager.irCutEnable(open)
    fun getIrCutStatus(): Boolean = PolicyManager.getIrCutStatus()
    fun laserLightEnabled(open: Boolean) = PolicyManager.laserLightEnabled(open)
    fun strobeLightEnable(open: Boolean) = PolicyManager.strobeLightEnable(open)
    fun openFlash(open: Boolean) = PolicyManager.openFlash(open)
    fun pilotLampOpen(open: Boolean) = PolicyManager.pilotLampOpen(open)
    fun redLightEnable(open: Boolean) = PolicyManager.redLightEnable(open)
    fun greenLightEnable(open: Boolean) = PolicyManager.greenLightEnable(open)
    fun blueLightEnable(open: Boolean) = PolicyManager.blueLightEnable(open)
    fun getPhotosensitive(): Int = PolicyManager.getPhotosensitive()
    fun getExternalSDCard(): String? = PolicyManager.getExternalSDCard()
    fun getStatusBarDropEnable(): Boolean = PolicyManager.getStatusBarDropEnable()
    fun setStatusBarDropEnable(enable: Boolean) = PolicyManager.setStatusBarDropEnable(enable)
    fun getNotificationBarEnable(): Boolean = PolicyManager.getNotificationBarEnable()
    fun setNotificationBarEnable(enable: Boolean) = PolicyManager.setNotificationBarEnable(enable)
    fun getAirplaneModeState(): Boolean = PolicyManager.getAirplaneModeState()
    fun openAirplaneMode(open: Boolean) = PolicyManager.openAirplaneMode(open)
    fun getUsbDiskStatus(): Boolean = PolicyManager.getUsbDiskStatus()
    fun openUsbDisk(open: Boolean) = PolicyManager.openUsbDisk(open)
    fun rebootDevice(): Boolean = PolicyManager.rebootDevice()
    fun shutdownDevice(): Boolean = PolicyManager.shutdownDevice()
}

object SystemMcs8PolicyClient : Mcs8PolicyClient {

    private const val POLICY_MANAGER_CLASS = "mcs8.mdm.PolicyManager"

    private fun resolvePolicyClass(): Class<*> = Class.forName(POLICY_MANAGER_CLASS)

    override fun isClassPresent(): Boolean = runCatching { resolvePolicyClass() }.isSuccess

    override fun classLoaderName(): String? {
        return runCatching {
            val clazz = resolvePolicyClass()
            clazz.classLoader?.javaClass?.simpleName ?: "BootClassLoader"
        }.getOrNull()
    }

    override fun listDeclaredMethodSignatures(): List<String> {
        return runCatching {
            resolvePolicyClass().declaredMethods
                .filterNot { it.isSynthetic }
                .map { method ->
                    val params = method.parameterTypes.joinToString(", ") { it.simpleName }
                    "${method.returnType.simpleName} ${method.name}($params)"
                }
                .sorted()
        }.getOrElse { emptyList() }
    }

    private inline fun <T> invokeWithFallback(
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>,
        directCall: () -> T,
        crossinline convert: (Any?) -> T
    ): T {
        return try {
            directCall()
        } catch (_: IncompatibleClassChangeError) {
            invokeReflectively(methodName, paramTypes, args, convert)
        }
    }

    private inline fun invokeVoidWithFallback(
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>,
        directCall: () -> Unit
    ) {
        try {
            directCall()
        } catch (_: IncompatibleClassChangeError) {
            invokeReflectively(methodName, paramTypes, args) { Unit }
        }
    }

    private inline fun <T> invokeReflectively(
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>,
        convert: (Any?) -> T
    ): T {
        try {
            val clazz = resolvePolicyClass()
            val method = try {
                clazz.getMethod(methodName, *paramTypes)
            } catch (_: NoSuchMethodException) {
                clazz.getDeclaredMethod(methodName, *paramTypes).apply {
                    isAccessible = true
                }
            }
            return convert(method.invoke(null, *args))
        } catch (ite: InvocationTargetException) {
            throw (ite.targetException ?: ite)
        }
    }

    override fun getDeviceSn(): String? = invokeWithFallback(
        methodName = "getDeviceSn",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getDeviceSn() },
        convert = { it as? String }
    )

    override fun getDeviceImei(): String? = invokeWithFallback(
        methodName = "getDeviceImei",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getDeviceImei() },
        convert = { it as? String }
    )

    override fun getIrLedState(): Boolean = invokeWithFallback(
        methodName = "getIrLedState",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getIrLedState() },
        convert = { it as? Boolean ?: false }
    )

    override fun irLedEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "irLedEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.irLedEnable(open) }
    )

    override fun irCutEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "irCutEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.irCutEnable(open) }
    )

    override fun getIrCutStatus(): Boolean = invokeWithFallback(
        methodName = "getIrCutStatus",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getIrCutStatus() },
        convert = { it as? Boolean ?: false }
    )

    override fun laserLightEnabled(open: Boolean) = invokeVoidWithFallback(
        methodName = "laserLightEnabled",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.laserLightEnabled(open) }
    )

    override fun strobeLightEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "strobeLightEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.strobeLightEnable(open) }
    )

    override fun openFlash(open: Boolean) = invokeVoidWithFallback(
        methodName = "openFlash",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.openFlash(open) }
    )

    override fun pilotLampOpen(open: Boolean) = invokeVoidWithFallback(
        methodName = "pilotLampOpen",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.pilotLampOpen(open) }
    )

    override fun redLightEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "redLightEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.redLightEnable(open) }
    )

    override fun greenLightEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "greenLightEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.greenLightEnable(open) }
    )

    override fun blueLightEnable(open: Boolean) = invokeVoidWithFallback(
        methodName = "blueLightEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.blueLightEnable(open) }
    )

    override fun getPhotosensitive(): Int = invokeWithFallback(
        methodName = "getPhotosensitive",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getPhotosensitive() },
        convert = { (it as? Number)?.toInt() ?: 0 }
    )

    override fun getExternalSDCard(): String? = invokeWithFallback(
        methodName = "getExternalSDCard",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getExternalSDCard() },
        convert = { it as? String }
    )

    override fun getStatusBarDropEnable(): Boolean = invokeWithFallback(
        methodName = "getStatusBarDropEnable",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getStatusBarDropEnable() },
        convert = { it as? Boolean ?: true }
    )

    override fun setStatusBarDropEnable(enable: Boolean) = invokeVoidWithFallback(
        methodName = "setStatusBarDropEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(enable),
        directCall = { Mcs8PolicyDirectBridge.setStatusBarDropEnable(enable) }
    )

    override fun getNotificationBarEnable(): Boolean = invokeWithFallback(
        methodName = "getNotificationBarEnable",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getNotificationBarEnable() },
        convert = { it as? Boolean ?: true }
    )

    override fun setNotificationBarEnable(enable: Boolean) = invokeVoidWithFallback(
        methodName = "setNotificationBarEnable",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(enable),
        directCall = { Mcs8PolicyDirectBridge.setNotificationBarEnable(enable) }
    )

    override fun getAirplaneModeState(): Boolean = invokeWithFallback(
        methodName = "getAirplaneModeState",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getAirplaneModeState() },
        convert = { it as? Boolean ?: false }
    )

    override fun openAirplaneMode(open: Boolean) = invokeVoidWithFallback(
        methodName = "openAirplaneMode",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.openAirplaneMode(open) }
    )

    override fun getUsbDiskStatus(): Boolean = invokeWithFallback(
        methodName = "getUsbDiskStatus",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.getUsbDiskStatus() },
        convert = { it as? Boolean ?: false }
    )

    override fun openUsbDisk(open: Boolean) = invokeVoidWithFallback(
        methodName = "openUsbDisk",
        paramTypes = arrayOf(Boolean::class.javaPrimitiveType!!),
        args = arrayOf(open),
        directCall = { Mcs8PolicyDirectBridge.openUsbDisk(open) }
    )

    override fun rebootDevice(): Boolean = invokeWithFallback(
        methodName = "rebootDevice",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.rebootDevice() },
        convert = { it as? Boolean ?: false }
    )

    override fun shutdownDevice(): Boolean = invokeWithFallback(
        methodName = "shutdownDevice",
        paramTypes = emptyArray(),
        args = emptyArray(),
        directCall = { Mcs8PolicyDirectBridge.shutdownDevice() },
        convert = { it as? Boolean ?: false }
    )
}
