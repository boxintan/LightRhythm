package com.example.lightrhythm.camera

import com.example.lightrhythm.model.FrameRegion
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class FlickerExposure(val timeNs: Long, val iso: Int, val frameNs: Long) {
    fun matches(actual: FlickerExposure): Boolean =
        abs(timeNs - actual.timeNs) <= maxOf(150_000L, timeNs * 6 / 100) &&
            abs(iso - actual.iso) <= maxOf(8, iso * 12 / 100) &&
            actual.frameNs <= frameNs + maxOf(2_000_000L, frameNs / 10)
}

internal data class FlickerReading(val bands: Double, val brightness: Double, val highlights: Double) {
    fun improves(reference: FlickerReading): Boolean =
        brightness in reference.brightness * .80..reference.brightness * 1.25 &&
            highlights <= reference.highlights + .06 &&
            bands <= reference.bands * .75 && reference.bands - bands >= .008

    fun consistentWith(reference: FlickerReading): Boolean =
        brightness in reference.brightness * .85..reference.brightness * 1.18 &&
            abs(bands - reference.bands) <= maxOf(.012, reference.bands * .35)
}

/** Scores fixed and moving bands from the uncorrected Y plane, independent of temporal detection. */
internal object FlickerMeter {
    private const val ROWS = 96
    private const val STRIPS = 5
    private const val SAMPLES = 9
    private val shutterTimes = longArrayOf(2_083_333, 4_166_667, 5_000_000, 8_333_333, 10_000_000, 16_666_667)

    fun candidates(reference: FlickerExposure, timeRange: LongRange, isoRange: IntRange): List<FlickerExposure> {
        val signal = reference.timeNs.toDouble() * reference.iso
        return shutterTimes.asSequence()
            .filter { it in timeRange && it <= reference.frameNs && abs(it - reference.timeNs) >= 150_000 }
            .mapNotNull { time ->
                val iso = (signal / time).roundToInt().coerceIn(isoRange)
                val ratio = time.toDouble() * iso / signal
                FlickerExposure(time, iso, reference.frameNs).takeIf { ratio in .75..1.30 }
            }.sortedBy { abs(it.timeNs - reference.timeNs) }.toList()
    }

    fun read(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, region: FrameRegion): FlickerReading? {
        if (region.width < STRIPS * SAMPLES || region.height < ROWS) return null
        val base = buffer.position()
        val last = base.toLong() + (region.bottom - 1L) * rowStride + (region.right - 1L) * pixelStride
        if (last >= buffer.limit() || region.left < 0 || region.top < 0) return null
        val profiles = Array(STRIPS) { DoubleArray(ROWS) }
        val strip = IntArray(SAMPLES)
        var highlights = 0
        for (y in 0 until ROWS) {
            val py = region.top + (2 * y + 1) * region.height / (2 * ROWS)
            for (s in 0 until STRIPS) {
                for (i in strip.indices) {
                    val px = region.left + (2 * (s * SAMPLES + i) + 1) * region.width / (2 * STRIPS * SAMPLES)
                    val value = buffer.get(base + py * rowStride + px * pixelStride).toInt() and 255
                    strip[i] = value
                    if (value >= 235) highlights++
                }
                strip.sort()
                profiles[s][y] = ((strip[6] + strip[7]) * .5 - 16.0).coerceAtLeast(1.0)
            }
        }
        val brightness = profiles.map { it.average() }.sorted()[STRIPS / 2]
        if (brightness < 12.0) return null
        profiles.forEach(::normalize)
        val values = DoubleArray(STRIPS)
        var meanSquare = 0.0
        for (y in 0 until ROWS) {
            for (s in values.indices) values[s] = profiles[s][y]
            values.sort()
            val shared = values[STRIPS / 2]
            meanSquare += shared * shared / ROWS
        }
        return FlickerReading(sqrt(meanSquare), brightness, highlights.toDouble() / (ROWS * STRIPS * SAMPLES))
    }

    private fun normalize(profile: DoubleArray) {
        val center = (profile.size - 1) / 2.0
        val average = profile.average().coerceAtLeast(12.0)
        val slope = profile.indices.sumOf { (it - center) * (profile[it] - average) } /
            profile.indices.sumOf { (it - center) * (it - center) }
        for (i in profile.indices) profile[i] = (profile[i] - average - slope * (i - center)) / average
    }
}
