package com.dsh.feature.settings

import com.dsh.feature.settings.ui.ResolvedSettingsSearchEntry
import com.dsh.feature.settings.ui.SettingsSearchIndex
import com.dsh.feature.settings.ui.SettingsSearchTarget
import com.dsh.feature.settings.ui.StPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {

    private val fixture = listOf(
        ResolvedSettingsSearchEntry(
            id = "accessibility",
            title = "Доступность",
            subtitle = "Размер текста, контраст, движение",
            keywords = "accessibility contrast reduced motion высокий контраст масштаб",
            category = "Приложение",
            target = SettingsSearchTarget.Page(StPage.Accessibility),
        ),
        ResolvedSettingsSearchEntry(
            id = "expenses",
            title = "Расходы",
            subtitle = "Расход по провайдерам и сессиям",
            keywords = "expenses spend budget cost tokens тариф",
            category = "Рабочая среда",
            target = SettingsSearchTarget.Page(StPage.Expenses),
        ),
        ResolvedSettingsSearchEntry(
            id = "mcp",
            title = "MCP",
            subtitle = "Внешние серверы инструментов",
            keywords = "mcp oauth server tools",
            category = "Инструменты",
            target = SettingsSearchTarget.Page(StPage.Mcp),
        ),
        ResolvedSettingsSearchEntry(
            id = "host",
            title = "Host",
            subtitle = "Локальная среда Linux",
            keywords = "host ssh tunnel remote сервер",
            category = "Рабочая среда",
            target = SettingsSearchTarget.Page(StPage.Host),
        ),
        ResolvedSettingsSearchEntry(
            id = "security",
            title = "Безопасность",
            subtitle = "Данные и доверие",
            keywords = "security biometric fingerprint биометрия keystore",
            category = "Приложение",
            target = SettingsSearchTarget.Page(StPage.Security),
        ),
    )

    @Test
    fun `search resolves Russian and English queries to expected targets`() {
        assertEquals(
            listOf(SettingsSearchTarget.Page(StPage.Accessibility)),
            SettingsSearchIndex.search("контраст", fixture).map { it.target },
        )
        assertEquals(
            listOf(SettingsSearchTarget.Page(StPage.Expenses)),
            SettingsSearchIndex.search("budget", fixture).map { it.target },
        )
        assertEquals(
            listOf(SettingsSearchTarget.Page(StPage.Mcp)),
            SettingsSearchIndex.search("oauth", fixture).map { it.target },
        )
        assertEquals(
            listOf(SettingsSearchTarget.Page(StPage.Host)),
            SettingsSearchIndex.search("ssh", fixture).map { it.target },
        )
        assertEquals(
            listOf(SettingsSearchTarget.Page(StPage.Security)),
            SettingsSearchIndex.search("биометрия", fixture).map { it.target },
        )
    }

    @Test
    fun `blank or unmatched query returns empty list and catalog covers new Wave 6 pages`() {
        assertTrue(SettingsSearchIndex.search("   ", fixture).isEmpty())
        assertTrue(SettingsSearchIndex.search("zzzz-no-match", fixture).isEmpty())

        val catalogPages = SettingsSearchIndex.entries
            .mapNotNull { (it.target as? SettingsSearchTarget.Page)?.page }
            .toSet()
        assertTrue(StPage.Accessibility in catalogPages)
        assertTrue(StPage.Tools in catalogPages)
        assertTrue(StPage.Expenses in catalogPages)
    }
}
