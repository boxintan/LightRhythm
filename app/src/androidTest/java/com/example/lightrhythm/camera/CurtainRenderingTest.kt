package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class CurtainRenderingTest {
    @Test fun stillKeepsEveryPixelOutsideTheCurtain() {
        val width = 96
        val height = 72
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(178, 185, 209))
        }
        val gains = FloatArray(height * 3) { if (it % 3 == 2) .80f else 1f }
        val region = CurtainRegion.Default.moveCorner(1, CurtainPoint(.83f, .24f))
        val result = repairCurtainPhoto(source, region, CurtainCorrection(7, gains, .7f))
        try {
            for (row in 0 until height) for (column in 0 until width) {
                if (!region.contains((column + .5f) / width, (row + .5f) / height)) {
                    assertEquals(source.getPixel(column, row), result.getPixel(column, row))
                }
            }
            assertNotEquals(source.getPixel(width / 2, height / 2), result.getPixel(width / 2, height / 2))
            assertEquals(Color.rgb(178, 185, 209), source.getPixel(width / 2, height / 2))
        } finally {
            result.recycle()
            source.recycle()
        }
    }

    @Test fun rendererRejectsWrongFrameExpiredDataAndEditsOfTheCurtain() {
        val bitmap = Bitmap.createBitmap(10, 8, Bitmap.Config.ARGB_8888)
        try {
            val source = CameraFrame(9, 1, 400_000_000, 500_000_000,
                bitmap, FrameGeometry(10, 8, 90))
            val correction = CurtainCorrection(9, FloatArray(8 * 3) { 1f }, .5f)
            val frame = CurtainDisplayFrame(source, 3, CurtainRegion.Default, correction)
            assertSame(correction, frame.usableCorrection(3, 550_000_000))
            assertNull(frame.usableCorrection(3, 660_000_000))
            assertNull(frame.usableCorrection(4, 550_000_000))
            assertNull(frame.copy(correction = correction.copy(frameId = 8)).usableCorrection(3, 550_000_000))
        } finally {
            bitmap.recycle()
        }
    }
}
