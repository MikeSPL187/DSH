package com.dsh.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.dsh.core.model.ChatMode
import com.dsh.core.model.PromptDeliveryMode

/**
 * Контроллер живого состояния поля ввода и отправки сообщений чата.
 *
 * Всегда читает актуальные `MutableState` и `State` (через [rememberUpdatedState]) вместо
 * захвата снимка композиции локальной ссылкой `::send`, исключая устаревшие лямбды при
 * Strong Skipping Mode (Kotlin 2.1.10+).
 */
internal class ChatComposerController(
    private val persistedInputStateRef: State<MutableState<TextFieldValue>>,
    private val incognitoInputStateRef: State<MutableState<TextFieldValue>>,
    private val activeCommandTokenState: MutableState<String?>,
    private val persistedDraftKeyRef: State<String?>,
    private val draftKeyRef: State<String>,
    private val wave6StateRef: State<ChatWave6State>,
    private val attachmentsRef: State<List<ChatAttachment>>,
    private val onBtwPromptRef: State<((String) -> Unit)?>,
    private val onSendMessageRef: State<(String) -> Unit>,
    private val onStickToBottomRef: State<() -> Unit>,
    private val canPromptQueueOrSteerRef: State<Boolean> = mutableStateOf(false),
    private val onRequestQueueOrSteerRef: State<((String) -> Unit)?> = mutableStateOf(null),
    private val onSendMessageWithModeRef: State<((String, PromptDeliveryMode) -> Unit)?> = mutableStateOf(null),
) {
    fun currentInputValue(): TextFieldValue =
        if (wave6StateRef.value.isIncognito) incognitoInputStateRef.value.value else persistedInputStateRef.value.value

    fun updateInputValue(next: TextFieldValue) {
        if (wave6StateRef.value.isIncognito) {
            incognitoInputStateRef.value.value = next
        } else {
            persistedInputStateRef.value.value = next
            persistedDraftKeyRef.value?.let { SessionDraftStore.put(it, next) }
        }
    }

    fun updateInputText(nextText: String) {
        updateInputValue(TextFieldValue(nextText, TextRange(nextText.length)))
    }

    fun insertAtCursor(snippet: String) {
        updateInputValue(insertTextAtSelection(currentInputValue(), snippet))
    }

    fun setActiveCommand(token: String?) {
        activeCommandTokenState.value = token
    }

    fun clearActiveCommand() {
        activeCommandTokenState.value = null
    }

    fun send() {
        val currentWave6 = wave6StateRef.value
        val currentInput = currentInputValue()
        val currentAttachments = attachmentsRef.value
        val currentCommand = activeCommandTokenState.value
        val liveCanSend = currentInput.text.isNotBlank() || currentAttachments.isNotEmpty() || currentCommand != null
        if (!liveCanSend) return
        val attachmentBlock = if (currentWave6.chatMode == ChatMode.AGENT) {
            currentAttachments.filterNot { it.isImageAttachment() }
                .joinToString(" ") { it.asMessageReference() }
                .let { block -> if (block.isBlank()) "" else block + "\n\n" }
        } else {
            ""
        }
        val commandPrefix = currentCommand?.let { "/$it " } ?: ""
        val text = commandPrefix + attachmentBlock + currentInput.text.trim()
        val requestQueueOrSteer = onRequestQueueOrSteerRef.value
        val isSlash = text.trimStart().startsWith("/")
        if (canPromptQueueOrSteerRef.value && text.isNotBlank() && !isSlash && requestQueueOrSteer != null) {
            // Пока агент занят, не очищаем черновик до явного «Сохранить» в листе 67-4.
            requestQueueOrSteer(text)
            return
        }
        updateInputValue(TextFieldValue(""))
        if (!currentWave6.isIncognito) SessionDraftStore.clear(draftKeyRef.value)
        activeCommandTokenState.value = null
        val btwPrompt = parseBtwCommand(text)
        val btwHandler = onBtwPromptRef.value
        if (btwPrompt != null && btwHandler != null) {
            btwHandler(btwPrompt)
            return
        }
        onStickToBottomRef.value()
        onSendMessageRef.value(text)
    }

    /** Подтвердить отправку из листа `67-4` («В конец очереди» / «Уточнить сейчас») и очистить черновик. */
    fun confirmRunningSend(editedText: String, mode: PromptDeliveryMode) {
        val cleaned = editedText.trim()
        if (cleaned.isEmpty()) return
        val currentWave6 = wave6StateRef.value
        updateInputValue(TextFieldValue(""))
        if (!currentWave6.isIncognito) SessionDraftStore.clear(draftKeyRef.value)
        activeCommandTokenState.value = null
        onStickToBottomRef.value()
        val sendWithMode = onSendMessageWithModeRef.value
        if (sendWithMode != null) sendWithMode(cleaned, mode) else onSendMessageRef.value(cleaned)
    }
}

@Composable
internal fun rememberChatComposerController(
    persistedInputState: MutableState<TextFieldValue>,
    incognitoInputState: MutableState<TextFieldValue>,
    activeCommandTokenState: MutableState<String?>,
    persistedDraftKey: String?,
    draftKey: String,
    wave6State: ChatWave6State,
    attachments: List<ChatAttachment>,
    onBtwPrompt: ((String) -> Unit)?,
    onSendMessage: (String) -> Unit,
    onStickToBottom: () -> Unit,
    canPromptQueueOrSteer: Boolean = false,
    onRequestQueueOrSteer: ((String) -> Unit)? = null,
    onSendMessageWithMode: ((String, PromptDeliveryMode) -> Unit)? = null,
): ChatComposerController {
    val persistedRef = rememberUpdatedState(persistedInputState)
    val incognitoRef = rememberUpdatedState(incognitoInputState)
    val persistedKeyRef = rememberUpdatedState(persistedDraftKey)
    val draftKeyRef = rememberUpdatedState(draftKey)
    val wave6Ref = rememberUpdatedState(wave6State)
    val attachmentsRef = rememberUpdatedState(attachments)
    val btwRef = rememberUpdatedState(onBtwPrompt)
    val sendRef = rememberUpdatedState(onSendMessage)
    val stickRef = rememberUpdatedState(onStickToBottom)
    val canPromptRef = rememberUpdatedState(canPromptQueueOrSteer)
    val requestPromptRef = rememberUpdatedState(onRequestQueueOrSteer)
    val sendWithModeRef = rememberUpdatedState(onSendMessageWithMode)
    return remember(activeCommandTokenState) {
        ChatComposerController(
            persistedInputStateRef = persistedRef,
            incognitoInputStateRef = incognitoRef,
            activeCommandTokenState = activeCommandTokenState,
            persistedDraftKeyRef = persistedKeyRef,
            draftKeyRef = draftKeyRef,
            wave6StateRef = wave6Ref,
            attachmentsRef = attachmentsRef,
            onBtwPromptRef = btwRef,
            onSendMessageRef = sendRef,
            onStickToBottomRef = stickRef,
            canPromptQueueOrSteerRef = canPromptRef,
            onRequestQueueOrSteerRef = requestPromptRef,
            onSendMessageWithModeRef = sendWithModeRef,
        )
    }
}
