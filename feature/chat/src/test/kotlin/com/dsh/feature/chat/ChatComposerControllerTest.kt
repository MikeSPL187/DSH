package com.dsh.feature.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.dsh.core.model.ChatMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ChatComposerControllerTest {

    @Before
    fun clearBefore() {
        SessionDraftStore.clearAll()
    }

    @After
    fun clearAfter() {
        SessionDraftStore.clearAll()
    }

    @Test
    fun singleCapturedSendLambdaAlwaysSendsLatestTypedTextNotFirstChar() {
        val persistedInput = mutableStateOf(TextFieldValue(""))
        val incognitoInput = mutableStateOf(TextFieldValue(""))
        val commandToken = mutableStateOf<String?>(null)
        val draftKey = SessionDraftStore.keyFor("direct-local", null, "unit-1")
        val wave6 = mutableStateOf(ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false))
        val sent = mutableListOf<String>()
        var stickCalls = 0

        val controller = ChatComposerController(
            persistedInputStateRef = mutableStateOf(persistedInput),
            incognitoInputStateRef = mutableStateOf(incognitoInput),
            activeCommandTokenState = commandToken,
            persistedDraftKeyRef = mutableStateOf<String?>(draftKey),
            draftKeyRef = mutableStateOf(draftKey),
            wave6StateRef = wave6,
            attachmentsRef = mutableStateOf(emptyList()),
            onBtwPromptRef = mutableStateOf(null),
            onSendMessageRef = mutableStateOf({ sent += it }),
            onStickToBottomRef = mutableStateOf({ stickCalls++ }),
        )

        // Capture a SINGLE callback right before typing (simulating Compose memoization)
        val memoizedOnSend: () -> Unit = { controller.send() }
        val memoizedOnChange: (TextFieldValue) -> Unit = { controller.updateInputValue(it) }

        val fullPrompt = "Расскажи про Deepseek V4.1 Flash 1214"
        var acc = ""
        for (ch in fullPrompt) {
            acc += ch
            memoizedOnChange(TextFieldValue(acc, TextRange(acc.length), composition = TextRange(0, acc.length)))
        }
        // Live state retains IME composing span while typing; persisted store strips stale composition.
        assertEquals(TextRange(0, fullPrompt.length), persistedInput.value.composition)
        assertNull(SessionDraftStore.get(draftKey).composition)
        assertEquals(fullPrompt, SessionDraftStore.get(draftKey).text)

        memoizedOnSend()

        assertEquals(listOf(fullPrompt), sent)
        assertEquals(1, stickCalls)
        assertEquals("", persistedInput.value.text)
        assertNull(persistedInput.value.composition)
        assertEquals("", SessionDraftStore.get(draftKey).text)
    }

    @Test
    fun incognitoModeSwitchThroughMemoizedCallbacksStaysIsolatedInRam() {
        val persistedInput = mutableStateOf(TextFieldValue(""))
        val incognitoInput = mutableStateOf(TextFieldValue(""))
        val commandToken = mutableStateOf<String?>(null)
        val persistedKey = mutableStateOf<String?>("direct-local\u0000__new__\u0000unit-2")
        val draftKey = mutableStateOf("direct-local\u0000__new__\u0000unit-2")
        val wave6 = mutableStateOf(ChatWave6State(chatMode = ChatMode.DIRECT, isCodingMode = false))
        val sent = mutableListOf<String>()

        val controller = ChatComposerController(
            persistedInputStateRef = mutableStateOf(persistedInput),
            incognitoInputStateRef = mutableStateOf(incognitoInput),
            activeCommandTokenState = commandToken,
            persistedDraftKeyRef = persistedKey,
            draftKeyRef = draftKey,
            wave6StateRef = wave6,
            attachmentsRef = mutableStateOf(emptyList()),
            onBtwPromptRef = mutableStateOf(null),
            onSendMessageRef = mutableStateOf({ sent += it }),
            onStickToBottomRef = mutableStateOf({}),
        )

        val memoizedOnSend: () -> Unit = { controller.send() }
        val memoizedOnChange: (TextFieldValue) -> Unit = { controller.updateInputValue(it) }

        // Switch to Incognito without replacing the captured callbacks
        wave6.value = ChatWave6State(chatMode = ChatMode.INCOGNITO, isCodingMode = false)
        persistedKey.value = null
        draftKey.value = "incognito:direct-local:unit-2"

        memoizedOnChange(TextFieldValue("С", TextRange(1)))
        memoizedOnChange(TextFieldValue("Секрет", TextRange(6)))
        assertEquals("", persistedInput.value.text)
        assertEquals("Секрет", incognitoInput.value.text)
        assertEquals("", SessionDraftStore.get("direct-local\u0000__new__\u0000unit-2").text)

        memoizedOnSend()

        assertEquals(listOf("Секрет"), sent)
        assertEquals("", incognitoInput.value.text)
    }

    @Test
    fun sendIncludesActiveCommandAndAgentAttachmentsAndRoutesBtw() {
        val persistedInput = mutableStateOf(TextFieldValue("поясни код", TextRange(10)))
        val incognitoInput = mutableStateOf(TextFieldValue(""))
        val commandToken = mutableStateOf<String?>("goal")
        val wave6 = mutableStateOf(ChatWave6State(chatMode = ChatMode.AGENT, isCodingMode = true))
        val attachments = mutableStateOf(
            listOf(ChatAttachment(displayName = "Main.kt", workspaceRelativePath = "src/Main.kt", sizeBytes = 42)),
        )
        val sent = mutableListOf<String>()
        val btwSent = mutableListOf<String>()

        val controller = ChatComposerController(
            persistedInputStateRef = mutableStateOf(persistedInput),
            incognitoInputStateRef = mutableStateOf(incognitoInput),
            activeCommandTokenState = commandToken,
            persistedDraftKeyRef = mutableStateOf<String?>("local\u0000s1"),
            draftKeyRef = mutableStateOf("local\u0000s1"),
            wave6StateRef = wave6,
            attachmentsRef = attachments,
            onBtwPromptRef = mutableStateOf({ btwSent += it }),
            onSendMessageRef = mutableStateOf({ sent += it }),
            onStickToBottomRef = mutableStateOf({}),
        )

        controller.send()
        assertEquals(listOf("/goal @src/Main.kt\n\nпоясни код"), sent)
        assertNull(commandToken.value)

        attachments.value = emptyList()
        controller.updateInputText("/btw быстрый вопрос")
        controller.send()
        assertEquals(listOf("быстрый вопрос"), btwSent)
        assertEquals(1, sent.size)
    }
}
