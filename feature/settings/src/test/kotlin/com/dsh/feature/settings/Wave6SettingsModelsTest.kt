package com.dsh.feature.settings

import com.dsh.feature.settings.ui.NoActions
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.Wave6SearchKeyPresets
import com.dsh.feature.settings.ui.isLoopbackOllamaUrl
import com.dsh.feature.settings.ui.isValidDirectSearchUrl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6SettingsModelsTest {

    @Test
    fun `SettingsUi and NoActions expose Wave 6 defaults cleanly`() = runBlocking {
        val ui = SettingsUi()
        assertTrue(ui.showCodingView)
        assertEquals("DEEPSEEK_SEARCH", ui.directSearchProvider)
        assertEquals("", ui.directSearchCustomUrl)
        assertEquals("OPENAI", ui.imageGenProvider)
        assertEquals(100, ui.textScalePercent)
        assertFalse(ui.highContrast)
        assertFalse(ui.reducedMotion)
        assertTrue(ui.announceSummaries)
        assertFalse(ui.developerMode)
        assertTrue(StPage.Accessibility in StPage.entries)
        assertTrue(StPage.Tools in StPage.entries)
        assertTrue(StPage.Expenses in StPage.entries)
        assertFalse(NoActions.setShowCodingView(false))
    }

    @Test
    fun `loopback Ollama URL validator allows only localhost and 127_0_0_1`() {
        assertTrue(isLoopbackOllamaUrl("http://127.0.0.1:11434"))
        assertTrue(isLoopbackOllamaUrl("http://localhost:11434"))
        assertFalse(isLoopbackOllamaUrl("http://192.168.1.10:11434"))
        assertFalse(isLoopbackOllamaUrl("https://ollama.example.com"))
    }

    @Test
    fun `direct search custom URL requires valid https prefix`() {
        assertTrue(isValidDirectSearchUrl("https://searx.example.org"))
        assertFalse(isValidDirectSearchUrl("http://searx.example.org"))
        assertFalse(isValidDirectSearchUrl("https://"))
        assertFalse(isValidDirectSearchUrl(""))
    }

    @Test
    fun `Wave6SearchKeyPresets cover Perplexity, Exa and Tavily vault refs`() {
        val refs = Wave6SearchKeyPresets.associate { it.id to it.vaultRef }
        assertEquals("PERPLEXITY_API_KEY", refs["perplexity"])
        assertEquals("EXA_API_KEY", refs["exa"])
        assertEquals("TAVILY_API_KEY", refs["tavily"])
    }
}
