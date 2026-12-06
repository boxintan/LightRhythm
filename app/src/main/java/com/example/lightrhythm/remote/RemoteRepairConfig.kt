package com.example.lightrhythm.remote

import com.example.lightrhythm.BuildConfig

internal enum class RemoteRepairProvider {
    /** OpenAI-compatible multipart `{baseUrl}/images/edits`. */
    OPENAI,

    /** Volcengine Ark JSON `{baseUrl}/images/generations`. */
    VOLCENGINE,

    /** DashScope-style multimodal generation used by Qwen-Image. */
    QWEN,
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

    /** Endpoint for the DashScope-style Qwen-Image multimodal API. */
    val multimodalUrl: String
        get() = baseUrl.trimEnd('/') + "/api/v1/services/aigc/multimodal-generation/generation"

    /**
     * The instruction sent to the model.
     *
     * Written in Chinese for Doubao/Seedream, and phrased as an edit command in the first
     * sentence: without that, the model tends to describe or lightly re-render the photo
     * instead of removing the banding. The strength slider is deliberately not mentioned —
     * a "subtle" hint can talk the model out of editing at all. A's detection is not
     * mentioned either: the model inspects the image itself.
     */
    fun promptText(): String = prompt.trimEnd()

    companion object {
        const val DEFAULT_PROMPT =
            "这是一张需要修复的照片。请直接输出修复后的图片，" +
                "画面中存在拍摄屏幕或 LED 时产生的水平频闪横纹，" +
                "画面中存在拍摄屏幕或 LED 时产生的水平频闪横纹，" +
                "请彻底修复它们"

        const val DEFAULT_OPENAI_MODEL = "gpt-image-1"
        const val DEFAULT_VOLCENGINE_MODEL = "doubao-seedream-5-0-pro-260628"
        const val DEFAULT_QWEN_MODEL = "qwen-image-3.0-pro"

        fun fromBuildConfig(): RemoteRepairConfig {
            val provider = providerFrom(BuildConfig.REMOTE_REPAIR_PROVIDER)
            return RemoteRepairConfig(
                baseUrl = BuildConfig.REMOTE_REPAIR_BASE_URL,
                apiKey = BuildConfig.REMOTE_REPAIR_API_KEY,
                model = BuildConfig.REMOTE_REPAIR_MODEL.ifBlank {
                    when (provider) {
                        RemoteRepairProvider.VOLCENGINE -> DEFAULT_VOLCENGINE_MODEL
                        RemoteRepairProvider.QWEN -> DEFAULT_QWEN_MODEL
                        RemoteRepairProvider.OPENAI -> DEFAULT_OPENAI_MODEL
                    }
                },
                provider = provider,
            )
        }

        private fun providerFrom(raw: String): RemoteRepairProvider =
            when (raw.trim().lowercase()) {
                "volcengine", "volces", "ark", "doubao" -> RemoteRepairProvider.VOLCENGINE
                "qwen", "dashscope", "bailian", "aliyun", "maas" -> RemoteRepairProvider.QWEN
                else -> RemoteRepairProvider.OPENAI
            }
    }
}
