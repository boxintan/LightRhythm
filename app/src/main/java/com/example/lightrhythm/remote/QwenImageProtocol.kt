package com.example.lightrhythm.remote

/**
 * Request/response shaping for the DashScope-style multimodal generation endpoint used by
 * Qwen-Image.
 *
 * Unlike Ark, the payload nests the image and the instruction inside
 * `input.messages[].content`, and the response carries an image **URL** rather than base64:
 *
 * `{"output":{"choices":[{"message":{"content":[{"image":"https://..."}]}}]}}`
 *
 * The URL is valid for 24 hours, so the client downloads it immediately.
 */
internal object QwenImageProtocol {

    fun requestBody(
        model: String,
        prompt: String,
        imageDataUri: String,
        size: String? = null,
        promptExtend: Boolean = true,
    ): String = buildString {
        append('{')
        append("\"model\":").append(ImageApiJson.quoted(model)).append(',')
        append("\"input\":{\"messages\":[{\"role\":\"user\",\"content\":[")
        append("{\"image\":").append(ImageApiJson.quoted(imageDataUri)).append("},")
        append("{\"text\":").append(ImageApiJson.quoted(prompt)).append("}")
        append("]}]},")
        append("\"parameters\":{\"prompt_extend\":").append(promptExtend)
        append(",\"watermark\":false")
        size?.let { append(",\"size\":").append(ImageApiJson.quoted(it)) }
        append('}')
        append('}')
    }

    /** Returns the generated image URL from the first content item that has one. */
    fun parseImageUrl(json: String): String? = ImageApiJson.stringField(json, "image")
}
