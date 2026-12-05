package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.*

class CurtainRollingLumaTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun originalPreviewDetectsRollingBlackWhiteBandsWithoutLocatedCurtain() {
        val probe = CurtainLumaProbe()
        var confirmed = 0
        for (i in 0 until 30) {
            val w = 512; val h = 384
            val pixels = IntArray(w * h) { p ->
                val x = p % w; val y = p / w
                val glyph = x > w * .62 && ((x / 12 * 17 + y / 13 * 13) % 11 < 4)
                val value = ((if (glyph) 70.0 else 185.0) +
                    4 * cos(6 * PI * y / h + i * .35)).roundToInt()
                (255 shl 24) or (value shl 16) or (value shl 8) or value
            }
            val source = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            try {
                // Region and consent changes must not reset original-preview rolling evidence.
                val result = probe.inspect(source, i * 50_000_000L, 91, i.toLong(),
                    if (i % 2 == 0) null else CurtainRegion.Default, i % 2 == 0)
                val rolling = result.rollingLuma
                assertEquals(91L, rolling.streamId)
                if (rolling.isSuspected) {
                    confirmed++
                    assertEquals("疑似滚动明暗横纹", result.banding.curtainStatus(rolling))
                }
                val after = IntArray(pixels.size); source.getPixels(after, 0, w, 0, 0, w, h)
                assertArrayEquals(pixels, after)
            } finally { source.recycle() }
        }
        assertTrue(confirmed > 0)
    }

    @Test fun privateRollingVideoReplayRecordsOriginalPreviewVerdicts() {
        val path = InstrumentationRegistry.getArguments().getString("rollingReplayDirectory")
        assumeTrue("No private rolling-video replay requested", path != null)
        val input = File(requireNotNull(path)).canonicalFile
        val lines = File(input, "frames.tsv").readLines()
        require(lines.first() == "index\ttimestampNs\tfile")
        val probe = CurtainLumaProbe()
        val output = File(context.getExternalFilesDir(null), "rolling-luma-replay-${System.currentTimeMillis()}.csv")
        var confirmed = 0; var count = 0; var first: Long? = null
        output.bufferedWriter().use { report ->
            report.appendLine("index,timestampNs,rollingStatus,isSuspected,observedAtNs,cycles,strips,textureCorrelation,phaseTravel,moireStatus,elapsedMs")
            for (line in lines.drop(1).filter { it.isNotBlank() }) {
                val fields = line.split('\t'); require(fields.size == 3)
                val file = File(input, fields[2]).canonicalFile
                require(file.toPath().startsWith(input.toPath()))
                val source = requireNotNull(BitmapFactory.decodeFile(file.path))
                try {
                    val timestamp = fields[1].toLong()
                    val start = System.nanoTime()
                    val result = probe.inspect(source, timestamp, 101, 1, null, false)
                    val ms = (System.nanoTime() - start) / 1e6
                    val r = result.rollingLuma
                    assertNull(result.banding)
                    if (r.isSuspected) { confirmed++; if (first == null) first = timestamp }
                    report.appendLine(listOf(fields[0], timestamp, r.status, r.isSuspected, r.timestampNs,
                        r.cyclesPerRegion, r.supportingStrips, r.textureCorrelation, r.phaseTravelCycles,
                        result.moire.status, ms).joinToString(","))
                    count++
                } finally { source.recycle() }
            }
        }
        assertEquals(lines.size - 1, count)
        assertTrue("The positive video never reached a rolling verdict", confirmed > 0)
        android.util.Log.i("RollingLumaReplay", "frames=$count, confirmed=$confirmed, firstNs=$first, report=$output")
    }
}
