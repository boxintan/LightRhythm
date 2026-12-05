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
    /** Address and key are present, so the cloud path is reachable. */
    val configured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    /**
     * Ark's pro models are explicitly banned for this project (team decision, 2026-12-05).
     * Any configuration that names one is refused instead of silently billing for it.
     */
    val usesBannedVolcengineModel: Boolean
        get() = provider == RemoteRepairProvider.VOLCENGINE &&
            model.contains("pro", ignoreCase = true)

    val enabled: Boolean get() = configured && !usesBannedVolcengineModel

    /** Endpoint for OpenAI-compatible image edits. */
    val editsUrl: String
        get() = baseUrl.trimEnd('/') + "/images/edits"

    /** Endpoint for Volcengine Ark image generation/editing. */
    val generationsUrl: String
        get() = baseUrl.trimEnd('/') + "/images/generations"

    /**
     * The instruction sent to the model: the fixed no-content-change rule plus what A measured.
     * Keeping both in one place makes the evidence visible in unit tests.
     */
    fun promptFor(hint: RemoteRepairHint, strengthHint: String): String =
        "${prompt.trimEnd()} The detector measured ${hint.promptDescription}. " +
            "Remove exactly that banding and nothing else. Strength: $strengthHint."

    companion object {
        const val DEFAULT_PROMPT =
            "Remove horizontal flicker banding and colour banding caused by a camera photographing " +
                "a screen or LED light. Keep every detail of the scene unchanged: text, faces, edges " +
                "and framing must stay identical."

        const val DEFAULT_OPENAI_MODEL = "gpt-image-1"
        const val DEFAULT_VOLCENGINE_MODEL = "doubao-seedream-5-0-flash-260915"

        fun strengthHint(strength: Float): String =
            if (strength >= 0.75f) "strong" else if (strength >= 0.4f) "moderate" else "subtle"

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
