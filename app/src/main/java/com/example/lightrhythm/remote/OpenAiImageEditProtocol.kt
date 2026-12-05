package com.example.lightrhythm.remote

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Request/response shaping for the OpenAI-compatible `/v1/images/edits` endpoint.
 *
 * Deliberately free of Android and HTTP types so the fiddly part (multipart layout, response
 * shape) is covered by plain JVM tests. JSON is read with narrow extraction rather than a
 * parser: the fields we need are flat strings, and pulling in a JSON library for two fields
 * would be a dependency the rest of the app does not otherwise need.
 */
internal object OpenAiImageEditProtocol {

    fun multipartBody(
        boundary: String,
        fields: Map<String, String>,
        imageBytes: ByteArray,
        fileName: String = "photo.jpg",
        mimeType: String = "image/jpeg",
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(value: String) {
            out.write(value.toByteArray(StandardCharsets.UTF_8))
        }

        for ((name, value) in fields) {
            text("--$boundary\r\n")
            text("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
            text(value)
            text("\r\n")
        }

        text("--$boundary\r\n")
        text("Content-Disposition: form-data; name=\"image\"; filename=\"$fileName\"\r\n")
        text("Content-Type: $mimeType\r\n\r\n")
        out.write(imageBytes)
        text("\r\n--$boundary--\r\n")

        return out.toByteArray()
    }

    /** Returns the base64 payload of `data[0].b64_json`, or null when the response has none. */
    fun parseImageBase64(json: String): String? = ImageApiJson.stringField(json, "b64_json")

    /** Returns `data[0].url`, or null when the response has none. */
    fun parseImageUrl(json: String): String? = ImageApiJson.stringField(json, "url")
}
