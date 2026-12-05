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
    fun parseImageBase64(json: String): String? = extractStringField(json, "b64_json")

    /** Returns `data[0].url`, or null when the response has none. */
    fun parseImageUrl(json: String): String? = extractStringField(json, "url")

    /**
     * Pulls the first `"name":"value"` occurrence and unescapes the common sequences.
     * Base64 payloads contain no quotes, so this stays safe for the field we actually read.
     */
    private fun extractStringField(json: String, name: String): String? {
        val keyIndex = json.indexOf("\"$name\"")
        if (keyIndex < 0) return null
        val colon = json.indexOf(':', keyIndex + name.length + 2)
        if (colon < 0) return null
        var index = colon + 1
        while (index < json.length && json[index].isWhitespace()) index++
        if (index >= json.length || json[index] != '"') return null
        index++

        val value = StringBuilder()
        while (index < json.length) {
            val ch = json[index]
            when {
                ch == '"' -> return value.toString()
                ch == '\\' && index + 1 < json.length -> {
                    when (val next = json[index + 1]) {
                        'n' -> value.append('\n')
                        't' -> value.append('\t')
                        'r' -> value.append('\r')
                        'u' -> {
                            if (index + 5 < json.length) {
                                val code = json.substring(index + 2, index + 6).toIntOrNull(16)
                                if (code != null) value.append(code.toChar())
                                index += 4
                            }
                        }
                        else -> value.append(next)
                    }
                    index += 2
                }
                else -> {
                    value.append(ch)
                    index++
                }
            }
        }
        return null
    }
}
