package com.dsh

import com.dsh.core.data.DshRepository
import com.dsh.core.data.StreamingTextBuffer
import com.dsh.core.model.ChatMode
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Запуск эфемерного побочного вопроса `/btw` (через `session/btw` Host RPC с fallback на [com.dsh.ai.QuickLlm]
 * и коалесингом стрима через [StreamingTextBuffer] (`AG-OPT-01`)).
 */
internal fun launchBtwSideThread(
    context: android.content.Context,
    scope: CoroutineScope,
    repository: DshRepository,
    hostId: String,
    sessionId: String?,
    question: String,
    preferredProviderId: String?,
    preferredModelId: String?,
    onStateChanged: (com.dsh.feature.chat.BtwState) -> Unit,
): Job {
    onStateChanged(com.dsh.feature.chat.BtwState(prompt = question, streaming = true))
    return scope.launch {
        val acc = StringBuilder()
        var rpcSucceeded = false
        var rpcError: String? = null
        var activeSource = "session/btw"
        val buffer = StreamingTextBuffer(this)
        val publisher = launch {
            buffer.snapshots.collect { snapshot ->
                if (snapshot.isEmpty()) return@collect
                onStateChanged(
                    com.dsh.feature.chat.BtwState(
                        prompt = question,
                        answer = snapshot,
                        streaming = true,
                        source = activeSource,
                    ),
                )
            }
        }
        try {
            if (!sessionId.isNullOrBlank()) {
                runSuspendCatching {
                    repository.streamBtw(hostId, sessionId, question).collect { chunk ->
                        when (chunk) {
                            is com.dsh.core.protocol.SessionBtwChunk.Delta -> {
                                acc.append(chunk.text)
                                buffer.append(chunk.text, baseline = false)
                            }
                            is com.dsh.core.protocol.SessionBtwChunk.Done -> {
                                rpcSucceeded = acc.isNotEmpty()
                            }
                            is com.dsh.core.protocol.SessionBtwChunk.Error -> {
                                rpcError = chunk.message.takeIf { it.isNotBlank() } ?: context.getString(R.string.btw_offline)
                            }
                            is com.dsh.core.protocol.SessionBtwChunk.Reasoning -> Unit
                        }
                    }
                }
            }
            if (rpcSucceeded || acc.isNotEmpty()) {
                publisher.cancel()
                buffer.flushNow()
                onStateChanged(
                    com.dsh.feature.chat.BtwState(
                        prompt = question,
                        answer = acc.toString(),
                        streaming = false,
                        error = rpcError,
                        source = "session/btw",
                    ),
                )
                return@launch
            }
            activeSource = "quick-llm"
            buffer.clear()
            val fallback = com.dsh.ai.QuickLlm.ask(
                system = "Answer concisely in the user's language. Ephemeral side question (/btw).",
                user = question,
                maxTokens = 1024,
                preferredProviderId = preferredProviderId,
                preferredModelId = preferredModelId,
            ) { partial ->
                buffer.append(partial, baseline = true)
            }
            publisher.cancel()
            buffer.flushNow()
            val finalState = when (fallback) {
                is com.dsh.ai.DeepSeekQuick.Outcome.Ok ->
                    com.dsh.feature.chat.BtwState(prompt = question, answer = fallback.text, streaming = false, source = "quick-llm")
                com.dsh.ai.DeepSeekQuick.Outcome.NoKey ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_no_key))
                com.dsh.ai.DeepSeekQuick.Outcome.BadKey ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_bad_key))
                com.dsh.ai.DeepSeekQuick.Outcome.NoBalance ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_no_balance))
                com.dsh.ai.DeepSeekQuick.Outcome.Offline ->
                    com.dsh.feature.chat.BtwState(prompt = question, streaming = false, error = context.getString(R.string.btw_offline))
            }
            onStateChanged(finalState)
        } finally {
            publisher.cancel()
        }
    }
}

/**
 * При выборе пользовательского пресета/субагента с заданным `model` в `.md` frontmatter
 * автоматически применяет его модель к будущей/текущей сессии.
 */
internal suspend fun applyPresetConfiguredModel(
    presetId: String,
    dynamicPresets: List<com.dsh.core.model.AgentPresetGroupInfo>,
    dshHomeDir: File,
    projectDir: File,
    effectiveModelGroups: List<com.dsh.core.model.ModelProviderGroup>,
    modelIdByName: Map<String, String>,
    defaultProvider: String,
    modelSelection: ChatModelSelection,
    settingsRepository: com.dsh.core.data.DefaultSettingsRepository,
    repository: DshRepository,
    hostId: String,
    chatMode: ChatMode,
    sessionId: String?,
) {
    val presetModel = dynamicPresets.firstOrNull { it.id == presetId }?.model?.trim()?.takeIf { it.isNotEmpty() }
        ?: withContext(Dispatchers.IO) {
            com.dsh.feature.settings.logic.SubagentsStore.resolvePresetModel(dshHomeDir, projectDir, presetId)
        }
    if (presetModel == null) {
        settingsRepository.updateSettings { it.copy(transcriptView = presetId) }
        return
    }
    var matchedGroup: com.dsh.core.model.ModelProviderGroup? = null
    var matchedItem: com.dsh.core.model.ModelItem? = null
    for (grp in effectiveModelGroups) {
        val found = grp.models.firstOrNull {
            it.id.equals(presetModel, ignoreCase = true) || it.name.equals(presetModel, ignoreCase = true)
        }
        if (found != null) {
            matchedGroup = grp
            matchedItem = found
            break
        }
    }
    val resolvedModelId = matchedItem?.id ?: modelIdByName[presetModel] ?: presetModel
    val resolvedName = matchedItem?.name
        ?: modelIdByName.entries.firstOrNull { it.value.equals(resolvedModelId, ignoreCase = true) }?.key
        ?: resolvedModelId
    val resolvedProvider = matchedGroup?.id ?: defaultProvider
    modelSelection.rememberChoice(resolvedName)
    DirectProfileResolver.setActiveSelection(resolvedProvider, resolvedModelId)
    settingsRepository.updateSettings {
        it.copy(transcriptView = presetId, defaultModel = resolvedModelId)
    }
    if (chatMode == ChatMode.AGENT && sessionId != null) {
        repository.selectModel(hostId, sessionId, resolvedModelId, resolvedProvider, displayName = resolvedName)
    }
}
