package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenImageProtocolTest {

    @Test
    fun nestsImageAndInstructionInsideMessages() {
        val body = QwenImageProtocol.requestBody(
            model = "qwen-image-3.0-pro",
            prompt = "修复横纹",
            imageDataUri = "data:image/jpeg;base64,AAA",
            size = "1600*1200",
        )

        assertTrue(body.contains("\"model\":\"qwen-image-3.0-pro\""))
        assertTrue(body.contains("\"role\":\"user\""))
        assertTrue(body.contains("\"content\":[{\"image\":\"data:image/jpeg;base64,AAA\"},{\"text\":\"修复横纹\"}]"))
        assertTrue(body.contains("\"prompt_extend\":true"))
        assertTrue(body.contains("\"watermark\":false"))
        assertTrue(body.contains("\"size\":\"1600*1200\""))
        assertEquals("the JSON must be balanced", body.count { it == '{' }, body.count { it == '}' })
    }

    @Test
    fun parsesTheImageUrlFromTheDashScopeResponse() {
        val json = """
            {"output":{"choices":[{"finish_reason":"stop","message":{"role":"assistant",
             "content":[{"image":"https://dashscope-result.oss-cn-beijing.aliyuncs.com/a.png"}]}}]},
             "usage":{"image_count":1},"request_id":"abc"}
        """.trimIndent()

        assertEquals(
            "https://dashscope-result.oss-cn-beijing.aliyuncs.com/a.png",
            QwenImageProtocol.parseImageUrl(json),
        )
    }

    @Test
    fun returnsNullWhenTheResponseHasNoImage() {
        assertNull(QwenImageProtocol.parseImageUrl("""{"code":"InvalidApiKey","message":"bad"}"""))
        assertNull(QwenImageProtocol.parseImageUrl(""))
    }

    @Test
    fun escapesQuotesInThePrompt() {
        val body = QwenImageProtocol.requestBody(
            model = "m",
            prompt = "say \"hi\"",
            imageDataUri = "data:image/jpeg;base64,AAA",
        )

        assertTrue(body.contains("\"text\":\"say \\\"hi\\\"\""))
    }
}
