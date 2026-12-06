package com.example.lightrhythm.restoration

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** Runs the same pixel code as the app. Input photos stay at their original paths. */
fun main(args: Array<String>) {
    require(args.size >= 4) { "Output directory, max side, AUTO|MOIRE|COLOR_BANDS|LUMA_BANDS, then image paths" }
    val output = File(args[0])
    require(!output.exists() && output.mkdirs()) { "Choose a new output directory." }
    val side = args[1].toInt().also { require(it in 128..1600) }
    val mode = RestorationMode.valueOf(args[2])
    for ((number, filename) in args.drop(3).withIndex()) {
        val source = ImageIO.read(File(filename)) ?: error("Unsupported image: $filename")
        val scale = minOf(1.0, side.toDouble() / maxOf(source.width, source.height))
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val preview = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        preview.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            drawImage(source, 0, 0, width, height, null)
            dispose()
        }
        source.flush()
        val pixels = preview.getRGB(0, 0, width, height, null, 0, width)
        val start = System.nanoTime()
        val repaired = ArtifactRestoration.restore(pixels, width, height, mode,
            analysisLimit = if (side <= 640) 256 else 384,
            lumaAcrossColumns = side > 640)
        val elapsedMs = (System.nanoTime() - start) / 1e6
        val label = "%02d".format(number + 1)
        ImageIO.write(preview, "png", File(output, "$label-before.png"))
        if (repaired != null) {
            preview.setRGB(0, 0, width, height, repaired.pixels, 0, width)
            ImageIO.write(preview, "png", File(output, "$label-after.png"))
        }
        println("$label\t${File(filename).name}\t${repaired?.modes?.joinToString("+") ?: "unchanged"}\t" +
            "${repaired?.changedPixels ?: 0}\t$elapsedMs")
    }
}
