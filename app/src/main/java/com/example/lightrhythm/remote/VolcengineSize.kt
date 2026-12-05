package com.example.lightrhythm.remote

/**
 * Fits a photo's dimensions into the range Ark's image API accepts.
 *
 * Measured against the real endpoint on 2026-12-05: explicit `WxH` is accepted, total pixels
 * must stay within [921_600, 16_777_216] and the aspect ratio within 1:16..16:1. Preserving the
 * aspect ratio matters here — a different one would stretch the repair preview.
 */
internal object VolcengineSize {

    const val MIN_PIXELS = 921_600L
    const val MAX_PIXELS = 16_777_216L
    private const val MAX_ASPECT = 16.0

    fun fit(width: Int, height: Int): String {
        require(width > 0 && height > 0) { "Invalid image size $width x $height" }
        var w = width.toDouble()
        var h = height.toDouble()

        if (w > h * MAX_ASPECT) w = h * MAX_ASPECT
        if (h > w * MAX_ASPECT) h = w * MAX_ASPECT

        val pixels = w * h
        val scale = when {
            pixels < MIN_PIXELS -> kotlin.math.sqrt(MIN_PIXELS / pixels)
            pixels > MAX_PIXELS -> kotlin.math.sqrt(MAX_PIXELS / pixels)
            else -> 1.0
        }
        w *= scale
        h *= scale

        // Even sides are friendlier to JPEG encoders; rounding down keeps us under the cap.
        var outW = (w / 2).toInt() * 2
        var outH = (h / 2).toInt() * 2
        while (outW.toLong() * outH < MIN_PIXELS) {
            outW += 2
            outH += 2
        }
        while (outW.toLong() * outH > MAX_PIXELS) {
            outW -= 2
            outH -= 2
        }
        return "${outW}x$outH"
    }
}
