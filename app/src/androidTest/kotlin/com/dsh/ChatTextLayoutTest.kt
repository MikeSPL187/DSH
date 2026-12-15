package com.dsh

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.kit.StatRow
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.feature.chat.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** Regression for screenshots 2190/2191: actual Android text layouts, not just text presence. */
class ChatTextLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val model = "DeepSeek-V4.1-Flash · High"
    private val amounts = listOf("89,53 CNY", "≈ 0.115–0.23 CNY", "≈ 0.115–0.23 CNY · ≈ 1 USD")
    private data class Frame(val width: Int, val scale: Float, val dark: Boolean = true)

    @Composable
    private fun Frame(frame: Frame, content: @Composable () -> Unit) {
        val context = LocalContext.current
        val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ru")) }
        val localized = remember(context) { context.createConfigurationContext(config) }
        CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides config,
            LocalDensity provides Density(LocalDensity.current.density, frame.scale)) {
            DshTheme(darkTheme = frame.dark) {
                Box(Modifier.width(frame.width.dp).fillMaxHeight().background(Dsh.colors.bg).statusBarsPadding().testTag("text-viewport")) { content() }
            }
        }
    }

    private fun fullText(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("Missing text layout for $text", 1, layouts.size)
        val layout = layouts.single()
        val diagnostic = "text=$text size=${layout.size} paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height} " +
            "overflowWidth=${layout.didOverflowWidth} overflowHeight=${layout.didOverflowHeight} lines=${layout.lineCount} " +
            "constraints=${layout.layoutInput.constraints} maxLines=${layout.layoutInput.maxLines} softWrap=${layout.layoutInput.softWrap} " +
            (0 until layout.lineCount).joinToString { "line$it=${layout.getLineStart(it)}..${layout.getLineEnd(it)} right=${layout.getLineRight(it)} bottom=${layout.getLineBottom(it)}" }
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "qa-text-layout.txt").appendText(diagnostic + "\n")
        // A shrink-wrapped Text can report didOverflowWidth because the paragraph keeps
        // its original available width (e.g. 444px), although every glyph fits in 348px.
        // Check actual line extents and retained characters, not that allocated width.
        val clipped = layout.didOverflowHeight || layout.multiParagraph.didExceedMaxLines ||
            (0 until layout.lineCount).any { layout.isLineEllipsized(it) || layout.getLineLeft(it) < -1f ||
                layout.getLineRight(it) > layout.size.width + 1f || layout.getLineBottom(it) > layout.size.height + 1f }
        if (clipped) screenshot("overflow-" + if (text == model) "model" else "amount")
        assertFalse("Clipped text: $diagnostic", clipped)
        assertEquals("Missing trailing characters: $diagnostic", text.length, layout.getLineEnd(layout.lineCount - 1))
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val viewport = compose.onNodeWithTag("text-viewport").fetchSemanticsNode().boundsInRoot
        assertTrue("Text outside horizontal viewport: $text", bounds.left >= viewport.left - 1 && bounds.right <= viewport.right + 1)
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Semantics can advance before Android presents the next surface buffer.
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(300)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.cacheDir, "qa-text-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun amountsAndModelStayCompleteAtNarrowWidthsAndLargeFonts() {
        var frame by mutableStateOf(Frame(320, 1f))
        compose.setContent {
            Frame(frame) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    StatRow(amounts.zip(listOf("баланс", "сегодня", "за месяц")) { amount, label -> Triple(amount, label, false) })
                    StRow("Модели и ключи", icon = DshGlyphs.Cpu, value = model, valueBelow = true, chevron = true)
                }
            }
        }
        for (width in listOf(320, 360)) for (scale in listOf(1f, 1.3f)) {
            compose.runOnIdle { frame = Frame(width, scale) }
            // The repeated estimate is intentionally different from the other cells.
            amounts.forEach(::fullText)
            fullText(model)
            screenshot("settings-$width-$scale")
        }
        compose.runOnIdle { frame = Frame(320, 1.3f, false) }
        amounts.forEach(::fullText); fullText(model)
        screenshot("settings-light")
    }

    @Test fun composerWrapsAllChipsAndKeepsPermissionClickable() {
        var frame by mutableStateOf(Frame(320, 1f))
        var permissionClicks = 0
        compose.setContent {
            Frame(frame) {
                ChatComposer("", {}, "Спросить DSH", SendMode.Stop, {}, {}, Modifier.padding(10.dp), chipsOpen = true,
                    chips = {
                        ComposerChip(model, DshGlyphs.Cpu, accent = true, chevron = true) {}
                        ComposerChip("Только чтение", DshGlyphs.Shield) { permissionClicks++ }
                        ComposerChip("Default", DshGlyphs.Spark) {}
                    })
            }
        }
        for (width in listOf(320, 360)) for (scale in listOf(1f, 1.3f)) {
            compose.runOnIdle { frame = Frame(width, scale) }
            listOf(model, "Только чтение", "Default").forEach(::fullText)
            compose.onNodeWithText("Только чтение").performClick()
            screenshot("composer-$width-$scale")
        }
        compose.runOnIdle { assertEquals(4, permissionClicks) }
    }

    @Test fun reasoningAndFinishedToolsDoNotShowDoneUntilTheRunEnds() {
        var active by mutableStateOf(true)
        val messages = listOf(
            ChatMessage("local", "s", "q", MessageRole.USER, "Расскажи про архитектуру приложения", createdAt = 1000),
            ChatMessage("local", "s", "t", MessageRole.TOOL, listOf("", "", "call", "read_file", "done", "source", "{}").joinToString("\u0002"), createdAt = 2000),
            ChatMessage("local", "s", "a", MessageRole.ASSISTANT, "Продолжаю изучать архитектуру\u0001", createdAt = 3000),
        )
        compose.setContent { Frame(Frame(360, 1.3f)) { ModernChatScreen(messages, {}, isThinking = active) } }
        compose.onAllNodes(hasText("Готово", substring = true), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Продолжаю изучать архитектуру", substring = true).assertIsDisplayed()
        screenshot("reasoning-active")
        compose.runOnIdle { active = false }
        compose.onNode(hasText("Готово", substring = true)).assertIsDisplayed()
        screenshot("reasoning-finished")
    }

    @Test fun emptyChatHomeAndComposerNeverOverlapAndCardsNeverSplitWords() {
        var heightDp by mutableStateOf(740)
        compose.setContent {
            val frame = Frame(360, 1f)
            val context = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ru")) }
            val localized = remember(context) { context.createConfigurationContext(config) }
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, frame.scale),
            ) {
                DshTheme(darkTheme = frame.dark) {
                    Box(
                        Modifier
                            .width(frame.width.dp)
                            .height(heightDp.dp)
                            .background(Dsh.colors.bg)
                            .testTag("text-viewport"),
                    ) {
                        ModernChatScreen(
                            messages = emptyList(),
                            onSendMessage = {},
                            selectedModel = "DeepSeek-V4.1-Flash",
                            selectedModelId = "deepseek-flash",
                            selectedProviderId = "deepseek-official",
                            availableModels = listOf("DeepSeek-V4.1-Flash", "DeepSeek Chat"),
                            wave6State = ChatWave6State(
                                chatMode = com.dsh.core.model.ChatMode.DIRECT,
                                isCodingMode = false,
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        // 1. All 4 StartCard titles must render completely; "Автозадачи" must not split mid-word.
        val autoNode = compose.onNodeWithText("Автозадачи", useUnmergedTree = true).assertIsDisplayed()
        val autoLayouts = mutableListOf<TextLayoutResult>()
        autoNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(autoLayouts) }
        assertEquals(1, autoLayouts.size)
        assertEquals("Автозадачи must fit on one line without mid-word split", 1, autoLayouts.single().lineCount)
        fullText("Автозадачи")
        // 2. Model chip must be visible immediately even when composer is unfocused.
        compose.onNodeWithText("DeepSeek-V4.1-Flash", useUnmergedTree = true).assertIsDisplayed()
        // 3. Composer and welcome content must never overlap.
        val composerBounds = compose.onNodeWithTag("chat-composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val autoBounds = autoNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Composer top (${composerBounds.top}) must be at or below StartCard bottom (${autoBounds.bottom})",
            composerBounds.top >= autoBounds.bottom - 1f,
        )
        screenshot("home-360")

        // 4. Simulate open soft keyboard (short viewport height = 420dp): composer must stay cleanly separated.
        compose.runOnIdle { heightDp = 420 }
        compose.waitForIdle()
        val imeComposerBounds = compose.onNodeWithTag("chat-composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val emptyBounds = compose.onNodeWithTag("chat-content-pane", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Under IME height, composer top (${imeComposerBounds.top}) must not overlap chat-content-pane bottom (${emptyBounds.bottom})",
            imeComposerBounds.top >= emptyBounds.bottom - 1f,
        )
        screenshot("home-ime-360")
    }

    @Test fun composerSendsFullMessageAfterCharacterByCharacterTyping() {
        val sent = mutableListOf<String>()
        var mode by mutableStateOf(com.dsh.core.model.ChatMode.DIRECT)
        compose.setContent {
            Frame(Frame(360, 1f)) {
                ModernChatScreen(
                    messages = emptyList(),
                    onSendMessage = { sent += it },
                    hostId = "direct-local",
                    pendingChatId = "kvm-char-by-char-regression",
                    wave6State = ChatWave6State(chatMode = mode, isCodingMode = false),
                )
            }
        }
        compose.waitForIdle()

        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("chat-composer")))
        val sendBtn = compose.onNode(hasContentDescription("Отправить"))

        fun typeCharByChar(text: String) {
            field.performClick()
            compose.waitForIdle()
            for (ch in text) {
                field.performTextInput(ch.toString())
                compose.waitForIdle()
            }
        }

        val firstPrompt = "Расскажи про Deepseek V4.1 Flash 1214"
        typeCharByChar(firstPrompt)
        assertEquals(firstPrompt, field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        screenshot("composer-char-send")
        sendBtn.performClick()
        compose.runOnIdle { assertEquals(listOf(firstPrompt), sent) }
        assertEquals("", field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)

        val secondPrompt = "Второе сообщение после очистки"
        typeCharByChar(secondPrompt)
        sendBtn.performClick()
        compose.runOnIdle { assertEquals(listOf(firstPrompt, secondPrompt), sent) }

        compose.runOnIdle { mode = com.dsh.core.model.ChatMode.INCOGNITO }
        compose.waitForIdle()
        val incognitoPrompt = "Инкогнито тест 2026"
        typeCharByChar(incognitoPrompt)
        sendBtn.performClick()
        compose.runOnIdle { assertEquals(listOf(firstPrompt, secondPrompt, incognitoPrompt), sent) }
    }
}
