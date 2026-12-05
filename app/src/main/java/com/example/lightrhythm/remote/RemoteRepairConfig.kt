package com.example.lightrhythm.remote

import com.example.lightrhythm.BuildConfig

internal enum class RemoteRepairProvider {
    /** OpenAI-compatible multipart `{baseUrl}/images/edits`. */
    OPENAI,

    /** Volcengine Ark JSON `{baseUrl}/images/generations`. */
    VOLCENGINE,
}

/**
 * Temporary cloud-repair settings for the preliminary round.
 *
 * This whole package is meant to be deleted once a proper algorithm replaces it: nothing
 * outside it depends on the remote path except the one-line processor choice.
 *
 * Values come from `local.properties` (git-ignored) through BuildConfig, so no key is ever
 * committed. When either the base URL or the key is blank the module stays disabled and the
 * local algorithms keep being used.
 */
internal data class RemoteRepairConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "gpt-image-1",
    val provider: RemoteRepairProvider = RemoteRepairProvider.OPENAI,
    val prompt: String = DEFAULT_PROMPT,
    val timeoutMillis: Int = 120_000,
) {
    val enabled: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    /** Endpoint for OpenAI-compatible image edits. */
    val editsUrl: String
        get() = baseUrl.trimEnd('/') + "/images/edits"

    /** Endpoint for Volcengine Ark image generation/editing. */
    val generationsUrl: String
        get() = baseUrl.trimEnd('/') + "/images/generations"

    /**
     * The instruction sent to the model.
     *
     * Written in Chinese for Doubao/Seedream, and phrased as an edit command in the first
     * sentence: without that, the model tends to describe or lightly re-render the photo
     * instead of removing the banding. The strength slider is deliberately not mentioned —
     * a "subtle" hint can talk the model out of editing at all.
     */
    fun promptFor(hint: RemoteRepairHint?): String {
        val measurement = hint?.let {
            "检测结果：${it.chineseDescription}。请只修复这些横纹，不要保留任何条纹。"
        } ?: "检测没有给出明确结论；请自行检查整张图片，去除所有可见的水平频闪横纹。"
        return "${prompt.trimEnd()} $measurement"
    }

    companion object {
        const val DEFAULT_PROMPT =
            "这是一张需要修复的照片。请直接输出修复后的图片，不要描述、识别或分析图片内容。" +
                "画面中存在拍摄屏幕或 LED 时产生的水平频闪横纹，表现为周期性的明暗条纹或偏红、偏蓝的彩色条纹。" +
                "请彻底去除这些横纹，使受影响区域恢复均匀；除此之外，保持场景内容、构图、文字、人脸和边缘不变。"

        const val DEFAULT_OPENAI_MODEL = "gpt-image-1"
        const val DEFAULT_VOLCENGINE_MODEL = "doubao-seedream-5-0-pro-260628"

        fun fromBuildConfig(): RemoteRepairConfig {
            val provider = providerFrom(BuildConfig.REMOTE_REPAIR_PROVIDER)
            return RemoteRepairConfig(
                baseUrl = BuildConfig.REMOTE_REPAIR_BASE_URL,
                apiKey = BuildConfig.REMOTE_REPAIR_API_KEY,
                model = BuildConfig.REMOTE_REPAIR_MODEL.ifBlank {
                    if (provider == RemoteRepairProvider.VOLCENGINE) {
                        DEFAULT_VOLCENGINE_MODEL
                    } else {
                        DEFAULT_OPENAI_MODEL
                    }
                },
                provider = provider,
            )
        }

        private fun providerFrom(raw: String): RemoteRepairProvider =
            when (raw.trim().lowercase()) {
                "volcengine", "volces", "ark", "doubao" -> RemoteRepairProvider.VOLCENGINE
                else -> RemoteRepairProvider.OPENAI
            }
    }
}
