package com.example.lightrhythm.restoration

import java.util.stream.IntStream

/** Per-frame chroma error versus the known clean slide is E(g) = base + 2*g*cross + g*g*power.
 * Include non-candidates in totals. No inferred or hand-tuned labels from the old algorithm. */
private fun example(seed: Int, audit: Boolean, recover: Boolean, guard: Boolean): String {
    val scene = syntheticScene(seed)
    val plan = analyzeRestoration(
        scene.pixels, scene.width, scene.height, RestorationMode.AUTO, null,
        allowLuma = false, moireEvidence = false, analysisLimit = 256,
        lumaAcrossColumns = false, colorAcrossColumns = true, collectBandFeatures = !recover,
        // Keep training independent of the fitted classifier used for axis selection.
        recoverPreviewBands = recover,
    )
    val color = plan?.color
    val image = plan?.image
    val reference = AnalysisImage.create(scene.clean, scene.width, scene.height, 256, null)
    val input = image ?: AnalysisImage.create(scene.pixels, scene.width, scene.height, 256, null)
    var base = 0.0
    var cross = 0.0
    var power = 0.0
    for (i in input.y.indices) {
        val b = input.blue[i] - reference.blue[i]
        val r = input.red[i] - reference.red[i]
        base += b*b + r*r
        if (color == null) continue
        val p = scene.pixels[i]
        val red = p ushr 16 and 255
        val green = p ushr 8 and 255
        val blue = p and 255
        val saturation = (maxOf(red, green, blue) - minOf(red, green, blue)).toFloat()
        val weight = plan.colorWeight!![i] *
            ramp(input.y[i], input.surfaceThreshold - 48f, input.surfaceThreshold - 12f) *
            (1f - ramp(saturation, 72f, 134f))
        val db = weight * color.blue[i]
        val dr = weight * color.red[i]
        cross += b*db + r*dr
        power += db*db + dr*dr
    }
    val n = input.y.size
    val columns = color?.columns
    if (guard) {
        val inputs = plan?.slideColorFeatures()?.inputs ?: return ""
        val gain = requireNotNull(color?.decision).gain.toDouble()
        return listOf(seed, scene.kind, scene.banded, base/n, cross*gain/n, power*gain*gain/n,
            inputs.joinToString("\t")).joinToString("\t")
    }
    if (audit) {
        // Measure the exact Float policy shipped to Android, including no-candidate frames.
        val decision = if (recover) plan?.guardedBandDecision() else color?.let { BandPolicy.predict(it.features, it.columns) }
        val gain = decision?.gain?.toDouble() ?: 1.0
        fun error(scale: Double) = (base + 2 * cross * scale + power * scale * scale) / n
        val original = error(1.0)
        val assisted = error(gain)
        val reason = when {
            color == null -> "no_candidate"
            decision == null -> "no_features"
            assisted < original -> "improved"
            assisted == original -> "unchanged"
            !scene.banded -> "clean_regression"
            columns != scene.columns -> "wrong_axis"
            gain > 1.0 -> "overcorrected"
            else -> "overattenuated"
        }
        fun axis(columns: Boolean) = if (columns) "cols" else "rows"
        return listOf(seed, scene.kind, if (scene.banded) axis(scene.columns) else "clean",
            columns?.let(::axis) ?: "-", decision?.probability ?: "-", gain,
            if (power > 0) -cross / power else "-", base / n, original, assisted, reason).joinToString("\t")
    }
    return listOf(seed, scene.kind, if (scene.banded) 1 else 0, scene.columns, columns,
        base/n, cross/n, power/n, color?.features?.joinToString("\t") ?: "-").joinToString("\t")
}

fun main(args: Array<String>) {
    val guard = args.first() == "--guard"
    val recover = guard || args.first() == "--audit"
    val audit = recover || args.first() == "--baseline"
    val start = if (audit) args[1].toInt() else 0
    val end = args.last().toInt()
    require(start >= 0 && end > start)
    if (audit && !guard) println("seed\tkind\ttruth\tcandidate\tprobability\tgain\toptimal_gain\tinput_mse\ta_mse\tb_mse\tresult")
    IntStream.range(start, end).parallel().mapToObj { example(it, audit, recover, guard) }.filter { it.isNotEmpty() }.forEachOrdered(::println)
}
