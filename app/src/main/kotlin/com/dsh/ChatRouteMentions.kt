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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

private val FENCED_CODE_REGEX = Regex("```[\\s\\S]*?```")
private val RICH_MENTION_DETECT_REGEX = Regex(
    """@(?:diff|commit(?::[0-9a-fA-F]{4,40})?|terminal|problems|web:\S+|docs(?::\S+)?|clipboard)\b|@"docs:[^"]+"""",
    RegexOption.IGNORE_CASE,
)
private val COMMIT_MENTION_REGEX = Regex("""@commit(?::([0-9a-fA-F]{4,40}))?\b""", RegexOption.IGNORE_CASE)
private val WEB_MENTION_REGEX = Regex("""@web:(\S+)""", RegexOption.IGNORE_CASE)
private val DOCS_QUOTED_REGEX = Regex("""@"docs:([^"]+)"""", RegexOption.IGNORE_CASE)
private val DOCS_PLAIN_REGEX = Regex("""@docs(?::(\S+))?(?=\s|$)""", RegexOption.IGNORE_CASE)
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

/** Быстрая проверка наличия богатых `@`-ссылок в отправляемом сообщении. */
internal fun containsRichMentions(text: String): Boolean = RICH_MENTION_DETECT_REGEX.containsMatchIn(text)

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
    val diffDetail = if (diffCount > 0) "$diffCount file(s)" else ""
    val termCount = sessionId?.let { TerminalHub.recentShareableBlocks(hostId, it, limit = 5).size } ?: 0
    val termDetail = if (termCount > 0) "$termCount command(s)" else ""
    val problemsDetail = if (lspErrorCount > 0) "$lspErrorCount error(s)" else ""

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
                            detail = "${tag.kind} · line ${tag.line}",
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
): String = withContext(Dispatchers.IO) {
    if (!containsRichMentions(text)) return@withContext text
    val sections = mutableListOf<String>()
    var totalBudget = 24_000

    fun appendSection(tag: String, body: String) {
        val clean = body.trim()
        if (clean.isEmpty() || totalBudget <= 0) return
        val slice = clean.take(minOf(10_000, totalBudget))
        totalBudget -= slice.length
        sections += "<context source=\"$tag\">\n$slice\n</context>"
    }

    val lower = text.lowercase()
    val git = WorkspaceGit(layout, workspaceRoot)

    if (Regex("""@diff\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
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
        val commitRefs = COMMIT_MENTION_REGEX.findAll(text).map { it.groupValues[1].trim() }.distinct().take(3).toList()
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

    if (Regex("""@terminal\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) && !sessionId.isNullOrBlank()) {
        val termText = TerminalHub.formatShareableContext(hostId, sessionId, limit = 5, maxChars = 6_000)
        appendSection("@terminal", termText)
    }

    if (Regex("""@problems\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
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

    val webTargets = WEB_MENTION_REGEX.findAll(text).map { it.groupValues[1].trim().trimEnd(',', '.', ')', ']') }
        .filter { it.isNotEmpty() }.distinct().take(2).toList()
    for (rawUrl in webTargets) {
        val normalized = if (rawUrl.contains("://")) rawUrl else "https://$rawUrl"
        val fetched = fetchSafeExternalWebMention(normalized, blockedPorts, okHttpClient)
        if (fetched.isNotBlank()) {
            appendSection("@web:$rawUrl", fetched)
        }
    }

    val docTargets = buildList {
        DOCS_QUOTED_REGEX.findAll(text).forEach { add(it.groupValues[1].trim()) }
        DOCS_PLAIN_REGEX.findAll(text).forEach { add(it.groupValues[1].trim()) }
    }.distinct().take(4)
    if (docTargets.isNotEmpty() || lower.contains("@docs")) {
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

    if (Regex("""@clipboard\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) && capturedClipboardText.isNotBlank()) {
        appendSection("@clipboard", capturedClipboardText.take(8_000))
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
