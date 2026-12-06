package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRepairConfigTest {

    @Test
    fun staysDisabledWithoutUrlOrKey() {
        assertFalse(RemoteRepairConfig().enabled)
        assertFalse(RemoteRepairConfig(baseUrl = "https://api.test/v1").enabled)
        assertFalse(RemoteRepairConfig(apiKey = "sk-test").enabled)
    }

    @Test
    fun enablesOnlyWhenBothArePresent() {
        assertTrue(RemoteRepairConfig(baseUrl = "https://api.test/v1", apiKey = "sk-test").enabled)
    }

    @Test
    fun buildsTheEditsEndpoint() {
        assertEquals(
            "https://api.test/v1/images/edits",
            RemoteRepairConfig(baseUrl = "https://api.test/v1", apiKey = "k").editsUrl,
        )
        assertEquals(
            "https://api.test/v1/images/edits",
            RemoteRepairConfig(baseUrl = "https://api.test/v1/", apiKey = "k").editsUrl,
        )
    }

    @Test
    fun buildsTheGenerationsEndpoint() {
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/images/generations",
            RemoteRepairConfig(baseUrl = "https://ark.cn-beijing.volces.com/api/v3/", apiKey = "k").generationsUrl,
        )
    }

    @Test
    fun buildsTheQwenMultimodalEndpoint() {
        assertEquals(
            "https://cn-beijing.maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation",
            RemoteRepairConfig(
                baseUrl = "https://cn-beijing.maas.qianwenaiapi.com/",
                apiKey = "k",
                provider = RemoteRepairProvider.QWEN,
            ).multimodalUrl,
        )
    }

    @Test
    fun thePromptIsIndependentOfTheDetector() {
        val prompt = RemoteRepairConfig().promptText()

        assertFalse("no detection evidence must leak into the prompt", prompt.contains("检测结果"))
        assertTrue(prompt.contains("彻底修复它们"))
    }

    @Test
    fun thePromptIsAnExplicitEditCommand() {
        val prompt = RemoteRepairConfig.DEFAULT_PROMPT

        assertTrue(prompt.startsWith("这是一张需要修复的照片"))
        assertTrue(prompt.contains("直接输出修复后的图片"))
        assertTrue(prompt.contains("水平频闪横纹"))
    }
}
