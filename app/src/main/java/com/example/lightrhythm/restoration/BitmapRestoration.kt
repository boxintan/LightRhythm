package com.example.lightrhythm.restoration

import android.graphics.Bitmap
import com.example.lightrhythm.camera.CurtainRegion

internal data class RestoredBitmap(val bitmap: Bitmap, val modes: List<RestorationMode>) {
    val label: String get() = modes.joinToString("、") { it.title }
}

internal fun restoreBitmap(
    source: Bitmap,
    mode: RestorationMode = RestorationMode.AUTO,
    strength: Float = 1f,
    region: CurtainRegion? = null,
    allowLuma: Boolean = true,
    moireEvidence: Boolean = false,
    realtime: Boolean = false,
    sensorRows: Boolean = realtime,
    colorAcrossColumns: Boolean = realtime,
): RestoredBitmap? {
    val pixels = IntArray(source.width * source.height)
    source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
    val outcome = ArtifactRestoration.restore(
        pixels, source.width, source.height, mode, strength, region?.let { it::weight },
        allowLuma = allowLuma, moireEvidence = moireEvidence,
        analysisLimit = if (realtime) 256 else 384, lumaAcrossColumns = !sensorRows, parallelRows = realtime,
        colorAcrossColumns = colorAcrossColumns,
    ) ?: return null
    return RestoredBitmap(
        Bitmap.createBitmap(outcome.pixels, source.width, source.height, Bitmap.Config.ARGB_8888),
        outcome.modes,
    )
}
