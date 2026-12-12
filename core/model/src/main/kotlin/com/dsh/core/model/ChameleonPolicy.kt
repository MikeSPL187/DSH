package com.dsh.core.model

/**
 * Политика «Хамелеон»: скрывает инженерный интерфейс (терминал, diff, дерево файлов, IDE-панели),
 * когда пользователь находится в потребительских режимах [ChatMode.DIRECT] или [ChatMode.INCOGNITO],
 * либо в [ChatMode.AGENT] вне кодового проекта при выключенном `showCodingView`.
 */
object ChameleonPolicy {
    val CODING_MARKERS: Set<String> = setOf(
        ".git",
        "package.json",
        "build.gradle",
        "build.gradle.kts",
        "settings.gradle",
        "settings.gradle.kts",
        "Cargo.toml",
        "pyproject.toml",
        "go.mod",
        "pom.xml",
        "CMakeLists.txt",
        "Makefile",
    )

    fun isCodingMode(
        showCodingView: Boolean,
        chatMode: ChatMode,
        isCodingWorkspace: Boolean,
    ): Boolean = when (chatMode) {
        ChatMode.DIRECT, ChatMode.INCOGNITO -> false
        ChatMode.AGENT -> showCodingView || isCodingWorkspace
    }
}
