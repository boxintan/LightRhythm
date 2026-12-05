package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.example.lightrhythm.savePhotoPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Uses real Android Bitmap/PNG/MediaStore. Private replay data is supplied by runner args. */
class CurtainColorPipelineTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun knownMovingColorSequenceDetectsRepairsRendersAndSavesWithoutChangingInput() = runBlocking {
        val width = 320; val height = 280
        val probe = CurtainLumaProbe()
        val engine = ProjectionBandingEngine()
        val region = CurtainRegion.Default
        var verified = false
        for (i in 0 until 10) {
            val pixels = IntArray(width * height) { p ->
                val wave = 26 * sin(2 * PI * (p / width) / 45 + i * .7)
                val g = (194 - .114 / .587 * wave).roundToInt()
                val b = (194 + wave).roundToInt()
                (255 shl 24) or (194 shl 16) or (g shl 8) or b
            }
            val source = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            try {
                val timestamp = i * 33_333_333L
                val detected = probe.inspect(source, timestamp, 1, 17, region, true).banding
                val input = CurtainFrameInput(i.toLong(), timestamp, FrameGeometry(width, height, 0), region) { y, out ->
                    source.getPixels(out, 0, width, 0, y, width, 1)
                }
                val correction = engine.analyze(input).correction ?: continue
                assertTrue(detected.curtainColorConfirmed(17, timestamp))
                assertFalse(detected.curtainColorConfirmed(18, timestamp))
                assertFalse(detected.curtainColorConfirmed(17, timestamp - 1))
                assertTrue(correction.matches(input.id, height))
                val fixed = repairCurtainPhoto(source, region, correction)
                try {
                    val changed = changedPixels(source, fixed, region)
                    assertTrue(changed > 0)
                    val unchanged = IntArray(pixels.size)
                    source.getPixels(unchanged, 0, width, 0, 0, width, height)
                    assertArrayEquals(pixels, unchanged)
                    val uri = savePhotoPreview(context, fixed)
                    try {
                        val saved = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }
                        assertNotNull(saved)
                        saved!!.let {
                            try {
                                assertEquals(width, it.width); assertEquals(height, it.height)
                                assertTrue(it.sameAs(fixed))
                            } finally { it.recycle() }
                        }
                    } finally { context.contentResolver.delete(uri, null, null) }
                    verified = true
                } finally { fixed.recycle() }
                if (verified) break
            } finally { source.recycle() }
        }
        assertTrue("The complete synthetic pipeline never produced and saved a correction", verified)
    }

    @Test fun privateVideoReplayRecordsAutomaticAndManualDetectionRepairAndRendering() {
        val arguments = InstrumentationRegistry.getArguments()
        val inputPath = arguments.getString("curtainReplayDirectory")
        assumeTrue("Private video replay was not requested", inputPath != null)
        val input = File(requireNotNull(inputPath)).canonicalFile
        val lines = File(input, "frames.tsv").readLines()
        require(lines.first() == "index\ttimestampNs\tfile")
        val coordinates = requireNotNull(arguments.getString("curtainReplayRegion"))
            .split(',').map(String::toFloat)
        require(coordinates.size == 8)
        val manual = CurtainRegion(List(4) { CurtainPoint(coordinates[2 * it], coordinates[2 * it + 1]) })
        val output = File(context.getExternalFilesDir(null), "curtain-pipeline-replay-${System.currentTimeMillis()}")
        check(output.mkdirs())
        class Run(val label: String) {
            val probe = CurtainLumaProbe()
            val engine = ProjectionBandingEngine()
            var stream = -1L
            var located = 0; var detected = 0; var live = 0; var capture = 0
        }
        val automatic = Run("automatic"); val selected = Run("manual")
        val tracker = CurtainRegionTracker()
        File(output, "frames.csv").bufferedWriter().use { report ->
            report.appendLine("mode,index,timestampNs,regionFound,colorStatus,colorConfirmed,liveApplied,liveMessage,freshStillApplied,captureAdmitted,changedPixels")
            for (line in lines.drop(1).filter { it.isNotBlank() }) {
                val fields = line.split('\t')
                require(fields.size == 3)
                val index = fields[0].toLong(); val timestamp = fields[1].toLong()
                val path = File(input, fields[2]).canonicalFile
                require(path.toPath().startsWith(input.toPath()))
                val bitmap = requireNotNull(BitmapFactory.decodeFile(path.path))
                try {
                    val autoRegion = tracker.update(CurtainLocator.locate(bitmap))
                    for (run in listOf(automatic, selected)) {
                        val region = if (run === automatic) autoRegion else manual
                        val stream = if (run === automatic) tracker.streamId else 500L
                        if (stream != run.stream) { run.engine.reset(); run.stream = stream }
                        // Exercise the same combined raw-frame adapter as the camera session.
                        val evidence = run.probe.inspect(bitmap, timestamp, 71, stream, region, true)
                        assertEquals(timestamp, evidence.moire.timestampNs)
                        if (region == null) {
                            report.appendLine("${run.label},$index,$timestamp,false,,false,false,no_region,false,false,0")
                            continue
                        }
                        run.located++
                        val detected = evidence.banding
                        val colorConfirmed = detected.curtainColorConfirmed(stream, timestamp)
                        if (colorConfirmed) run.detected++
                        val frame = CurtainFrameInput(index, timestamp, FrameGeometry(bitmap.width, bitmap.height, 90), region) { y, row ->
                            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                        }
                        val live = run.engine.analyze(frame)
                        val still = ProjectionBandingEngine().analyze(frame, still = true)
                        if (live.correction != null) run.live++
                        val admitted = (colorConfirmed || live.correction != null) && still.correction != null
                        var changed = 0
                        val correction = live.correction ?: still.correction?.takeIf { admitted }
                        if (correction != null) {
                            assertTrue(correction.matches(frame.id, bitmap.height))
                            val fixed = repairCurtainPhoto(bitmap, region, correction)
                            try {
                                changed = changedPixels(bitmap, fixed, region)
                                if (admitted) {
                                    run.capture++
                                    File(output, "${run.label}-$index-repaired.png").outputStream().use {
                                        assertTrue(fixed.compress(Bitmap.CompressFormat.PNG, 100, it))
                                    }
                                }
                            } finally { fixed.recycle() }
                        }
                        report.appendLine(listOf(run.label, index, timestamp, true, detected?.color?.status,
                            colorConfirmed, live.correction != null, live.message, still.correction != null,
                            admitted, changed).joinToString(",") { "\"${it?.toString()?.replace("\"", "\"\"") ?: ""}\"" })
                    }
                } finally { bitmap.recycle() }
            }
        }
        val summary = listOf(automatic, selected).joinToString("\n") {
            "${it.label}: regionFrames=${it.located}, colorConfirmed=${it.detected}, liveCorrections=${it.live}, admittedFreshCaptures=${it.capture}"
        }
        File(output, "summary.txt").writeText(summary)
        android.util.Log.i("CurtainPipelineReplay", "$summary\nReport: $output")
        assertEquals(lines.size - 1, selected.located)
        assertTrue("Color input did not reach the selected-region detector", selected.detected > 0)
        // Intentionally do not assert that the teammate algorithm repairs every real frame.
        // A diagnostic pass is not evidence of real-video restoration success; inspect the counts.
    }

    private fun changedPixels(source: Bitmap, fixed: Bitmap, region: CurtainRegion): Int {
        val width = source.width; val height = source.height
        val before = IntArray(width * height); val after = IntArray(width * height)
        source.getPixels(before, 0, width, 0, 0, width, height)
        fixed.getPixels(after, 0, width, 0, 0, width, height)
        var changed = 0
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            if (before[i] != after[i]) {
                assertTrue("Changed a pixel outside the selected region", region.weight((x + .5f) / width, (y + .5f) / height) > 0f)
                changed++
            }
        }
        return changed
    }
}
