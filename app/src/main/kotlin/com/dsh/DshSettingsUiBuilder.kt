package com.dsh

import android.content.Context
import com.dsh.core.data.AgentMemory
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.SessionInfo
import com.dsh.core.protocol.HostJobInfo
import com.dsh.feature.settings.logic.InstructionFile
import com.dsh.feature.settings.logic.InstructionScope
import com.dsh.feature.settings.logic.ToolCallLog
import com.dsh.feature.settings.logic.UsageLedger
import com.dsh.feature.settings.ui.ExpensesPeriodUi
import com.dsh.feature.settings.ui.ExpensesProviderUi
import com.dsh.feature.settings.ui.ExpensesSessionUi
import com.dsh.feature.settings.ui.ExpensesUi
import com.dsh.feature.settings.ui.HostRunningJobUi
import com.dsh.feature.settings.ui.InstructionRow
import com.dsh.feature.settings.ui.MemoryRow
import com.dsh.feature.settings.ui.MemoryUi
import com.dsh.feature.settings.ui.RemoteHostRow
import com.dsh.feature.settings.ui.SshKeyUi
import com.dsh.feature.settings.ui.SshTunnelUi
import com.dsh.feature.settings.ui.ToolCallUi
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ACTIVE_HOST_JOB_STATUSES = setOf("running", "queued", "pending", "starting", "in_progress")
private val TIME_HM_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

/** Собирает предвычисленную сводку расходов (`Сегодня / Неделя / Месяц`) из [UsageLedger]. */
internal fun buildExpensesUi(
    context: Context,
    breakdowns: Map<UsageLedger.Period, UsageLedger.Breakdown>,
    sessions: List<SessionInfo>,
): ExpensesUi {
    val titlesByKey = sessions.associate { "${it.hostId}/${it.sessionId}" to it.title }
    val titlesById = sessions.associate { it.sessionId to it.title }
    return ExpensesUi(
        today = mapExpensesPeriod(context, breakdowns[UsageLedger.Period.TODAY], titlesByKey, titlesById),
        week = mapExpensesPeriod(context, breakdowns[UsageLedger.Period.WEEK], titlesByKey, titlesById),
        month = mapExpensesPeriod(context, breakdowns[UsageLedger.Period.MONTH], titlesByKey, titlesById),
    )
}

private fun mapExpensesPeriod(
    context: Context,
    b: UsageLedger.Breakdown?,
    titlesByKey: Map<String, String>,
    titlesById: Map<String, String>,
): ExpensesPeriodUi {
    if (b == null) return ExpensesPeriodUi()
    val tokensStr = formatCompactTokens(b.totalTokens)
    val costDisplay = b.totalCost.display()
    val totalLabel = costDisplay ?: if (b.totalTokens > 0L) "$tokensStr tok" else "—"
    return ExpensesPeriodUi(
        totalLabel = totalLabel,
        tokensLabel = tokensStr,
        requests = b.requests,
        incomplete = b.totalCost.unknown > 0,
        providers = b.providers.map { p ->
            ExpensesProviderUi(
                provider = p.provider,
                costLabel = p.cost.display().orEmpty(),
                tokensLabel = "${formatCompactTokens(p.tokens)} tok",
                shareFraction = p.shareFraction,
            )
        },
        sessions = b.todaySessions.take(20).map { s ->
            val title = titlesByKey["${s.hostId}/${s.sessionId}"]?.takeIf { it.isNotBlank() }
                ?: titlesById[s.sessionId]?.takeIf { it.isNotBlank() }
                ?: "${context.getString(com.dsh.feature.settings.R.string.st_sessions)} ${s.sessionId.take(6)}"
            val timeStr = if (s.lastAt > 0L) {
                Instant.ofEpochMilli(s.lastAt).atZone(ZoneId.systemDefault()).format(TIME_HM_FMT)
            } else {
                ""
            }
            val sub = listOfNotNull(
                "${s.requests} req",
                timeStr.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            ExpensesSessionUi(
                sessionId = s.sessionId,
                title = title,
                subtitle = sub,
                costLabel = s.cost.display().orEmpty(),
                tokensLabel = "${formatCompactTokens(s.tokens)} tok",
            )
        },
    )
}

internal fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.getDefault(), "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> String.format(Locale.getDefault(), "%.1fK", tokens / 1_000.0)
    else -> tokens.toString()
}

