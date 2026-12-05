package com.example.lightrhythm.camera

import android.Manifest
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.lightrhythm.ui.theme.LightRhythmTheme
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot

class CurtainCameraActivity : ComponentActivity() {
    private var preview: CurtainPreview? = null
    private lateinit var session: CurtainCameraSession
    private var authorized by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var geometry by mutableStateOf<FrameGeometry?>(null)
    private var region by mutableStateOf(CurtainRegion.Default)
    private var confirmed by mutableStateOf(false)
    private var showCorrected by mutableStateOf(true)
    private var detectionMessage by mutableStateOf("请先框选并确认幕布")
    private val frameSettings = AtomicReference(FrameSettings(0, CurtainRegion.Default, false))
    private val liveAssessment = AtomicReference<LiveAssessment?>()
    private val engine: CurtainBandingEngine = ProjectionBandingEngine()
    private var analyzedRevision = -1L // Camera worker only
    private var analyzedGeometry: FrameGeometry? = null
    private var lastPostedStatus: String? = null
    @Volatile private var cameraActive = false
    @Volatile private var previousGeometry: FrameGeometry? = null
    private val permission = registerForActivityResult(RequestPermission()) { granted ->
        authorized = granted
        if (granted && cameraActive) openCamera()
        else if (!granted) error = "请允许使用相机。也可以在系统设置里开启光律的相机权限。"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val glVersion = getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion
        if (glVersion >= 0x30000) preview = CurtainPreview(this) {
            runOnUiThread { error = "无法初始化取景渲染。"; closeCamera() }
        } else error = "这台设备暂时无法打开实时取景，可以返回相册处理照片。"
        savedInstanceState?.getFloatArray("curtain")?.takeIf { it.size == 8 }?.let { saved ->
            region = CurtainRegion(List(4) { CurtainPoint(saved[it * 2], saved[it * 2 + 1]) })
        }
        confirmed = savedInstanceState?.getBoolean("confirmed") ?: false
        updateRegion(region, confirmed)
        session = CurtainCameraSession(this, this, ::onFrame, { ready = it }, { error = it })
        setContent {
            LightRhythmTheme {
                Scaffold { insets -> CameraContent(Modifier.padding(insets)) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        cameraActive = true
        authorized = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (authorized) openCamera()
    }

    override fun onResume() {
        super.onResume()
        preview?.onResume()
    }

    override fun onPause() {
        preview?.onPause()
        super.onPause()
    }

    override fun onStop() {
        cameraActive = false
        closeCamera()
        super.onStop()
    }

    override fun onDestroy() {
        session.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putFloatArray("curtain", region.corners.flatMap { listOf(it.x, it.y) }.toFloatArray())
        outState.putBoolean("confirmed", confirmed)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    private fun openCamera() {
        if (preview == null) return
        error = null
        updateRegion(region, confirmed)
        session.start(windowManager.defaultDisplay.rotation,
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun closeCamera() {
        session.stop()
        updateRegion(region, confirmed)
        preview?.show(null)
        previousGeometry = null
        geometry = null
    }

    private fun onFrame(frame: CameraFrame) {
        if (!cameraActive || !session.isCurrent(frame)) return
        val settings = frameSettings.get()
        if (settings.revision != analyzedRevision || analyzedGeometry != frame.geometry) {
            engine.reset()
            analyzedRevision = settings.revision
            analyzedGeometry = frame.geometry
            lastPostedStatus = null
            liveAssessment.set(null)
        }
        val sensorRegion = settings.region.inSensorCoordinates(frame.geometry.rotation)
        val analysis = if (!settings.confirmed) CurtainAnalysis("请先框选并确认幕布")
        else try {
            engine.analyze(frame.input(sensorRegion))
        } catch (_: Exception) {
            engine.reset()
            CurtainAnalysis("无法分析当前画面，显示原画面")
        }
        if (!cameraActive || !session.isCurrent(frame) || settings != frameSettings.get()) return
        val now = SystemClock.elapsedRealtimeNanos()
        val correction = analysis.correction?.takeIf {
            now - frame.receivedNanos <= PREVIEW_BUDGET_NANOS && it.matches(frame.id, frame.geometry.height)
        }
        if (correction != null) liveAssessment.set(LiveAssessment(settings.revision, now))
        else liveAssessment.set(null)
        preview?.show(CurtainDisplayFrame(frame, settings.revision, sensorRegion, correction))
        val message = if (analysis.correction != null && correction == null) "当前帧校正超时，显示原画面" else analysis.message
        if (lastPostedStatus != message) {
            lastPostedStatus = message
            runOnUiThread {
                if (cameraActive && session.isCurrent(frame) && settings == frameSettings.get()) detectionMessage = message
            }
        }
        if (previousGeometry != frame.geometry) {
            previousGeometry = frame.geometry
            runOnUiThread { if (cameraActive && session.isCurrent(frame)) geometry = frame.geometry }
        }
    }

    private fun updateRegion(next: CurtainRegion, apply: Boolean) {
        if (next != region || apply != confirmed) detectionMessage = if (apply) "正在确认色带" else "请先框选并确认幕布"
        region = next
        confirmed = apply
        val settings = FrameSettings(frameSettings.get().revision + 1, next, apply)
        frameSettings.set(settings)
        liveAssessment.set(null)
        preview?.setCorrectionRevision(settings.revision)
    }

    @Composable
    private fun CameraContent(modifier: Modifier) {
        Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = ::finish) { Text("返回") }
                Text("实时拍摄", style = MaterialTheme.typography.titleLarge)
            }
            if (!authorized) {
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("允许使用相机") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (authorized && error != null && preview != null) {
                OutlinedButton(onClick = ::openCamera) { Text("重新打开相机") }
            }
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
                preview?.let { surface ->
                    AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize())
                }
                geometry?.let { size -> CurtainOverlay(size, region) { updateRegion(it, false) } }
                if (authorized && !ready && error == null) CircularProgressIndicator()
            }
            if (geometry != null) {
                Text(detectionMessage)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { updateRegion(region, true) }, enabled = !confirmed) { Text("确认幕布") }
                    Switch(checked = showCorrected, onCheckedChange = {
                        showCorrected = it
                        preview?.showCorrection(it)
                    })
                    Text(if (showCorrected) "实时修复" else "原画面")
                }
                if (!confirmed) Text("拖动四角，让幕布框避开人物和边缘。")
            }
        }
    }

}

