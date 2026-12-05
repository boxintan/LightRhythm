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
    fun thePromptStillRepairsWhenTheDetectorIsUnsure() {
        val prompt = RemoteRepairConfig().promptFor(null)

        assertTrue("a null hint must not stop the repair", prompt.contains("检测没有给出明确结论"))
        assertTrue(prompt.contains("去除所有可见的水平频闪横纹"))
        assertTrue(prompt.contains("保持不变"))
    }

    @Test
    fun theDefaultPromptForbidsContentChanges() {
        val prompt = RemoteRepairConfig.DEFAULT_PROMPT

        assertTrue(prompt.contains("保持不变"))
        assertTrue(prompt.contains("横纹"))
        assertTrue("the edit task must be explicit", prompt.contains("直接输出修复后的图片"))
        assertTrue(prompt.contains("不要描述、识别或分析"))
    }
}
