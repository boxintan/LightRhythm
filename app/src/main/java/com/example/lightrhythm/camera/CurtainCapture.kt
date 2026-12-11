package com.example.lightrhythm.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.lightrhythm.decodePhoto
import com.example.lightrhythm.decodePhotoPreview
import com.example.lightrhythm.restoration.restoreBitmap
import com.example.lightrhythm.saveCameraPhoto
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CurtainStill(
    val source: File,
    val original: Bitmap?,
    val region: CurtainRegion?,
    val rotation: Int,
    val repaired: Bitmap? = null,
) {
    val refinedFile: File get() = File(source.parentFile, "${source.nameWithoutExtension}-refined.png")
}

internal class CurtainCaptureModel(application: Application) : AndroidViewModel(application) {
    var review by mutableStateOf<CurtainStill?>(null)
        private set
    var takingPhoto by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var refining by mutableStateOf(false)
        private set
    var showOriginal by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private var captureFile: File? = null

    fun beginCapture(): File? {
        if (takingPhoto || review != null) return null
        message = null
        val folder = File(getApplication<Application>().cacheDir, "camera-captures")
        val file = try {
            check(folder.isDirectory || folder.mkdirs())
            File.createTempFile("capture-", ".jpg", folder)
        } catch (_: Exception) {
            message = "无法创建照片，请检查手机存储空间。"
            return null
        }
        captureFile = file
        takingPhoto = true
        return file
    }

    fun captureFailed(file: File) {
        file.delete()
        if (captureFile != file) return
        captureFile = null
        takingPhoto = false
        message = "拍照失败，请重试。"
    }

    fun showCapture(file: File, selectedRegion: CurtainRegion?, rotation: Int) {
        if (captureFile != file) {
            file.delete()
            return
        }
        viewModelScope.launch {
            try {
                val original = withContext(Dispatchers.IO) {
                    decodePhotoPreview(getApplication<Application>(), Uri.fromFile(file))
                }
                review = CurtainStill(file, original, selectedRegion, rotation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                review = CurtainStill(file, null, selectedRegion, rotation)
                message = "无法显示预览，仍可保存刚拍的照片。"
            } finally {
                takingPhoto = false
            }
        }
    }

    fun selectOriginal(original: Boolean) {
        showOriginal = original
    }

    fun refine() {
        val still = review ?: return
        if (saving || refining || still.repaired != null) return
        refining = true
        message = null
        val output = still.refinedFile
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val label = withContext(Dispatchers.Default) { refineStill(context, still, output) }
                if (label == null) {
                    message = "未发现可进一步修复的条纹。可以保存原图。"
                    return@launch
                }
                val repaired = withContext(Dispatchers.IO) { decodePhotoPreview(context, Uri.fromFile(output)) }
                showOriginal = false
                review = still.copy(repaired = repaired)
                message = "精修完成 · ${label}"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                message = "照片尺寸过大，精修未完成。可以保存原图。"
            } catch (_: Exception) {
                message = "精修失败，可以重试或保存原图。"
            } finally {
                if (review?.repaired == null) output.delete()
                refining = false
            }
        }
    }

    fun save() {
        val still = review ?: return
        if (saving || refining) return
        val refined = !showOriginal && still.repaired != null
        saving = true
        message = null
        viewModelScope.launch {
            try {
                saveCameraPhoto(getApplication<Application>(), if (refined) still.refinedFile else still.source, refined)
                message = if (refined) "精修副本已保存到相册。" else "照片已保存到相册。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "保存失败，请检查空间和权限后重试。"
            } finally {
                saving = false
            }
        }
    }

    fun storagePermissionDenied() {
        message = "未获得相册保存权限。"
    }

    fun resumeCamera() {
        if (saving || refining) return
        discardCapture()
        message = null
    }

    override fun onCleared() {
        discardCapture()
        super.onCleared()
    }

    private fun discardCapture() {
        review?.refinedFile?.delete()
        captureFile?.delete()
        captureFile = null
        review = null
        showOriginal = true
    }
}

private fun refineStill(context: Application, still: CurtainStill, output: File): String? {
    val original = decodePhoto(context, Uri.fromFile(still.source))
    val sensor = try {
        original.rotated(-still.rotation)
    } catch (failure: Throwable) {
        original.recycle()
        throw failure
    }
    if (sensor !== original) original.recycle()
    val restored = try {
        restoreBitmap(sensor, region = still.region?.inSensorCoordinates(still.rotation),
            sensorRows = true, colorAcrossColumns = true)
    } finally {
        sensor.recycle()
    }
    if (restored == null) return null
    val upright = try {
        restored.bitmap.rotated(still.rotation)
    } catch (failure: Throwable) {
        restored.bitmap.recycle()
        throw failure
    }
    if (upright !== restored.bitmap) restored.bitmap.recycle()
    try {
        output.outputStream().buffered().use {
            check(upright.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return restored.label
    } finally {
        upright.recycle()
    }
}

private fun Bitmap.rotated(degrees: Int): Bitmap {
    if (degrees % 360 == 0) return this
    return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, false)
}
