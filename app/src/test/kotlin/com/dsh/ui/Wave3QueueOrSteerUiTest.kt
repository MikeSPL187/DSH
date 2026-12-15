package com.dsh.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.MessageRole
import com.dsh.core.model.PromptDeliveryMode
import com.dsh.feature.chat.ChatWave6State
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.feature.chat.QueueOrSteerSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-тесты Wave 3: лист `67-4` («Следующий запрос» — «В конец очереди» / «Уточнить сейчас»)
 * и защита от утечки содержимого при `LocalScreenLocked`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w390dp-h844dp-xxhdpi")
class Wave3QueueOrSteerUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun resetLock() {
        ScreenLockState.locked = false
    }

    private fun advanceAndIdle(millis: Long = 500L) {
        compose.mainClock.advanceTimeByFrame()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(millis)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun withManualClock(block: () -> Unit) {
        compose.mainClock.autoAdvance = false
        try {
            block()
        } finally {
            ScreenLockState.locked = false
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun sendingWhileAgentRunningOpensQueueOrSteerSheetAndDeliversEditedSteerPrompt() {
        val sentWithMode = mutableListOf<Pair<String, PromptDeliveryMode>>()
        val sentPlain = mutableListOf<String>()
        val messages = listOf(
            ChatMessage("local-host", "s1", "m1", MessageRole.USER, "Исправь баг"),
        )
        withManualClock {
            compose.setContent {
                DshTheme {
                    ModernChatScreen(
                        messages = messages,
                        onSendMessage = { sentPlain += it },
                        onSendMessageWithMode = { text, mode -> sentWithMode += text to mode },
                        isThinking = true,
                        sessionId = "s1",
                        wave6State = ChatWave6State(chatMode = ChatMode.AGENT, isCodingMode = true),
                    )
                }
            }
            advanceAndIdle()
            val composerField = compose.onNode(hasSetTextAction())
            composerField.performTextInput("Проверь миграцию")
            advanceAndIdle(200L)

            val sendDesc = compose.activity.getString(com.dsh.feature.chat.R.string.ck_send)
            compose.onNode(hasContentDescription(sendDesc)).performClick()
            advanceAndIdle()

            // Лист 67-4 открыт с предзаполненным сообщением и выбором режима.
            val sheetTitle = compose.activity.getString(com.dsh.feature.chat.R.string.qs_title)
            val queueTitle = compose.activity.getString(com.dsh.feature.chat.R.string.qs_queue_title)
            val steerTitle = compose.activity.getString(com.dsh.feature.chat.R.string.qs_steer_title)
            val saveLabel = compose.activity.getString(com.dsh.feature.chat.R.string.qs_save)
            compose.onNodeWithText(sheetTitle).assertIsDisplayed()
            compose.onNodeWithText(queueTitle).assertIsDisplayed()
            compose.onNodeWithText(steerTitle).assertIsDisplayed()
            assertTrue(sentPlain.isEmpty())
            assertTrue(sentWithMode.isEmpty())

            // Переключаемся на «Уточнить сейчас», правим текст и нажимаем «Сохранить».
            compose.onNodeWithText(steerTitle).performClick()
            advanceAndIdle(200L)

            val sheetInputDesc = compose.activity.getString(com.dsh.feature.chat.R.string.qs_message_placeholder)
            val sheetInput = compose.onNode(hasContentDescription(sheetInputDesc))
            sheetInput.performTextReplacement("Проверь миграцию v6")
            advanceAndIdle(200L)

            compose.onNodeWithText(saveLabel).performClick()
            advanceAndIdle()

            assertEquals(listOf("Проверь миграцию v6" to PromptDeliveryMode.STEER), sentWithMode)
            assertTrue(sentPlain.isEmpty())
            assertTrue(compose.onAllNodes(hasText(sheetTitle)).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun queueOrSteerSheetRespectsScreenLockAndDefaultsToQueue() {
        val delivered = mutableListOf<Pair<String, PromptDeliveryMode>>()
        withManualClock {
            var localLocked by mutableStateOf(true)
            compose.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalScreenLocked provides localLocked) {
                        QueueOrSteerSheet(
                            initialText = "Скрыто под замком",
                            onConfirm = { text, mode -> delivered += text to mode },
                            onDismiss = {},
                        )
                    }
                }
            }
            val sheetTitle = compose.activity.getString(com.dsh.feature.chat.R.string.qs_title)
            val saveLabel = compose.activity.getString(com.dsh.feature.chat.R.string.qs_save)
            advanceAndIdle()
            assertTrue(compose.onAllNodes(hasText(sheetTitle)).fetchSemanticsNodes().isEmpty())
            assertTrue(delivered.isEmpty())

            compose.runOnUiThread {
                ScreenLockState.locked = true
                localLocked = false
            }
            advanceAndIdle()
            assertTrue(compose.onAllNodes(hasText(sheetTitle)).fetchSemanticsNodes().isEmpty())
            assertTrue(delivered.isEmpty())

            compose.runOnUiThread {
                ScreenLockState.locked = false
            }
            advanceAndIdle()
            compose.onNodeWithText(sheetTitle).assertIsDisplayed()
            compose.onNodeWithText(saveLabel).performClick()
            advanceAndIdle()
            assertEquals(listOf("Скрыто под замком" to PromptDeliveryMode.QUEUE), delivered)
        }
    }

    @Test
    fun initialSheetQueueSteerRendersDirectlyInDarkTheme() {
        val delivered = mutableListOf<Pair<String, PromptDeliveryMode>>()
        withManualClock {
            compose.setContent {
                DshTheme(darkTheme = true) {
                    ModernChatScreen(
                        messages = listOf(ChatMessage("local-host", "s1", "u1", MessageRole.USER, "Покажи diff")),
                        onSendMessage = {},
                        onSendMessageWithMode = { text, mode -> delivered += text to mode },
                        isThinking = true,
                        sessionId = "s1",
                        initialSheet = "queue-steer",
                        wave6State = ChatWave6State(chatMode = ChatMode.AGENT, isCodingMode = true),
                    )
                }
            }
            val sheetTitle = compose.activity.getString(com.dsh.feature.chat.R.string.qs_title)
            val saveLabel = compose.activity.getString(com.dsh.feature.chat.R.string.qs_save)
            advanceAndIdle()
            compose.onNodeWithText(sheetTitle).assertIsDisplayed()
            compose.onNodeWithText(saveLabel).performClick()
            advanceAndIdle()
            assertEquals(listOf("Покажи diff" to PromptDeliveryMode.QUEUE), delivered)
        }
    }
}
