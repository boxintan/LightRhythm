package com.example.lightrhythm.remote

import kotlin.math.roundToInt

/**
 * Fits a photo into Qwen-Image's output range while keeping its aspect ratio.
 *
 * The API accepts `宽*高` with sides between 384 and 2048. Without an explicit size the model
 * returns a 2048x2048 square, which would stretch a normal photo in the preview.
 */
internal object QwenSize {

    const val MIN_SIDE = 384
    const val MAX_SIDE = 2048

    fun fit(width: Int, height: Int): String {
        require(width > 0 && height > 0) { "Invalid image size $width x $height" }
        var w = width.toDouble()
        var h = height.toDouble()
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h)

        var scale = if (longSide > MAX_SIDE) MAX_SIDE / longSide else 1.0
        if (shortSide * scale < MIN_SIDE) scale = MIN_SIDE / shortSide
        if (longSide * scale > MAX_SIDE) scale = MAX_SIDE / longSide

        val outW = (w * scale).roundToInt().coerceAtLeast(MIN_SIDE)
        val outH = (h * scale).roundToInt().coerceAtLeast(MIN_SIDE)
        return "${outW}*$outH"
    }
}
