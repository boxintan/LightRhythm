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
import com.example.lightrhythm.decodePhotoPreview
import com.example.lightrhythm.savePhotoPreview
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CurtainStill(val original: Bitmap, val repaired: Bitmap?, val message: String)

internal class CurtainCaptureModel(application: Application) : AndroidViewModel(application) {
    var review by mutableStateOf<CurtainStill?>(null)
        private set
    var takingPhoto by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun beginCapture(): Boolean {
        if (takingPhoto || saving) return false
        takingPhoto = true
        message = null
        return true
    }

    fun captureFailed() {
        takingPhoto = false
        message = "拍照失败，请重试。"
    }

    fun process(file: File, selectedRegion: CurtainRegion?, rotation: Int, liveEvidence: Boolean, automatic: Boolean) {
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val original = withContext(Dispatchers.IO) {
                    val decoded = decodePhotoPreview(context, Uri.fromFile(file))
                    val longest = max(decoded.width, decoded.height)
                    if (longest <= 1600) decoded else {
                        val scale = 1600f / longest
                        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).roundToInt(),
                            (decoded.height * scale).roundToInt(), true).also { if (it !== decoded) decoded.recycle() }
                    }
                }
                review = withContext(Dispatchers.Default) {
                    assessStill(original, selectedRegion, rotation, liveEvidence, automatic)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "原始照片已保留，无法生成修复预览。"
            } finally {
                takingPhoto = false
            }
        }
    }

    fun save() {
        val fixed = review?.repaired ?: return
        if (saving) return
        saving = true
        message = null
        viewModelScope.launch {
            try {
                savePhotoPreview(getApplication<Application>(), fixed)
                message = "修复副本已保存到相册 Pictures/LightRhythm。"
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
        message = "未获得保存权限，修复预览仍可查看。"
    }

    fun resumeCamera() {
        if (saving) return
        review = null
        message = null
    }
}

private fun assessStill(
    original: Bitmap, selectedRegion: CurtainRegion?, rotation: Int, liveEvidence: Boolean, automatic: Boolean,
): CurtainStill {
    if (selectedRegion == null) return CurtainStill(original, null, "取景时未定位到幕布，已保留原始照片。")
    val sensor = original.rotated(-rotation)
    try {
        val previewRegion = selectedRegion.inSensorCoordinates(rotation)
        val sensorRegion = if (automatic) {
            CurtainLocator.locate(sensor)?.takeIf { it.isNear(previewRegion) }
                ?: return CurtainStill(original, null, "拍下的照片中无法确认同一幕布，已保留原始照片。")
        } else previewRegion
        val geometry = FrameGeometry(sensor.width, sensor.height, rotation)
        val input = CurtainFrameInput(1, 0, geometry, sensorRegion) { y, row ->
            sensor.getPixels(row, 0, geometry.width, 0, y, geometry.width, 1)
        }
        val fresh = ProjectionBandingEngine().analyze(input, still = true)
        val correction = fresh.correction?.takeIf { it.matches(input.id, geometry.height) }
            ?: return CurtainStill(original, null, fresh.message)
        if (!liveEvidence) {
            return CurtainStill(original, null, "取景时还未确认彩色横带干扰，已保留原始照片。")
        }
        val fixed = repairCurtainPhoto(sensor, sensorRegion, correction)
        val upright = fixed.rotated(rotation)
        if (upright !== fixed) fixed.recycle()
        return CurtainStill(original, upright, "已针对这张照片重新计算幕布内的修复预览。")
    } finally {
        if (sensor !== original) sensor.recycle()
    }
}

private fun Bitmap.rotated(degrees: Int): Bitmap {
    if (degrees % 360 == 0) return this
    return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, false)
}
