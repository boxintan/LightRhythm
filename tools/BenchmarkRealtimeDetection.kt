package com.example.lightrhythm.detection

import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionConfig
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.math.*

/** Desktop benchmark/replay only. Image generation/decoding is outside timed analyze calls. */
fun main(args: Array<String>) {
    require(args.size in 1..2) { "outputDirectory [privatePhotoDirectory]" }
    val output = File(args[0])
    require(output.isDirectory)
    val summary = mutableListOf("scenario,width,height,measuredFrames,medianMs,p95Ms,maxMs,firstInstanceCallMs,temporalCandidates,fullSearches")
    val timings = mutableListOf("scenario,width,height,index,status,searchMode,elapsedMs")
    for ((width, height) in listOf(1280 to 720, 1920 to 1080)) {
        for (scenario in listOf("moving-bands", "stationary-texture", "clean-gradient")) {
            val buffer = ByteBuffer.allocate(width * height)
            val detector = RealtimeBandingDetector()
            val elapsed = mutableListOf<Double>()
            var firstMs = 0.0
            var suspected = 0
            var full = 0
            for (i in 0 until 180) {
                val phase = if (scenario == "moving-bands") .25 * i else .5
                for (y in 0 until height) {
                    val stripe = if (scenario == "clean-gradient") 0.0 else 14 * cos(2 * PI * y / 24 + phase)
                    for (x in 0 until width) {
                        val value = 100 + 18.0 * y / height + 12.0 * x / width + stripe
                        buffer.put(y * width + x, value.roundToInt().coerceIn(0, 255).toByte())
                    }
                }
                val frame = LumaFrame(i * 33_333_333L, width, height, buffer, width)
                val start = System.nanoTime()
                val result = detector.analyze(frame)
                val ms = (System.nanoTime() - start) / 1e6
                if (i == 0) firstMs = ms
                if (i >= 60) {
                    elapsed += ms
                    if (result.isSuspected) suspected++
                    if (result.searchMode.name == "FULL") full++
                    timings += "$scenario,$width,$height,$i,${result.status},${result.searchMode},$ms"
                }
            }
            val sorted = elapsed.sorted()
            val median = (sorted[59] + sorted[60]) / 2
            val p95 = sorted[ceil(sorted.size * .95).toInt() - 1]
            summary += "$scenario,$width,$height,${sorted.size},$median,$p95,${sorted.last()},$firstMs,$suspected,$full"
        }
    }
    File(output, "timings.csv").writeText(timings.joinToString("\n", postfix = "\n"))
    File(output, "summary.csv").writeText(summary.joinToString("\n", postfix = "\n"))
    summary.forEach(::println)

    if (args.size == 2) {
        val directory = File(args[1])
        require(directory.isDirectory)
        val replay = mutableListOf("file,width,height,repeatedFrames,temporalCandidates,lastStatus,inputUnchanged")
        for (file in directory.listFiles()!!.filter {
            it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "bmp")
        }.sortedBy { it.name }) {
            val source = ImageIO.read(file) ?: continue
            val scale = minOf(1.0, 1600.0 / maxOf(source.width, source.height))
            val width = maxOf(1, (source.width * scale).roundToInt())
            val height = maxOf(1, (source.height * scale).roundToInt())
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try { graphics.drawImage(source, 0, 0, width, height, null) } finally { graphics.dispose() }
            val pixels = image.getRGB(0, 0, width, height, null, 0, width)
            val bytes = ByteArray(pixels.size) { p ->
                val rgb = pixels[p]
                (.299 * ((rgb ushr 16) and 255) + .587 * ((rgb ushr 8) and 255) +
                    .114 * (rgb and 255)).roundToInt().toByte()
            }
            val before = bytes.copyOf()
            val buffer = ByteBuffer.wrap(bytes)
            val detector = RealtimeBandingDetector(RealtimeDetectionConfig())
            var suspected = 0
            var status = ""
            repeat(12) { i ->
                val result = detector.analyze(LumaFrame(i * 33_333_333L, width, height, buffer, width))
                if (result.isSuspected) suspected++
                status = result.status.name
            }
            check(bytes.contentEquals(before))
            check(suspected == 0) { "Frozen image generated temporal evidence: ${file.name}" }
            replay += "\"${file.name.replace("\"", "\"\"")}\",$width,$height,12,$suspected,$status,true"
        }
        File(output, "static-photo-replay.csv").writeText(replay.joinToString("\n", postfix = "\n"))
        println("Static replay: ${replay.size - 1} files; this is not real-video accuracy validation.")
    }
    println("Desktop JVM timings only; no camera, GPU, decoding, network or device latency is measured.")
}
