package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolcengineImageProtocolTest {

    @Test
    fun requestCarriesEverythingArkNeedsAndNoWatermark() {
        val body = VolcengineImageProtocol.requestBody(
            model = "doubao-seedream-5-0-pro-260628",
            prompt = "remove the bands",
            imageDataUri = "data:image/jpeg;base64,AAA",
            size = "1080x1920",
        )

        assertTrue(body.contains("\"model\":\"doubao-seedream-5-0-pro-260628\""))
        assertTrue(body.contains("\"prompt\":\"remove the bands\""))
        assertTrue(body.contains("\"image\":\"data:image/jpeg;base64,AAA\""))
        assertTrue(body.contains("\"response_format\":\"b64_json\""))
        assertTrue(body.contains("\"size\":\"1080x1920\""))
        assertTrue(body.contains("\"stream\":false"))
        assertTrue("a watermark would corrupt the preview", body.contains("\"watermark\":false"))
    }

    @Test
    fun escapesQuotesBackslashesAndNewlinesInThePrompt() {
        val body = VolcengineImageProtocol.requestBody(
            model = "m",
            prompt = "say \"hi\"\nC:\\tmp\ttab",
            imageDataUri = "data:image/jpeg;base64,AAA",
            size = "960x960",
        )

        assertTrue(body.contains("\"prompt\":\"say \\\"hi\\\"\\nC:\\\\tmp\\ttab\""))
    }

    @Test
    fun buildsAJpegDataUri() {
        val uri = VolcengineImageProtocol.imageDataUri(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))

        assertEquals("data:image/jpeg;base64,/9g=", uri)
    }

    @Test
    fun parsesTheShapeTheLiveEndpointReturned() {
        // Trimmed copy of a real 2026-12-05 response; the payload is replaced with "aW1n".
        val json = """
            {"model":"doubao-seedream-5-0-pro-260628","created":1765000000,
             "data":[{"b64_json":"aW1n","size":"1024x1024","output_format":"jpeg","background":"opaque"}],
             "usage":{"generated_images":1}}
        """.trimIndent()

        assertEquals("aW1n", VolcengineImageProtocol.parseImageBase64(json))
    }

    @Test
    fun returnsNullWhenTheResponseHasNoImage() {
        assertNull(VolcengineImageProtocol.parseImageBase64("""{"error":{"message":"bad"}}"""))
        assertNull(VolcengineImageProtocol.parseImageBase64(""))
    }
}
