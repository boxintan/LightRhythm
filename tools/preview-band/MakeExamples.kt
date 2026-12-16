package com.example.lightrhythm.restoration

import java.util.stream.IntStream

/** Per-frame chroma error versus the known clean slide is E(g) = base + 2*g*cross + g*g*power.
 * Include non-candidates in totals. No inferred or hand-tuned labels from the old algorithm. */
private fun example(seed: Int): String {
    val scene = syntheticScene(seed)
    val plan = analyzeRestoration(
        scene.pixels, scene.width, scene.height, RestorationMode.AUTO, null,
        allowLuma = false, moireEvidence = false, analysisLimit = 256,
        lumaAcrossColumns = false, colorAcrossColumns = true, collectBandFeatures = true,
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
    return listOf(seed, scene.kind, if (scene.banded) 1 else 0, scene.columns, columns,
        base/n, cross/n, power/n, color?.features?.joinToString("\t") ?: "-").joinToString("\t")
}

fun main(args: Array<String>) {
    val count = args.single().toInt()
    require(count > 0)
    IntStream.range(0, count).parallel().mapToObj(::example).forEachOrdered(::println)
}
