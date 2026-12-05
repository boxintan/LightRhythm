package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import kotlin.math.abs

data class RealtimeMoireConfig(
    val grid: Int = 3,
    val cellsPerScan: Int = 1,
    val minScanIntervalNs: Long = 100_000_000,
    val maxEvidenceAgeNs: Long = 2_000_000_000,
    val maxFrameGapNs: Long = 500_000_000,
    val minPositiveScans: Int = 2,
    val maxSceneDifference: Double = .12,
) {
    init {
        require(grid in 3..4 && cellsPerScan in 1..3)
        require(minScanIntervalNs in 1..1_000_000_000L)
        require(maxEvidenceAgeNs in minScanIntervalNs..5_000_000_000L)
        require(maxFrameGapNs in 1..maxEvidenceAgeNs)
        require(minPositiveScans in 1..8 && maxSceneDifference in .02..1.0)
    }
}

enum class RealtimeMoireStatus {
    NO_COLOR_DATA, INSUFFICIENT_DATA, STALE_FRAME, SCENE_CHANGED,
    SCANNING, SPATIAL_CANDIDATE, NO_CLEAR_MOIRE, SUSPECTED_MOIRE,
}

data class TimedMoireTile(val tile: MoireTile, val timestampNs: Long)

/** Original-preview observations only. Tiles are recent, not all measured on this frame.
 * NO_CLEAR_MOIRE requires complete recent cell coverage; SCANNING is not a clean verdict.
 * A straight recurring color texture can still be a candidate. No optical cause is diagnosed.
 */
data class RealtimeMoireResult(
    val timestampNs: Long,
    val streamId: Long,
    val region: FrameRegion,
    val status: RealtimeMoireStatus,
    val observations: List<TimedMoireTile>,
    val testedCells: Int,
    val totalCells: Int,
    val didScan: Boolean,
    val latestObservationTimestampNs: Long?,
    val resetReason: RealtimeResetReason? = null,
    val algorithmVersion: String = "realtime-chroma-cells-v1",
) {
    val isSuspected: Boolean get() = status == RealtimeMoireStatus.SUSPECTED_MOIRE
}

/**
 * Serial, bounded monitor of the ORIGINAL preview. Call before any color repair is applied.
 * Scans one 3x3 cell per scheduling tick, at native 16/32/64 px scales; no whole-image rescale.
 * Holds tile measurements/signatures only, never camera buffers. Not thread-safe.
 */
class RealtimeMoireMonitor(val config: RealtimeMoireConfig = RealtimeMoireConfig()) {
    private data class Geometry(val width: Int, val height: Int, val roi: FrameRegion, val stream: Long, val color: String)
    private data class Observation(val timestamp: Long, val tile: MoireTile?)
    private var geometry: Geometry? = null
    private var lastFrameTimestamp: Long? = null
    private var lastSignature: DoubleArray? = null
    private var nextScanTimestamp = 0L
    private var nextCell = 0
    private var positiveScans = 0
    private val cells = arrayOfNulls<Observation>(config.grid * config.grid)
    private var pendingReset: RealtimeResetReason? = RealtimeResetReason.START

    fun reset() {
        clearEvidence()
        geometry = null
        lastFrameTimestamp = null
        lastSignature = null
        pendingReset = RealtimeResetReason.MANUAL
    }

