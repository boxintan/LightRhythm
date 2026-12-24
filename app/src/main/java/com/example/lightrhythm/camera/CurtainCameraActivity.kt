package com.example.lightrhythm.camera

import android.Manifest
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.lightrhythm.BuildConfig
import com.example.lightrhythm.model.RealtimeDetectionStatus
import com.example.lightrhythm.restoration.BandGainHistory
import com.example.lightrhythm.restoration.PreviewRestoration
import com.example.lightrhythm.rhythmBackground
import com.example.lightrhythm.ui.theme.LightRhythmTheme
import com.example.lightrhythm.ui.theme.RhythmPalette as Palette
import com.example.lightrhythm.ui.theme.enableRhythmEdgeToEdge
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot

internal const val HAS_BAND_COMPARISON = BuildConfig.CONTEST_BUILD || BuildConfig.BAND_MODEL_LAB

internal fun CurtainFrameRequest.estimatePreview(
    pixels: IntArray, width: Int, height: Int, region: CurtainRegion?, allowLuma: Boolean, moireEvidence: Boolean,
): PreviewRestoration? = PreviewRestoration.estimate(
    pixels, width, height, region?.let { it::weight }, allowLuma, moireEvidence, useBandModel = useBandModel,
)

class CurtainCameraActivity : ComponentActivity() {
    private val captureModel: CurtainCaptureModel by viewModels()
    private var preview: CurtainPreview? = null
    private lateinit var session: CurtainCameraSession
    private var authorized by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var geometry by mutableStateOf<FrameGeometry?>(null)
    private var zoom by mutableStateOf<CurtainZoom?>(null)
    private var preferredZoom = 1f
    private var zoomStable by mutableStateOf(true)
    private var zoomRevision = 0L
    private var manualRegion by mutableStateOf<CurtainRegion?>(null)
    private var automaticRegion by mutableStateOf<CurtainRegion?>(null)
    private var editingRegion by mutableStateOf(false)
    private var showCorrected by mutableStateOf(true)
    private var bandModelSelected by mutableStateOf(HAS_BAND_COMPARISON)
    private var detectionMessage by mutableStateOf(SEARCHING)
    private var lumaMessage by mutableStateOf<String?>(null)
    private var colorMessage by mutableStateOf<String?>(null)
    private var moireMessage by mutableStateOf<String?>(null)
    private var neutralSource by mutableStateOf(false)
    private var antiFlicker by mutableStateOf(AntiFlickerStatus(AntiFlickerState.UNAVAILABLE))
    private val frameSettings = AtomicReference(CurtainFrameRequest(0, null))
    internal val currentFrameRequest: CurtainFrameRequest get() = frameSettings.get()
    private val bandHistory = BandGainHistory()
    private val vividTracker = VividBandTracker()
    private var analyzedStream = -1L // Camera worker only
    private var analyzedPreviewRevision = -1L
    private var lastPostedStatus: String? = null
    private var lastPostedLumaStatus: String? = null
    private var lastPostedColorStatus: String? = null
    private var lastPostedMoireStatus: String? = null
    private var lastPostedRegion: CurtainRegion? = null
    @Volatile private var cameraActive = false
    private val permission = registerForActivityResult(RequestPermission()) { granted ->
        authorized = granted
        if (granted && cameraActive) openCamera()
        else if (!granted) error = "请允许使用相机。也可以在系统设置里开启光律的相机权限。"
    }
    private val storagePermission = registerForActivityResult(RequestPermission()) { granted ->
        if (granted) captureModel.save() else captureModel.storagePermissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableRhythmEdgeToEdge()
        val developerMode = developerCameraMode
        val glVersion = getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion
        if (glVersion >= 0x30000) preview = CurtainPreview(this) {
            runOnUiThread { error = "无法初始化取景渲染。"; closeCamera() }
        } else error = "这台设备暂时无法打开实时取景，可以返回相册处理照片。"
        savedInstanceState?.getFloatArray("curtain")?.takeIf { it.size == 8 }?.let { saved ->
            manualRegion = CurtainRegion(List(4) { CurtainPoint(saved[it * 2], saved[it * 2 + 1]) })
        }
        neutralSource = savedInstanceState?.getBoolean("neutralSource") == true
        if (HAS_BAND_COMPARISON) {
            bandModelSelected = savedInstanceState?.getBoolean("bandModelSelected", true) ?: true
            if (BuildConfig.BAND_MODEL_LAB) preview?.showBandModel(bandModelSelected)
        }
        preferredZoom = savedInstanceState?.getFloat("zoomRatio", 1f) ?: 1f
        refreshFrameRegion()
        session = CurtainCameraSession(
            this, this, ::currentFrameRequest, ::onFrame, { ready = it }, { error = it }, { antiFlicker = it },
            ::updateZoom,
        )
        setContent {
            LightRhythmTheme {
                Scaffold { insets ->
                    val review = captureModel.review
                    val reviewing = review != null
                    LaunchedEffect(reviewing) { if (reviewing) closeCamera() }
                    BackHandler(enabled = reviewing, onBack = ::returnToCamera)
                    if (review != null) ReviewContent(review, Modifier.padding(insets))
                    else if (developerMode) CameraContent(Modifier.padding(insets))
                    else StandardCameraContent(Modifier.padding(insets))
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        cameraActive = true
        authorized = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (authorized && captureModel.review == null && !captureModel.takingPhoto) openCamera()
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
        outState.putBoolean("neutralSource", neutralSource)
        if (HAS_BAND_COMPARISON) outState.putBoolean("bandModelSelected", bandModelSelected)
        outState.putFloat("zoomRatio", preferredZoom)
        manualRegion?.let { region ->
            outState.putFloatArray("curtain", region.corners.flatMap { listOf(it.x, it.y) }.toFloatArray())
        }
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    private fun openCamera() {
        if (preview == null) return
        error = null
        zoom = null
        zoomStable = true
        refreshFrameRegion()
        session.start(windowManager.defaultDisplay.rotation,
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE, preferredZoom)
    }

    private fun updateZoom(state: CurtainZoom?, failed: Boolean) {
        val prior = zoom
        zoom = state
        if (state == null) return
        preferredZoom = state.ratio
        if (failed) {
            manualRegion = null
            Toast.makeText(this, "相机未能切换到该倍率，请重试。", Toast.LENGTH_SHORT).show()
        }
        if (state.pending != (prior?.pending == true)) {
            zoomStable = false
            zoomRevision++
            refreshFrameRegion()
        }
    }

    private fun changeZoom(ratio: Float) {
        val current = zoom ?: return
        if (!ready || editingRegion || captureModel.takingPhoto || !ratio.isFinite()) return
        val target = ratio.coerceIn(current.minimum, current.maximum)
        if (abs(target - current.ratio) < .005f) return
        // A user-drawn rectangle only describes the crop in which it was drawn.
        manualRegion = null
        session.setZoomRatio(target)
    }

    private fun closeCamera() {
        session.stop()
        refreshFrameRegion()
        preview?.show(null)
        geometry = null
        moireMessage = null
    }

    private fun onFrame(frame: CameraFrame, pixels: IntArray?) {
        if (!cameraActive || !session.isCurrent(frame)) return
        val settings = currentFrameRequest
        val selection = frame.selection ?: return
        if (selection.revision != settings.revision) return
        if (selection.streamId != analyzedStream || settings.previewRevision != analyzedPreviewRevision) {
            analyzedStream = selection.streamId
            analyzedPreviewRevision = settings.previewRevision
            lastPostedStatus = null
        }
        val sensorRegion = selection.sensorRegion
        val evidence = frame.lumaEvidence?.takeIf {
            it.streamId == selection.streamId && it.timestampNs == frame.timestampNanos
        }
        val rolling = frame.rollingEvidence?.takeIf {
            val observed = it.timestampNs
            it.streamId == frame.sessionId && observed != null &&
                frame.timestampNanos - observed in 0..150_000_000L
        }
        val hasLumaEvidence = rolling?.isSuspected == true ||
            evidence?.luminanceStatus == RealtimeDetectionStatus.TEMPORAL_CANDIDATE
        val moireEvidence = frame.moireEvidence?.takeIf {
            it.streamId == frame.sessionId && it.timestampNs == frame.timestampNanos
        }
        val available = !settings.editing && preview?.showsCorrection == true &&
            SystemClock.elapsedRealtimeNanos() - frame.receivedNanos <= PREVIEW_BUDGET_NANOS
        val primary = if (!available || pixels == null) null else try {
            settings.estimatePreview(pixels, frame.geometry.width, frame.geometry.height,
                sensorRegion, hasLumaEvidence, moireEvidence?.isSuspected == true)
        } catch (_: Exception) { null }
        // Only augment an empty automatic preview. Never replace the manual selection,
        // influence the exposure search or compete with a moire/luma map.
        val vivid = if (settings.useBandModel && primary == null && available && pixels != null &&
            settings.manualRegion == null && !hasLumaEvidence && moireEvidence?.isSuspected != true &&
            SystemClock.elapsedRealtimeNanos() - frame.receivedNanos < PREVIEW_BUDGET_NANOS) {
            try {
                vividTracker.update(pixels, frame.geometry.width, frame.geometry.height,
                    frame.timestampNanos, settings.previewRevision, frame.exposureRevision)
            } catch (_: Exception) {
                vividTracker.reset()
                null
            }
        } else {
            vividTracker.reset()
            null
        }
        val restored = primary ?: vivid?.maps
        if (!cameraActive || !session.isCurrent(frame) || settings != currentFrameRequest) {
            return
        }
        val overdue = SystemClock.elapsedRealtimeNanos() - frame.receivedNanos > PREVIEW_BUDGET_NANOS
        val fixed = restored.takeUnless { overdue }
        val modelGain = if (settings.useBandModel) bandHistory.update(
            fixed?.bandDecision, frame.timestampNanos, selection.streamId, settings.previewRevision, frame.exposureRevision,
        ) else 1f
        val displayRegion = vivid?.region?.takeIf { fixed != null } ?: sensorRegion
        val uprightRegion = displayRegion?.inSensorCoordinates((360 - frame.geometry.rotation) % 360)
        preview?.show(CurtainDisplayFrame(frame, settings.previewRevision, displayRegion ?: CurtainRegion.Default,
            correction = null, restored = fixed?.let { RestoredPreview(frame.id, it, modelGain) }))
        val message = when {
            frame.adjustingZoom -> "变焦后正在重新检测"
            frame.probingExposure -> "正在比较不同快门下的横纹"
            settings.editing -> "正在调整修复范围"
            fixed?.vivid == true -> "检测到移动强彩带，B 模式可校正"
            fixed?.bandDecision != null -> "本帧检测到彩带候选，已计算 AI 修复强度"
            fixed != null -> "本帧已校正${fixed.label}"
            overdue -> "当前帧校正超时，显示原画面"
            else -> "正在分析干扰，显示原画面"
        }
        val luma = evidence.curtainStatus(rolling)
        val color = evidence.curtainColorStatus()
        val moire = moireEvidence.curtainMoireStatus()
        if (lastPostedStatus != message || lastPostedRegion != uprightRegion || lastPostedLumaStatus != luma ||
            lastPostedColorStatus != color || lastPostedMoireStatus != moire) {
            lastPostedStatus = message
            lastPostedRegion = uprightRegion
            lastPostedLumaStatus = luma
            lastPostedColorStatus = color
            lastPostedMoireStatus = moire
            runOnUiThread {
                if (cameraActive && session.isCurrent(frame) && settings == currentFrameRequest) {
                    geometry = frame.geometry
                    zoomStable = !frame.adjustingZoom
                    detectionMessage = message
                    automaticRegion = uprightRegion.takeIf { settings.manualRegion == null }
                    lumaMessage = luma
                    colorMessage = color
                    moireMessage = moire
                }
            }
        }
    }

    private fun refreshFrameRegion(editing: Boolean = false) {
        editingRegion = editing
        detectionMessage = when {
            editing -> "正在调整修复范围"
            manualRegion != null -> "正在分析框内画面"
            else -> SEARCHING
        }
        automaticRegion = null
        val previous = currentFrameRequest
        val settings = CurtainFrameRequest(
            previous.revision + 1, manualRegion, editing, neutralSource,
            zoomRevision = zoomRevision, zoomPending = zoom?.pending == true,
            previewRevision = previous.previewRevision + 1,
            useBandModel = BuildConfig.BAND_MODEL_LAB || (BuildConfig.CONTEST_BUILD && bandModelSelected),
        )
        preview?.setCorrectionRevision(settings.previewRevision)
        frameSettings.set(settings)
        lumaMessage = null
        colorMessage = null
        moireMessage = null
    }

    private fun selectBandModel(assisted: Boolean) {
        if (!HAS_BAND_COMPARISON || assisted == bandModelSelected) return
        bandModelSelected = assisted
        if (BuildConfig.CONTEST_BUILD) {
            // Reject work in flight before publishing the next mode to the camera worker.
            val next = currentFrameRequest.selectPreviewModel(assisted)
            preview?.setCorrectionRevision(next.previewRevision)
            frameSettings.set(next)
            detectionMessage = SEARCHING
        } else {
            // The lab compares gain only on a shared map, including same-frame redraws.
            preview?.showBandModel(assisted)
        }
    }

    private fun takePhoto() {
        if (!canTakePhoto()) return
        val camera = session.capture ?: return
        val current = geometry ?: return
        val settings = frameSettings.get()
        val file = captureModel.beginCapture() ?: return
        session.reserveCapture { releaseExposure ->
            if (releaseExposure == null || !cameraActive || camera !== session.capture) {
                releaseExposure?.invoke()
                captureModel.captureFailed(file)
                if (cameraActive && camera === session.capture) openCamera()
                return@reserveCapture
            }
            try {
                camera.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
                    ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                            releaseExposure()
                            captureModel.showCapture(file, settings.manualRegion, current.rotation)
                        }

                        override fun onError(exception: ImageCaptureException) {
                            releaseExposure()
                            captureModel.captureFailed(file)
                            if (cameraActive && session.capture == null && !isDestroyed) openCamera()
                        }
                    })
            } catch (_: Exception) {
                releaseExposure()
                captureModel.captureFailed(file)
            }
        }
    }

    private fun returnToCamera() {
        if (captureModel.saving || captureModel.refining) return
        captureModel.resumeCamera()
        if (cameraActive && authorized) openCamera()
    }

    private fun canTakePhoto(): Boolean =
        ready && geometry != null && zoomStable && !editingRegion && !captureModel.takingPhoto

    @Composable
    private fun StandardCameraContent(modifier: Modifier) {
        BoxWithConstraints(modifier.fillMaxSize().background(Color(0xFF0B1018))) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    StandardViewfinder(Modifier.weight(1f).fillMaxHeight())
                    ShutterControls(Modifier.width(112.dp).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    StandardViewfinder(Modifier.weight(1f).fillMaxWidth())
                    ShutterControls(Modifier.fillMaxWidth().height(116.dp))
                }
            }
        }
    }

    @Composable
    private fun StandardViewfinder(modifier: Modifier) {
        Box(modifier) {
            Viewfinder(Modifier.fillMaxSize(), showOverlay = false)
            TextButton(
                onClick = ::finish,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(
                    Color(0xCC0B1018), CircleShape,
                ),
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
            ) { Text("返回") }
            if (HAS_BAND_COMPARISON) {
                BandModelSelector(Modifier.align(Alignment.TopEnd).padding(start = 84.dp, end = 8.dp, top = 8.dp))
            }
            val failure = error ?: captureModel.message
            if (!authorized || failure != null) {
                Surface(
                    Modifier.align(Alignment.Center).padding(20.dp),
                    shape = RoundedCornerShape(20.dp), color = Color(0xE6161E2A),
                    contentColor = Color.White,
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        failure?.let { Text(it) }
                        if (!authorized) {
                            Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("允许使用相机") }
                        } else if (error != null && preview != null) {
                            Button(onClick = ::openCamera) { Text("重新打开相机") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BandModelSelector(modifier: Modifier = Modifier) {
        Surface(modifier, shape = CircleShape, color = Color(0xE60B1018)) {
            Row(Modifier.widthIn(max = 200.dp).padding(horizontal = 4.dp).selectableGroup()) {
                for (assisted in listOf(false, true)) {
                    val active = assisted == bandModelSelected
                    TextButton(
                        onClick = { selectBandModel(assisted) },
                        enabled = ready && showCorrected && !editingRegion && !captureModel.takingPhoto,
                        modifier = Modifier.weight(1f).semantics { selected = active },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (active) Color(0xFFCEE5FF) else Color.Transparent,
                            contentColor = if (active) Color(0xFF0B223B) else Color.White,
                            disabledContentColor = Color.White.copy(alpha = .5f),
                        ),
                    ) { Text(if (assisted) "B AI 辅助" else "A 原算法") }
                }
            }
        }
    }

    @Composable
    private fun ShutterControls(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val enabled = canTakePhoto()
            val tint = Color.White.copy(alpha = if (enabled || captureModel.takingPhoto) 1f else .40f)
            Box(
                Modifier.size(72.dp).clip(CircleShape).border(3.dp, tint, CircleShape)
                    .clickable(enabled = enabled, role = Role.Button, onClick = ::takePhoto)
                    .semantics { contentDescription = "拍照" },
                contentAlignment = Alignment.Center,
            ) {
                if (captureModel.takingPhoto) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = tint, strokeWidth = 2.dp)
                } else {
                    Box(Modifier.size(58.dp).background(tint, CircleShape))
                }
            }
        }
    }

    @Composable
    private fun CameraContent(modifier: Modifier) {
        Column(
            modifier.fillMaxSize().rhythmBackground().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = ::finish) { Text("返回") }
                Text("实时修复", style = MaterialTheme.typography.titleLarge)
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if (maxWidth >= 540.dp && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Viewfinder(Modifier.fillMaxHeight().weight(1.2f))
                        CameraControls(Modifier.fillMaxHeight().weight(1f).verticalScroll(rememberScrollState()))
                    }
                } else {
                    val previewHeight = (maxHeight * 0.51f).coerceIn(180.dp, 460.dp)
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Viewfinder(Modifier.fillMaxWidth().height(previewHeight))
                        CameraControls(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }

    @Composable
    private fun Viewfinder(modifier: Modifier, showOverlay: Boolean = true) {
        val zoomState = zoom
        val canZoom = zoomState?.supported == true && ready && !editingRegion && !captureModel.takingPhoto
        val area = modifier.pinchCameraZoom(canZoom) { scale ->
            zoom?.let { changeZoom(it.ratio * scale) }
        }.semantics { contentDescription = "相机取景" }
        Box(
            if (showOverlay) area.clip(RoundedCornerShape(24.dp)).background(Color(0xFF101E38))
            else area.background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            preview?.let { surface ->
                AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize())
            }
            val selected = manualRegion ?: automaticRegion
            val size = geometry
            if (showOverlay && zoomStable && size != null && selected != null) {
                CurtainOverlay(
                    size, selected, draggable = manualRegion != null,
                    onAdjustmentStart = {
                        if (captureModel.takingPhoto || antiFlicker.state == AntiFlickerState.SCANNING) false
                        else {
                            refreshFrameRegion(editing = true)
                            true
                        }
                    },
                    onRegion = { manualRegion = it },
                    onAdjustmentEnd = { refreshFrameRegion() },
                )
            }
            if (authorized && !ready && error == null) {
                CircularProgressIndicator(color = Palette.Panel)
            }
            if (zoomState?.supported == true) {
                CurtainZoomControls(zoomState, canZoom, ::changeZoom, Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = 8.dp, vertical = 12.dp))
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun CameraControls(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!authorized) {
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("允许使用相机") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            captureModel.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (authorized && error != null && preview != null) {
                OutlinedButton(onClick = ::openCamera) { Text("重新打开相机") }
            }
            if (geometry != null) {
                val scanning = antiFlicker.state == AntiFlickerState.SCANNING
                if (HAS_BAND_COMPARISON) BandModelSelector()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::takePhoto,
                        enabled = canTakePhoto()) {
                        Text(if (captureModel.takingPhoto) "正在处理…" else "拍照")
                    }
                    OutlinedButton(
                        enabled = zoomStable && !captureModel.takingPhoto && !editingRegion && !scanning,
                        onClick = {
                            manualRegion = if (manualRegion == null) automaticRegion ?: CurtainRegion.Default else null
                            refreshFrameRegion()
                        },
                    ) {
                        Text(if (manualRegion == null) "手动调框" else "恢复自动定位")
                    }
                    OutlinedButton(
                        enabled = ready && !editingRegion && !captureModel.takingPhoto &&
                            antiFlicker.state != AntiFlickerState.UNAVAILABLE,
                        onClick = session::toggleAntiFlicker,
                    ) {
                        Text(if (antiFlicker.state == AntiFlickerState.PAUSED) "启用防频闪" else "暂停防频闪")
                    }
                }
                Text(when (antiFlicker.state) {
                    AntiFlickerState.UNAVAILABLE -> "当前相机不支持手动设置快门"
                    AntiFlickerState.READY -> "检测到条纹后会自动试快门"
                    AntiFlickerState.SCANNING -> "正在自动试快门，请保持构图"
                    AntiFlickerState.LOCKED -> String.format(Locale.ROOT, "快门已锁定在 %.2f 毫秒",
                        (antiFlicker.exposureNs ?: 0L) / 1_000_000.0)
                    AntiFlickerState.NO_IMPROVEMENT -> "未测到更好的快门，使用相机自动曝光"
                    AntiFlickerState.INTERRUPTED -> "已结束试扫，使用相机自动曝光"
                    AntiFlickerState.PAUSED -> "防频闪已暂停，使用相机自动曝光"
                }, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = Palette.Panel,
                    shadowElevation = 3.dp,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("修复预览", style = MaterialTheme.typography.titleMedium)
                                Text(if (showCorrected) "显示画面校正效果" else "显示当前快门拍到的画面",
                                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(
                                checked = showCorrected,
                                modifier = Modifier.semantics { contentDescription = "修复预览" },
                                onCheckedChange = {
                                    showCorrected = it
                                    preview?.showCorrection(it)
                                },
                            )
                        }
                        val previewMessage = if (showCorrected) detectionMessage else "显示当前快门的原画面"
                        Text("实时修复 · " + previewMessage, style = MaterialTheme.typography.bodyMedium)
                        lumaMessage?.let { Text("明暗检测 · " + it, style = MaterialTheme.typography.bodySmall) }
                        colorMessage?.let { Text("彩色检测 · " + it, style = MaterialTheme.typography.bodySmall) }
                        moireMessage?.let { Text("原图摩尔纹 · " + it, style = MaterialTheme.typography.bodySmall) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = neutralSource, modifier = Modifier.semantics {
                                contentDescription = "确认原画面为白色或灰色"
                            }, onCheckedChange = {
                                neutralSource = it
                                refreshFrameRegion(editingRegion)
                            })
                            Text("原画面应为白色或灰色")
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ReviewContent(review: CurtainStill, modifier: Modifier) {
        val original = captureModel.showOriginal
        val busy = captureModel.saving || captureModel.refining
        Column(modifier.fillMaxSize().rhythmBackground().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = ::returnToCamera) { Text("继续拍摄") }
                Text("拍摄结果", style = MaterialTheme.typography.titleLarge)
            }
            val image = if (original) review.original else review.repaired ?: review.original
            Surface(Modifier.fillMaxWidth().weight(1f), shape = RoundedCornerShape(22.dp), color = Palette.Panel) {
                if (image != null) {
                    Image(image.asImageBitmap(), if (original) "拍摄原图" else "拍摄修复图",
                        Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
                }
            }
            if (review.repaired != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = original, onClick = { captureModel.selectOriginal(true) },
                        enabled = !busy, label = { Text("原图") })
                    FilterChip(selected = !original, onClick = { captureModel.selectOriginal(false) },
                        enabled = !busy, label = { Text("精修图") })
                }
            }
            if (captureModel.refining) LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = ::savePreview) {
                    Text(when {
                        captureModel.saving -> "正在保存…"
                        !original -> "保存精修副本"
                        else -> "保存"
                    })
                }
                if (review.repaired == null) {
                    OutlinedButton(enabled = !busy, onClick = captureModel::refine) {
                        Text(if (captureModel.refining) "正在精修…" else "进一步修复")
                    }
                }
            }
            captureModel.message?.let { Text(it) }
        }
    }

    private fun savePreview() {
        if (Build.VERSION.SDK_INT <= 28 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else captureModel.save()
    }
}

