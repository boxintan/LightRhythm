package com.example.lightrhythm.camera

import android.content.Context
import android.graphics.Bitmap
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
import com.example.lightrhythm.detection.RealtimeMoireResult
import com.example.lightrhythm.detection.AsyncMoireMonitor
import com.example.lightrhythm.model.ArgbColorPixels
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionResult
import com.example.lightrhythm.model.RealtimeColorResult
import com.example.lightrhythm.model.RollingLumaEvidence
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.nio.ByteBuffer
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
    val selection: CurtainFrameSelection? = null,
    val moireEvidence: RealtimeMoireResult? = null,
    val rollingEvidence: RollingLumaEvidence? = null,
    val previewColor: RealtimeColorResult? = null,
)

internal data class CurtainFrameRequest(val revision: Long, val manualRegion: CurtainRegion?, val editing: Boolean = false,
    val neutralSource: Boolean = false)
internal data class CurtainFrameSelection(val revision: Long, val streamId: Long, val sensorRegion: CurtainRegion?)

internal class CurtainCameraSession(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val regionRequest: () -> CurtainFrameRequest,
    private val onFrame: (CameraFrame) -> Unit,
    private val onReady: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = ContextCompat.getMainExecutor(context)
    private val worker = Executors.newSingleThreadExecutor()
    private val epoch = AtomicLong()
    private val frameIds = AtomicLong()
    private val lumaProbe = CurtainLumaProbe()
    private val moireWorker = AsyncMoireMonitor()
    private val regionTracker = CurtainRegionTracker()
    private var trackedRevision = -1L
    private var trackedGeometry: FrameGeometry? = null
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
                            ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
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
            val source=image.toBitmap()
            val original=if(crop==Rect(0,0,source.width,source.height)) source else
                Bitmap.createBitmap(source,crop.left,crop.top,crop.width(),crop.height()).also {source.recycle()}
            // Admit at most one background photo-detector job; copy native detail BEFORE
            // downscaling/recycling the preview. Busy frames do not allocate another snapshot.
            moireWorker.submit(timestamp,request) { nativeMoireSnapshot(original,timestamp,request) }
            val bitmap = boundPreview(original)
            val geometry = FrameGeometry(bitmap.width, bitmap.height, rotation)
            val settings = regionRequest()
            val selection = selectRegion(settings, bitmap, geometry)
            val evidence = lumaProbe.inspect(bitmap, timestamp, request, selection.streamId,
                selection.sensorRegion, settings.neutralSource, analyzeMoire = false,
                moireOverride = moireWorker.latest(timestamp, request),
                allowColorFallback = settings.manualRegion == null && !settings.editing)
            CameraFrame(frameIds.incrementAndGet(), request, timestamp, received, bitmap, geometry,
                evidence.banding, selection, evidence.moire, evidence.rollingLuma, evidence.previewColor)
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

    private fun selectRegion(
        settings: CurtainFrameRequest, bitmap: Bitmap, geometry: FrameGeometry,
    ): CurtainFrameSelection {
        if (trackedRevision != settings.revision || trackedGeometry != geometry) {
            regionTracker.reset()
            trackedRevision = settings.revision
            trackedGeometry = geometry
        }
        val region = when {
            settings.editing -> null
            settings.manualRegion != null -> settings.manualRegion.inSensorCoordinates(geometry.rotation)
            else -> regionTracker.update(CurtainLocator.locate(bitmap))
        }
        return CurtainFrameSelection(settings.revision, regionTracker.streamId, region)
    }

    fun isCurrent(frame: CameraFrame): Boolean = frame.sessionId == epoch.get()

    fun stop() {
        val next=epoch.incrementAndGet()
        moireWorker.reset(next)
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
        moireWorker.close()
    }

    private fun boundPreview(cropped: Bitmap): Bitmap {
        val longest = max(cropped.width, cropped.height)
        if (longest <= 640) return cropped
        val scale = 640f / longest
        return Bitmap.createScaledBitmap(cropped, (cropped.width * scale).roundToInt(),
            (cropped.height * scale).roundToInt(), true).also { if (it !== cropped) cropped.recycle() }
    }
}

/** Owned color snapshot for the photo algorithm, capped at the photo preview's 1600 edge.
 * Its unused Y validation plane is not computed; the moire path reads ARGB only.
 */
internal fun nativeMoireSnapshot(original: Bitmap,timestampNs: Long,streamId: Long): LumaFrame {
    val edge=max(original.width,original.height)
    val image=if(edge<=1600) original else Bitmap.createScaledBitmap(original,
        (original.width*1600.0/edge).roundToInt(),(original.height*1600.0/edge).roundToInt(),true)
    try {
        val pixels=IntArray(image.width*image.height)
        image.getPixels(pixels,0,image.width,0,0,image.width,image.height)
        return LumaFrame(timestampNs,image.width,image.height,ByteBuffer.allocate(pixels.size),image.width,
            streamId=streamId,color=ArgbColorPixels(pixels,image.width))
    } finally {if(image!==original) image.recycle()}
}
