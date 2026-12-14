package com.dsh

import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogKeyCheckTest {
    @Test
    fun parsesModelsOfEachProvider() {
        assertEquals(listOf("claude-sonnet-4-5", "claude-haiku-4-5"), catalogModels("anthropic", """{"data":[{"id":"claude-sonnet-4-5"},{"id":"claude-haiku-4-5"}],"has_more":false}"""))
        assertEquals(listOf("gpt-5"), catalogModels("openai", """{"object":"list","data":[{"id":"gpt-5"}]}"""))
        assertEquals(listOf("gemini-2.5-pro"), catalogModels("google", """{"models":[{"name":"models/gemini-2.5-pro"}]}"""))
        assertEquals(emptyList<String>(), catalogModels("openrouter", """{"data":{"label":"x"}}"""))
        assertEquals(emptyList<String>(), catalogModels("openai", "not json"))
    }

    @Test
    fun unknownProviderIsRejectedWithoutNetwork() = runBlocking {
        assertEquals(com.dsh.feature.runtime.KeyCheck.Bad, checkCatalogKey("openai-codex", "sk-anything"))
    }

    @Test
    fun boundedResponseTextReturnsNullOverLimitAndCapIsAtLeastOneMegabyte() {
        org.junit.Assert.assertTrue(MAX_KEY_CHECK_BODY_BYTES >= 1024 * 1024)
        val okBody = "hello".toResponseBody(null)
        assertEquals("hello", readBoundedResponseText(okBody, maxBytes = 10))
        val bigBody = "01234567890".toResponseBody(null)
        org.junit.Assert.assertNull(readBoundedResponseText(bigBody, maxBytes = 10))
    }
}
