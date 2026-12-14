package com.dsh.feature.settings

import com.dsh.feature.settings.ui.ProviderRow
import com.dsh.feature.settings.ui.isCatalogProviderRow
import com.dsh.feature.settings.ui.isCustomProviderId
import com.dsh.feature.settings.ui.isValidRemoteToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave56SettingsRegressionTest {

    @Test
    fun `fallback DeepSeek provider uses llm-pi-ai namespace`() {
        val providers = parseModelProviders(
            providersRaw = null,
            settingsRaw = null,
            credentialsRaw = null,
        )
        val deepseek = providers.single { it.id == "deepseek" }
        assertEquals("llm-pi-ai", deepseek.settingsNs)
        assertEquals(listOf("providers", "deepseek"), deepseek.settingsPath)
    }

    @Test
    fun `remote token validator matches RemotePairingManager rules`() {
        assertTrue(isValidRemoteToken("tok_0123456789abcdef"))
        assertTrue(isValidRemoteToken("  tok_0123456789abcdef  "))
        assertFalse(isValidRemoteToken("short_tok"))
        assertFalse(isValidRemoteToken("tok_with space_123456"))
        assertFalse(isValidRemoteToken("tok_with\nnewline_123456"))
        assertFalse(isValidRemoteToken("a".repeat(4097)))
    }

    @Test
    fun `custom- prefix is never treated as catalog provider`() {
        assertTrue(isCustomProviderId("custom-api"))
        assertTrue(isCustomProviderId("custom-openai"))
        assertFalse(isCustomProviderId("openai"))

        val customFlagged = ProviderRow(id = "custom-openai", name = "My OpenAI", sub = "https://x.test", ok = true, catalog = true)
        assertFalse(isCatalogProviderRow(customFlagged))

        val official = ProviderRow(id = "openai", name = "OpenAI", sub = "platform.openai.com", ok = true, catalog = true)
        assertTrue(isCatalogProviderRow(official))
    }

    @Test
    fun `parseModelProviders treats built-in pi-ai providers as declared and custom declared routes as custom`() {
        val raw = """
            {
              "result": {
                "providers": [
                  {"id":"google","name":"Google Gemini","models":["gemini-2.5-pro"],"declared":false,"apiKeyRef":"GOOGLE_API_KEY","settingsNamespace":"llm-pi-ai","settingsPath":["providers","google"]},
                  {"id":"custom-api","name":"Custom","models":["m1"],"declared":true,"apiKeyRef":"CUSTOM_API_API_KEY","settingsNamespace":"llm-pi-ai","settingsPath":["providers","custom-api"]},
                  {"id":"deepseek-official","name":"DeepSeek","models":["deepseek-flash"],"declared":false,"settingsNamespace":"deepseek-official","settingsPath":["providers","deepseek"]}
                ]
              }
            }
        """.trimIndent()
        val parsed = parseModelProviders(raw, settingsRaw = null, credentialsRaw = null)
        val google = parsed.single { it.id == "google" }
        val custom = parsed.single { it.id == "custom-api" }
        val deepseek = parsed.single { it.id == "deepseek-official" }

        assertTrue("Built-in pi-ai provider must be treated as declared (no forced api field)", google.declared)
        assertFalse("User-declared custom provider must remain editable/non-builtin", custom.declared)
        assertEquals("DEEPSEEK_API_KEY", deepseek.keyRef)
    }
}