/** Преобразует активные фоновые задачи Host в строки подтверждения остановки (`50-4`). */
internal fun buildRunningHostJobs(jobs: List<HostJobInfo>): List<HostRunningJobUi> =
    jobs.filter { it.finishedAt == null && it.status.lowercase(Locale.ROOT) in ACTIVE_HOST_JOB_STATUSES }
        .map { j ->
            HostRunningJobUi(
                id = j.id,
                title = j.label.ifBlank { j.kind.ifBlank { j.id } },
                subtitle = listOfNotNull(
                    j.progress?.takeIf { it.isNotBlank() },
                    j.detail?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
            )
        }

/** Преобразует очищенные записи [ToolCallLog] в строки листа диагностики (`35-1`). */
internal fun buildRecentToolCalls(entries: List<ToolCallLog.Entry>): List<ToolCallUi> =
    entries.take(30).map { e ->
        val timeLabel = if (e.at > 0L) {
            Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()).format(TIME_HM_FMT)
        } else {
            ""
        }
        val source = when {
            e.tool.contains(':') -> e.tool.substringBefore(':')
            e.tool.contains("__") -> e.tool.substringBefore("__")
            else -> "Host"
        }
        ToolCallUi(
            toolName = e.tool,
            source = source,
            durationMs = e.durationMs ?: 0L,
            ok = e.status != "err" && e.status != "deny",
            timeLabel = timeLabel,
            summary = SecretScrubber.scrub(e.result),
        )
    }

/** Собирает модель секции удалённых хостов и SSH-туннелей. */
internal fun buildRemoteHostRows(
    context: Context,
    hostId: String,
    hosts: List<RemoteHostRecord>,
    hostAuthFailed: Boolean,
    remoteTokenLast4: Map<String, String?>,
    sshKeysByHost: Map<String, SshKeyUi>,
    sshTunnels: List<com.dsh.runtime.host.SshPortForwarder.TunnelInfo>,
): List<RemoteHostRow> = hosts.map { rec ->
    val active = rec.id == hostId
    val fpText = rec.tlsFingerprint?.let(::shortFingerprint) ?: rec.baseUrl.removePrefix("https://").ifBlank { rec.sshHost }
    val hostTunnels = sshTunnels.filter { it.hostId == rec.id }.map {
        SshTunnelUi(id = it.id, hostId = it.hostId, localPort = it.localPort, remotePort = it.remotePort)
    }
    RemoteHostRow(
        id = rec.id,
        name = rec.name,
        fingerprint = fpText,
        online = active && !hostAuthFailed,
        transport = rec.transport,
        active = active,
        authRequired = active && hostAuthFailed,
        tokenLast4 = remoteTokenLast4[rec.id],
        subtitle = when (rec.transport) {
            RemoteHostTransport.SSH -> "SSH · ${rec.sshHost} · ${rec.sshWorkspace}"
            RemoteHostTransport.CLOUD -> context.getString(com.dsh.feature.settings.R.string.st_host_sub_cloud, fpText)
            RemoteHostTransport.GATEWAY_HTTPS -> "HTTPS · $fpText"
        },
        sshHost = rec.sshHost,
        sshWorkspace = rec.sshWorkspace,
        sshKey = sshKeysByHost[rec.id],
        sshTunnels = hostTunnels,
    )
}

internal fun buildInstructionRows(
    context: Context,
    instFiles: List<InstructionFile>,
    activeProjectName: String,
): List<InstructionRow> = instFiles.map { f ->
    InstructionRow(
        scope = f.scope,
        name = f.file.name,
        path = when (f.scope) {
            InstructionScope.GLOBAL -> "~/.dsh/${f.file.name}"
            InstructionScope.PROJECT -> "$activeProjectName/${f.file.name}"
            InstructionScope.LOCAL -> context.getString(com.dsh.feature.settings.R.string.st_inst_local_path, f.file.name)
        },
        bytes = f.bytes,
        memoryBytes = f.memoryBytes,
    )
}

internal fun buildMemoryUi(memory: AgentMemory.State, memProject: String?): MemoryUi = MemoryUi(
    on = memory.on,
    auto = memory.auto,
    projectName = memProject?.let { File(it).name },
    rows = memory.facts.map {
        MemoryRow(
            id = it.id,
            text = it.text,
            date = shortDate(it.addedAt),
            fromChat = it.fromChat,
            project = it.project?.let { p -> File(p).name },
            here = it.project != null && it.project == memProject,
        )
    },
)

