package com.example.lightrhythm.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * Client for Volcengine Ark's synchronous image generation/editing endpoint.
 *
 * Unlike the OpenAI-shaped client this sends JSON, not multipart, and asks for a pixel size
 * derived from the photo so the returned preview keeps its aspect ratio.
 */
internal class VolcengineImageClient(
    private val config: RemoteRepairConfig,
) : RemoteRepairClient {

    override suspend fun repair(image: ByteArray, hint: RemoteRepairHint?, strength: Float): ByteArray =
        withContext(Dispatchers.IO) {
            require(config.enabled) { "Remote repair is not configured" }
            val context = currentCoroutineContext()

            val size = JpegSize.parse(image)
                ?.let { VolcengineSize.fit(it.width, it.height) }
                ?: "2K"
            val body = VolcengineImageProtocol.requestBody(
                model = config.model,
                prompt = config.promptFor(hint, RemoteRepairConfig.strengthHint(strength)),
                imageDataUri = VolcengineImageProtocol.imageDataUri(image),
                size = size,
            )

            val connection = (URL(config.generationsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = config.timeoutMillis
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            try {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                context.ensureActive()
                val status = connection.responseCode
                val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    .orEmpty()
                context.ensureActive()

                if (status !in 200..299) {
                    throw IllegalStateException("HTTP $status: ${text.take(300)}")
                }

                val encoded = VolcengineImageProtocol.parseImageBase64(text)
                    ?: throw IllegalStateException("Response contained no b64_json: ${text.take(200)}")
                Base64.getDecoder().decode(encoded)
            } finally {
                connection.disconnect()
            }
        }
}
