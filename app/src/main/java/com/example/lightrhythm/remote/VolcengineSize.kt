package com.example.lightrhythm.remote

/**
 * Fits a photo's dimensions into the range Ark's image API accepts.
 *
 * Limits differ per model tier (verified against the official docs on 2026-12-06):
 * Seedream 5.5 allows up to 8,294,400 pixels, 5.0 Pro 16,777,216, 5.0 Flash about 4.6 M.
 * The minimum is 921,600 and the aspect ratio must stay within 1:16..16:1. Preserving the
 * aspect ratio matters here — a different one would stretch the repair preview.
 */
internal object VolcengineSize {

    const val MIN_PIXELS = 921_600L
    const val PRO_MAX_PIXELS = 16_777_216L
    const val V55_MAX_PIXELS = 8_294_400L
    const val FLASH_MAX_PIXELS = 4_624_220L
    private const val MAX_ASPECT = 16.0

    fun maxPixelsFor(model: String): Long = when {
        model.contains("5-5") -> V55_MAX_PIXELS
        model.contains("flash", ignoreCase = true) -> FLASH_MAX_PIXELS
        else -> PRO_MAX_PIXELS
    }

    fun fit(width: Int, height: Int, maxPixels: Long = PRO_MAX_PIXELS): String {
        require(width > 0 && height > 0) { "Invalid image size $width x $height" }
        var w = width.toDouble()
        var h = height.toDouble()

        if (w > h * MAX_ASPECT) w = h * MAX_ASPECT
        if (h > w * MAX_ASPECT) h = w * MAX_ASPECT

        val pixels = w * h
        val scale = when {
            pixels < MIN_PIXELS -> kotlin.math.sqrt(MIN_PIXELS / pixels)
            pixels > maxPixels -> kotlin.math.sqrt(maxPixels / pixels)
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
        while (outW.toLong() * outH > maxPixels) {
            outW -= 2
            outH -= 2
        }
        return "${outW}x$outH"
    }
}
