package com.example.lightrhythm.remote

/**
 * Swappable boundary between the app and any cloud image-repair service.
 *
 * The processor only talks to this interface, so a different provider (or a future
 * on-device model) can replace [OpenAiCompatibleClient] without touching anything else.
 */
internal fun interface RemoteRepairClient {
    /**
     * @param image JPEG bytes of the preview to repair.
     * @param hint A's detection conclusion, so the algorithm aims at the measured banding
     *   instead of guessing.
     * @param strength 0..1, forwarded as a hint; providers may ignore it.
     * @return repaired image bytes, ready to decode.
     */
    suspend fun repair(image: ByteArray, hint: RemoteRepairHint, strength: Float): ByteArray
}
