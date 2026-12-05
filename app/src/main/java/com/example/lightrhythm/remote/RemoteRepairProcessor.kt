package com.example.lightrhythm.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.lightrhythm.PhotoProcessor
import com.example.lightrhythm.ProcessingResult
import com.example.lightrhythm.detection.detectBanding
import com.example.lightrhythm.model.BandingResult
import com.example.lightrhythm.model.BandingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Temporary repair algorithm for the preliminary round.
 *
 * Flow: A's detector runs first on the photo; when it reports banding, its conclusion is
 * summarised into a [RemoteRepairHint] and handed to the cloud model together with the image.
 * The model is the "new algorithm" in this round; B's local repairer is deliberately not
 * called here and remains available for the later switch back.
 *
 * A's raw row arrays never leave the device — only the measured conclusion does.
 *
 * It implements the same [PhotoProcessor] boundary as the local path, so switching between
 * them is a one-line choice in [selectPhotoProcessor] and deleting this package returns the
 * app to a purely local implementation.
 */
internal class RemoteRepairProcessor(
    private val config: RemoteRepairConfig = RemoteRepairConfig.fromBuildConfig(),
    private val client: RemoteRepairClient = clientFor(config),
    private val detect: (Bitmap) -> BandingResult = ::detectBanding,
) : PhotoProcessor {

    override suspend fun process(source: Bitmap, strength: Float): ProcessingResult {
        if (config.usesBannedVolcengineModel) {
            return ProcessingResult.NotApplied(MESSAGE_PRO_BANNED)
        }
        if (!config.enabled) {
            return ProcessingResult.NotApplied(MESSAGE_NOT_CONFIGURED)
        }
        if (strength <= 0f) {
            return ProcessingResult.NotApplied("修复强度为零，未生成修复预览。")
        }

        val context = currentCoroutineContext()
        val detection = detect(source)
        context.ensureActive()
        val hint = RemoteRepairHint.from(detection)
            ?: return ProcessingResult.NotApplied(messageFor(detection.status))

        val jpeg = withContext(Dispatchers.IO) {
            ByteArrayOutputStream().use { out ->
                if (!source.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    return@withContext null
                }
                out.toByteArray()
            }
        } ?: return ProcessingResult.NotApplied("无法编码这张照片，未生成修复预览。")

        val repaired = try {
            client.repair(jpeg, hint, strength)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ProcessingResult.NotApplied("云端修复失败，请检查网络或接口配置后重试。")
        }

        val bitmap = BitmapFactory.decodeByteArray(repaired, 0, repaired.size)
            ?: return ProcessingResult.NotApplied("云端返回的图片无法解码，未生成修复预览。")
        if (bitmap === source) {
            return ProcessingResult.NotApplied("云端修复未返回新图片，未生成修复预览。")
        }
        return ProcessingResult.Preview(bitmap)
    }

    private fun messageFor(status: BandingStatus): String = when (status) {
        BandingStatus.NO_CLEAR_PERIODICITY -> "未发现明确的周期性横纹，未调用云端修复。"
        BandingStatus.LOW_AMPLITUDE -> "横纹幅度过低，未调用云端修复。"
        BandingStatus.INCONSISTENT_REGIONS -> "横纹在画面各区域不一致，未调用云端修复。"
        BandingStatus.INSUFFICIENT_DATA -> "画面数据不足，无法判断横纹，未调用云端修复。"
        else -> "未检测到可修复的横纹，未调用云端修复。"
    }

    companion object {
        const val MESSAGE_NOT_CONFIGURED = "云端修复未配置，未生成修复预览。"
        const val MESSAGE_PRO_BANNED = "pro 模型已禁用，请在 local.properties 中改用 flash 模型。"
        private const val JPEG_QUALITY = 92
    }
}
