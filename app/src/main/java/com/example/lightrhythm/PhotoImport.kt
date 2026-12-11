package com.example.lightrhythm

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.lightrhythm.camera.CurtainCameraActivity
import com.example.lightrhythm.restoration.RestorationMode
import com.example.lightrhythm.ui.theme.RhythmPalette as Palette

@Composable
internal fun PhotoImportRoute(
    model: PhotoViewModel,
    modifier: Modifier = Modifier,
    headerAction: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) model.save() else model.permissionDenied()
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        uri?.let(model::select)
    }
    BackHandler(enabled = model.bitmap != null, onBack = model::returnHome)
    PhotoImportScreen(
        bitmap = model.bitmap, loading = model.loading, error = model.error,
        processing = model.processing, processingMessage = model.processingMessage,
        repairedPreview = model.repairedPreview, decodeMs = model.decodeMs,
        saving = model.saving, saveMessage = model.saveMessage, modifier = modifier,
        detecting = model.detecting, detection = model.detection, detectionError = model.detectionError,
        showOriginal = model.showOriginal, onShowOriginalChange = model::showOriginal,
        onDetectPhoto = model::detectAgain,
        neutralBackground = model.neutralBackground,
        onNeutralBackgroundChange = model::changeNeutralBackground,
        restorationMode = model.restorationMode,
        onRestorationModeChange = if (model.hasLocalRestorationModes) model::selectRestorationMode else null,
        onSelectPhoto = {
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: android.content.ActivityNotFoundException) {
                model.pickerUnavailable()
            }
        },
        onSavePhoto = {
            if (Build.VERSION.SDK_INT <= 28 && ContextCompat.checkSelfPermission(
                    context, Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else model.save()
        },
        onProcessPhoto = model::process,
        onBack = model::returnHome,
        onOpenCamera = { context.startActivity(Intent(context, CurtainCameraActivity::class.java)) },
        onDemo = {
            model.select(Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(context.packageName).appendPath(R.drawable.rhythm_demo_banding.toString()).build())
        },
        headerAction = headerAction,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoImportScreen(
    bitmap: Bitmap?, loading: Boolean, error: String?,
    onSelectPhoto: () -> Unit, modifier: Modifier = Modifier,
    processing: Boolean = false, processingMessage: String? = null,
    repairedPreview: Bitmap? = null, decodeMs: Long? = null,
    saving: Boolean = false, saveMessage: String? = null,
    onSavePhoto: () -> Unit = {},
    onProcessPhoto: () -> Unit = {},
    detecting: Boolean = false,
    detection: TimedDetectionResult? = null,
    detectionError: String? = null,
    onDetectPhoto: () -> Unit = {},
    neutralBackground: Boolean = false,
    onNeutralBackgroundChange: (Boolean) -> Unit = {},
    showOriginal: Boolean = false,
    onShowOriginalChange: (Boolean) -> Unit = {},
    onOpenCamera: (() -> Unit)? = null,
    onDemo: (() -> Unit)? = null,
    headerAction: @Composable () -> Unit = {},
    restorationMode: RestorationMode = RestorationMode.AUTO,
    onRestorationModeChange: ((RestorationMode) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    if (bitmap == null) {
        RhythmHome(loading, error, onSelectPhoto, onOpenCamera, onDemo, modifier, headerAction)
        return
    }
    val busy = loading || detecting || processing || saving
    val controls: @Composable (Modifier) -> Unit = { area ->
        Column(
            area.verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("照片修复", style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onSelectPhoto, enabled = !busy) { Text("选择照片") }
                onOpenCamera?.let { open -> TextButton(onClick = open, enabled = !busy) { Text("实时修复") } }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = neutralBackground, onCheckedChange = onNeutralBackgroundChange, enabled = !busy)
                Text("原画面应为白色或灰色（检测宽幅色带）")
            }
            OutlinedButton(onClick = onDetectPhoto, enabled = !busy) {
                Text(if (detection == null) "检测横纹" else "重新检测")
            }
            if (detecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在检测横纹…")
            }
            detectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            detection?.let { DetectionResultCard(it) }
            if (onRestorationModeChange != null) {
                var showModes by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { showModes = true }, enabled = !busy) {
                        Text("修复方式 · ${restorationMode.title}")
                    }
                    DropdownMenu(expanded = showModes, onDismissRequest = { showModes = false }) {
                        RestorationMode.entries.forEach { mode ->
                            DropdownMenuItem(text = { Text(mode.title) }, onClick = {
                                onRestorationModeChange(mode)
                                showModes = false
                            })
                        }
                    }
                }
            }
            Button(onClick = onProcessPhoto, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("生成修复预览")
            }
            if (repairedPreview != null) {
                Text("修复前后对比", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(selected = showOriginal, onClick = { onShowOriginalChange(true) },
                        enabled = !busy, label = { Text("原图") })
                    FilterChip(selected = !showOriginal, onClick = { onShowOriginalChange(false) },
                        enabled = !busy, label = { Text("修复图") })
                }
                Text(if (showOriginal) "当前显示：原图预览" else "当前显示：修复预览")
            }
            OutlinedButton(onClick = onSavePhoto, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    saving -> "正在保存…"
                    repairedPreview != null -> "保存修复副本"
                    else -> "保存预览副本"
                })
            }
            Text("保存当前预览尺寸的 PNG 副本，不覆盖原图。", style = MaterialTheme.typography.bodySmall)
            saveMessage?.let { Text(it) }
            decodeMs?.let { Text("照片读取耗时：$it ms（不含修复）") }
            processingMessage?.let { Text(it) }
            if (processing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在处理…")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    val showingRepair = repairedPreview != null && !showOriginal
    val photo = if (showOriginal) bitmap else repairedPreview ?: bitmap
    val preview: @Composable (Modifier) -> Unit = { area ->
        Surface(area, shape = RoundedCornerShape(22.dp), color = Palette.Panel) {
            Image(
                photo.asImageBitmap(), if (showingRepair) "修复预览" else "所选照片预览",
                Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit,
            )
        }
    }
    Column(
        modifier.fillMaxSize().rhythmBackground().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RhythmHeader(onBack = onBack, action = headerAction)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth >= 540.dp && maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    controls(Modifier.weight(1f).fillMaxHeight())
                    preview(Modifier.weight(1.3f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    preview(Modifier.fillMaxWidth().weight(0.42f))
                    controls(Modifier.fillMaxWidth().weight(0.58f))
                }
            }
        }
    }
}

/** Decode only a bounded preview; never overwrite the source Uri. Call off the UI thread. */
internal fun decodePhotoPreview(context: Context, uri: Uri): Bitmap = decodePhoto(context, uri, maxEdge = 1600)

/** With no edge limit, decode the original resolution. Both paths honor EXIF orientation. */
internal fun decodePhoto(context: Context, uri: Uri, maxEdge: Int? = null): Bitmap {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            if (maxEdge != null) {
                val ratio = minOf(1.0, maxEdge.toDouble() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * ratio).toInt()), maxOf(1, (info.size.height * ratio).toInt()))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    // Android 8.x fallback: sample before allocating pixels, then apply EXIF orientation.
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0) { "Unsupported image" }
    var sample = 1
    while (maxEdge != null && maxOf(options.outWidth, options.outHeight) / sample > maxEdge) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("Cannot decode image")
    // Bundled drawables have a fixed orientation and do not need EXIF parsing on Android 8.x.
    if (uri.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE && uri.authority == context.packageName) return decoded
    val orientation = resolver.openInputStream(uri)?.use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    if (matrix.isIdentity) return decoded
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
        if (it !== decoded) decoded.recycle()
    }
}
