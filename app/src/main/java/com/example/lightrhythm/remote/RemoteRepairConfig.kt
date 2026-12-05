package com.example.lightrhythm.remote

import com.example.lightrhythm.BuildConfig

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
    val prompt: String = DEFAULT_PROMPT,
    val timeoutMillis: Int = 120_000,
) {
    val enabled: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    /** Endpoint for OpenAI-compatible image edits. */
    val editsUrl: String
        get() = baseUrl.trimEnd('/') + "/images/edits"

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

        fun fromBuildConfig(): RemoteRepairConfig = RemoteRepairConfig(
            baseUrl = BuildConfig.REMOTE_REPAIR_BASE_URL,
            apiKey = BuildConfig.REMOTE_REPAIR_API_KEY,
            model = BuildConfig.REMOTE_REPAIR_MODEL.ifBlank { "gpt-image-1" },
        )
    }
}
