package com.example.lightrhythm.camera

import android.Manifest
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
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
import kotlin.math.hypot

class CurtainCameraActivity : ComponentActivity() {
    private var preview: CurtainPreview? = null
    private lateinit var session: CurtainCameraSession
    private var authorized by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var geometry by mutableStateOf<FrameGeometry?>(null)
    private var region by mutableStateOf(CurtainRegion.Default)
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
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    private fun openCamera() {
        if (preview == null) return
        error = null
        session.start(windowManager.defaultDisplay.rotation,
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun closeCamera() {
        session.stop()
        preview?.show(null)
        previousGeometry = null
        geometry = null
    }

    private fun onFrame(frame: CameraFrame) {
        if (!cameraActive) return
        preview?.show(frame)
        if (previousGeometry != frame.geometry) {
            previousGeometry = frame.geometry
            runOnUiThread { if (cameraActive) geometry = frame.geometry }
        }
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
                geometry?.let { size -> CurtainOverlay(size, region) { region = it } }
                if (authorized && !ready && error == null) CircularProgressIndicator()
            }
            if (geometry != null) Text("拖动四角，让幕布框避开人物和边缘。")
        }
    }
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
