package com.example.lightrhythm.camera

import android.graphics.Bitmap
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

internal val LINEAR_SRGB = DoubleArray(256) {
    val encoded = it / 255.0
    if (encoded <= .04045) encoded / 12.92 else ((encoded + .055) / 1.055).pow(2.4)
}
internal val LOG_LINEAR_SRGB = DoubleArray(256) { ln(LINEAR_SRGB[it].coerceAtLeast(.0001)) }

internal fun CurtainCorrection.matches(id: Long, rows: Int): Boolean =
    frameId == id && rgbGains.size == rows * 3 && strength in 0f..1f &&
        rgbGains.all { it in .75f..1.25f }

/** CPU counterpart of the preview shader, applied to the independently captured still. */
internal fun repairCurtainPhoto(source: Bitmap, region: CurtainRegion, correction: CurtainCorrection): Bitmap {
    val width = source.width
    val height = source.height
    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    for (y in 0 until height) {
        val rowGain = y * 3
        for (x in 0 until width) {
            val amount = region.weight((x + .5f) / width, (y + .5f) / height) * correction.strength
            if (amount == 0f) continue
            val index = y * width + x
            val original = pixels[index]
            val r = LINEAR_SRGB[original ushr 16 and 255]
            val g = LINEAR_SRGB[original ushr 8 and 255]
            val b = LINEAR_SRGB[original and 255]
            val rr = r * correction.rgbGains[rowGain]
            val gg = g * correction.rgbGains[rowGain + 1]
            val bb = b * correction.rgbGains[rowGain + 2]
            val scale = luminance(r, g, b) / luminance(rr, gg, bb).coerceAtLeast(.000001)
            pixels[index] = (original and 0xff000000.toInt()) or
                (encode(r + (rr * scale - r) * amount) shl 16) or
                (encode(g + (gg * scale - g) * amount) shl 8) or
                encode(b + (bb * scale - b) * amount)
        }
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

private fun luminance(r: Double, g: Double, b: Double) = .2126 * r + .7152 * g + .0722 * b

private fun encode(value: Double): Int {
    val linear = value.coerceIn(0.0, 1.0)
    val encoded = if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1 / 2.4) - .055
    return (encoded * 255).roundToInt()
}
