package com.example.lightrhythm.remote

/**
 * Request/response shaping for Volcengine Ark `POST /api/v3/images/generations`.
 *
 * Verified against the live endpoint on 2026-12-05 with doubao-seedream-5-0-pro-260628:
 * a `data:image/jpeg;base64,...` value in `image` is accepted as the source picture, and
 * `response_format=b64_json` returns `data[0].b64_json`.
 *
 * `watermark` is deliberately forced off — a watermark would be burned into the repaired preview.
 */
internal object VolcengineImageProtocol {

    fun requestBody(
        model: String,
        prompt: String,
        imageDataUri: String,
        size: String,
        watermark: Boolean = false,
    ): String = buildString {
        append('{')
        append("\"model\":").append(ImageApiJson.quoted(model)).append(',')
        append("\"prompt\":").append(ImageApiJson.quoted(prompt)).append(',')
        append("\"image\":").append(ImageApiJson.quoted(imageDataUri)).append(',')
        append("\"response_format\":\"b64_json\",")
        append("\"size\":").append(ImageApiJson.quoted(size)).append(',')
        append("\"stream\":false,")
        append("\"watermark\":").append(watermark)
        append('}')
    }

    fun imageDataUri(jpeg: ByteArray): String =
        "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpeg)

    /** Returns the base64 payload of `data[0].b64_json`, or null when the response has none. */
    fun parseImageBase64(json: String): String? = ImageApiJson.stringField(json, "b64_json")
}
