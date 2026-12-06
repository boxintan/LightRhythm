package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.example.lightrhythm.detection.RealtimeMoireStatus
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Original Bitmap -> bounded monitor; no repaired Bitmap or curtain required. */
class CurtainMoirePipelineTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun fixture(width: Int, height: Int, broad: Boolean = false): Bitmap {
        val pixels = IntArray(width * height) { i ->
            val x = i % width; val y = i / width
            val phase = if (broad) y.toDouble() / height else y / 15.0 + x * x / 18000.0
            val w = (18 * sin(2 * PI * phase)).roundToInt()
            (255 shl 24) or ((185 + w) shl 16) or (185 shl 8) or (185 - w)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    @Test fun detectsOriginalFineChromaWithoutCurtainAndSurvivesSelectionChanges() {
        val source = fixture(384, 384)
        val before = source.copy(Bitmap.Config.ARGB_8888, false)
        try {
            val probe = CurtainLumaProbe()
            var suspected = false
            repeat(12) { i ->
                // Changing the repair region/consent must not reset full-frame monitoring.
                val region = if (i % 2 == 0) null else CurtainRegion.Default
                val result = probe.inspect(source, i * 110_000_000L, 41, i.toLong(), region, i % 2 == 0)
                if (region == null) assertNull(result.banding)
                assertEquals(41L, result.moire.streamId)
                assertEquals(i * 110_000_000L, result.moire.timestampNs)
                assertNull(result.moire.resetReason.takeIf { i > 0 })
                suspected = suspected || result.moire.isSuspected
                assertEquals(result.moire.singleFrameResult?.testedTiles,result.moire.testedCells)
            }
            assertTrue("Fine original chroma never reached the monitor", suspected)
            assertTrue(source.sameAs(before))
            val restarted = probe.inspect(source, 1_400_000_000L, 42, 99, null, false).moire
            assertEquals(restarted.singleFrameResult?.testedTiles,restarted.testedCells)
            assertFalse(restarted.isSuspected)
        } finally { before.recycle(); source.recycle() }
    }

    @Test fun wideColorRemainsSeparateAndRecordsBitmapAdapterTiming() {
        val source = fixture(640, 480, broad = true)
        try {
            val probe = CurtainLumaProbe()
            val scans = mutableListOf<Double>(); val skipped = mutableListOf<Double>()
            var lastStatus = RealtimeMoireStatus.SCANNING
            repeat(150) { i ->
                val start = System.nanoTime()
                val result = probe.inspect(source, i * 33_333_333L, 51, 1, null, false).moire
                val elapsed = (System.nanoTime() - start) / 1e6
                assertFalse("Wide banding was confused with fine moire", result.isSuspected)
                lastStatus = result.status
                if (i >= 60) (if (result.didScan) scans else skipped).add(elapsed)
            }
            assertEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE, lastStatus)
            assertTrue(scans.isNotEmpty() && skipped.isNotEmpty())
            val sorted = scans.sorted()
            val summary = "Android emulator, raw 640x480 Bitmap adapter + moire + rolling-luma; " +
                "scanCalls=${scans.size}, scanMedianMs=${sorted[sorted.size / 2]}, " +
                "scanP95Ms=${sorted[(sorted.size * .95).toInt().coerceAtMost(sorted.lastIndex)]}, " +
                "skippedMedianMs=${skipped.sorted()[skipped.size / 2]}"
            File(context.getExternalFilesDir(null), "curtain-moire-timing.txt").writeText(summary)
            android.util.Log.i("CurtainMoireReplay", summary)
        } finally { source.recycle() }
    }

    @Test fun privateVideoMonitorsOriginalFramesEvenWithoutLocatedCurtain() {
        val inputPath = InstrumentationRegistry.getArguments().getString("curtainReplayDirectory")
        assumeTrue("Private video replay was not requested", inputPath != null)
        val directory = File(requireNotNull(inputPath)).canonicalFile
        val lines = File(directory, "frames.tsv").readLines()
        require(lines.first() == "index\ttimestampNs\tfile")
        val probe = CurtainLumaProbe()
        val counts = mutableMapOf<RealtimeMoireStatus, Int>()
        val output = File(context.getExternalFilesDir(null), "curtain-moire-replay-${System.currentTimeMillis()}.csv")
        output.bufferedWriter().use { report ->
            report.appendLine("index,timestampNs,status,testedCells,didScan,tiles,elapsedMs")
            for (line in lines.drop(1).filter { it.isNotBlank() }) {
                val fields = line.split('\t'); require(fields.size == 3)
                val timestamp = fields[1].toLong()
                val path = File(directory, fields[2]).canonicalFile
                require(path.toPath().startsWith(directory.toPath()))
                val source = requireNotNull(BitmapFactory.decodeFile(path.path))
                try {
                    val start = System.nanoTime()
                    val result = probe.inspect(source, timestamp, 61, 0, null, false)
                    val elapsed = (System.nanoTime() - start) / 1e6
                    assertNull(result.banding)
                    assertEquals(timestamp, result.moire.timestampNs)
                    val m = result.moire
                    counts[m.status] = (counts[m.status] ?: 0) + 1
                    report.appendLine("${fields[0]},$timestamp,${m.status},${m.testedCells},${m.didScan},${m.observations.size},$elapsed")
                } finally { source.recycle() }
            }
        }
        assertEquals(lines.size - 1, counts.values.sum())
        // This is a colored-banding clip, not labelled positive/negative moire video.
        android.util.Log.i("CurtainMoireReplay", "$counts; report=$output")
    }
}
