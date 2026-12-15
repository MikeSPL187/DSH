package com.dsh

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dsh.core.data.ContextRepository
import com.dsh.core.data.fileMention
import com.dsh.core.data.localDocCandidates
import com.dsh.core.data.localFileCandidates
import com.dsh.core.data.richContextBaseCandidates
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.MessageRole
import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.ReferenceCandidate
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.SafePublicDns
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.PermissionPreset
import com.dsh.feature.chat.asMessageReference
import com.dsh.feature.chat.isImageAttachment
import com.dsh.feature.chat.parseBtwCommand
import com.dsh.runtime.host.CtagsRunner
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.WorkspaceCodeIntel
import com.dsh.runtime.host.WorkspaceGit
import com.dsh.terminal.TerminalHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

private val FENCED_CODE_REGEX = Regex("```[\\s\\S]*?```")
private val RICH_MENTION_DETECT_REGEX = Regex(
    """(?<=^|\s)@(?:diff|commit(?::[0-9a-fA-F]{4,40})?|terminal|problems|web:\S+|docs(?::\S+)?|clipboard)(?=$|[\s,;!?)\]]|\.(?=\s|$))|(?<=^|\s)@"docs:[^"]+"""",
    RegexOption.IGNORE_CASE,
)
private val DIFF_MENTION_REGEX = Regex("""(?<=^|\s)@diff(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val COMMIT_MENTION_REGEX = Regex("""(?<=^|\s)@commit(?::([0-9a-fA-F]{4,40}))?(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val TERMINAL_MENTION_REGEX = Regex("""(?<=^|\s)@terminal(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val PROBLEMS_MENTION_REGEX = Regex("""(?<=^|\s)@problems(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val WEB_MENTION_REGEX = Regex("""(?<=^|\s)@web:(\S+)""", RegexOption.IGNORE_CASE)
private val DOCS_QUOTED_REGEX = Regex("""(?<=^|\s)@"docs:([^"]+)"""", RegexOption.IGNORE_CASE)
private val DOCS_PLAIN_REGEX = Regex("""(?<=^|\s)@docs(?::(\S+))?(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val CLIPBOARD_MENTION_REGEX = Regex("""(?<=^|\s)@clipboard(?=$|[\s,;!?)\]]|\.(?=\s|$))""", RegexOption.IGNORE_CASE)
private val HTML_SCRIPT_STYLE_REGEX = Regex("""<(script|style)\b[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")
private val MULTI_NL_REGEX = Regex("""\n{3,}""")

/**
 * Эффект полнодуплексного режима «Живой голос» (`DuplexVoiceController`) для [ChatRoute]:
 * 1) гарантированная остановка микрофона и TTS при `Lifecycle.Event.ON_STOP` и `onDispose`;
 * 2) автоотправка распознанной реплики пользователя в чат;
 * 3) автоматическое озвучивание нового завершённого ответа ассистента с поддержкой `< 20 мс` barge-in.
 */
@Composable
internal fun ChatRouteDuplexVoiceEffect(
    runtimeUi: AppRuntimeUiState,
    voice: VoiceInput,
    messages: List<ChatMessage>,
    isThinking: Boolean,
    onSendUtterance: (String) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestSend by rememberUpdatedState(onSendUtterance)

    DisposableEffect(lifecycle, voice) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && runtimeUi.voiceDuplexActive) {
                voice.stopDuplex()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (runtimeUi.voiceDuplexActive) {
                voice.stopDuplex()
            }
        }
    }

    LaunchedEffect(runtimeUi.voiceDuplexActive, runtimeUi.duplexVoiceUtterance) {
        if (!runtimeUi.voiceDuplexActive) return@LaunchedEffect
        val utterance = runtimeUi.duplexVoiceUtterance?.trim()
        if (!utterance.isNullOrEmpty()) {
            runtimeUi.duplexVoiceUtterance = null
            latestSend(utterance)
        }
    }

    var wasThinking by remember { mutableStateOf(false) }
    var lastSpokenMessageId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isThinking, runtimeUi.voiceDuplexActive, messages.size) {
        if (!runtimeUi.voiceDuplexActive) {
            wasThinking = isThinking
            return@LaunchedEffect
        }
        if (wasThinking && !isThinking) {
            val reply = messages.lastOrNull { it.role == MessageRole.ASSISTANT }
            if (reply != null && reply.messageId != lastSpokenMessageId) {
                lastSpokenMessageId = reply.messageId
                val clean = stripMarkdownForSpeech(reply.visibleText())
                if (clean.isNotEmpty() && !clean.startsWith("⚠️")) {
                    voice.speakDuplex(clean)
                }
            }
        }
        wasThinking = isThinking
    }
}

internal fun stripMarkdownForSpeech(raw: String, maxChars: Int = 1_600): String =
    raw.replace(FENCED_CODE_REGEX, " ")
        .replace("`", "")
        .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
        .replace(Regex("""[#*_>~]+"""), " ")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
        .take(maxChars)

/** Прочитать текст буфера обмена строго по явному действию пользователя (выбор `@clipboard` или нажатие Отправить). */
internal fun readClipboardOnceOnUserAction(context: Context, maxChars: Int = 8_000): String {
    val cm = runCatching { context.getSystemService(ClipboardManager::class.java) }.getOrNull() ?: return ""
    val clip = runCatching { cm.primaryClip }.getOrNull() ?: return ""
    if (clip.itemCount <= 0) return ""
    return runCatching {
        clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().take(maxChars)
    }.getOrDefault("")
}

private fun stripFencedCodeBlocks(text: String): String =
    if (text.contains("```")) FENCED_CODE_REGEX.replace(text, " ") else text

/** Проверка наличия явного `@clipboard` вне блоков кода и email/URL. */
internal fun containsClipboardMention(text: String): Boolean =
    CLIPBOARD_MENTION_REGEX.containsMatchIn(stripFencedCodeBlocks(text))

/** Быстрая проверка наличия богатых `@`-ссылок в отправляемом сообщении. */
internal fun containsRichMentions(text: String, allowLocalSources: Boolean = true): Boolean {
    val scan = stripFencedCodeBlocks(text)
    return if (allowLocalSources) {
        RICH_MENTION_DETECT_REGEX.containsMatchIn(scan)
    } else {
        WEB_MENTION_REGEX.containsMatchIn(scan)
    }
}

/** Оформление цитаты перед текстом сообщения (общее для Agent и CONTINUABLE-субагентов). */
internal fun formatQuotedPrompt(text: String, quote: com.dsh.core.model.QuotedReply?): String {
    if (quote == null) return text
    val excerpt = quote.excerpt.trim().lineSequence().joinToString("\n") { "> $it" }
    val header = quote.authorLabel.takeIf { it.isNotBlank() }?.let { "> [$it]\n" } ?: ""
    return "$header$excerpt\n\n$text"
}

/** Снимок всех параметров отправки, захваченный синхронно в момент нажатия «Отправить». */
internal data class CapturedChatSend(
    val hostId: String,
    val sessionId: String?,
    val pendingChatId: String,
    val chatMode: ChatMode,
    val subagentView: com.dsh.feature.chat.SubagentView?,
    val providerId: String,
    val modelId: String,
    val agentModel: ModelChoice,
    val workspaceRoot: String,
    val workspaceName: String,
    val workspaceDir: File,
    val planMode: Boolean,
    val pendingPermission: String?,
    val quote: com.dsh.core.model.QuotedReply?,
    val attachments: List<ChatAttachment>,
    val deliveryMode: com.dsh.core.model.PromptDeliveryMode = com.dsh.core.model.PromptDeliveryMode.QUEUE,
)

/** Отправка уже развёрнутого текста строго в захваченную цель [captured] (без чтения живого UI-состояния после async). */
internal fun dispatchCapturedChatSend(
    finalText: String,
    captured: CapturedChatSend,
    d: ChatDeps,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    toast: (String, Boolean) -> Unit,
) {
    if (captured.chatMode != ChatMode.AGENT) {
        d.directCoordinator.send(
            text = finalText,
            preferredProviderId = captured.providerId,
            preferredModelId = captured.modelId,
            attachments = captured.attachments,
            workspaceDir = captured.workspaceDir,
            quote = captured.quote,
        )
        return
    }
    val view = captured.subagentView
    if (view != null && view.mode == com.dsh.core.model.SubagentInfo.Mode.CONTINUABLE) {
        val imageRefs = captured.attachments.filter { it.isImageAttachment() }
        val isRemoteHttpsHost = captured.hostId != com.dsh.core.model.HostDescriptor.Local().id && !captured.hostId.startsWith("ssh_")
        if (imageRefs.isNotEmpty() && isRemoteHttpsHost) {
            // На удалённом HTTPS Host локальные файлы телефона недоступны — сохраняем вложения и сообщаем (DSH-061).
            captured.attachments.forEach { item ->
                if (d.attachments.none { it.workspaceRelativePath == item.workspaceRelativePath }) d.attachments.add(item)
            }
            toast(context.getString(R.string.subagent_images_remote_unsupported), true)
            return
        }
        val quoted = formatQuotedPrompt(finalText, captured.quote)
        val textWithImages = if (imageRefs.isEmpty()) {
            quoted
        } else {
            toast(context.getString(R.string.subagent_images_as_path), true)
            val refsBlock = imageRefs.joinToString(" ") { it.asMessageReference() }
            if (quoted.isBlank()) refsBlock else "$quoted\n$refsBlock"
        }
        scope.launch {
            d.repository.context.promptSubagent(
                captured.hostId,
                view.parentSessionId,
                view.childSessionId,
                textWithImages,
                delivery = captured.deliveryMode.wireValue,
            )
                .onFailure { toast(context.getString(R.string.send_failed_toast, it.message.orEmpty()).trimEnd(' ', ':'), true) }
        }
        return
    }
    d.sender.send(
        finalText,
        captured.agentModel,
        ChatSender.SendSnapshot(
            hostId = captured.hostId,
            sessionId = captured.sessionId,
            pendingChatId = captured.pendingChatId,
            workspace = captured.workspaceRoot,
            workspaceName = captured.workspaceName,
            attachments = captured.attachments,
            quote = captured.quote,
            planMode = captured.planMode,
            pendingPermissionPreset = captured.pendingPermission,
            deliveryMode = captured.deliveryMode.wireValue,
        ),
    )
}

/**
 * Загрузить всех кандидатов автодополнения `@` (все 7 богатых источников + символы `ctags` + файлы и сессии)
 * строго на `Dispatchers.IO`, без обращения к `ClipboardManager`.
 */
internal suspend fun loadRichReferenceCandidates(
    repository: com.dsh.core.data.DshRepository,
    layout: RuntimeLayout,
    workspaceRoot: File,
    projectName: String,
    projectDir: File,
    hostId: String,
    sessionId: String?,
    chatMode: ChatMode,
    query: String,
    filesOnly: Boolean,
    changes: ChangesSummaryInfo?,
    lspErrorCount: Int,
    resources: android.content.res.Resources? = null,
): ContextRepository.Candidates = withContext(Dispatchers.IO) {
    val baseCandidates = if (chatMode == ChatMode.AGENT && !sessionId.isNullOrBlank()) {
        repository.context.candidates(hostId, sessionId, query, filesOnly)
    } else {
        ContextRepository.Candidates(localFileCandidates(projectDir, query), failed = false)
    }
    if (filesOnly) return@withContext baseCandidates

    val q = query.trim().removePrefix("@")
    val qLower = q.lowercase()
    val git = WorkspaceGit(layout, workspaceRoot)
    val diffCount = changes?.files?.size ?: 0
    val diffDetail = if (diffCount > 0 && resources != null) {
        resources.getQuantityString(com.dsh.feature.chat.R.plurals.mention_diff_files, diffCount, diffCount)
    } else ""
    val termCount = sessionId?.let { TerminalHub.recentShareableBlocks(hostId, it, limit = 5).size } ?: 0
    val termDetail = if (termCount > 0 && resources != null) {
        resources.getQuantityString(com.dsh.feature.chat.R.plurals.mention_term_commands, termCount, termCount)
    } else ""
    val problemsDetail = if (lspErrorCount > 0 && resources != null) {
        resources.getQuantityString(com.dsh.feature.chat.R.plurals.mention_problems_errors, lspErrorCount, lspErrorCount)
    } else ""

    val rich = mutableListOf<ReferenceCandidate>()
    rich += richContextBaseCandidates(
        query = q,
        diffDetail = diffDetail,
        terminalDetail = termDetail,
        problemsDetail = problemsDetail,
    )

    if ((qLower.startsWith("commit") || "commit".startsWith(qLower)) && git.available()) {
        val hashFilter = if (qLower.startsWith("commit:")) qLower.substringAfter("commit:").trim() else ""
        val commits = runSuspendCatching { git.log(projectName, skip = 0, limit = 5) }.getOrNull().orEmpty()
        commits.filter { hashFilter.isEmpty() || it.short.startsWith(hashFilter, ignoreCase = true) || it.hash.startsWith(hashFilter, ignoreCase = true) }
            .forEach { c ->
                rich += ReferenceCandidate(
                    kind = ReferenceCandidate.Kind.COMMIT,
                    title = "@commit:${c.short}",
                    mention = "@commit:${c.short}",
                    detail = c.subject.take(72),
                    payload = c.hash,
                )
            }
    }

    if (qLower.isEmpty() || "docs".startsWith(qLower) || qLower.startsWith("docs:")) {
        rich += localDocCandidates(projectDir, q, limit = 10)
    }

    if (q.length >= 2 && !q.contains(':') && !q.contains('/')) {
        val ctags = CtagsRunner(layout, workspaceRoot)
        if (ctags.available()) {
            val candidateFiles = buildList {
                changes?.files?.map { it.path }?.let(::addAll)
                projectDir.walkTopDown()
                    .onEnter { dir -> !dir.name.startsWith(".") && dir.name != "build" && dir.name != "node_modules" }
                    .maxDepth(3)
                    .filter { it.isFile && it.length() in 1..131_072 }
                    .take(8)
                    .mapTo(this) { it.relativeTo(projectDir).invariantSeparatorsPath }
            }.distinct().take(6)

            val symbols = mutableListOf<ReferenceCandidate>()
            for (rel in candidateFiles) {
                if (symbols.size >= 8) break
                val tags = runSuspendCatching { ctags.outline(projectName, rel) }.getOrDefault(emptyList())
                for (tag in tags) {
                    if (tag.name.contains(q, ignoreCase = true)) {
                        symbols += ReferenceCandidate(
                            kind = ReferenceCandidate.Kind.SYMBOL,
                            title = "${tag.name} ($rel:${tag.line})",
                            mention = fileMention(rel),
                            detail = resources?.getString(com.dsh.feature.chat.R.string.mention_symbol_line, tag.kind, tag.line)
                                ?: "${tag.kind}:${tag.line}",
                        )
                        if (symbols.size >= 8) break
                    }
                }
            }
            rich += symbols
        }
    }

    val deduplicatedRich = rich.distinctBy { "${it.kind}:${it.mention}" }
    ContextRepository.Candidates(
        items = deduplicatedRich + baseCandidates.items,
        failed = baseCandidates.failed && deduplicatedRich.isEmpty(),
    )
}

/**
 * Развернуть богатые `@`-контексты (`@diff`, `@commit`, `@terminal`, `@problems`, `@web:<url>`, `@docs`, `@clipboard`)
 * на `Dispatchers.IO` с жёсткими лимитами размера и защитой от SSRF / симлинков.
 */
internal suspend fun expandOutgoingRichMentions(
    text: String,
    layout: RuntimeLayout,
    workspaceRoot: File,
    projectName: String,
    projectDir: File,
    hostId: String,
    sessionId: String?,
    changes: ChangesSummaryInfo?,
    trackedErrorsText: String,
    capturedClipboardText: String,
    blockedPorts: Set<Int>,
    okHttpClient: OkHttpClient,
    allowLocalSources: Boolean = true,
): String = withContext(Dispatchers.IO) {
    if (!containsRichMentions(text, allowLocalSources)) return@withContext text
    val scanText = stripFencedCodeBlocks(text)
    val sections = mutableListOf<String>()
    var totalBudget = 24_000

    fun appendSection(tag: String, body: String) {
        val clean = body.trim()
        if (clean.isEmpty() || totalBudget <= 0) return
        val slice = clean.take(minOf(10_000, totalBudget))
        totalBudget -= slice.length
        sections += "<context source=\"$tag\">\n$slice\n</context>"
    }

    if (allowLocalSources) {
        val git = WorkspaceGit(layout, workspaceRoot)

        if (DIFF_MENTION_REGEX.containsMatchIn(scanText)) {
            val diffText = buildString {
                val status = if (git.available()) runSuspendCatching { git.status(projectName) }.getOrNull() else null
                if (status != null && status.changes.isNotEmpty()) {
                    appendLine("Branch: ${status.branch}")
                    for (ch in status.changes.take(15)) {
                        if (length > 9_500) break
                        appendLine("--- ${ch.path} (${ch.kind.name.lowercase()}, +${ch.added} -${ch.deleted})")
                        val lines = runSuspendCatching { git.diff(projectName, ch.path) }.getOrDefault(emptyList())
                        for (line in lines.take(80)) {
                            when (line) {
                                is WorkspaceGit.DiffLine.Hunk -> appendLine(line.text)
                                is WorkspaceGit.DiffLine.Line -> appendLine("${line.sign}${line.text}")
                                is WorkspaceGit.DiffLine.NoNewline -> Unit
                            }
                        }
                    }
                } else if (changes != null && changes.files.isNotEmpty()) {
                    changes.files.take(20).forEach { f ->
                        appendLine("${f.path} (+${f.added} -${f.deleted})")
                    }
                }
            }
            appendSection("@diff", diffText)
        }

        if (git.available()) {
            val commitRefs = COMMIT_MENTION_REGEX.findAll(scanText).map { it.groupValues[1].trim() }.distinct().take(3).toList()
            if (commitRefs.isNotEmpty()) {
                val recent = runSuspendCatching { git.log(projectName, skip = 0, limit = 20) }.getOrNull().orEmpty()
                for (ref in commitRefs) {
                    val target = if (ref.isEmpty()) recent.firstOrNull()
                    else recent.firstOrNull { it.hash.startsWith(ref, ignoreCase = true) || it.short.startsWith(ref, ignoreCase = true) }
                    if (target != null) {
                        val files = runSuspendCatching { git.commitFiles(projectName, target.hash) }.getOrNull().orEmpty()
                        val body = buildString {
                            appendLine("Commit ${target.hash} (${target.author})")
                            appendLine(target.subject)
                            if (target.body.isNotBlank()) appendLine(target.body.trim())
                            for (cf in files.take(10)) {
                                if (length > 8_500) break
                                appendLine("--- ${cf.path} (+${cf.added} -${cf.deleted})")
                                val lines = runSuspendCatching { git.commitDiff(projectName, target.hash, cf) }.getOrDefault(emptyList())
                                for (line in lines.take(60)) {
                                    when (line) {
                                        is WorkspaceGit.DiffLine.Hunk -> appendLine(line.text)
                                        is WorkspaceGit.DiffLine.Line -> appendLine("${line.sign}${line.text}")
                                        is WorkspaceGit.DiffLine.NoNewline -> Unit
                                    }
                                }
                            }
                        }
                        appendSection(if (ref.isEmpty()) "@commit" else "@commit:$ref", body)
                    }
                }
            }
        }

        if (TERMINAL_MENTION_REGEX.containsMatchIn(scanText) && !sessionId.isNullOrBlank()) {
            val termText = TerminalHub.formatShareableContext(hostId, sessionId, limit = 5, maxChars = 6_000)
            appendSection("@terminal", termText)
        }

        if (PROBLEMS_MENTION_REGEX.containsMatchIn(scanText)) {
            val problemsBody = if (trackedErrorsText.isNotBlank()) {
                trackedErrorsText
            } else {
                val intel = WorkspaceCodeIntel(layout, workspaceRoot, projectName)
                try {
                    val paths = changes?.files?.map { it.path }.orEmpty().take(5)
                    val collected = mutableListOf<String>()
                    for (p in paths) {
                        val f = WorkspacePathGuard.resolveInside(projectDir, p, allowRoot = false) ?: continue
                        if (!f.isFile || WorkspacePathGuard.isSymlink(f) || f.length() > 256 * 1024) continue
                        val content = runCatching { f.readText() }.getOrNull() ?: continue
                        val diags = withTimeoutOrNull(2_500L) {
                            runSuspendCatching { intel.diagnostics(p, content) }.getOrDefault(emptyList())
                        }.orEmpty()
                        diags.filter { it.severity <= 2 }.take(15).forEach { d ->
                            collected += "$p:${d.line}:${d.col} [${if (d.severity == 1) "ERROR" else "WARN"}] ${d.message}"
                        }
                    }
                    collected.joinToString("\n")
                } finally {
                    runCatching { intel.close() }
                }
            }
            appendSection("@problems", problemsBody)
        }

        val docTargets = buildList {
            DOCS_QUOTED_REGEX.findAll(scanText).forEach { add(it.groupValues[1].trim()) }
            DOCS_PLAIN_REGEX.findAll(scanText).forEach { add(it.groupValues[1].trim().trimEnd(',', '.', ')', ']', ';')) }
        }.distinct().take(4)
        if (docTargets.isNotEmpty()) {
            val base = runCatching { projectDir.canonicalFile }.getOrNull()
            if (base != null && base.isDirectory) {
                val effectiveDocs = if (docTargets.all { it.isEmpty() }) {
                    listOf("README.md", "CLAUDE.md", "AGENTS.md", "docs/ARCHITECTURE.md")
                } else {
                    docTargets.flatMap { if (it.isEmpty()) listOf("README.md", "docs/ARCHITECTURE.md") else listOf(it) }
                }
                for (rel in effectiveDocs.distinct().take(4)) {
                    val f = WorkspacePathGuard.resolveInside(base, rel, allowRoot = false) ?: continue
                    if (!f.isFile || WorkspacePathGuard.isSymlink(f) || f.length() > 256 * 1024) continue
                    val content = runCatching { f.readText() }.getOrNull()?.take(8_000).orEmpty()
                    if (content.isNotBlank()) appendSection("@docs:$rel", content)
                }
            }
        }

        if (CLIPBOARD_MENTION_REGEX.containsMatchIn(scanText) && capturedClipboardText.isNotBlank()) {
            appendSection("@clipboard", capturedClipboardText.take(8_000))
        }
    }

    val webTargets = WEB_MENTION_REGEX.findAll(scanText).map { it.groupValues[1].trim().trimEnd(',', '.', ')', ']') }
        .filter { it.isNotEmpty() }.distinct().take(2).toList()
    for (rawUrl in webTargets) {
        val normalized = if (rawUrl.contains("://")) rawUrl else "https://$rawUrl"
        val fetched = fetchSafeExternalWebMention(normalized, blockedPorts, okHttpClient)
        if (fetched.isNotBlank()) {
            appendSection("@web:$rawUrl", fetched)
        }
    }

    if (sections.isEmpty()) text else "$text\n\n${sections.joinToString("\n\n")}"
}

/**
 * Безопасная загрузка `@web:<url>` с защитой от SSRF:
 * - разрешён строго внешний `https://` (`PublicNetGuard.validateRemoteHttpUrl(..., allowLoopback = false)` + `BrowserUrls.allowed`);
 * - `SafePublicDns(allowLoopback = false)` блокирует DNS-rebinding на приватные / loopback / link-local / cloud metadata IP;
 * - `followRedirects(false)` исключает редирект во внутреннюю сеть; тело ограничено 96 КБ.
 */
internal fun fetchSafeExternalWebMention(
    url: String,
    blockedPorts: Set<Int>,
    baseClient: OkHttpClient,
): String {
    val safeUrl = PublicNetGuard.validateRemoteHttpUrl(url, allowLoopback = false) ?: return ""
    if (!safeUrl.startsWith("https://", ignoreCase = true)) return ""
    if (!BrowserUrls.allowed(safeUrl, blockedPorts)) return ""
    val client = baseClient.newBuilder()
        .dns(SafePublicDns(allowLoopback = false))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()
    val request = runCatching {
        Request.Builder()
            .url(safeUrl)
            .header("Accept", "text/markdown, text/plain, text/html;q=0.9")
            .get()
            .build()
    }.getOrNull() ?: return ""
    return runCatching {
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use ""
            val raw = readBoundedResponseText(resp.body, maxBytes = 96 * 1024).orEmpty()
            stripHtmlToReadableText(raw, maxChars = 8_000)
        }
    }.getOrDefault("")
}

internal fun stripHtmlToReadableText(raw: String, maxChars: Int = 8_000): String {
    if (raw.isBlank()) return ""
    val looksHtml = raw.contains("<html", ignoreCase = true) || raw.contains("<body", ignoreCase = true) || raw.contains("<p>", ignoreCase = true)
    val cleaned = if (!looksHtml) {
        raw
    } else {
        raw.replace(HTML_SCRIPT_STYLE_REGEX, " ")
            .replace(Regex("""<(br|p|div|li|h[1-6]|tr)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(HTML_TAG_REGEX, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
    }
    return cleaned
        .replace("\r\n", "\n")
        .replace(MULTI_SPACE_REGEX, " ")
        .lines()
        .joinToString("\n") { it.trim() }
        .replace(MULTI_NL_REGEX, "\n\n")
        .trim()
        .take(maxChars)
}

internal fun extractBtwPrompt(text: String, attachments: List<ChatAttachment>): String? {
    parseBtwCommand(text)?.let { return it }
    val nonImagePrefix = attachments
        .filterNot { it.isImageAttachment() }
        .joinToString(" ") { it.asMessageReference() }
    if (nonImagePrefix.isNotBlank() && text.startsWith(nonImagePrefix)) {
        val remainder = text.removePrefix(nonImagePrefix).trimStart()
        parseBtwCommand(remainder)?.let { return it }
    }
    return null
}

private const val HOST_WORKSPACE = "/workspace/"

internal fun workspaceFileOf(path: String, workspace: File): File? {
    val candidate = when {
        path.startsWith(HOST_WORKSPACE) -> File(workspace, path.removePrefix(HOST_WORKSPACE))
        path.startsWith(workspace.absolutePath + File.separator) -> File(path)
        else -> return null
    }
    val root = workspace.canonicalFile.toPath()
    val real = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
    return real.takeIf { it.toPath().startsWith(root) }
}

internal fun permissionPresetOf(hostId: String?): PermissionPreset = when (hostId?.replace('_', '-')) {
    "read-only" -> PermissionPreset.READ_ONLY
    "danger-full-access" -> PermissionPreset.FULL_ACCESS
    "auto", "auto-review" -> PermissionPreset.AUTO_REVIEW
    else -> PermissionPreset.WORKSPACE_WRITE
}

internal fun PermissionPreset.hostId(): String = when (this) {
    PermissionPreset.READ_ONLY -> READ_ONLY_PRESET
    PermissionPreset.FULL_ACCESS -> "danger-full-access"
    PermissionPreset.AUTO_REVIEW -> "auto"
    else -> "workspace-write"
}
