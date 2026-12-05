package com.example.lightrhythm.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal client for services that expose the OpenAI images-edit shape.
 *
 * Uses HttpURLConnection on purpose: the module must be deleteable without leaving a
 * networking dependency behind, and the app does not otherwise depend on one.
 */
internal class OpenAiCompatibleClient(
    private val config: RemoteRepairConfig,
) : RemoteRepairClient {

    override suspend fun repair(image: ByteArray, hint: RemoteRepairHint, strength: Float): ByteArray =
        withContext(Dispatchers.IO) {
            require(config.enabled) { "Remote repair is not configured" }
            val context = currentCoroutineContext()

            val boundary = "----lightrhythm" + BOUNDARY_COUNTER.incrementAndGet()
            val strengthHint = if (strength >= 0.75f) "strong" else if (strength >= 0.4f) "moderate" else "subtle"
            val body = OpenAiImageEditProtocol.multipartBody(
                boundary = boundary,
                fields = mapOf(
                    "model" to config.model,
                    "prompt" to config.promptFor(hint, strengthHint),
                    "n" to "1",
                    "response_format" to "b64_json",
                ),
                imageBytes = image,
            )

            val connection = (URL(config.editsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = config.timeoutMillis
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            try {
                connection.outputStream.use { it.write(body) }
                context.ensureActive()
                val status = connection.responseCode
                val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    .orEmpty()
                context.ensureActive()

                if (status !in 200..299) {
                    throw IllegalStateException("HTTP $status: ${text.take(300)}")
                }

                val encoded = OpenAiImageEditProtocol.parseImageBase64(text)
                    ?: throw IllegalStateException("Response contained no b64_json: ${text.take(200)}")
                Base64.getDecoder().decode(encoded)
            } finally {
                connection.disconnect()
            }
        }

    private companion object {
        val BOUNDARY_COUNTER = AtomicLong(0)
    }
}
