package com.example.lightrhythm.remote

import com.example.lightrhythm.BandingPhotoProcessor
import com.example.lightrhythm.PhotoProcessor

/**
 * The only place the app decides between the temporary cloud path and the local algorithms.
 *
 * Cloud repair is used only when `local.properties` supplied both a base URL and a key
 * (see [RemoteRepairConfig]); otherwise the app behaves exactly as before. Removing this
 * module means deleting the `remote` package and restoring the one line in PhotoViewModel.
 */
internal fun selectPhotoProcessor(
    config: RemoteRepairConfig = RemoteRepairConfig.fromBuildConfig(),
): PhotoProcessor = if (config.enabled) RemoteRepairProcessor(config) else BandingPhotoProcessor

/** Picks the wire format. Adding a provider means adding one branch and one client file. */
internal fun clientFor(config: RemoteRepairConfig): RemoteRepairClient = when (config.provider) {
    RemoteRepairProvider.OPENAI -> OpenAiCompatibleClient(config)
    RemoteRepairProvider.VOLCENGINE -> VolcengineImageClient(config)
    RemoteRepairProvider.QWEN -> QwenImageClient(config)
}
