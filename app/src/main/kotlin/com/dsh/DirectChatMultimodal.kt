package com.dsh

import android.util.Base64
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.CsvTableParser
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.Tr
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.protocol.DeepResearchUpdate
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.ImageGenProviderKind
import com.dsh.core.protocol.PromptImagePart
import com.dsh.core.protocol.WebSearchProviderKind
import com.dsh.core.protocol.WebSearchResult
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.isImageAttachment
import com.dsh.runtime.host.DataInterpreterResult
import com.dsh.runtime.host.LocalDataInterpreter
import com.dsh.runtime.host.OOXmlQuickReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/**
 * Мультимодальные и исследовательские операции для [DirectChatCoordinator]:
 * - [analyzeAttachment]: анализ CSV/TSV/XLSX/DOCX/PDF через [LocalDataInterpreter] или строго в RAM в Инкогнито;
 * - [generateImage]: генерация и редактирование изображений через [ImageGenClient];
 * - [runDeepResearchTurn]: многоэтапный глубокий поиск со сносками `[1]`;
 * - кодирование изображений и текстовых вложений для Direct/Incognito.
 */
suspend fun DirectChatCoordinator.analyzeAttachment(
    attachment: ChatAttachment,
    workspaceDir: File,
) {
    val startMode = ui.chatMode
    val isIncognito = startMode == ChatMode.INCOGNITO
    val startSessionId = ui.selectedSessionId
    val ext = attachment.displayName.substringAfterLast('.', "").lowercase()
    analyzingAttachmentFlow.value = true
    try {
        val result: DataInterpreterResult = withContext(Dispatchers.IO) {
            val ramBytes = attachment.inMemoryBytes ?: resolveIncognitoRamBytes(attachment.workspaceRelativePath)
            if (isIncognito && ramBytes != null) {
                analyzeRamBytesOnly(attachment.displayName, ext, ramBytes)
            } else {
                val file = resolveAttachmentFile(attachment, workspaceDir)
                if (file == null || !file.isFile) {
                    DataInterpreterResult.Failed(
                        Tr.t("Attachment file not found", "Файл вложения не найден"),
                    )
                } else {
                    LocalDataInterpreter.analyze(
                        file = file,
                        layout = layout,
                        attachmentsDir = if (isIncognito) null else File(workspaceDir, "attachments"),
                        allowDiskExecution = !isIncognito,
                    )
                }
            }
        }

        if (result is DataInterpreterResult.Failed) {
            statusNoticeFlow.value = result.message
            return
        }

        val sessionId = ensureTargetSessionId(
            isIncognito = isIncognito,
            seedTitle = attachment.displayName,
            expectedMode = startMode,
            expectedSessionId = startSessionId,
        )
        val history = loadActiveBranchHistory(isIncognito, sessionIdOverride = sessionId)
        val allMsgs = if (!isIncognito) loadAllMessages(false, sessionId) else history
        val parentId = history.lastOrNull()?.messageId
        val nextSeq = nextSequenceFor(isIncognito, allMsgs)

        when (result) {
            is DataInterpreterResult.TableReady -> {
                needsLinuxDataInterpreterFlow.value = false
                needsLinuxSessionIdFlow.value = null
                val msgId = newMessageId(isIncognito, "tbl")
                dataTablesFlow.update { it + (msgId to result.payload) }
                val summary = result.payload.summary.ifBlank { attachment.displayName }
                val blocks = listOf(
                    MessageBlock.Text(summary),
                    MessageBlock.Card(Wave6CardCodec.CARD_DATA_TABLE, Wave6CardCodec.encodeDataTable(result.payload)),
                )
                persistAssistantMessage(isIncognito, sessionId, parentId, blocks, nextSeq, msgId)
            }
            is DataInterpreterResult.DocumentText -> {
                val preview = result.text.take(8_000)
                val blocks = listOf(MessageBlock.Text("### ${result.title}\n\n$preview"))
                persistAssistantMessage(isIncognito, sessionId, parentId, blocks, nextSeq)
            }
            is DataInterpreterResult.NeedsLinuxPython -> {
                needsLinuxDataInterpreterFlow.value = true
                needsLinuxSessionIdFlow.value = sessionId
                val blocks = buildList {
                    add(MessageBlock.Text(result.message))
                    val partial = result.partialTable
                    if (partial != null) {
                        add(MessageBlock.Card(Wave6CardCodec.CARD_DATA_TABLE, Wave6CardCodec.encodeDataTable(partial)))
                    } else {
                        add(MessageBlock.Card(Wave6CardCodec.CARD_NEEDS_LINUX, "{}"))
                    }
                }
                persistAssistantMessage(isIncognito, sessionId, parentId, blocks, nextSeq)
            }
            is DataInterpreterResult.Failed -> Unit
        }
    } finally {
        analyzingAttachmentFlow.value = false
    }
}