internal fun loadSubagentsUi(
    dshHomeDir: File,
    projectDir: File,
    availableModels: List<String>,
): com.dsh.feature.settings.ui.SubagentsUi {
    val rows = com.dsh.feature.settings.logic.SubagentsStore.list(dshHomeDir, projectDir).map {
        com.dsh.feature.settings.ui.SubagentRow(
            id = it.id,
            scope = it.scope,
            name = it.name,
            description = it.description,
            tools = it.tools,
            disallowedTools = it.disallowedTools,
            prompt = it.prompt,
            fileName = it.fileName,
            extraFrontmatter = it.extraFrontmatter,
            model = it.model,
        )
    }
    return com.dsh.feature.settings.ui.SubagentsUi(
        projectName = projectDir.name,
        items = rows,
        availableModels = availableModels,
    )
}

internal fun loadHooksUi(
    dshHomeDir: File,
    projectDir: File,
    hooksProjectTrust: com.dsh.runtime.host.HooksProjectTrust,
    hooksRuntime: com.dsh.runtime.host.HooksRuntime,
): com.dsh.feature.settings.ui.HooksUi {
    val globalSnap = com.dsh.feature.settings.logic.HooksStore.readScopeSnapshot(dshHomeDir, projectDir, com.dsh.feature.settings.logic.ConfigScope.GLOBAL)
    val projSnap = com.dsh.feature.settings.logic.HooksStore.readScopeSnapshot(dshHomeDir, projectDir, com.dsh.feature.settings.logic.ConfigScope.PROJECT)
    fun toRows(snap: com.dsh.feature.settings.logic.HookScopeSnapshot): List<com.dsh.feature.settings.ui.HookRow> {
        val counts = HashMap<String, Int>()
        return snap.rules.mapIndexed { idx, r ->
            val fp = com.dsh.feature.settings.logic.HooksStore.ruleFingerprint(r)
            val occ = counts[fp] ?: 0
            counts[fp] = occ + 1
            com.dsh.feature.settings.ui.HookRow(idx, r.event, r.scope, r.matcher, r.command, r.timeoutSeconds, fp, occ, snap.revision)
        }
    }
    val rows = toRows(projSnap) + toRows(globalSnap)
    val projTrust = hooksProjectTrust.inspectProject(projectDir)
        ?.takeIf { it.commandCount > 0 }
        ?.let {
            com.dsh.feature.settings.ui.ProjectHooksTrustUi(
                sha256 = it.sha256,
                trusted = it.trusted,
                commandCount = it.commandCount,
                previewCommands = it.previewCommands,
            )
        }
    return com.dsh.feature.settings.ui.HooksUi(
        projectName = projectDir.name,
        rules = rows,
        projectTrust = projTrust,
        restartNeeded = hooksRuntime.restartNeeded(projectDir),
    )
}

internal fun loadSkillsUi(dshHomeDir: File, projectDir: File): com.dsh.feature.settings.ui.SkillsUi {
    val rows = com.dsh.feature.settings.logic.SkillsStore.list(dshHomeDir, projectDir).map {
        com.dsh.feature.settings.ui.SkillRow(
            it.id, it.scope, it.name, it.description, it.whenToUse, it.modelInvocable, it.body,
            fileName = it.fileName, extraFrontmatter = it.extraFrontmatter,
        )
    }
    return com.dsh.feature.settings.ui.SkillsUi(projectName = projectDir.name, items = rows)
}

internal fun loadLspBaseUi(
    lspServers: com.dsh.runtime.host.LspServers,
    rootfsReady: Boolean,
): com.dsh.feature.settings.ui.LspUi {
    val rows = lspServers.list().map { s ->
        com.dsh.feature.settings.ui.LspRow(
            id = s.id, name = s.name, command = s.command, args = s.args,
            extensions = s.extensions, enabled = s.enabled,
            installed = lspServers.isCommandInstalled(s.command), builtin = s.builtin,
            installable = com.dsh.runtime.host.LspServerInstaller.isInstallable(s.id),
        )
    }
    return com.dsh.feature.settings.ui.LspUi(
        servers = rows,
        restartNeeded = lspServers.restartNeeded(),
        rootfsReady = rootfsReady,
    )
}