private const val SEARCHING = "等待相机画面"

@Composable
private fun CurtainOverlay(
    geometry: FrameGeometry,
    region: CurtainRegion,
    draggable: Boolean,
    onAdjustmentStart: () -> Boolean,
    onRegion: (CurtainRegion) -> Unit,
    onAdjustmentEnd: () -> Unit,
) {
    val latestRegion by rememberUpdatedState(region)
    val outline = MaterialTheme.colorScheme.primaryContainer
    Canvas(
        Modifier.fillMaxSize().semantics {
            contentDescription = if (draggable) "可拖动四角的幕布框" else "自动定位的幕布"
        }
            .pointerInput(geometry, draggable) {
                if (!draggable) return@pointerInput
                var selected = -1
                val area = FitArea.of(size.width, size.height, geometry)
                fun finishAdjustment() {
                    if (selected >= 0) onAdjustmentEnd()
                    selected = -1
                }
                detectDragGestures(
                    onDragStart = { position ->
                        val distances = latestRegion.corners.map {
                            val point = area.toView(it)
                            hypot(position.x - point.x, position.y - point.y)
                        }
                        selected = distances.indices.minBy { distances[it] }
                            .takeIf { distances[it] <= 32.dp.toPx() } ?: -1
                        if (selected >= 0 && !onAdjustmentStart()) selected = -1
                    },
                    onDragEnd = ::finishAdjustment,
                    onDragCancel = ::finishAdjustment,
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
        if (draggable) points.forEach {
            val center = Offset(it.x, it.y)
            drawCircle(Color.Black, 9.dp.toPx(), center)
            drawCircle(outline, 7.dp.toPx(), center)
        }
    }
}
