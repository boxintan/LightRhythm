package com.example.lightrhythm.camera

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Finds the bright interior of a projection with four visible, supported edges. */
internal object CurtainLocator {
    fun locate(bitmap: Bitmap): CurtainRegion? {
        val scale = 96f / maxOf(bitmap.width, bitmap.height)
        val width = (bitmap.width * scale).roundToInt()
        val height = (bitmap.height * scale).roundToInt()
        if (width < 24 || height < 24) return null
        val sample = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        try {
            sample.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            if (sample !== bitmap) sample.recycle()
        }
        for (index in pixels.indices) {
            val rgb = pixels[index]
            val red = (rgb shr 16) and 255
            val green = (rgb shr 8) and 255
            val blue = rgb and 255
            pixels[index] = (54 * red + 183 * green + 19 * blue) shr 8
        }
        return locate(width, height, pixels)
    }

    fun locate(width: Int, height: Int, luma: IntArray): CurtainRegion? {
        val threshold = threshold(luma) ?: return null
        val component = largestBrightArea(width, height, luma, threshold)
        if (component.size < luma.size * .10f) return null

        val left = IntArray(height) { width }
        val right = IntArray(height) { -1 }
        val top = IntArray(width) { height }
        val bottom = IntArray(width) { -1 }
        for (pixel in component) {
            val x = pixel % width
            val y = pixel / width
            left[y] = minOf(left[y], x)
            right[y] = maxOf(right[y], x)
            top[x] = minOf(top[x], y)
            bottom[x] = maxOf(bottom[x], y)
        }
        val leftEdge = fitEdge(left, width) ?: return null
        val rightEdge = fitEdge(right, width) ?: return null
        val topEdge = fitEdge(top, height) ?: return null
        val bottomEdge = fitEdge(bottom, height) ?: return null

        val corners = listOf(
            intersection(leftEdge, topEdge), intersection(rightEdge, topEdge),
            intersection(rightEdge, bottomEdge), intersection(leftEdge, bottomEdge),
        )
        if (corners.any { it.x !in 1f..(width - 2f) || it.y !in 1f..(height - 2f) }) return null
        val twiceArea = corners.indices.sumOf { index ->
            val a = corners[index]
            val b = corners[(index + 1) % 4]
            val c = corners[(index + 2) % 4]
            if ((b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) <= 0) return null
            (a.x * b.y - a.y * b.x).toDouble()
        }
        val area = twiceArea * .5
        if (area < luma.size * .13 || component.size / area !in .65..1.12) return null
        val centerX = corners.sumOf { it.x.toDouble() }.toFloat() / 4
        val centerY = corners.sumOf { it.y.toDouble() }.toFloat() / 4
        // Keep a small margin inside the fitted edges to exclude the wall.
        return CurtainRegion(corners.map {
            CurtainPoint((centerX + (it.x - centerX) * .96f) / (width - 1),
                (centerY + (it.y - centerY) * .96f) / (height - 1))
        })
    }

    private fun threshold(luma: IntArray): Int? {
        val histogram = IntArray(256)
        var total = 0
        for (value in luma) {
            histogram[value]++
            total += value
        }
        var darkCount = 0
        var darkSum = 0
        var bestScore = 0.0
        var cutoff: Int? = null
        for (value in 0..254) {
            darkCount += histogram[value]
            darkSum += histogram[value] * value
            val lightCount = luma.size - darkCount
            if (darkCount < luma.size / 20 || lightCount < luma.size / 10) continue
            val separation = (total - darkSum).toDouble() / lightCount - darkSum.toDouble() / darkCount
            val score = separation * separation * darkCount * lightCount
            if (separation >= 32 && score > bestScore) {
                bestScore = score
                cutoff = maxOf(115, value + 9)
            }
        }
        return cutoff
    }

    private fun largestBrightArea(width: Int, height: Int, luma: IntArray, threshold: Int): IntArray {
        val bright = BooleanArray(luma.size) { luma[it] >= threshold }
        val queue = IntArray(luma.size)
        var largest = IntArray(0)
        for (start in bright.indices) {
            if (!bright[start]) continue
            var read = 0
            var size = 0
            fun enqueue(index: Int) {
                if (!bright[index]) return
                bright[index] = false
                queue[size++] = index
            }
            enqueue(start)
            while (read < size) {
                val pixel = queue[read++]
                val x = pixel % width
                val y = pixel / width
                if (x > 0) enqueue(pixel - 1)
                if (x < width - 1) enqueue(pixel + 1)
                if (y > 0) enqueue(pixel - width)
                if (y < height - 1) enqueue(pixel + width)
            }
            if (size > largest.size) largest = queue.copyOf(size)
        }
        return largest
    }

    private data class Line(val slope: Float, val offset: Float)

    private fun fitEdge(boundary: IntArray, limit: Int): Line? {
        val first = boundary.indexOfFirst { it in 0 until limit }
        val last = boundary.indexOfLast { it in 0 until limit }
        if (last - first < boundary.size * .28f) return null
        val trim = (last - first) / 10
        val span = (first + trim)..(last - trim)
        val anchors = span.step(maxOf(2, span.count() / 10)).filter { boundary[it] in 1..(limit - 2) }
        var best: Line? = null
        var bestSupport = 0
        for (start in anchors) {
            for (end in anchors) {
                if (end - start < span.count() / 2) continue
                val slope = (boundary[end] - boundary[start]).toFloat() / (end - start)
                if (abs(slope) > .6f) continue
                val line = Line(slope, boundary[start] - slope * start)
                val support = span.count { supports(boundary, limit, it, line) }
                if (support > bestSupport) {
                    best = line
                    bestSupport = support
                }
            }
        }
        val model = best?.takeIf { bestSupport >= span.count() * .64f } ?: return null
        // Refit the edge using only the samples that support the best line.
        val inliers = span.filter { supports(boundary, limit, it, model) }
        val meanX = inliers.average()
        val meanY = inliers.map { boundary[it] }.average()
        val slope = inliers.sumOf { (it - meanX) * (boundary[it] - meanY) } /
            inliers.sumOf { (it - meanX) * (it - meanX) }
        return Line(slope.toFloat(), (meanY - slope * meanX).toFloat())
    }

    private fun supports(boundary: IntArray, limit: Int, index: Int, line: Line): Boolean =
        boundary[index] in 1..(limit - 2) && abs(boundary[index] - line.offset - line.slope * index) <= 1.6f

    private fun intersection(vertical: Line, horizontal: Line): CurtainPoint {
        val x = (vertical.offset + vertical.slope * horizontal.offset) / (1f - vertical.slope * horizontal.slope)
        return CurtainPoint(x, horizontal.offset + horizontal.slope * x)
    }
}

internal fun CurtainRegion.isNear(other: CurtainRegion): Boolean =
    corners.zip(other.corners).all { (a, b) -> abs(a.x - b.x) <= .055f && abs(a.y - b.y) <= .055f }

/** Requires agreement across frames and returns only a region measured on the current frame. */
internal class CurtainRegionTracker {
    private var reference: CurtainRegion? = null
    private var previous: CurtainRegion? = null
    var streamId = 0L
        private set

    fun reset() {
        reference = null
        previous = null
        streamId++
    }

    fun update(candidate: CurtainRegion?): CurtainRegion? {
        if (candidate == null || reference?.isNear(candidate) != true || previous?.isNear(candidate) != true) {
            if (previous != null) reset()
            reference = candidate
            previous = candidate
            return null
        }
        previous = candidate
        return candidate
    }
}
