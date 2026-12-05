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
     * The instruction sent to the model: the fixed no-content-change rule plus what A measured.
     * Keeping both in one place makes the evidence visible in unit tests.
     */
    fun promptFor(hint: RemoteRepairHint?, strengthHint: String): String {
        val measurement = hint?.let {
            "The detector measured ${it.promptDescription}. Remove exactly that banding and nothing else."
        } ?: "The detector found no clear periodicity; inspect the image itself and remove any " +
            "visible flicker or colour banding."
        return "${prompt.trimEnd()} $measurement Strength: $strengthHint."
    }

    companion object {
        const val DEFAULT_PROMPT =
            "Remove horizontal flicker banding and colour banding caused by a camera photographing " +
                "a screen or LED light. Keep every detail of the scene unchanged: text, faces, edges " +
                "and framing must stay identical."

        const val DEFAULT_OPENAI_MODEL = "gpt-image-1"
        const val DEFAULT_VOLCENGINE_MODEL = "doubao-seedream-5-0-pro-260628"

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