private data class FrameSettings(val revision: Long, val region: CurtainRegion, val confirmed: Boolean)
private data class LiveAssessment(val revision: Long, val verifiedNanos: Long)

private fun CameraFrame.input(region: CurtainRegion) =
    CurtainFrameInput(id, timestampNanos, geometry, region) { row, pixels ->
        bitmap.getPixels(pixels, 0, geometry.width, 0, row, geometry.width, 1)
    }

@Composable
private fun CurtainOverlay(geometry: FrameGeometry, region: CurtainRegion, onRegion: (CurtainRegion) -> Unit) {
    val latestRegion by rememberUpdatedState(region)
    val outline = MaterialTheme.colorScheme.primaryContainer
    Canvas(
        Modifier.fillMaxSize().semantics { contentDescription = "可拖动四角的幕布框" }
            .pointerInput(geometry) {
                var selected = -1
                val area = FitArea.of(size.width, size.height, geometry)
                detectDragGestures(
                    onDragStart = { position ->
                        val distances = latestRegion.corners.map {
                            val point = area.toView(it)
                            hypot(position.x - point.x, position.y - point.y)
                        }
                        selected = distances.indices.minBy { distances[it] }
                            .takeIf { distances[it] <= 32.dp.toPx() } ?: -1
                    },
                ) { change, _ ->
                    if (selected >= 0) {
                        change.consume()
                        onRegion(latestRegion.moveCorner(selected, area.fromView(change.position.x, change.position.y)))
                    }
                }
            },
    ) {
        val area = FitArea.of(size.width.toInt(), size.height.toInt(), geometry)
        val points = region.corners.map(area::toView)
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, Color.Black.copy(alpha = .65f), style = Stroke(5.dp.toPx()))
        drawPath(path, outline, style = Stroke(2.dp.toPx()))
        points.forEach {
            drawCircle(Color.Black, 9.dp.toPx(), Offset(it.x, it.y))
            drawCircle(outline, 7.dp.toPx(), Offset(it.x, it.y))
        }
    }
}
