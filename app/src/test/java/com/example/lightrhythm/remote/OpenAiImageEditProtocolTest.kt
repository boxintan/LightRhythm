package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiImageEditProtocolTest {

    @Test
    fun multipartCarriesEveryFieldAndTheImage() {
        val image = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0x03)

        val body = OpenAiImageEditProtocol.multipartBody(
            boundary = "BOUND",
            fields = mapOf("model" to "gpt-image-1", "prompt" to "remove banding"),
            imageBytes = image,
        )

        val text = String(body, Charsets.ISO_8859_1)
        assertTrue(text.contains("--BOUND\r\n"))
        assertTrue(text.contains("name=\"model\"\r\n\r\n gpt-image-1".replace(" ", "")) || text.contains("name=\"model\"\r\n\r\ngpt-image-1"))
        assertTrue(text.contains("name=\"prompt\"\r\n\r\nremove banding"))
        assertTrue(text.contains("filename=\"photo.jpg\""))
        assertTrue(text.contains("Content-Type: image/jpeg"))
        assertTrue(text.endsWith("--BOUND--\r\n"))
        assertTrue("image bytes must be embedded verbatim", text.contains(String(image, Charsets.ISO_8859_1)))
    }

    @Test
    fun multipartHonoursACustomFileName() {
        val body = OpenAiImageEditProtocol.multipartBody(
            boundary = "B",
            fields = emptyMap(),
            imageBytes = byteArrayOf(1),
            fileName = "preview.png",
            mimeType = "image/png",
        )

        val text = String(body, Charsets.ISO_8859_1)
        assertTrue(text.contains("filename=\"preview.png\""))
        assertTrue(text.contains("Content-Type: image/png"))
    }

    @Test
    fun parsesBase64Payload() {
        val json = """{"created":1,"data":[{"b64_json":"aW1hZ2U="}]}"""

        assertEquals("aW1hZ2U=", OpenAiImageEditProtocol.parseImageBase64(json))
    }

    @Test
    fun parsesUrlPayload() {
        val json = """{"data":[{"url":"https://example.test/a.png"}]}"""

        assertEquals("https://example.test/a.png", OpenAiImageEditProtocol.parseImageUrl(json))
    }

    @Test
    fun toleratesWhitespaceAroundTheColon() {
        val json = "{ \"data\" : [ { \"b64_json\" :  \"abc\" } ] }".replace(": ", " : ")

        assertEquals("abc", OpenAiImageEditProtocol.parseImageBase64(json))
    }

    @Test
    fun returnsNullWhenTheFieldIsAbsent() {
        assertNull(OpenAiImageEditProtocol.parseImageBase64("""{"error":"quota"}"""))
        assertNull(OpenAiImageEditProtocol.parseImageBase64(""))
        assertNull(OpenAiImageEditProtocol.parseImageUrl("""{"data":[{"b64_json":"x"}]}"""))
    }

    @Test
    fun unescapesSimpleSequences() {
        val json = """{"b64_json":"a\nb\tc\"d"}"""

        assertEquals("a\nb\tc\"d", OpenAiImageEditProtocol.parseImageBase64(json))
    }
}
