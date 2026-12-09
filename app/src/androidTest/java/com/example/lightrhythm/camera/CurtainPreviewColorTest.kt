package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.test.platform.app.InstrumentationRegistry
import com.example.lightrhythm.model.RealtimeColorStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class CurtainPreviewColorTest {
    @Test
    fun previewReportsWideColorWithoutCurtainOrNeutralConfirmation() {
        val width = 480
        val height = 640
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            // Bright tilted screen over a dim background. Some dark "text" interrupts the color.
            val screen = x in 60..416 && y in (100 + x / 7)..(424 + x / 7)
            val text = screen && y % 31 in 0..2 && x in 126..327
            if (!screen || text) {
                0xff67635d.toInt()
            } else {
                val chroma = (19 * sin(4 * PI * x / width)).roundToInt()
                (255 shl 24) or ((193 - chroma) shl 16) or (193 shl 8) or (193 + chroma)
            }
        }
        val original = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val turned = Bitmap.createBitmap(original, 0, 0, width, height, Matrix().apply { setRotate(90f) }, false)
        try {
            val probe = CurtainLumaProbe()
            val first = probe.inspect(original, 1L, 1L, 1L, null, false, analyzeMoire = false)
            assertEquals(RealtimeColorStatus.SPATIAL_COLOR_PATTERN, first.previewColor?.status)
            assertEquals("疑似竖向宽幅彩色条带", first.previewColor.curtainColorStatus(0))
            assertFalse(requireNotNull(first.previewColor).isSuspected)
            assertNull(first.banding)

            val rotated = probe.inspect(turned, 2L, 2L, 1L, null, false, analyzeMoire = false)
            assertEquals("疑似横向宽幅彩色条带", rotated.previewColor.curtainColorStatus(0))
            assertEquals("疑似竖向宽幅彩色条带", rotated.previewColor.curtainColorStatus(270))

            val editing = probe.inspect(original, 3L, 1L, 1L, null, false, analyzeMoire = false,
                allowColorFallback = false)
            assertNull(editing.previewColor)
        } finally {
            turned.recycle()
            original.recycle()
        }
    }

    @Test
    fun visibleWideBandsInBothRecordingsReachTheCameraProbe() {
        val directory = InstrumentationRegistry.getArguments().getString("previewColorReplayDirectory")
        assumeTrue("No private cropped-preview fixtures supplied", directory != null)
        val probe = CurtainLumaProbe()
        val visible = listOf("1-0", "1-68", "1-136", "1-409", "1-749", "2-82", "2-165", "2-329", "2-659")
        val samples = (visible + listOf("1-204", "2-0")).withIndex()
        for ((index, name) in samples) {
            val source = requireNotNull(BitmapFactory.decodeFile(File(requireNotNull(directory), "$name.png").path))
            try {
                val result = probe.inspect(source, index * 100_000_000L, 1L, 1L, null, false,
                    analyzeMoire = false)
                assertNull(result.banding)
                if (name in visible) {
                    assertEquals(name, "疑似竖向宽幅彩色条带", result.previewColor.curtainColorStatus(0))
                } else {
                    assertTrue(name, result.previewColor?.bands.isNullOrEmpty())
                }
            } finally {
                source.recycle()
            }
        }
    }
}
