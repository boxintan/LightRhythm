package com.example.lightrhythm.detection

import com.example.lightrhythm.model.FrameStripeAxis
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionConfig

internal data class RealtimeProfiles(val regions: List<DoubleArray>, val widths: List<Int>) {
    val length: Int get() = regions[0].size
    val mean: Double get() {
        val totalWidth = widths.sum().toDouble()
        return regions.indices.sumOf { regions[it].average() * widths[it] / totalWidth }
    }
}

/** Validate before changing tracker state; honor position/limit and padded/interleaved rows. */
internal fun validateRealtimeFrame(frame: LumaFrame) {
    require(frame.timestampNs >= 0)
    require(frame.width in 1..8192 && frame.height in 1..8192)
    require(frame.pixelStride > 0 && frame.rowStride > 0)
    require((frame.width - 1L) * frame.pixelStride + 1 <= frame.rowStride.toLong())
    val last = frame.buffer.position().toLong() + (frame.height - 1L) * frame.rowStride +
        (frame.width - 1L) * frame.pixelStride
    require(last < frame.buffer.limit().toLong()) { "Y plane does not contain the last active pixel" }
    val r = frame.region
    require(r.left >= 0 && r.top >= 0 && r.right <= frame.width && r.bottom <= frame.height)
    require(r.right > r.left && r.bottom > r.top)
    validateRealtimeColor(frame)
}

/** Four disjoint strips, bounded samples across each strip; never subsample the stripe axis. */
internal fun sampleRealtimeProfiles(frame: LumaFrame, config: RealtimeDetectionConfig): RealtimeProfiles? {
    val rows = config.axis == FrameStripeAxis.ROWS
    val r = frame.region
    val length = if (rows) r.height else r.width
    val across = if (rows) r.width else r.height
    if (length !in 64..config.maxAxisLength || across < 32) return null
    val widths = List(4) { (it + 1) * across / 4 - it * across / 4 }
    val base = frame.buffer.position()
    val profiles = List(4) { strip ->
        val start = strip * across / 4
        val count = minOf(widths[strip], config.samplesPerRegion)
        // Stratified centers avoid counting one narrow strip several times.
        val positions = IntArray(count) { start + ((it + .5) * widths[strip] / count).toInt() }
        DoubleArray(length) { along ->
            var sum = 0
            for (position in positions) {
                val x = r.left + if (rows) position else along
                val y = r.top + if (rows) along else position
                sum += frame.buffer.get(base + y * frame.rowStride + x * frame.pixelStride).toInt() and 255
            }
            sum.toDouble() / count
        }
    }
    return RealtimeProfiles(profiles, widths)
}
