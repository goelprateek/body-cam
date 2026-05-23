package com.kriyanshtech.bodycam

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy

fun ImageProxy.toBitmapCompatible(): Bitmap {
    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]
    val argb = IntArray(width * height)

    for (row in 0 until height) {
        val yRowOffset = row * yPlane.rowStride
        val uvRow = row / 2
        val uRowOffset = uvRow * uPlane.rowStride
        val vRowOffset = uvRow * vPlane.rowStride

        for (col in 0 until width) {
            val y = yPlane.buffer.get(yRowOffset + col).toInt() and 0xFF
            val uvCol = col / 2
            val u = (uPlane.buffer.get(uRowOffset + uvCol * uPlane.pixelStride).toInt() and 0xFF) - 128
            val v = (vPlane.buffer.get(vRowOffset + uvCol * vPlane.pixelStride).toInt() and 0xFF) - 128

            val yAdjusted = (y - 16).coerceAtLeast(0)
            val r = ((298 * yAdjusted + 409 * v + 128) shr 8).clampToColor()
            val g = ((298 * yAdjusted - 100 * u - 208 * v + 128) shr 8).clampToColor()
            val b = ((298 * yAdjusted + 516 * u + 128) shr 8).clampToColor()

            argb[row * width + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    return Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
}

fun Bitmap.ensureArgb8888(): Bitmap {
    return if (config == Bitmap.Config.ARGB_8888 && !isRecycled) {
        copy(Bitmap.Config.ARGB_8888, false) ?: this
    } else {
        copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("Failed to normalize bitmap to ARGB_8888")
    }
}

private fun Int.clampToColor(): Int {
    return when {
        this < 0 -> 0
        this > 255 -> 255
        else -> this
    }
}
