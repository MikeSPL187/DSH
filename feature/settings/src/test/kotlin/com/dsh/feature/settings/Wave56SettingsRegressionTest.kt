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
                "value": [
                  {"provider":"google","displayName":"Google Gemini","declared":false,"settingsNs":"llm-pi-ai","settingsPath":["providers","google"]},
                  {"provider":"custom-api","displayName":"Custom","declared":true,"settingsNs":"llm-pi-ai","settingsPath":["providers","custom-api"]},
                  {"provider":"deepseek-official","displayName":"DeepSeek","declared":false,"settingsNs":"llm-deepseek","settingsPath":[]}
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

    @Test
    fun `parseModelProviders handles JsonNull fields without literal null strings and uses Locale ROOT`() {
        val providersRaw = """
            {
              "result": {
                "value": [
                  {"provider":"openai","displayName":"OpenAI","declared":false,"defaultBaseURL":null,"settingsNs":"llm-pi-ai","settingsPath":["providers","openai"]},
                  {"provider":"anthropic","displayName":null,"declared":false,"settingsNs":"llm-pi-ai","settingsPath":["providers","anthropic"]}
                ]
              }
            }
        """.trimIndent()
        val settingsRaw = """
            {
              "result": {
                "value": {
                  "namespaces": [
                    {
                      "ns": "llm-pi-ai",
                      "value": {
                        "providers": {
                          "openai": {"apiKeyEnv": null, "baseURL": null, "models": [null, {"name": null, "id": "gpt-4.1"}]},
                          "anthropic": {"apiKeyEnv": null, "baseURL": "https://api.anthropic.com"}
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("tr", "TR"))
            val parsed = parseModelProviders(providersRaw, settingsRaw, credentialsRaw = null)
            val openai = parsed.single { it.id == "openai" }
            val anthropic = parsed.single { it.id == "anthropic" }
            assertEquals("OPENAI_API_KEY", openai.keyRef)
            assertEquals("", openai.baseUrl)
            assertEquals("", openai.defaultBaseUrl)
            assertEquals(listOf("gpt-4.1"), openai.models)
            assertEquals("ANTHROPIC_API_KEY", anthropic.keyRef)
            assertEquals("anthropic", anthropic.name)
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }
}
