package com.example.lightrhythm.camera

import com.example.lightrhythm.detection.analyzeRealtimeBroadColor
import com.example.lightrhythm.detection.realtimeColorReader
import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.FrameStripeAxis
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeColorResult
import com.example.lightrhythm.model.RealtimeColorStatus

/** A detection-only fallback when the strict four-edge curtain fit has no color evidence. */
internal fun detectPreviewColor(frame: LumaFrame): RealtimeColorResult? {
    val readRgb = realtimeColorReader(frame) ?: return null
    val region = findBrightColorRegion(frame) ?: return null
    val local = frame.copy(region = region)
    val bands = FrameStripeAxis.entries.mapNotNull { axis ->
        analyzeRealtimeBroadColor(local, axis, readRgb)
    }
    return RealtimeColorResult(
        if (bands.isEmpty()) RealtimeColorStatus.NO_CLEAR_COLOR_BANDING else RealtimeColorStatus.SPATIAL_COLOR_PATTERN,
        bands,
        neutralBackgroundConfirmed = frame.assumeNeutralBackground,
    )
}

/**
 * Use a small luma grid to find the main bright surface. Sampling its central
 * interior removes the wall and screen border without needing four fitted edges.
 */
private fun findBrightColorRegion(frame: LumaFrame): FrameRegion? {
    val bounds = frame.region
    val width = minOf(64, bounds.width)
    val height = minOf(64, bounds.height)
    if (minOf(width, height) < 64) return null
    val position = frame.buffer.position()
    val histogram = IntArray(256)
    val samples = IntArray(width * height)
    for (y in 0 until height) {
        val row = position + (bounds.top + (2 * y + 1) * bounds.height / (2 * height)) * frame.rowStride
        for (x in 0 until width) {
            val column = bounds.left + (2 * x + 1) * bounds.width / (2 * width)
            val value = frame.buffer.get(row + column * frame.pixelStride).toInt() and 255
            samples[y * width + x] = value
            histogram[value]++
        }
    }
    var count = 0
    val bright = histogram.indices.first { value ->
        count += histogram[value]
        count >= samples.size * .90
    }
    val threshold = maxOf(135, bright - 35)
    val component = CurtainLocator.largestBrightArea(width, height, samples, threshold)
    if (component.size < samples.size * .06) return null
    var left = width
    var right = 0
    var top = height
    var bottom = 0
    for (index in component) {
        val x = index % width
        val y = index / width
        left = minOf(left, x)
        right = maxOf(right, x + 1)
        top = minOf(top, y)
        bottom = maxOf(bottom, y + 1)
    }
    val area = (right - left) * (bottom - top)
    if (component.size < area * .60) return null
    val horizontalInset = (right - left) / 10
    val verticalInset = (bottom - top) / 8
    val candidate = FrameRegion(
        bounds.left + (left + horizontalInset) * bounds.width / width,
        bounds.top + (top + verticalInset) * bounds.height / height,
        bounds.left + (right - horizontalInset) * bounds.width / width,
        bounds.top + (bottom - verticalInset) * bounds.height / height,
    )
    return candidate.takeIf { minOf(it.width, it.height) >= 64 }
}
