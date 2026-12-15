package com.dsh

/** Пять верхнеуровневых вкладок Дизайн-системы 2.0 (`.nav` / `.rail`). */
enum class NavTab {
    CHATS,
    FILES,
    TERMINAL,
    TASKS,
    MORE,
}

/** Страницы приложения; чат — главная, остальные открываются через вкладки или хаб «Ещё». */
enum class ActivePage {
    CHAT,
    FILES,
    PLUGINS,
    AUTOMATION,
    TERMINAL,
    SETTINGS,
    MORE,
    CONTINUE_WORK,
    REVIEW_RESULT,
}

internal fun ActivePage.toNavTab(): NavTab = when (this) {
    ActivePage.CHAT, ActivePage.CONTINUE_WORK, ActivePage.REVIEW_RESULT -> NavTab.CHATS
    ActivePage.FILES -> NavTab.FILES
    ActivePage.TERMINAL -> NavTab.TERMINAL
    ActivePage.AUTOMATION -> NavTab.TASKS
    ActivePage.MORE, ActivePage.PLUGINS, ActivePage.SETTINGS -> NavTab.MORE
}

internal fun NavTab.toDefaultPage(): ActivePage = when (this) {
    NavTab.CHATS -> ActivePage.CHAT
    NavTab.FILES -> ActivePage.FILES
    NavTab.TERMINAL -> ActivePage.TERMINAL
    NavTab.TASKS -> ActivePage.AUTOMATION
    NavTab.MORE -> ActivePage.MORE
}

internal fun ActivePage.isTopLevelTab(): Boolean =
    this == ActivePage.CHAT ||
        this == ActivePage.FILES ||
        this == ActivePage.TERMINAL ||
        this == ActivePage.AUTOMATION ||
        this == ActivePage.MORE

internal fun ActivePage.paneKey(): String = when (this) {
    ActivePage.CHAT -> "pane:chat"
    ActivePage.FILES -> "pane:files"
    ActivePage.TERMINAL -> "pane:terminal"
    ActivePage.AUTOMATION -> "pane:tasks"
    ActivePage.MORE -> "pane:more"
    ActivePage.PLUGINS -> "pane:plugins"
    ActivePage.SETTINGS -> "pane:settings"
    ActivePage.CONTINUE_WORK -> "pane:continue_work"
    ActivePage.REVIEW_RESULT -> "pane:review_result"
}

internal const val PLUGIN_SELECTION_PREFS = "dsh_plugin_selection"
internal const val PLUGIN_SELECTION_KEY = "enabled_bundles"

/**
 * Имя папки проекта по умолчанию на диске; в интерфейсе показывается R.string.workspace_default.
 * Папку со старым именем [LEGACY_DEFAULT_WORKSPACE_DIR_NAME] переносит [migrateDefaultWorkspace].
 */
internal const val DEFAULT_WORKSPACE_DIR_NAME = "Default"