suspend fun DirectChatCoordinator.generateImage(
    prompt: String,
    workspaceDir: File,
    editingArtifact: GeneratedImageArtifact? = null,
) {
    val cleanPrompt = SecretScrubber.scrub(prompt.trim())
    if (cleanPrompt.isEmpty()) return

    val target = imageTargetResolver(ui.currentAppSettings.imageGenProvider)
    if (target == null) {
        statusNoticeFlow.value = context.getString(R.string.direct_image_no_key)
        return
    }
    val (kind, baseUrl, refs) = target
    val startMode = ui.chatMode
    val isIncognito = startMode == ChatMode.INCOGNITO
    val startSessionId = ui.selectedSessionId
    pendingImageGenFlow.value = true

    try {
        val model = when (kind) {
            ImageGenProviderKind.OPENAI_COMPAT -> "gpt-image-1"
            ImageGenProviderKind.GEMINI_IMAGEN -> "gemini-2.0-flash-preview-image-generation"
            ImageGenProviderKind.OPENROUTER -> "google/gemini-2.5-flash-image-preview"
        }
        val result = withContext(Dispatchers.IO) {
            keyAccessor.withFirstKey(refs) { key ->
                if (editingArtifact != null) {
                    val srcBytes = Wave6MediaExport.readImageBytes(
                        editingArtifact.localPath,
                        editingArtifact.inMemoryPngBase64,
                    ) ?: return@withFirstKey Result.failure(
                        IllegalStateException(Tr.t("Source image unavailable", "Исходное изображение недоступно")),
                    )
                    imageGenClient.edit(
                        provider = kind,
                        baseUrl = baseUrl,
                        apiKey = key,
                        model = model,
                        prompt = cleanPrompt,
                        imagePngBytes = srcBytes,
                    )
                } else {
                    imageGenClient.generate(
                        provider = kind,
                        baseUrl = baseUrl,
                        apiKey = key,
                        model = model,
                        prompt = cleanPrompt,
                    )
                }
            }
        }
        if (result == null) {
            statusNoticeFlow.value = context.getString(R.string.direct_image_no_key)
            return
        }
        result.fold(
            onSuccess = { img ->
                val (w, h) = withContext(Dispatchers.Default) { Wave6MediaExport.imageDimensions(img.pngBytes) }
                val artifactId = "img_${UUID.randomUUID().toString().take(8)}"
                val artifact = if (isIncognito) {
                    val b64 = withContext(Dispatchers.Default) {
                        Base64.encodeToString(img.pngBytes, Base64.NO_WRAP)
                    }
                    GeneratedImageArtifact(
                        id = artifactId,
                        prompt = cleanPrompt,
                        model = model,
                        localPath = null,
                        inMemoryPngBase64 = b64,
                        width = w,
                        height = h,
                        createdAt = System.currentTimeMillis(),
                    )
                } else {
                    val savedPath = withContext(Dispatchers.IO) {
                        val dir = File(workspaceDir, "attachments").apply { mkdirs() }
                        val file = File(dir, "$artifactId.png")
                        file.writeBytes(img.pngBytes)
                        file.absolutePath
                    }
                    GeneratedImageArtifact(
                        id = artifactId,
                        prompt = cleanPrompt,
                        model = model,
                        localPath = savedPath,
                        inMemoryPngBase64 = null,
                        width = w,
                        height = h,
                        createdAt = System.currentTimeMillis(),
                    )
                }
                val sid = ensureTargetSessionId(
                    isIncognito = isIncognito,
                    seedTitle = cleanPrompt,
                    expectedMode = startMode,
                    expectedSessionId = startSessionId,
                )
                val history = loadActiveBranchHistory(isIncognito, sessionIdOverride = sid)
                val allMsgs = if (!isIncognito) loadAllMessages(false, sid) else history
                val userMsg = persistUserMessage(
                    isIncognito = isIncognito,
                    sessionId = sid,
                    displayText = cleanPrompt,
                    parentMessageId = history.lastOrNull()?.messageId,
                    quote = null,
                    nextSeq = nextSequenceFor(isIncognito, allMsgs),
                )
                val caption = img.revisedPrompt?.takeIf { it.isNotBlank() } ?: cleanPrompt
                val blocks = listOf(
                    MessageBlock.Text(caption),
                    MessageBlock.Card(Wave6CardCodec.CARD_GENERATED_IMAGE, Wave6CardCodec.encodeGeneratedImage(artifact)),
                )
                persistAssistantMessage(isIncognito, sid, userMsg.messageId, blocks, userMsg.seq + 1L)
            },
            onFailure = { err ->
                statusNoticeFlow.value = SecretScrubber.scrub(err.message ?: context.getString(R.string.direct_offline))
            },
        )
    } finally {
        pendingImageGenFlow.value = false
    }
}

