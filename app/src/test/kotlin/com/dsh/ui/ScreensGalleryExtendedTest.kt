package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.dsh.core.designsystem.DshTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Продолжение галереи экранов на JVM (ссылки `@`, цели сессии, проверка плана, субагенты, секреты).
 * Вынесено из [ScreensGalleryTest] для соблюдения лимита размера файлов.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w411dp-h891dp-xxhdpi")
class ScreensGalleryExtendedTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun render(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { DshTheme(darkTheme = dark) { content() } }
        compose.mainClock.advanceTimeBy(1_500)
        ScreenShots.capture(compose, name, compose.activity)
    }

    private fun msg(id: String, role: com.dsh.core.model.MessageRole, text: String) =
        com.dsh.core.model.ChatMessage("local-host", "s1", id, role, text)

    private fun tool(id: String, name: String, status: String, body: String, args: String) =
        msg(id, com.dsh.core.model.MessageRole.TOOL, "\u0002TOOL\u0002$id\u0002$name\u0002$status\u0002$body\u0002$args")

    private val agentTurn
        get() = listOf(
            msg("u1", com.dsh.core.model.MessageRole.USER, "Сборка падает после обновления Compose. Найди причину и исправь."),
            tool("t1", "read_file", "ok", "[versions]", "{\"path\":\"gradle/libs.versions.toml\"}"),
            tool("t2", "bash", "error", "BUILD FAILED in 12s", "{\"command\":\"./gradlew :app:assembleDebug\"}"),
            tool("t3", "edit_file", "ok", "1 line changed", "{\"path\":\"gradle/libs.versions.toml\"}"),
            msg("a1", com.dsh.core.model.MessageRole.ASSISTANT, "Причина — несовместимые версии: компилятор Compose требует Kotlin 2.0.21. Я обновил версию в `gradle/libs.versions.toml`, сборка проходит."),
        )

    // ── Ссылки «@» и цель сессии ──
    private val refFiles = listOf(
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.DIRECTORY, "app/", "@app/"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.DIRECTORY, "gradle/", "@gradle/"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.FILE, "build.gradle.kts", "@build.gradle.kts"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.FILE, "README.md", "@README.md"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.SESSION, "Архитектура плагинов", "@[Архитектура плагинов](dsh-session:YWE)", createdAt = System.currentTimeMillis() - 3 * 86_400_000L),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.SESSION, "Разбор протокола bridge", "@[Разбор протокола bridge](dsh-session:YmI)", detail = "/workspace/Bridge", createdAt = System.currentTimeMillis() - 2 * 3_600_000L),
    )
    private val refApp = listOf(
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.DIRECTORY, "app/src/", "@app/src/"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.FILE, "app/build.gradle.kts", "@app/build.gradle.kts"),
        com.dsh.core.model.ReferenceCandidate(com.dsh.core.model.ReferenceCandidate.Kind.FILE, "app/proguard-rules.pro", "@app/proguard-rules.pro"),
    )

    private fun renderMention(name: String, dark: Boolean = false, typed: String = "@", fail: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DshTheme(darkTheme = dark) {
                com.dsh.feature.chat.ModernChatScreen(
                    messages = emptyList(), onSendMessage = {},
                    loadReferences = { q, _ ->
                        val items = (if (q.startsWith("app/")) refApp else refFiles).filter { it.title.contains(q.substringAfterLast('/'), ignoreCase = true) }
                        com.dsh.core.data.ContextRepository.Candidates(if (fail) emptyList() else items, failed = fail)
                    },
                )
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Сообщение")).performTextInput(typed)
        compose.mainClock.advanceTimeBy(1_500)
        ScreenShots.capture(compose, name, compose.activity)
    }

    @Test fun mentionRoot() = renderMention("18_mention")
    @Test fun mentionRootDark() = renderMention("18b_mention_dark", dark = true)
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun mentionRoot360() = renderMention("18c_mention_360")
    @Test @Config(qualifiers = "ru-w390dp-h844dp-xxhdpi") fun mentionRoot390() = renderMention("18d_mention_390", dark = true)
    @Test fun mentionDrill() = renderMention("18e_mention_drill", typed = "посмотри @app/")
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun mentionDrill360() = renderMention("18f_mention_drill_360_dark", dark = true, typed = "@app/")
    @Test fun mentionEmpty() = renderMention("18g_mention_empty", typed = "@zzz")
    @Test fun mentionError() = renderMention("18h_mention_error_dark", dark = true, fail = true)

    private val goalDemo = com.dsh.core.model.GoalInfo(
        objective = "Сборка зелёная после обновления Compose, все тесты проходят на x86_64 и arm64",
        phase = "active", roundsStarted = 3, maxGoalRounds = 10, id = "g1", revision = 2,
    )

    private fun renderGoal(name: String, dark: Boolean = false, goal: com.dsh.core.model.GoalInfo = goalDemo, steps: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.() -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DshTheme(darkTheme = dark) {
                com.dsh.feature.chat.ModernChatScreen(
                    messages = agentTurn.take(2), onSendMessage = {}, goal = goal,
                    todos = listOf(
                        com.dsh.core.model.TodoEntryInfo("Найти несовместимую версию", "completed"),
                        com.dsh.core.model.TodoEntryInfo("Обновить Kotlin до 2.0.21", "in_progress"),
                        com.dsh.core.model.TodoEntryInfo("Прогнать тесты", "pending"),
                    ),
                    onGoalAction = { _, _ -> Result.success(Unit) },
                )
            }
        }
        compose.mainClock.advanceTimeBy(800)
        compose.steps()
        compose.mainClock.advanceTimeBy(1_500)
        ScreenShots.capture(compose, name, compose.activity)
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.openGoal() =
        onAllNodes(androidx.compose.ui.test.hasText("Сборка зелёная", substring = true))[0].performClick()

    @Test fun goalCollapsed() = renderGoal("19_goal")
    @Test fun goalOpen() = renderGoal("19b_goal_open") { openGoal() }
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun goalOpen360() = renderGoal("19c_goal_open_360_dark", dark = true) { openGoal() }
    @Test fun goalPausedSure() = renderGoal("19d_goal_paused_sure", goal = goalDemo.copy(phase = "paused")) {
        openGoal(); mainClock.advanceTimeBy(500)
        onNode(androidx.compose.ui.test.hasText("Убрать")).performClick()
    }
    @Test fun goalEdit() = renderGoal("19e_goal_edit_dark", dark = true) {
        openGoal(); mainClock.advanceTimeBy(500)
        onNode(androidx.compose.ui.test.hasText("Изменить")).performClick()
    }

    @Test
    fun chatMentionsSent() = render("20_chat_mentions_sent") {
        com.dsh.feature.chat.ModernChatScreen(
            messages = listOf(
                msg("m1", com.dsh.core.model.MessageRole.USER, "Сравни @app/build.gradle.kts с решением из @[Архитектура плагинов](dsh-session:YWE) и поправь"),
                msg("a1", com.dsh.core.model.MessageRole.ASSISTANT, "Прочитал файл и сессию: версии плагинов совпадают, отличается только `compileSdk`."),
            ),
            onSendMessage = {},
        )
    }

    // ── Проверка плана ──
    private val planDemo = com.dsh.feature.chat.PlanReviewInfo(
        eventId = "e1", questionId = "plan-review", approveLabel = "Approve", keepLabel = "Keep planning",
        markdown = "# Обновить Kotlin и починить сборку\n\n## Причина\n\nCompose Compiler 1.5.14 требует Kotlin 2.0.21, а в проекте 1.9.24.\n\n" +
            "## Шаги\n\n1. Поднять `kotlin` до 2.0.21 в `gradle/libs.versions.toml`\n2. Подключить плагин `org.jetbrains.kotlin.plugin.compose` в `app/build.gradle.kts`\n" +
            "3. Удалить устаревший `composeOptions.kotlinCompilerExtensionVersion`\n4. Собрать `:app:assembleDebug` и прогнать тесты\n\n## Риски\n\n- Предупреждения новых проверок Kotlin 2 — исправлю, если сборка их сделает ошибками",
    )

    private fun renderPlan(name: String, dark: Boolean = false, steps: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.() -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        compose.setContent { DshTheme(darkTheme = dark) { com.dsh.feature.chat.PlanReviewScreen(planDemo, "Сборка падает после обновления Compose", {}, {}, {}) } }
        compose.mainClock.advanceTimeBy(800)
        compose.steps()
        compose.mainClock.advanceTimeBy(1_000)
        ScreenShots.capture(compose, name, compose.activity)
    }

    @Test fun planReview() = renderPlan("21_plan_review")
    @Test fun planReviewDark() = renderPlan("21b_plan_review_dark", dark = true)
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun planReview360() = renderPlan("21c_plan_review_360")
    @Test @Config(qualifiers = "ru-w390dp-h844dp-xxhdpi") fun planReviewFeedback() = renderPlan("21d_plan_feedback_390_dark", dark = true) {
        onNode(androidx.compose.ui.test.hasText("Доработать")).performClick()
    }

    @Test
    fun planCard() = render("22_plan_card") {
        com.dsh.feature.chat.ModernChatScreen(messages = agentTurn.take(3), onSendMessage = {}, pendingPlan = planDemo)
    }

    // ── Субагенты ──
    private val subDemo = listOf(
        com.dsh.core.model.SubagentInfo("c1", "Проверка тестов", com.dsh.core.model.SubagentInfo.Mode.CONTINUABLE, System.currentTimeMillis() - 120_000),
        com.dsh.core.model.SubagentInfo("c2", "Поиск устаревших API во всех модулях проекта", com.dsh.core.model.SubagentInfo.Mode.ONE_SHOT, System.currentTimeMillis() - 300_000),
        com.dsh.core.model.SubagentInfo("c3", "Codex: ревью diff", com.dsh.core.model.SubagentInfo.Mode.EXTERNAL, System.currentTimeMillis() - 86_400_000),
    )

    private fun renderSub(name: String, dark: Boolean = false, sheet: Boolean = false, view: com.dsh.feature.chat.SubagentView? = null) = render(name, dark) {
        com.dsh.feature.chat.ModernChatScreen(
            messages = if (view == null) agentTurn.take(3) else listOf(
                msg("u1", com.dsh.core.model.MessageRole.USER, "Прогони модульные тесты app и собери список упавших"),
                msg("a1", com.dsh.core.model.MessageRole.ASSISTANT, "Запустил `./gradlew :app:testDebugUnitTest`. Упали 2 теста в `ChatLogicTest`: оба ждут старый формат даты."),
            ),
            onSendMessage = {}, subagents = if (view == null) subDemo else emptyList(), runningSessionIds = setOf("c1"),
            initialSheet = if (sheet) "subagents" else null, subagentView = view,
        )
    }

    @Test fun subagentsDock() = renderSub("23_subagents_dock")
    @Test fun subagentsSheet() = renderSub("23b_subagents_sheet", sheet = true)
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun subagentsSheet360() = renderSub("23c_subagents_sheet_360_dark", dark = true, sheet = true)
    @Test fun subagentChild() = renderSub("23d_subagent_child", view = com.dsh.feature.chat.SubagentView("p1", "Сборка падает после обновления Compose", "c1", "Проверка тестов", com.dsh.core.model.SubagentInfo.Mode.CONTINUABLE))
    @Test @Config(qualifiers = "ru-w390dp-h844dp-xxhdpi") fun subagentOneShot() = renderSub("23e_subagent_one_shot_390_dark", dark = true, view = com.dsh.feature.chat.SubagentView("p1", "Сборка падает после обновления Compose", "c2", "Поиск устаревших API", com.dsh.core.model.SubagentInfo.Mode.ONE_SHOT))

    // ── Секреты в сообщении ──
    private fun renderSecret(name: String, dark: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DshTheme(darkTheme = dark) {
                com.dsh.feature.chat.ModernChatScreen(
                    messages = listOf(msg("m1", com.dsh.core.model.MessageRole.USER, "Подключи DeepSeek с ключом sk-4f8a2b9c0d1e2f3a4b5c6d7eQ9z1 и проверь")),
                    onSendMessage = {},
                )
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Сообщение")).performTextInput("и вот токен ghp_abcdefghijklmnopqrstuvwxyz0123456789")
        compose.mainClock.advanceTimeBy(1_500)
        ScreenShots.capture(compose, name, compose.activity)
    }

    @Test fun secretWarning() = renderSecret("24_secret_warning")
    @Test @Config(qualifiers = "ru-w360dp-h780dp-xxhdpi") fun secretWarning360() = renderSecret("24b_secret_warning_360_dark", dark = true)
}
