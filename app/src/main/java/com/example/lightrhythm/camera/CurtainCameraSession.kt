package com.example.lightrhythm.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.os.SystemClock
import android.util.Rational
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

internal data class CameraFrame(
    val id: Long,
    val sessionId: Long,
    val timestampNanos: Long,
    val receivedNanos: Long,
    val bitmap: Bitmap,
    val geometry: FrameGeometry,
    val lumaEvidence: RealtimeDetectionResult? = null,
)

internal class CurtainCameraSession(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val lumaRequest: () -> CurtainLumaRequest?,
    private val onFrame: (CameraFrame) -> Unit,
    private val onReady: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = ContextCompat.getMainExecutor(context)
    private val worker = Executors.newSingleThreadExecutor()
    private val epoch = AtomicLong()
    private val frameIds = AtomicLong()
    private val lumaProbe = CurtainLumaProbe()
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    var capture: ImageCapture? = null
        private set

    fun start(rotation: Int, portrait: Boolean) {
        stop()
        val request = epoch.get()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (request != epoch.get()) return@addListener
            try {
                val cameraProvider = future.get()
                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    onError("这台设备没有可用的后置相机。")
                    return@addListener
                }
                val analyzer = ImageAnalysis.Builder()
                    .setTargetRotation(rotation)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                        ).build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                val photo = ImageCapture.Builder().setTargetRotation(rotation).build()
                val ratio = if (portrait) Rational(3, 4) else Rational(4, 3)
                val group = UseCaseGroup.Builder().setViewPort(ViewPort.Builder(ratio, rotation).build())
                    .addUseCase(analyzer).addUseCase(photo).build()
                cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
                provider = cameraProvider
                analysis = analyzer
                capture = photo
                analyzer.setAnalyzer(worker) { image -> readFrame(image, request) }
                onReady(true)
            } catch (_: Exception) {
                onError("相机启动失败，请检查权限或重新打开相机。")
            }
        }, main)
    }

    private fun readFrame(image: ImageProxy, request: Long) {
        val received = SystemClock.elapsedRealtimeNanos()
        val frame = try {
            if (request != epoch.get()) return
            val crop = Rect(image.cropRect)
            val rotation = image.imageInfo.rotationDegrees
            val timestamp = image.imageInfo.timestamp
            val luminance = readLuma(image, crop, rotation, timestamp)
            val bitmap = boundPreview(image.toBitmap(), crop)
            CameraFrame(frameIds.incrementAndGet(), request, timestamp, received, bitmap,
                FrameGeometry(bitmap.width, bitmap.height, rotation), luminance)
        } catch (_: Exception) {
            main.execute {
                if (request == epoch.get()) onError("无法读取相机画面，请重新打开相机。")
            }
            return
        } finally {
            image.close()
        }
        if (request == epoch.get()) onFrame(frame)
    }

    private fun readLuma(image: ImageProxy, crop: Rect, rotation: Int, timestamp: Long): RealtimeDetectionResult? {
        val settings = lumaRequest() ?: return null
        if (image.format != ImageFormat.YUV_420_888) return null
        val plane = image.planes.firstOrNull() ?: return null
        val input = LumaFrame(timestamp, image.width, image.height, plane.buffer.duplicate(),
            plane.rowStride, plane.pixelStride, streamId = settings.revision)
        return try {
            lumaProbe.analyze(input, FrameRegion(crop.left, crop.top, crop.right, crop.bottom),
                settings.region.inSensorCoordinates(rotation))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun isCurrent(frame: CameraFrame): Boolean = frame.sessionId == epoch.get()

    fun stop() {
        epoch.incrementAndGet()
        val analyzer = analysis
        val photo = capture
        analyzer?.clearAnalyzer()
        if (analyzer != null && photo != null) provider?.unbind(analyzer, photo)
        analysis = null
        capture = null
        onReady(false)
    }

    fun close() {
        stop()
        worker.shutdown()
    }

    private fun boundPreview(source: Bitmap, crop: Rect): Bitmap {
        val cropped = if (crop == Rect(0, 0, source.width, source.height)) source
            else Bitmap.createBitmap(source, crop.left, crop.top, crop.width(), crop.height())
        if (cropped !== source) source.recycle()
        val longest = max(cropped.width, cropped.height)
        if (longest <= 640) return cropped
        val scale = 640f / longest
        return Bitmap.createScaledBitmap(cropped, (cropped.width * scale).roundToInt(),
            (cropped.height * scale).roundToInt(), true).also { if (it !== cropped) cropped.recycle() }
    }
}
