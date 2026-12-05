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
    fun strengthIsSummarisedIntoThreeHints() {
        assertEquals("strong", RemoteRepairConfig.strengthHint(1f))
        assertEquals("moderate", RemoteRepairConfig.strengthHint(0.5f))
        assertEquals("subtle", RemoteRepairConfig.strengthHint(0.1f))
    }

    @Test
    fun thePromptStillRepairsWhenTheDetectorIsUnsure() {
        val prompt = RemoteRepairConfig().promptFor(null, "moderate")

        assertTrue("A's 'no clear periodicity' must not stop the repair",
            prompt.contains("no clear periodicity"))
        assertTrue(prompt.contains("remove any visible"))
        assertTrue(prompt.contains("unchanged"))
    }

    @Test
    fun theDefaultPromptForbidsContentChanges() {
        val prompt = RemoteRepairConfig.DEFAULT_PROMPT.lowercase()
        assertTrue(prompt.contains("unchanged"))
        assertTrue(prompt.contains("banding"))
    }
}
