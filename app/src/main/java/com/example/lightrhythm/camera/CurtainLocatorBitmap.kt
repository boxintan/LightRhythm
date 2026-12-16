package com.example.lightrhythm.camera

import android.graphics.Bitmap
import kotlin.math.roundToInt

internal fun CurtainLocator.locate(bitmap: Bitmap): CurtainRegion? {
    val scale = 96f / maxOf(bitmap.width, bitmap.height)
    val width = (bitmap.width * scale).roundToInt()
    val height = (bitmap.height * scale).roundToInt()
    if (width < 24 || height < 24) return null
    val sample = Bitmap.createScaledBitmap(bitmap, width, height, true)
    val pixels = IntArray(width * height)
    try {
        sample.getPixels(pixels, 0, width, 0, 0, width, height)
    } finally {
        if (sample !== bitmap) sample.recycle()
    }
    for (index in pixels.indices) {
        val rgb = pixels[index]
        val red = (rgb shr 16) and 255
        val green = (rgb shr 8) and 255
        val blue = rgb and 255
        pixels[index] = (54 * red + 183 * green + 19 * blue) shr 8
    }
    return locate(width, height, pixels)
}
