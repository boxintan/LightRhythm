package com.example.lightrhythm.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.lightrhythm.restoration.PreviewRestoration
import com.example.lightrhythm.restoration.RestorationMode
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CurtainRenderingTest {
    @Test fun captureOpensBeforeRefiningAndRefinedFileKeepsCaptureSize() = runBlocking(Dispatchers.Main) {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val width = 1920
        val height = 1440
        val pixels = IntArray(width * height) { index ->
            val x = index % width / 6
            val y = index / width / 6
            val background = 100 + x / 8 + y / 15 + if (x % 37 in 4..10) 20 else 0
            val gray = (background * (1 + .19 * sin(2 * PI * y / 22.0 + 1.1))).roundToInt()
            Color.rgb(gray, gray, gray)
        }
        val image = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val model = CurtainCaptureModel(application)
        val file = requireNotNull(model.beginCapture())
        try {
            file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            val originalBytes = file.readBytes()
            model.showCapture(file, selectedRegion = null, rotation = 0)
            withTimeout(5_000) { while (model.takingPhoto) delay(20) }
            val first = requireNotNull(model.review)
            assertNull(first.repaired)
            assertTrue(model.showOriginal)
            assertFalse(first.refinedFile.exists())

            model.refine()
            withTimeout(15_000) { while (model.refining) delay(20) }
            val review = requireNotNull(model.review)
            val repaired = requireNotNull(review.repaired)
            try {
                assertTrue(model.message.orEmpty().contains("明暗频闪"))
                assertFalse(model.showOriginal)
                assertFalse(requireNotNull(review.original).sameAs(repaired))
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(review.refinedFile.absolutePath, bounds)
                assertEquals(width, bounds.outWidth)
                assertEquals(height, bounds.outHeight)
                assertArrayEquals(originalBytes, file.readBytes())
            } finally {
                repaired.recycle()
                review.original?.recycle()
            }
            model.resumeCamera()
            assertNull(model.review)
            assertFalse(file.exists())
            assertFalse(review.refinedFile.exists())
        } finally {
            image.recycle()
            file.delete()
            model.resumeCamera()
        }
        Unit
    }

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

    @Test fun restoredPixelsBelongToOneFrameAndOneSelection() {
        val original = Bitmap.createBitmap(10, 8, Bitmap.Config.ARGB_8888)
        val restored = PreviewRestoration(2, 2, FloatArray(16), FloatArray(16), 90f, false,
            listOf(RestorationMode.COLOR_BANDS), true)
        try {
            val source = CameraFrame(9, 1, 400_000_000, 500_000_000, original, FrameGeometry(10, 8, 90))
            val frame = CurtainDisplayFrame(source, 3, CurtainRegion.Default, correction = null,
                restored = RestoredPreview(9, restored))
            assertSame(restored, frame.usableRestoration(3, 550_000_000))
            assertNull(frame.usableRestoration(3, 660_000_000))
            assertNull(frame.usableRestoration(4, 550_000_000))
            assertNull(frame.copy(frame = source.copy(id = 10)).usableRestoration(3, 550_000_000))
        } finally {
            original.recycle()
        }
    }
}