    fun analyze(frame: LumaFrame): RealtimeMoireResult {
        validateRealtimeFrame(frame)
        val colorKey = when (val input = frame.color) {
            is Yuv420ColorPlanes -> "${input.matrix}/${input.range}"
            is RgbColorPlane -> "RGB"
            is ArgbColorPixels -> "ARGB"
            null -> "none"
        }
        val key = Geometry(frame.width, frame.height, frame.region, frame.streamId, colorKey)
        var reason = pendingReset
        if (geometry != null && geometry != key) {
            clearEvidence()
            lastFrameTimestamp = null
            lastSignature = null
            reason = RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED
        }
        val previous = lastFrameTimestamp
        if (previous != null && frame.timestampNs <= previous) return result(frame, RealtimeMoireStatus.STALE_FRAME)
        if (previous != null && frame.timestampNs - previous > config.maxFrameGapNs) {
            clearEvidence()
            lastSignature = null
            reason = RealtimeResetReason.FRAME_GAP
        }
        geometry = key
        lastFrameTimestamp = frame.timestampNs
        pendingReset = null
        val reader = realtimeColorReader(frame)
        if (reader == null || frame.region.width < 256 || frame.region.height < 256) {
            clearEvidence()
            lastSignature = null
            return result(frame, if (reader == null) RealtimeMoireStatus.NO_COLOR_DATA else RealtimeMoireStatus.INSUFFICIENT_DATA,
                resetReason = reason)
        }
        val roi = frame.region
        val signature = DoubleArray(8 * 8 * 3)
        for (y in 0..7) for (x in 0..7) {
            val pixel = reader(roi.left + ((x + .5) * roi.width / 8).toInt(),
                roi.top + ((y + .5) * roi.height / 8).toInt())
            val at = (y * 8 + x) * 3
            signature[at] = ((pixel ushr 16) and 255) / 255.0
            signature[at + 1] = ((pixel ushr 8) and 255) / 255.0
            signature[at + 2] = (pixel and 255) / 255.0
        }
        val change = lastSignature?.let { old -> signature.indices.sumOf { abs(old[it] - signature[it]) } / signature.size } ?: 0.0
        lastSignature = signature
        if (change > config.maxSceneDifference) {
            clearEvidence()
            return result(frame, RealtimeMoireStatus.SCENE_CHANGED,
                resetReason = RealtimeResetReason.SCENE_OR_EXPOSURE_CHANGED)
        }
        for (i in cells.indices) {
            val observation = cells[i]
            if (observation != null && frame.timestampNs - observation.timestamp > config.maxEvidenceAgeNs) cells[i] = null
        }
        if (!hasIndependentMoireSupport(activeTiles().map { it.tile })) positiveScans = 0
        if (nextScanTimestamp == 0L && cells.all { it == null }) nextScanTimestamp = frame.timestampNs
        if (frame.timestampNs < nextScanTimestamp) return snapshot(frame, false, reason)
        val selected = IntArray(config.cellsPerScan) { (nextCell + it) % cells.size }
        val scan = analyzeMoireCells(roi.width, roi.height, config.grid, selected, intArrayOf(16, 32, 64)) { left, top, width, height, out ->
            for (y in 0 until height) for (x in 0 until width) out[y * width + x] = reader(roi.left + left + x, roi.top + top + y)
        }
        // Each cell contributes at most one vote. Reconstruct its tile positions for all scales.
        for (cell in selected) {
            val gx = cell % config.grid; val gy = cell / config.grid
            val tile = scan.tiles.firstOrNull { tile ->
                tile.x == ((roi.width - tile.size) * (gx + .5) / config.grid).toInt() &&
                    tile.y == ((roi.height - tile.size) * (gy + .5) / config.grid).toInt()
            }?.let { it.copy(x = it.x + roi.left, y = it.y + roi.top) }
            cells[cell] = Observation(frame.timestampNs, tile)
        }
        nextCell = (nextCell + selected.size) % cells.size
        // Advance the time grid rather than drifting by one extra camera frame on rounding.
        nextScanTimestamp = maxOf(addClamped(nextScanTimestamp, config.minScanIntervalNs),
            addClamped(frame.timestampNs, config.minScanIntervalNs / 2))
        val supported = hasIndependentMoireSupport(activeTiles().map { it.tile })
        positiveScans = if (supported) minOf(config.minPositiveScans, positiveScans + 1) else 0
        return snapshot(frame, true, reason)
    }

    private fun activeTiles(): List<TimedMoireTile> = cells.mapNotNull { observation ->
        observation?.tile?.let { TimedMoireTile(it, observation.timestamp) }
    }

    private fun snapshot(frame: LumaFrame, didScan: Boolean, reason: RealtimeResetReason?): RealtimeMoireResult {
        val tiles = activeTiles()
        val support = hasIndependentMoireSupport(tiles.map { it.tile })
        val tested = cells.count { it != null }
        val status = when {
            support && positiveScans >= config.minPositiveScans -> RealtimeMoireStatus.SUSPECTED_MOIRE
            tiles.isNotEmpty() -> RealtimeMoireStatus.SPATIAL_CANDIDATE
            tested < cells.size -> RealtimeMoireStatus.SCANNING
            else -> RealtimeMoireStatus.NO_CLEAR_MOIRE
        }
        return RealtimeMoireResult(frame.timestampNs, frame.streamId, frame.region, status, tiles,
            tested, cells.size, didScan, cells.filterNotNull().maxOfOrNull { it.timestamp }, reason)
    }

    private fun result(frame: LumaFrame, status: RealtimeMoireStatus, resetReason: RealtimeResetReason? = null) =
        RealtimeMoireResult(frame.timestampNs, frame.streamId, frame.region, status, emptyList(),
            0, cells.size, false, null, resetReason)

    private fun clearEvidence() {
        cells.fill(null)
        nextCell = 0
        nextScanTimestamp = 0L
        positiveScans = 0
    }

    private fun addClamped(value: Long, delta: Long): Long = if (value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta
}