internal suspend fun DirectChatCoordinator.runDeepResearchTurn(
    question: String,
    profile: DirectLlmProfile,
    llmRefs: List<String>,
    isIncognito: Boolean,
    sessionId: String,
    userMsg: ChatMessage,
    persistAssistant: (suspend (List<MessageBlock>) -> Unit)? = null,
) {
    suspend fun saveReply(blocks: List<MessageBlock>) {
        if (persistAssistant != null) persistAssistant(blocks)
        else persistAssistantMessage(isIncognito, sessionId, userMsg.messageId, blocks, userMsg.seq + 1L)
    }

    val (searchProvider, customUrl) = currentSearchSettings()
    val searchRefs = searchVaultRefsResolver(searchProvider)
    val searchKey = keyAccessor.withFirstKey(searchRefs) { it }.orEmpty()
    if (searchKey.isBlank() && searchProvider != WebSearchProviderKind.SEARXNG) {
        val msg = "⚠️ ${context.getString(R.string.direct_search_no_key)}"
        saveReply(listOf(MessageBlock.Text(msg)))
        return
    }

    val llmKey = keyAccessor.withFirstKey(llmRefs) { it }.orEmpty()
    if (llmKey.isBlank() && !profile.isLocalOllama) {
        val msg = "⚠️ ${context.getString(R.string.direct_no_key)}"
        saveReply(listOf(MessageBlock.Text(msg)))
        return
    }

    val acc = StringBuilder()
    var completedSources: List<CitationSource> = emptyList()
    var failureText: String? = null
    var streamingStarted = false
    deepResearchSessionIdFlow.value = sessionId

    try {
        deepResearchOrchestrator.run(
            question = question,
            profile = profile,
            llmApiKey = llmKey,
            searchProvider = searchProvider,
            searchApiKey = searchKey,
            searchCustomUrl = customUrl,
        ).collect { update ->
            when (update) {
                is DeepResearchUpdate.Stage -> {
                    deepResearchSessionIdFlow.value = sessionId
                    deepResearchProgressFlow.value = update.progress
                }
                is DeepResearchUpdate.Delta -> {
                    if (!streamingStarted) {
                        streamingStarted = true
                        beginStreaming(isIncognito)
                    }
                    acc.append(update.text)
                    appendStreamingText(isIncognito, update.text)
                }
                is DeepResearchUpdate.Completed -> {
                    if (update.reportMarkdown.isNotBlank()) {
                        acc.clear()
                        acc.append(update.reportMarkdown)
                    }
                    if (streamingStarted) flushStreaming(isIncognito)
                    completedSources = update.sources
                    deepResearchSessionIdFlow.value = sessionId
                    deepResearchProgressFlow.value = DeepResearchProgress(
                        phase = DeepResearchPhase.DONE,
                        completedSources = update.sources.size,
                        totalSources = update.sources.size,
                    )
                }
                is DeepResearchUpdate.Failed -> {
                    if (streamingStarted) flushStreaming(isIncognito)
                    failureText = update.message
                    deepResearchSessionIdFlow.value = sessionId
                    deepResearchProgressFlow.value = DeepResearchProgress(
                        phase = DeepResearchPhase.FAILED,
                        message = update.message,
                    )
                }
            }
        }
    } catch (cancelled: CancellationException) {
        clearDeepResearchProgress()
        throw cancelled
    }

    val blocks = buildAssistantBlocks("", acc.toString(), failureText, completedSources)
    saveReply(blocks)
}

