package com.dsh.feature.settings.ui

import androidx.annotation.StringRes
import com.dsh.feature.settings.R

/** Назначение мгновенного поиска по настройкам (`62-1`). */
sealed interface SettingsSearchTarget {
    data class Page(val page: StPage) : SettingsSearchTarget
    data object OpenPlugins : SettingsSearchTarget
    data object OpenAutomation : SettingsSearchTarget
    data object OpenTerminal : SettingsSearchTarget
}

/** Элемент каталога поиска настроек (чистая модель для UI и JVM-тестов). */
data class SettingsSearchEntry(
    val id: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val keywordsRes: Int,
    @param:StringRes val categoryRes: Int,
    val target: SettingsSearchTarget,
)

/** Разрешённый локализованный элемент поиска настроек. */
data class ResolvedSettingsSearchEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val keywords: String,
    val category: String,
    val target: SettingsSearchTarget,
)

/**
 * Единый каталог мгновенного поиска настроек (`62-1`), покрывающий все подразделы
 * и ключевые пункты (доступность, расходы, инструменты, MCP, LSP, SSH, биометрия, бэкап и др.).
 */
object SettingsSearchIndex {
    val entries: List<SettingsSearchEntry> = listOf(
        SettingsSearchEntry(
            id = "models",
            titleRes = R.string.st_models,
            subtitleRes = R.string.st_models_sub,
            keywordsRes = R.string.st_search_kw_models,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Models),
        ),
        SettingsSearchEntry(
            id = "expenses",
            titleRes = R.string.st_expenses,
            subtitleRes = R.string.st_expenses_sub,
            keywordsRes = R.string.st_search_kw_expenses,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Expenses),
        ),
        SettingsSearchEntry(
            id = "tools",
            titleRes = R.string.st_tools,
            subtitleRes = R.string.st_tools_sub,
            keywordsRes = R.string.st_search_kw_tools,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Tools),
        ),
        SettingsSearchEntry(
            id = "agent",
            titleRes = R.string.st_agent,
            subtitleRes = R.string.st_agent_sub,
            keywordsRes = R.string.st_search_kw_agent,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Agent),
        ),
        SettingsSearchEntry(
            id = "memory",
            titleRes = R.string.st_mem,
            subtitleRes = R.string.st_mem_sub,
            keywordsRes = R.string.st_search_kw_memory,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Memory),
        ),
        SettingsSearchEntry(
            id = "instructions",
            titleRes = R.string.st_inst,
            subtitleRes = R.string.st_agent_sub,
            keywordsRes = R.string.st_search_kw_instructions,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Agent),
        ),
        SettingsSearchEntry(
            id = "subagents",
            titleRes = R.string.st_subagents,
            subtitleRes = R.string.st_subagents_sub,
            keywordsRes = R.string.st_search_kw_subagents,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Subagents),
        ),
        SettingsSearchEntry(
            id = "skills",
            titleRes = R.string.st_skills,
            subtitleRes = R.string.st_skills_sub,
            keywordsRes = R.string.st_search_kw_skills,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Skills),
        ),
        SettingsSearchEntry(
            id = "hooks",
            titleRes = R.string.st_hooks,
            subtitleRes = R.string.st_hooks_sub,
            keywordsRes = R.string.st_search_kw_hooks,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Hooks),
        ),
        SettingsSearchEntry(
            id = "automation",
            titleRes = R.string.st_automation,
            subtitleRes = R.string.st_for_auto,
            keywordsRes = R.string.st_search_kw_automation,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.OpenAutomation,
        ),
        SettingsSearchEntry(
            id = "plugins",
            titleRes = R.string.st_plugins,
            subtitleRes = R.string.st_tools_sub,
            keywordsRes = R.string.st_search_kw_plugins,
            categoryRes = R.string.st_search_cat_tools,
            target = SettingsSearchTarget.OpenPlugins,
        ),
        SettingsSearchEntry(
            id = "mcp",
            titleRes = R.string.st_mcp,
            subtitleRes = R.string.st_mcp_sub,
            keywordsRes = R.string.st_search_kw_mcp,
            categoryRes = R.string.st_search_cat_tools,
            target = SettingsSearchTarget.Page(StPage.Mcp),
        ),
        SettingsSearchEntry(
            id = "lsp",
            titleRes = R.string.st_lsp,
            subtitleRes = R.string.st_lsp_sub,
            keywordsRes = R.string.st_search_kw_lsp,
            categoryRes = R.string.st_search_cat_tools,
            target = SettingsSearchTarget.Page(StPage.Lsp),
        ),
        SettingsSearchEntry(
            id = "github",
            titleRes = R.string.st_gh,
            subtitleRes = R.string.st_gh_sub,
            keywordsRes = R.string.st_search_kw_github,
            categoryRes = R.string.st_search_cat_tools,
            target = SettingsSearchTarget.Page(StPage.GitHub),
        ),
        SettingsSearchEntry(
            id = "host",
            titleRes = R.string.st_host,
            subtitleRes = R.string.st_host_sub,
            keywordsRes = R.string.st_search_kw_host,
            categoryRes = R.string.st_search_cat_workspace,
            target = SettingsSearchTarget.Page(StPage.Host),
        ),
        SettingsSearchEntry(
            id = "terminal",
            titleRes = R.string.st_host_term,
            subtitleRes = R.string.st_tools_terminal_sub,
            keywordsRes = R.string.st_search_kw_terminal,
            categoryRes = R.string.st_search_cat_tools,
            target = SettingsSearchTarget.OpenTerminal,
        ),
        SettingsSearchEntry(
            id = "look",
            titleRes = R.string.st_look,
            subtitleRes = R.string.st_look_sub,
            keywordsRes = R.string.st_search_kw_look,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.Look),
        ),
        SettingsSearchEntry(
            id = "accessibility",
            titleRes = R.string.st_accessibility,
            subtitleRes = R.string.st_accessibility_sub,
            keywordsRes = R.string.st_search_kw_a11y,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.Accessibility),
        ),
        SettingsSearchEntry(
            id = "storage",
            titleRes = R.string.st_storage,
            subtitleRes = R.string.st_storage_sub,
            keywordsRes = R.string.st_search_kw_storage,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.Storage),
        ),
        SettingsSearchEntry(
            id = "security",
            titleRes = R.string.st_security,
            subtitleRes = R.string.st_security_sub,
            keywordsRes = R.string.st_search_kw_security,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.Security),
        ),
        SettingsSearchEntry(
            id = "notif",
            titleRes = R.string.st_notif,
            subtitleRes = R.string.st_notif,
            keywordsRes = R.string.st_search_kw_notif,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.Notif),
        ),
        SettingsSearchEntry(
            id = "about",
            titleRes = R.string.st_about,
            subtitleRes = R.string.st_about,
            keywordsRes = R.string.st_search_kw_about,
            categoryRes = R.string.st_search_cat_app,
            target = SettingsSearchTarget.Page(StPage.About),
        ),
    )

    /**
     * Фильтрует разрешённые записи настроек без учёта регистра.
     * Все слова запроса (разделённые пробелами) должны встречаться в заголовке, подписи, ключевых словах или категории.
     * Записи, совпадающие по заголовку, поднимаются выше совпадений только по ключевым словам.
     */
    private fun normalize(text: String): String = text.lowercase().replace('ё', 'е')

    fun search(
        query: String,
        items: List<ResolvedSettingsSearchEntry>,
    ): List<ResolvedSettingsSearchEntry> {
        val tokens = normalize(query.trim()).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return items
            .mapNotNull { item ->
                val titleLow = normalize(item.title)
                val haystack = "$titleLow ${normalize(item.subtitle)} ${normalize(item.keywords)} ${normalize(item.category)}"
                if (tokens.all { haystack.contains(it) }) {
                    val rank = when {
                        tokens.all { titleLow.contains(it) } -> 0
                        titleLow.startsWith(tokens.first()) -> 0
                        else -> 1
                    }
                    rank to item
                } else {
                    null
                }
            }
            .sortedBy { it.first }
            .map { it.second }
    }
}
