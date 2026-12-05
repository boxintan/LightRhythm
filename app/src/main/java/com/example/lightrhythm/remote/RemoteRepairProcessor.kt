package com.example.lightrhythm.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.lightrhythm.PhotoProcessor
import com.example.lightrhythm.ProcessingResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Temporary processor for the preliminary round: hands the whole photo to a vision model
 * instead of running the local banding algorithms.
 *
 * It implements the same [PhotoProcessor] boundary as the local path, so switching between
 * them is a one-line choice in [selectPhotoProcessor] and deleting this package returns the
 * app to a purely local implementation.
 */
internal class RemoteRepairProcessor(
    private val config: RemoteRepairConfig = RemoteRepairConfig.fromBuildConfig(),
    private val client: RemoteRepairClient = OpenAiCompatibleClient(config),
) : PhotoProcessor {

    override suspend fun process(source: Bitmap, strength: Float): ProcessingResult {
        if (!config.enabled) {
            return ProcessingResult.NotApplied(MESSAGE_NOT_CONFIGURED)
        }

        val jpeg = withContext(Dispatchers.IO) {
            ByteArrayOutputStream().use { out ->
                if (!source.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    return@withContext null
                }
                out.toByteArray()
            }
        } ?: return ProcessingResult.NotApplied("无法编码这张照片，未生成修复预览。")

        val repaired = try {
            client.repair(jpeg, strength)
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

    companion object {
        const val MESSAGE_NOT_CONFIGURED = "云端修复未配置，未生成修复预览。"
        private const val JPEG_QUALITY = 92
    }
}