internal suspend fun DirectChatCoordinator.encodeAttachmentsForDirect(
    attachments: List<ChatAttachment>,
    workspaceDir: File,
    isIncognito: Boolean,
    ramBytesById: Map<String, ByteArray> = emptyMap(),
): Pair<List<PromptImagePart>, Boolean> = withContext(Dispatchers.IO) {
    var hadTooLarge = false
    var totalInlineBytes = 0L
    val encoded = attachments.mapNotNull { att ->
        if (!att.isImageAttachment()) return@mapNotNull null
        val ram = att.inMemoryBytes ?: resolveIncognitoRamBytes(att.workspaceRelativePath, ramBytesById)
        val part = if (ram != null) {
            if (ram.size.toLong() > PromptImageEncoder.MAX_SOURCE_BYTES) {
                hadTooLarge = true
                null
            } else {
                val mime = detectImageMimeType(ram, att.displayName)
                PromptImageEncoder.encodeBytes(ram, mime, att.displayName)
            }
        } else if (!isIncognito) {
            val file = resolveAttachmentFile(att, workspaceDir) ?: return@mapNotNull null
            val header = runCatching {
                file.inputStream().use { s -> ByteArray(12).let { b -> b.copyOf(s.read(b).coerceAtLeast(0)) } }
            }.getOrNull()
            val mime = detectImageMimeType(header, att.displayName)
            when (val res = PromptImageEncoder.encodeResult(file, mime, att.displayName)) {
                is PromptImageEncoder.EncodeResult.Ok -> res.part
                PromptImageEncoder.EncodeResult.TooLarge -> {
                    hadTooLarge = true
                    null
                }
                else -> null
            }
        } else {
            null
        }
        if (part != null) {
            val nextTotal = totalInlineBytes + PromptImageEncoder.estimatedPayloadBytes(part)
            if (nextTotal > PromptImageEncoder.MAX_REQUEST_INLINE_IMAGE_BYTES) {
                hadTooLarge = true
                null
            } else {
                totalInlineBytes = nextTotal
                part
            }
        } else {
            null
        }
    }
    encoded to hadTooLarge
}

internal suspend fun DirectChatCoordinator.buildNonImagePromptContext(
    attachments: List<ChatAttachment>,
    workspaceDir: File,
    isIncognito: Boolean,
    ramBytesById: Map<String, ByteArray> = emptyMap(),
): String? = withContext(Dispatchers.IO) {
    val docs = attachments.filterNot { it.isImageAttachment() }
    if (docs.isEmpty()) return@withContext null
    val parts = docs.mapNotNull { att ->
        val ext = att.displayName.substringAfterLast('.', "").lowercase()
        val ram = att.inMemoryBytes ?: resolveIncognitoRamBytes(att.workspaceRelativePath, ramBytesById)
        if (isIncognito && ram != null) {
            when (ext) {
                "csv", "tsv" -> {
                    val payload = CsvTableParser.parse(
                        text = ram.decodeToString(),
                        title = att.displayName,
                        preferredDelimiter = if (ext == "tsv") '\t' else null,
                    )
                    "[File ${att.displayName}]\n${payload.summary}"
                }
                "xlsx" -> runCatching {
                    val payload = OOXmlQuickReader.readXlsx(ByteArrayInputStream(ram), att.displayName)
                    "[File ${att.displayName}]\n${payload.summary}"
                }.getOrNull()
                "docx" -> runCatching {
                    "[File ${att.displayName}]\n${OOXmlQuickReader.readDocx(ByteArrayInputStream(ram)).take(4000)}"
                }.getOrNull()
                else -> "[Attached: ${att.displayName}]"
            }
        } else if (!isIncognito) {
            val file = resolveAttachmentFile(att, workspaceDir) ?: return@mapNotNull "[Attached: ${att.displayName}]"
            when (val res = LocalDataInterpreter.analyze(file, layout, attachmentsDir = null, allowDiskExecution = false)) {
                is DataInterpreterResult.TableReady -> "[File ${att.displayName}]\n${res.payload.summary}"
                is DataInterpreterResult.DocumentText -> "[File ${att.displayName}]\n${res.text.take(4000)}"
                else -> "[Attached: ${att.displayName}]"
            }
        } else {
            "[Attached: ${att.displayName}]"
        }
    }
    parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
}

