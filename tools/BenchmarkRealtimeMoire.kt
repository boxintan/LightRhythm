package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.math.*

/** Desktop raw-preview monitoring only: decoded data/fixture generation excluded from timings. */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "freshOutputDirectory [--manifest frames.tsv] [--photos directory]" }
    val output = File(args[0])
    require(!output.exists() && output.mkdirs())
    fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r.coerceIn(0,255) shl 16) or
        (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)
    fun input(width: Int, height: Int, pixels: IntArray): LumaFrame {
        val y = ByteBuffer.allocate(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            y.put(i, ((299 * (p ushr 16 and 255) + 587 * (p ushr 8 and 255) + 114 * (p and 255) + 500) / 1000).toByte())
        }
        return LumaFrame(0, width, height, y, width, color = ArgbColorPixels(pixels, width))
    }
    val summary = mutableListOf("scenario,measuredCalls,scanCalls,medianScanMs,p95ScanMs,maxScanMs,medianSkippedMs,suspectedCalls")
    File(output, "synthetic-frames.csv").bufferedWriter().use { report ->
        report.appendLine("scenario,index,timestampNs,status,testedCells,didScan,tiles,elapsedMs")
        for (scenario in listOf("curved-chroma", "broad-color", "neutral-slats", "clean")) {
            val width = 640; val height = 480
            val pixels = IntArray(width * height) { i ->
                val x = i % width; val y = i / width
                when (scenario) {
                    "curved-chroma" -> { val w = (18 * sin(2 * PI * (y / 15.0 + x * x / 18000.0))).roundToInt(); rgb(185 + w,185,185-w) }
                    "broad-color" -> { val w = (20 * sin(2 * PI * y / height)).roundToInt(); rgb(185+w,185,185-w) }
                    "neutral-slats" -> { val v = (140 + 60 * sin(2 * PI * y / 17)).roundToInt(); rgb(v+42,v+14,v) }
                    else -> rgb(185,185,185)
                }
            }
            val base = input(width,height,pixels)
            val monitor = RealtimeMoireMonitor()
            val scans = mutableListOf<Double>(); val skipped = mutableListOf<Double>()
            var suspected = 0
            for (i in 0 until 270) {
                val frame = base.copy(timestampNs = i * 33_333_333L)
                val start = System.nanoTime(); val result = monitor.analyze(frame)
                val ms = (System.nanoTime() - start) / 1e6
                if (i >= 90) {
                    if (result.didScan) scans += ms else skipped += ms
                    if (result.isSuspected) suspected++
                    report.appendLine("$scenario,$i,${frame.timestampNs},${result.status},${result.testedCells},${result.didScan},${result.observations.size},$ms")
                }
            }
            val sorted = scans.sorted(); val cheap = skipped.sorted()
            summary += "$scenario,180,${scans.size},${sorted[sorted.size/2]},${sorted[ceil(sorted.size*.95).toInt()-1]},${sorted.last()},${cheap[cheap.size/2]},$suspected"
        }
    }
    File(output, "summary.csv").writeText(summary.joinToString("\n", postfix="\n"))
    summary.forEach(::println)
    var option = 1
    while (option < args.size) {
        when (args[option]) {
            "--manifest" -> {
                val manifest = File(args[option+1]).canonicalFile
                val root = requireNotNull(manifest.parentFile).toPath()
                val monitor = RealtimeMoireMonitor()
                File(output,"video-frames.csv").bufferedWriter().use { report ->
                    report.appendLine("index,timestampNs,status,testedCells,totalCells,didScan,tiles,isSuspected,elapsedMs,singleFrameSuspected,heldAfterMiss,confirmationCount")
                    val lines = manifest.readLines()
                    val hasColor = lines.first()=="index\ttimestampNs\twidth\theight\tfile\tuFile\tvFile\tmatrix\trange"
                    require(hasColor || lines.first()=="index\ttimestampNs\twidth\theight\tfile")
                    for (line in lines.drop(1).filter {it.isNotBlank()}) {
                        val f = line.split('\t'); require(f.size==if(hasColor)9 else 5)
                        val width=f[2].toInt(); val height=f[3].toInt()
                        require(width in 1..8192 && height in 1..8192)
                        fun plane(relative: String, length: Int): ByteBuffer {
                            val path=File(manifest.parentFile,relative).canonicalFile
                            require(path.toPath().startsWith(root) && path.length()==length.toLong())
                            return ByteBuffer.wrap(path.readBytes()).asReadOnlyBuffer()
                        }
                        val cw=(width+1)/2; val ch=(height+1)/2
                        val color=if(hasColor) Yuv420ColorPlanes(ColorPlane(plane(f[5],cw*ch),cw),
                            ColorPlane(plane(f[6],cw*ch),cw),YuvColorMatrix.valueOf(f[7]),YuvColorRange.valueOf(f[8])) else null
                        val frame=LumaFrame(f[1].toLong(),width,height,plane(f[4],width*height),width,color=color)
                        val start=System.nanoTime(); val result=monitor.analyze(frame); val ms=(System.nanoTime()-start)/1e6
                        report.appendLine("${f[0]},${f[1]},${result.status},${result.testedCells},${result.totalCells},${result.didScan},${result.observations.size},${result.isSuspected},$ms,${result.singleFrameResult?.isSuspected},${result.heldAfterMiss},${result.confirmationCount}")
                    }
                }
            }
            "--photos" -> {
                val directory=File(args[option+1]); require(directory.isDirectory)
                File(output,"static-photo-replay.csv").bufferedWriter().use { report ->
                    report.appendLine("file,width,height,status,testedCells,tiles,isSuspected")
                    for(file in directory.listFiles()!!.filter {it.isFile && it.extension.lowercase() in setOf("jpg","jpeg","png")}.sortedBy {it.name}) {
                        val source=ImageIO.read(file) ?: continue
                        val ratio=minOf(1.0,640.0/maxOf(source.width,source.height))
                        val width=(source.width*ratio).roundToInt(); val height=(source.height*ratio).roundToInt()
                        val image=BufferedImage(width,height,BufferedImage.TYPE_INT_RGB)
                        image.createGraphics().apply {drawImage(source,0,0,width,height,null);dispose()}
                        val pixels=image.getRGB(0,0,width,height,null,0,width)
                        val base=input(width,height,pixels); val monitor=RealtimeMoireMonitor()
                        var last=monitor.analyze(base)
                        for(i in 1 until 3) last=monitor.analyze(base.copy(timestampNs=i*250_000_000L))
                        report.appendLine("\"${file.name.replace("\"","\"\"")}\",$width,$height,${last.status},${last.testedCells},${last.observations.size},${last.isSuspected}")
                    }
                }
            }
            else -> error("Unknown option ${args[option]}")
        }
        option+=2
    }
    println("Shared photo kernel; temporal confirmation only. Desktop timings exclude decoding and display.")
}
