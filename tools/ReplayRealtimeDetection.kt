package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil

/** Offline native-Y8 replay. Never adjusts detector thresholds or infers ground-truth labels. */
fun main(args: Array<String>) {
    require(args.size in 2..4) { "frames.tsv freshReportDirectory [left,top,right,bottom|-] [neutral]" }
    val manifest = File(args[0]).canonicalFile
    require(manifest.isFile)
    val root = manifest.parentFile.canonicalFile.toPath()
    val output = File(args[1])
    require(!output.exists()) { "Refusing to overwrite a replay report" }
    require(output.mkdirs())
    val neutral = args.getOrNull(3)?.let { require(it == "neutral"); true } ?: false
    val roi = args.getOrNull(2)?.takeUnless { it == "-" }?.split(',')?.map(String::toInt)?.let {
        require(it.size == 4)
        FrameRegion(it[0], it[1], it[2], it[3])
    }
    data class Run(val label: String, val axis: FrameStripeAxis, val region: FrameRegion?,
        val detector: RealtimeBandingDetector = RealtimeBandingDetector(RealtimeDetectionConfig(axis = axis)),
        val elapsed: MutableList<Double> = mutableListOf(),
        val statuses: MutableMap<RealtimeDetectionStatus, Int> = linkedMapOf())
    val runs = mutableListOf(Run("whole-rows", FrameStripeAxis.ROWS, null),
        Run("whole-columns", FrameStripeAxis.COLUMNS, null))
    if (roi != null) {
        runs += Run("roi-rows", FrameStripeAxis.ROWS, roi)
        runs += Run("roi-columns", FrameStripeAxis.COLUMNS, roi)
    }
    var count = 0
    var firstTimestamp: Long? = null
    var lastTimestamp = 0L
    File(output, "frames.csv").bufferedWriter().use { report ->
        report.appendLine("run,index,timestampNs,timeSeconds,status,isSuspected,periodPixels,phaseRadians,amplitudeLuma,residualRmsLuma,autocorrelation,explainedFraction,regionSupport,spatialScore,temporalStatus,historyFrames,phaseTravelCycles,phaseChangingSteps,sceneDifference,searchMode,resetReason,elapsedMs,luminanceStatus,colorStatus,colorAxis,colorChannel,chromaSpread,colorRegionSupport,colorValidBinFraction,colorHistory,neutralBackground,rollingStatus,rollingCycles,rollingAmplitudeRelative,rollingStrips,textureCorrelation,contentShiftBins,rollingHistoryScans,rollingPhaseTravelCycles,rollingDidScan,rollingTimestampNs")
        manifest.bufferedReader().use { input ->
            val header = input.readLine()
            val hasColor = header == "index\ttimestampNs\twidth\theight\tfile\tuFile\tvFile\tmatrix\trange"
            require(hasColor || header == "index\ttimestampNs\twidth\theight\tfile") { "Unexpected replay manifest header" }
            input.forEachLine { line ->
                if (line.isNotBlank()) {
                    val fields = line.split('\t')
                    require(fields.size == if (hasColor) 9 else 5)
                    val index = fields[0].toInt()
                    require(index == count) { "Replay indices must be consecutive, starting at zero" }
                    val timestamp = fields[1].toLong()
                    val width = fields[2].toInt()
                    val height = fields[3].toInt()
                    require(width in 1..8192 && height in 1..8192)
                    fun readPlane(relative: String, size: Long): ByteBuffer {
                        val path = manifest.parentFile.resolve(relative).canonicalFile
                        require(path.toPath().startsWith(root)) { "Frame path escapes replay directory" }
                        require(path.length() == size) { "Frame plane length does not match dimensions" }
                        return ByteBuffer.wrap(path.readBytes()).asReadOnlyBuffer()
                    }
                    val pixels = readPlane(fields[4], width.toLong() * height)
                    val color = if (hasColor) {
                        val cw = (width + 1) / 2
                        val ch = (height + 1) / 2
                        Yuv420ColorPlanes(ColorPlane(readPlane(fields[5], cw.toLong() * ch), cw),
                            ColorPlane(readPlane(fields[6], cw.toLong() * ch), cw),
                            YuvColorMatrix.valueOf(fields[7]), YuvColorRange.valueOf(fields[8]))
                    } else null
                    if (firstTimestamp == null) firstTimestamp = timestamp
                    lastTimestamp = timestamp
                    for (run in runs) {
                        val frame = LumaFrame(timestamp, width, height, pixels, width,
                            region = run.region ?: FrameRegion(0, 0, width, height), color = color,
                            assumeNeutralBackground = neutral)
                        val start = System.nanoTime()
                        val result = run.detector.analyze(frame)
                        val elapsed = (System.nanoTime() - start) / 1e6
                        run.elapsed += elapsed
                        run.statuses[result.status] = (run.statuses[result.status] ?: 0) + 1
                        val m = result.measurement
                        val t = result.temporal
                        val band = result.color.bands.maxByOrNull { it.chromaSpread }
                        report.appendLine(listOf(run.label, index, timestamp, timestamp / 1e9,
                            result.status, result.isSuspected, m?.periodPixels, m?.phaseRadians,
                            m?.amplitudeLuma, m?.residualRmsLuma, m?.autocorrelation, m?.explainedFraction,
                            m?.regionSupport, m?.spatialScore, t.status, t.historyFrames, t.phaseTravelCycles,
                            t.phaseChangingSteps, t.sceneDifference, result.searchMode, result.resetReason,
                            elapsed, result.luminanceStatus, result.color.status, band?.axis, band?.channel,
                            band?.chromaSpread, band?.regionSupport, band?.validBinFraction,
                            result.color.historyFrames, result.color.neutralBackgroundConfirmed,
                            result.rollingLuma.status, result.rollingLuma.cyclesPerRegion,
                            result.rollingLuma.differentialAmplitudeRelative, result.rollingLuma.supportingStrips,
                            result.rollingLuma.textureCorrelation, result.rollingLuma.contentShiftBins,
                            result.rollingLuma.historyScans, result.rollingLuma.phaseTravelCycles,
                            result.rollingLuma.didScan, result.rollingLuma.timestampNs)
                            .joinToString(",") { it?.toString() ?: "" })
                    }
                    count++
                }
            }
        }
    }
    require(count > 0)
    val summary = buildString {
        appendLine("Decoded frames: $count; original PTS preserved, no frame-rate resampling")
        appendLine("First/last PTS ns: $firstTimestamp / $lastTimestamp")
        appendLine("Coordinates: native decoded plane; no display rotation applied")
        appendLine("ROI: ${roi ?: "none"}; selected manually from geometry, not detector output")
        appendLine("Shared detector configuration (luminance axis follows run label): ${RealtimeDetectionConfig()}")
        appendLine("Neutral source confirmed: $neutral; color scans both axes independently of luminance axis")
        appendLine("No ground truth is inferred; counts are outputs, not accuracy/recall.")
        appendLine("Timing: desktop JVM analyze only, excluding decode/file I/O/display; first call and JIT included.")
        for (run in runs) {
            val sorted = run.elapsed.sorted()
            val p95 = sorted[ceil(sorted.size * .95).toInt() - 1]
            appendLine("${run.label}: statuses=${run.statuses}; firstMs=${run.elapsed.first()}; " +
                "medianMs=${sorted[sorted.size / 2]}; p95Ms=$p95; maxMs=${sorted.last()}")
        }
    }
    File(output, "summary.txt").writeText(summary)
    print(summary)
}
