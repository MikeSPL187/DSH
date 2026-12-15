package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import com.dsh.TermStatus
import com.dsh.TermTab
import com.dsh.TerminalScreen
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.ChatMode
import com.dsh.feature.chat.ChatWave6State
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.terminal.TermModel
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Регрессионные UI-тесты на баг DSH v2.1.1: при посимвольном наборе (как на реальной клавиатуре)
 * `::send` / `::updateInputValue` / `::typed` застревали на первой букве из-за `FunctionReference.equals()`
 * в Compose Strong Skipping Mode (Kotlin 2.1.10).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w360dp-h740dp-xxhdpi")
class ChatComposerSendRegressionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun unlockScreen() {
        ScreenLockState.locked = false
    }

    private fun composerField(): SemanticsNodeInteraction =
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("chat-composer")))

    private fun sendButton(): SemanticsNodeInteraction =
        compose.onNode(hasContentDescription(compose.activity.getString(com.dsh.feature.chat.R.string.ck_send)))

    private fun editableTextOf(node: SemanticsNodeInteraction): String =
        node.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun typeCharacterByCharacter(node: SemanticsNodeInteraction, text: String) {
        node.performClick()
        compose.waitForIdle()
        for (ch in text) {
            node.performTextInput(ch.toString())
            compose.waitForIdle()
        }
    }

    @Test
    fun charByCharTypingInDirectModeSendsFullMessageAndAllowsSubsequentMessage() {
        val sent = mutableListOf<String>()
        val firstPrompt = "Расскажи про Deepseek V4.1 Flash 1214"
        val secondPrompt = "А теперь второе сообщение целиком!"

        compose.setContent {
            DshTheme(darkTheme = true) {
                Box(Modifier.requiredSize(360.dp, 740.dp)) {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = { sent += it },
                        hostId = "direct-local",
                        pendingChatId = "regression-direct-char-1",
                        wave6State = ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false),
                    )
                }
            }
        }
        compose.waitForIdle()

        val field = composerField()
        typeCharacterByCharacter(field, firstPrompt)
        assertEquals(firstPrompt, editableTextOf(field))

        sendButton().performClick()
        compose.waitForIdle()

        assertEquals(listOf(firstPrompt), sent)
        assertEquals("", editableTextOf(field))

        typeCharacterByCharacter(field, secondPrompt)
        assertEquals(secondPrompt, editableTextOf(field))

        sendButton().performClick()
        compose.waitForIdle()

        assertEquals(listOf(firstPrompt, secondPrompt), sent)
        assertEquals("", editableTextOf(field))
    }

    @Test
    fun charByCharTypingInIncognitoAndAcrossModeSwitchSendsFullMessages() {
        val sent = mutableListOf<String>()
        var mode by mutableStateOf(ChatMode.DIRECT)

        compose.setContent {
            DshTheme(darkTheme = true) {
                Box(Modifier.requiredSize(360.dp, 740.dp)) {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = { sent += it },
                        hostId = "direct-local",
                        pendingChatId = "regression-incognito-char-2",
                        wave6State = ChatWave6State(chatMode = mode, isCodingMode = mode == ChatMode.AGENT),
                    )
                }
            }
        }
        compose.waitForIdle()

        val field = composerField()
        typeCharacterByCharacter(field, "Обычное сообщение")
        sendButton().performClick()
        compose.waitForIdle()
        assertEquals(listOf("Обычное сообщение"), sent)

        compose.runOnIdle { mode = ChatMode.INCOGNITO }
        compose.waitForIdle()

        typeCharacterByCharacter(field, "Секретный запрос Инкогнито 42")
        assertEquals("Секретный запрос Инкогнито 42", editableTextOf(field))
        sendButton().performClick()
        compose.waitForIdle()

        assertEquals(listOf("Обычное сообщение", "Секретный запрос Инкогнито 42"), sent)
        assertEquals("", editableTextOf(field))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ctrlEnterAfterCharByCharTypingSendsCompleteMessage() {
        val sent = mutableListOf<String>()
        val prompt = "Отправка через Ctrl+Enter целиком"

        compose.setContent {
            DshTheme(darkTheme = true) {
                Box(Modifier.requiredSize(360.dp, 740.dp)) {
                    ModernChatScreen(
                        messages = emptyList(),
                        onSendMessage = { sent += it },
                        hostId = "direct-local",
                        pendingChatId = "regression-ctrl-enter-3",
                        wave6State = ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false),
                    )
                }
            }
        }
        compose.waitForIdle()

        val field = composerField()
        typeCharacterByCharacter(field, prompt)
        assertEquals(prompt, editableTextOf(field))

        field.performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.Enter)
            }
        }
        compose.waitForIdle()

        assertEquals(listOf(prompt), sent)
        assertEquals("", editableTextOf(field))
    }

    @Test
    fun terminalScreenCharByCharTypingAfterTabSwitchWritesToActiveTab() {
        val runs = mutableListOf<String>()
        var activeTab by mutableStateOf("tab-1")
        val tabs = listOf(TermTab("tab-1", "bash", false), TermTab("tab-2", "zsh", false))

        compose.setContent {
            val models = remember { mapOf("tab-1" to TermModel("tab-1"), "tab-2" to TermModel("tab-2")) }
            DshTheme(darkTheme = true) {
                TerminalScreen(
                    tabs = tabs,
                    activeId = activeTab,
                    model = models[activeTab],
                    status = TermStatus.Ready,
                    subtitle = null,
                    connected = true,
                    writable = true,
                    history = emptyList(),
                    fontSize = 12.5f,
                    toast = rememberToast(),
                    onBack = {},
                    onFont = {},
                    onClear = {},
                    onSelectTab = { activeTab = it },
                    onAddTab = {},
                    onCloseTab = {},
                    onRun = { runs += it },
                    onStdin = {},
                    onRaw = {},
                    onExplain = {},
                    onCopy = {},
                    onRetryStatus = {},
                    onResize = { _, _ -> },
                )
            }
        }
        compose.waitForIdle()

        val field = compose.onNode(hasSetTextAction())
        typeCharacterByCharacter(field, "echo first")
        assertEquals("echo first", editableTextOf(field))

        compose.runOnIdle { activeTab = "tab-2" }
        compose.waitForIdle()
        assertEquals("", editableTextOf(field))

        typeCharacterByCharacter(field, "pwd -P")
        assertEquals("pwd -P", editableTextOf(field))

        val runDesc = compose.activity.getString(com.dsh.R.string.tm_run)
        compose.onNode(hasContentDescription(runDesc)).performClick()
        compose.waitForIdle()

        assertEquals(listOf("pwd -P"), runs)
        assertEquals("", editableTextOf(field))

        compose.runOnIdle { activeTab = "tab-1" }
        compose.waitForIdle()
        assertEquals("echo first", editableTextOf(field))
    }
}
