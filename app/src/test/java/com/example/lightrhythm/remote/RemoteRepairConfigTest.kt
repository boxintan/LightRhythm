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
    fun theDefaultPromptForbidsContentChanges() {
        val prompt = RemoteRepairConfig.DEFAULT_PROMPT.lowercase()
        assertTrue(prompt.contains("unchanged"))
        assertTrue(prompt.contains("banding"))
    }
}
