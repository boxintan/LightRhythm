package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal data class BandScene(
    val pixels: IntArray,
    val clean: IntArray,
    val width: Int,
    val height: Int,
    val banded: Boolean,
    val columns: Boolean,
    val kind: String,
)

private fun Random.between(lo: Float, hi: Float) = lo + nextFloat() * (hi - lo)

private fun argb(r: Float, g: Float, b: Float): Int =
    (255 shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or
        (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

// Slide colours are offsets from the paper white. Adjacent fills intentionally
// produce common colour changes across several detector strips, even on clean slides.
private class SlideFills(random: Random, val kind: String) {
    val vertical = kind in listOf("split", "sections", "gradient") && random.nextInt(3) == 0
    val rows = random.nextInt(5, 11)
    val cols = random.nextInt(4, 9)
    val red = FloatArray(256)
    val green = FloatArray(256)
    val blue = FloatArray(256)

    init {
        val top = random.between(.02f, .28f)
        val end = top + random.between(.09f, .26f)
        val split = random.between(.23f, .77f)
        val sections = random.nextInt(3, 7)
        val strength = random.between(9f, 39f)
        val phase = random.between(0f, 6.28f)
        for (i in red.indices) {
            val p = i / 256f
            val group = when (kind) {
                "header" -> if (p in top..end) 1f else 0f
                "table" -> when {
                    p !in 0.22f..0.88f -> 0f
                    p < .33f -> 1f
                    else -> .32f * (1 + ((p - .33f) * rows / .55f).toInt() % 2)
                }
                "split" -> if (p < split) 1f else 2f
                "sections" -> 1f + (p * sections).toInt() % 3
                "gradient" -> 1f + 2f * p
                else -> 0f
            }
            if (group == 0f) continue
            val hue = phase + 2.1f * (group - 1f).coerceAtLeast(0f)
            val depth = strength * group.coerceAtMost(1f)
            red[i] = depth * (.54f * sin(hue) - .46f)
            green[i] = depth * (.54f * sin(hue + 2.094f) - .46f)
            blue[i] = depth * (.54f * sin(hue - 2.094f) - .46f)
        }
    }
}

// A small, irregular glyph mask lets dark text cross both tinted and plain regions.
private fun slideInk(random: Random, w: Int, h: Int): FloatArray {
    val ink = FloatArray(w * h)
    val spacing = random.nextInt(8, 15)
    val contrast = random.between(.18f, .64f)
    for (y in h / 12 until h - 7 step spacing) {
        var x = random.nextInt(w / 20, w / 6)
        val end = random.nextInt(w / 2, w * 19 / 20)
        while (x + 3 < end) {
            val bits = random.nextInt()
            for (dy in 0..4) for (dx in 0..2) {
                if (((bits ushr (dy * 3 + dx)) and 1) != 0) ink[(y + dy) * w + x + dx] = contrast
            }
            x += if (random.nextInt(6) == 0) 8 else 4
        }
    }
    return ink
}

// Vary chroma in sensor coordinates. The light pattern stays aligned with the
// sensor even when the slide's table and header are viewed obliquely.
private class ProjectorWave(random: Random, n: Int) {
    val red = FloatArray(n)
    val green = FloatArray(n)
    val blue = FloatArray(n)
    val slope = random.between(-.54f, .54f)

    init {
        val phase = random.nextDouble() * 2 * PI
        val cycles = random.nextDouble(.85, 4.45)
        val amplitude = random.between(7f, 41f)
        val harmonic = random.between(-.26f, .26f)
        val shift = random.nextDouble(.1, 3.2)
        val ratio = random.between(.15f, .95f)
        val luma = random.between(-.21f, .14f)
        for (i in 0 until n) {
            val angle = phase + 2 * PI * cycles * i / n
            val b = amplitude * (sin(angle) + harmonic * sin(2 * angle + phase)).toFloat()
            val r = amplitude * ratio * sin(angle + shift).toFloat()
            red[i] = r + luma * b
            green[i] = -(.299f * r + .114f * b) / .587f + luma * b
            blue[i] = b + luma * b
        }
    }
}

internal fun syntheticScene(seed: Int): BandScene {
    val random = Random(seed.toLong() * -7046029254386353131L)
    val banded = random.nextBoolean()
    val columns = random.nextBoolean()
    val w = random.nextInt(160, 225)
    val h = (w * random.between(.71f, .79f)).roundToInt()
    val kind = listOf("paper", "paper", "header", "header", "table", "table",
        "split", "sections", "sections", "gradient").random(random)
    val fills = SlideFills(random, kind)
    val ink = slideInk(random, w, h)
    val white = random.between(198f, 239f)
    val tilt = random.between(-.13f, .13f)
    val perspective = random.between(-.16f, .16f)
    val scale = random.between(.91f, 1.25f)
    val falloff = random.between(-27f, 27f)
    val cast = random.between(-7f, 7f)
    val grain = random.between(.8f, 4.5f)
    val chromaNoise = random.between(.25f, 3f)
    val wave = ProjectorWave(random, if (columns) w else h)
    val clean = IntArray(w * h)
    val pixels = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val index = y * w + x
        val dx = (x + .5f) / w - .5f
        val dy = (y + .5f) / h - .5f
        val u = .5f + scale * (dx + tilt * dy)
        val v = .5f + scale * (dy - tilt * dx) / (1f + perspective * dx)
        if (u < 0f || u >= 1f || v < 0f || v >= 1f) {
            clean[index] = argb(21f, 24f, 23f)
            pixels[index] = clean[index]
            continue
        }
        val fill = ((if (fills.vertical) u else v) * 256).toInt()
        val grid = kind == "table" && v in 0.33f..0.88f &&
            ((u * fills.cols) % 1f < .035f || ((v - .33f) * fills.rows / .55f) % 1f < .075f)
        val light = 1f - ink[(v * h).toInt() * w + (u * w).toInt()]
        val paper = white + dx * falloff - (if (grid) 17f else 0f)
        val noise = grain * (random.nextFloat() - random.nextFloat())
        val r = (paper + fills.red[fill] + cast) * light + noise + chromaNoise * (random.nextFloat() - .5f)
        val g = (paper + fills.green[fill]) * light + noise
        val b = (paper + fills.blue[fill] - cast) * light + noise + chromaNoise * (random.nextFloat() - .5f)
        clean[index] = argb(r, g, b)
        // Both classes use the same scene, sensor noise and quantization.
        val line = if (columns) x else y
        val amount = if (banded) light * (1f + wave.slope * (if (columns) dy else dx)) else 0f
        pixels[index] = argb(r + amount * wave.red[line], g + amount * wave.green[line],
            b + amount * wave.blue[line])
    }
    return BandScene(pixels, clean, w, h, banded, columns, kind)
}