internal fun analyzeRamBytesOnly(name: String, ext: String, bytes: ByteArray): DataInterpreterResult = when (ext) {
    "csv", "tsv" -> DataInterpreterResult.TableReady(
        payload = CsvTableParser.parse(
            text = bytes.decodeToString(),
            title = name,
            preferredDelimiter = if (ext == "tsv") '\t' else null,
        ),
        usedPython = false,
    )
    "xlsx" -> runCatching {
        DataInterpreterResult.TableReady(
            payload = OOXmlQuickReader.readXlsx(ByteArrayInputStream(bytes), name),
            usedPython = false,
        )
    }.getOrElse { err ->
        DataInterpreterResult.Failed(
            SecretScrubber.scrub(err.message ?: Tr.t("Failed to read .xlsx", "Не удалось прочитать .xlsx")),
        )
    }
    "docx" -> runCatching {
        DataInterpreterResult.DocumentText(
            title = name,
            text = OOXmlQuickReader.readDocx(ByteArrayInputStream(bytes)),
        )
    }.getOrElse { err ->
        DataInterpreterResult.Failed(
            SecretScrubber.scrub(err.message ?: Tr.t("Failed to read .docx", "Не удалось прочитать .docx")),
        )
    }
    "pdf" -> DataInterpreterResult.NeedsLinuxPython(
        partialTable = null,
        message = Tr.t(
            "Incognito mode keeps files strictly in RAM without writing PDFs to Linux disk.",
            "Режим Инкогнито не записывает PDF на диск Linux. Для глубокого разбора PDF перейдите в обычный чат.",
        ),
    )
    else -> DataInterpreterResult.Failed(Tr.t("Unsupported file format: .$ext", "Неподдерживаемый формат файла: .$ext"))
}

internal fun resolveIncognitoRamBytes(
    relativePath: String,
    preTakenById: Map<String, ByteArray> = emptyMap(),
): ByteArray? {
    if (!relativePath.startsWith("ram://")) return null
    val id = relativePath.removePrefix("ram://")
    return preTakenById[id] ?: IncognitoStore.state.value.attachments.firstOrNull { it.id == id }?.bytes
}

internal fun resolveAttachmentFile(att: ChatAttachment, workspaceDir: File): File? =
    listOfNotNull(
        att.localPath?.let(::File),
        File(workspaceDir, att.workspaceRelativePath),
        att.workspaceRelativePath.takeIf { it.isNotBlank() }?.let { File(workspaceDir.parentFile, it) },
    ).firstOrNull { it.isFile }

internal fun buildSearchAugmentedPrompt(question: String, results: List<WebSearchResult>): String = buildString {
    appendLine("Web search results:")
    results.forEachIndexed { idx, r ->
        appendLine("[${idx + 1}] ${r.title} (${r.domain}) — ${r.url}")
        if (r.snippet.isNotBlank()) appendLine("    ${r.snippet.take(400)}")
    }
    appendLine()
    append("User question: ")
    append(question)
}

internal fun WebSearchResult.toCitation(index: Int): CitationSource = CitationSource(
    index = index,
    url = url,
    domain = domain,
    title = title,
    snippet = snippet,
    fetchedOk = true,
)

internal fun detectImageMimeType(bytes: ByteArray?, fallbackName: String): String {
    if (bytes != null && bytes.size >= 3) {
        if ((bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 4 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1].toInt() == 0x50 &&
            bytes[2].toInt() == 0x4E &&
            bytes[3].toInt() == 0x47
        ) {
            return "image/png"
        }
        if (bytes.size >= 12 &&
            bytes[0].toInt() == 'R'.code && bytes[1].toInt() == 'I'.code &&
            bytes[2].toInt() == 'F'.code && bytes[3].toInt() == 'F'.code &&
            bytes[8].toInt() == 'W'.code && bytes[9].toInt() == 'E'.code &&
            bytes[10].toInt() == 'B'.code && bytes[11].toInt() == 'P'.code
        ) {
            return "image/webp"
        }
        if (bytes.size >= 4 &&
            bytes[0].toInt() == 'G'.code && bytes[1].toInt() == 'I'.code &&
            bytes[2].toInt() == 'F'.code && bytes[3].toInt() == '8'.code
        ) {
            return "image/gif"
        }
    }
    return mimeTypeForImage(fallbackName)
}

internal fun mimeTypeForImage(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    else -> "image/jpeg"
}
