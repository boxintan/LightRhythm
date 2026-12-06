package com.example.lightrhythm.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.CoroutineContext

/**
 * Client for Qwen-Image on the DashScope-style multimodal endpoint.
 *
 * The model returns an image URL (valid 24 h), so this client performs the second request
 * itself and hands the decoded bytes back. Network access stays on [Dispatchers.IO].
 */
internal class QwenImageClient(
    private val config: RemoteRepairConfig,
) : RemoteRepairClient {

    override suspend fun repair(image: ByteArray, strength: Float): ByteArray =
        withContext(Dispatchers.IO) {
            require(config.enabled) { "Remote repair is not configured" }
            val context = currentCoroutineContext()

            val body = QwenImageProtocol.requestBody(
                model = config.model,
                prompt = config.promptText(),
                imageDataUri = ImageDataUri.jpeg(image),
                size = JpegSize.parse(image)?.let { QwenSize.fit(it.width, it.height) },
            )

            val connection = (URL(config.multimodalUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                // prompt_extend can push a 2K edit close to two minutes; give it room.
                readTimeout = maxOf(config.timeoutMillis, 300_000)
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

                val imageUrl = QwenImageProtocol.parseImageUrl(text)
                    ?: throw IllegalStateException("Response contained no image URL: ${text.take(200)}")
                download(imageUrl, context)
            } finally {
                connection.disconnect()
            }
        }

    private fun download(url: String, context: CoroutineContext): ByteArray {
        var next = url
        repeat(6) {
            require(next.startsWith("https://")) { "Insecure image URL: $next" }
            val connection = (URL(next).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = config.timeoutMillis
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "LightRhythm")
            }
            try {
                when (val status = connection.responseCode) {
                    200 -> return connection.inputStream.use { it.readBytes() }
                    301, 302, 303, 307, 308 -> {
                        next = connection.getHeaderField("Location")
                            ?: throw IllegalStateException("Image redirect without Location")
                    }
                    else -> throw IllegalStateException("Image download HTTP $status")
                }
            } finally {
                connection.disconnect()
            }
            context.ensureActive()
        }
        throw IllegalStateException("Too many image redirects")
    }
}
