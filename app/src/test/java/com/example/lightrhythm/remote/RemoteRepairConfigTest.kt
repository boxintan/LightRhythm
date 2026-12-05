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
    fun bansProModelsOnVolcengine() {
        val config = RemoteRepairConfig(
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            apiKey = "k",
            model = "doubao-seedream-5-0-pro-260628",
            provider = RemoteRepairProvider.VOLCENGINE,
        )

        assertTrue(config.usesBannedVolcengineModel)
        assertFalse("a banned model must not reach the network", config.enabled)
        assertTrue("but the app still knows it was configured", config.configured)
    }

    @Test
    fun allowsTheFlashModel() {
        val config = RemoteRepairConfig(
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            apiKey = "k",
            model = "doubao-seedream-5-0-flash-260915",
            provider = RemoteRepairProvider.VOLCENGINE,
        )

        assertFalse(config.usesBannedVolcengineModel)
        assertTrue(config.enabled)
    }

    @Test
    fun theProBanIsScopedToVolcengine() {
        val config = RemoteRepairConfig(
            baseUrl = "https://api.test/v1",
            apiKey = "k",
            model = "some-pro-model",
            provider = RemoteRepairProvider.OPENAI,
        )

        assertFalse(config.usesBannedVolcengineModel)
    }

    @Test
    fun buildsTheGenerationsEndpoint() {
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/images/generations",
            RemoteRepairConfig(baseUrl = "https://ark.cn-beijing.volces.com/api/v3/", apiKey = "k").generationsUrl,
        )
    }

    @Test
    fun strengthIsSummarisedIntoThreeHints() {
        assertEquals("strong", RemoteRepairConfig.strengthHint(1f))
        assertEquals("moderate", RemoteRepairConfig.strengthHint(0.5f))
        assertEquals("subtle", RemoteRepairConfig.strengthHint(0.1f))
    }

    @Test
    fun theDefaultPromptForbidsContentChanges() {
        val prompt = RemoteRepairConfig.DEFAULT_PROMPT.lowercase()
        assertTrue(prompt.contains("unchanged"))
        assertTrue(prompt.contains("banding"))
    }
}
