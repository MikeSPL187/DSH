package com.dsh

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.dsh.core.data.AgentLimit
import com.dsh.core.data.AgentLimitValue
import com.dsh.core.data.WebSearchState
import com.dsh.core.designsystem.kit.DeviceCodeView
import com.dsh.core.designsystem.kit.DeviceSignInError
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ArenaSlotState
import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.BranchResolvedMessage
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DataTableChartSeries
import com.dsh.core.model.DataTableColumnStat
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelItem
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.QuotedReply
import com.dsh.feature.chat.BtwState
import com.dsh.feature.chat.ChatApproval
import com.dsh.feature.chat.DangerInfo
import com.dsh.feature.chat.DangerTarget
import com.dsh.feature.chat.PlanReviewInfo
import com.dsh.feature.chat.ReasoningOption
import com.dsh.feature.files.BranchState
import com.dsh.feature.files.BranchesInfo
import com.dsh.feature.files.ChangeKind
import com.dsh.feature.files.CommitFile
import com.dsh.feature.files.CommitInfo
import com.dsh.feature.files.DiffRow
import com.dsh.feature.files.FilesGit
import com.dsh.feature.files.FilesGitHub
import com.dsh.feature.files.GitChange
import com.dsh.feature.files.GitInfo
import com.dsh.feature.files.WorktreeRow
import com.dsh.feature.sessions.DrawerSession
import com.dsh.feature.sessions.drawerTime
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.HookEventName
import com.dsh.feature.settings.logic.InstructionScope
import com.dsh.feature.settings.ui.AutoProject
import com.dsh.feature.settings.ui.CatalogUi
import com.dsh.feature.settings.ui.GitHubUi
import com.dsh.feature.settings.ui.HookRow
import com.dsh.feature.settings.ui.HooksUi
import com.dsh.feature.settings.ui.InstructionRow
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.LspRow
import com.dsh.feature.settings.ui.LspUi
import com.dsh.feature.settings.ui.McpRow
import com.dsh.feature.settings.ui.McpStatus
import com.dsh.feature.settings.ui.McpUi
import com.dsh.feature.settings.ui.MemoryRow
import com.dsh.feature.settings.ui.MemoryUi
import com.dsh.feature.settings.ui.PluginCall
import com.dsh.feature.settings.ui.PluginPerm
import com.dsh.feature.settings.ui.PluginSetting
import com.dsh.feature.settings.ui.PluginTool
import com.dsh.feature.settings.ui.PluginUi
import com.dsh.feature.settings.ui.ProviderRow
import com.dsh.feature.settings.ui.RemoteHostRow
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.SkillRow
import com.dsh.feature.settings.ui.SkillsUi
import com.dsh.feature.settings.ui.StorageUsage
import com.dsh.feature.settings.ui.SubagentRow
import com.dsh.feature.settings.ui.SubagentsUi
import com.dsh.feature.settings.ui.ToolMode
import com.dsh.feature.settings.ui.TrustCandidate
import com.dsh.feature.settings.ui.TrustedPluginRow
import com.dsh.terminal.Explain
import com.dsh.terminal.TermModel
import java.io.ByteArrayOutputStream
import java.io.File

internal object FullAppVisualAuditFixtures {

    fun samplePngBytes(): ByteArray {
        val bmp = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(24, 34, 52))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(79, 140, 255) }
        canvas.drawCircle(120f, 80f, 48f, paint)
        paint.color = Color.rgb(16, 185, 129)
        canvas.drawRect(24f, 118f, 216f, 142f, paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
        bmp.recycle()
        return out.toByteArray()
    }

    fun demoProject(cacheDir: File): File {
        val root = File(cacheDir, "qa-audit-workspace").apply { deleteRecursively(); mkdirs() }
        fun put(path: String, text: String) {
            val f = File(root, path)
            f.parentFile?.mkdirs()
            f.writeText(text)
        }
        put("app/src/main/MainActivity.kt", "package dev.dsh.app\n\nclass MainActivity {\n    fun start() = println(\"DSH\")\n}\n")
        put("gradle/libs.versions.toml", "[versions]\nagp = \"8.7.2\"\nkotlin = \"2.0.21\"\ncompose = \"1.7.8\"\nroom = \"2.7.0\"\n")
        put("scripts/backup.sh", "#!/usr/bin/env bash\nset -euo pipefail\necho \"Backup OK\"\n")
        put("README.md", "# DSH-Workspace\n\nРабочая папка проекта.\n\n## Сборка\n`./gradlew :app:assembleDebug`\n")
        put("web/index.html", "<!doctype html><html><body><h1>DSH</h1></body></html>\n")
        return root
    }

    val demoGit: FilesGit = object : FilesGit {
        override suspend fun status() = GitInfo(
            "main",
            listOf(
                GitChange("gradle/libs.versions.toml", ChangeKind.MODIFIED, 2, 1),
                GitChange("scripts/backup.sh", ChangeKind.ADDED, 14, 0),
            ),
        )
        override suspend fun diff(path: String) = listOf(
            DiffRow.Hunk("@@ -1,5 +1,5 @@ [versions]"),
            DiffRow.Line(' ', 1, "[versions]"),
            DiffRow.Line('-', 2, "kotlin = \"2.0.0\""),
            DiffRow.Line('+', 2, "kotlin = \"2.0.21\""),
            DiffRow.Line(' ', 3, "compose = \"1.7.8\""),
        )
        override suspend fun revert(change: GitChange) = true
        override suspend fun clone(url: String, intoDir: String) = Result.success(Unit)
        override suspend fun unpushed() = 1 to "Обновить Kotlin до 2.0.21"
        override suspend fun pushTarget() = "origin/main"
        override suspend fun branchState() = BranchState("main", "main", onRemote = true, pull = null)
        override suspend fun branches() = BranchesInfo("main", listOf("main", "feature/ui-audit", "fix/v211"))
        override suspend fun listWorktrees() = listOf(
            WorktreeRow("/workspace/DSH", "main", "29a1a05", main = true),
            WorktreeRow("/workspace/DSH-wt", "feature/ui-audit", "add8bd9", main = false),
        )
        override suspend fun log(skip: Int, limit: Int) = listOf(
            CommitInfo("29a1a05c".padEnd(40, '0'), "29a1a05", "Михаил", System.currentTimeMillis() - 1_800_000L, "Исправлены вёрстка и UX экранов", "", false),
            CommitInfo("add8bd97".padEnd(40, '0'), "add8bd9", "DSH", System.currentTimeMillis() - 7_200_000L, "Обновлён поиск FTS4 и настройки", "", true),
        )
        override suspend fun commitFiles(hash: String) = listOf(
            CommitFile("gradle/libs.versions.toml", null, ChangeKind.MODIFIED, 2, 1),
        )
        override suspend fun commitDiff(hash: String, file: CommitFile) = diff(file.path)
    }

    val demoGitHub: FilesGitHub = object : FilesGitHub {
        override fun signedIn() = true
        override suspend fun begin() = Result.success(DeviceCodeView("WDJB-MJHT", "https://github.com/login/device", 899))
        override suspend fun await(): Result<String> = kotlinx.coroutines.awaitCancellation()
        override fun errorOf(t: Throwable) = DeviceSignInError.Other(t.message.orEmpty())
    }

    val demoModelGroups = listOf(
        ModelProviderGroup(
            id = "deepseek-official",
            name = "DeepSeek",
            models = listOf(
                ModelItem("deepseek-flash", "DeepSeek-V4.1-Flash", "Быстрая модель для чата и кода."),
                ModelItem("deepseek-v4-pro", "DeepSeek-V4-Pro", "Глубокий анализ и сложные задачи."),
                ModelItem("deepseek-reasoner", "DeepSeek R1", "Цепочка рассуждений перед ответом."),
            ),
        ),
    )

    val demoReasoningOptions = listOf(
        ReasoningOption("low", "Низкий", "Быстрый ответ для простых вопросов."),
        ReasoningOption("high", "Высокий", "Оптимальный баланс скорости и глубины."),
        ReasoningOption("max", "Макс.", "Максимальная глубина анализа кода."),
    )

    fun demoMarkdownMessages(): Pair<List<ChatMessage>, Map<String, BranchResolvedMessage>> {
        val t0 = 1_700_000_000_000L
        val u1 = ChatMessage("direct", "s1", "u1", MessageRole.USER, "Покажи пример формулы, таблицы и кода в Markdown.", createdAt = t0)
        val a1 = ChatMessage(
            "direct",
            "s1",
            "a1",
            MessageRole.ASSISTANT,
            "Вот компактный ответ с цитированием [1] и формулой \$E = mc^2\$:\n\n" +
                "| Модуль | Статус |\n| --- | --- |\n| Direct Chat | Готово |\n| KVM QA | 100% |\n\n" +
                "```kotlin\nfun greet(name: String) = \"Привет, \$name!\"\n```",
            createdAt = t0 + 3_000L,
        )
        val branch = mapOf(
            "a1" to BranchResolvedMessage(a1, branchIndex = 0, siblingCount = 2, siblingMessageIds = listOf("a1", "a2"), parentKey = "u1"),
        )
        return listOf(u1, a1) to branch
    }

    val demoCitations = mapOf(
        "a1" to listOf(
            CitationSource(1, "https://developer.android.com/jetpack/compose", "developer.android.com", "Jetpack Compose", "Декларативный UI для Android"),
            CitationSource(2, "https://kotlinlang.org/docs/home.html", "kotlinlang.org", "Kotlin Docs", "Официальная документация Kotlin"),
        ),
    )

    fun demoAgentMessages(): List<ChatMessage> {
        val t0 = 1_700_000_000_000L
        return listOf(
            ChatMessage("local", "s2", "u1", MessageRole.USER, "Проверь сборку проекта и почисти старый кэш.", createdAt = t0),
            ChatMessage("local", "s2", "t1", MessageRole.TOOL, "\u0002TOOL\u0002c1\u0002read\u0002ok\u0002...\u0002{\"path\":\"app/build.gradle.kts\"}", createdAt = t0 + 1_000),
            ChatMessage("local", "s2", "t2", MessageRole.TOOL, "\u0002TOOL\u0002c2\u0002bash\u0002error\u0002BUILD FAILED in 12s\u0002{\"command\":\"./gradlew :app:assembleDebug\"}", createdAt = t0 + 5_000),
        )
    }

    val demoDangerApproval = ChatApproval(
        eventId = "e2",
        toolName = "bash",
        reason = "Для сборки нужно освободить 1,2 ГБ временного кэша.",
        args = "{\"command\":\"rm -rf build/ ~/.gradle/caches\"}",
        callId = "c9",
        onAllow = {},
        onReject = {},
        inspect = { paths ->
            DangerInfo(
                listOf(
                    DangerTarget(paths.getOrElse(0) { "build/" }, 327_155_712, false),
                    DangerTarget(paths.getOrElse(1) { "~/.gradle/caches" }, 1_180_696_576, true),
                ),
                966_367_641,
            )
        },
    )

    val demoPlanReview = PlanReviewInfo(
        eventId = "plan-1",
        questionId = "plan-review",
        approveLabel = "Approve",
        keepLabel = "Keep planning",
        markdown = "# План релиза DSH v2.1.1\n\n## Шаги\n\n1. Исправить вёрстку и перекрытия на 360dp\n2. Прогнать KVM-эмулятор Android 11/13/15\n3. Опубликовать подписанный APK",
    )

    val demoArenaState = ArenaComparisonState(
        prompt = "Сравни Jetpack Compose и Views для сложных чатов",
        slotA = ArenaSlotState("A", "DeepSeek-V4.1-Flash", "deepseek-official", "deepseek-flash", text = "Compose упрощает реактивное состояние и 120 Гц потоковый вывод.", finished = true),
        slotB = ArenaSlotState("B", "DeepSeek R1", "deepseek-official", "deepseek-reasoner", reasoning = "Сравниваю производительность LazyColumn и RecyclerView…", text = "Views дают зрелый DiffUtil, но Compose быстрее в разработке и компактнее.", finished = true),
    )

    val demoDeepResearch = DeepResearchProgress(
        phase = DeepResearchPhase.READING,
        queries = listOf("Android 15 edge-to-edge Compose insets", "Jetpack Compose IME padding best practices"),
        completedSources = 4,
        totalSources = 6,
        activeDomains = listOf("developer.android.com", "kotlinlang.org"),
        message = "Читаю документацию и сопоставляю источники…",
    )

    val demoDataTable = DataTablePayload(
        title = "Продажи по кварталам (CSV)",
        columns = listOf("Квартал", "Выручка", "Рост"),
        rows = listOf(listOf("Q1", "124 500", "+12%"), listOf("Q2", "148 900", "+19%"), listOf("Q3", "171 200", "+15%")),
        totalRows = 3,
        stats = listOf(DataTableColumnStat("Выручка", 3, 3, min = 124500.0, max = 171200.0, mean = 148200.0)),
        summary = "Стабильный рост выручки по всем кварталам.",
        chartSeries = DataTableChartSeries("Выручка", listOf("Q1", "Q2", "Q3"), listOf(124.5, 148.9, 171.2)),
    )

    val demoBtwState = BtwState(
        prompt = "Что означает флаг -S в git commit?",
        answer = "Флаг `-S` подписывает коммит вашим настроенным SSH- или GPG-ключом для статуса Verified на GitHub.",
        streaming = false,
        source = "QuickLlm",
    )

    val demoQuote = QuotedReply("a1", "DSH", "Компилятор Compose требует Kotlin 2.0.21")

    fun demoDrawerSessions(): List<DrawerSession> {
        val now = System.currentTimeMillis()
        return listOf(
            DrawerSession("p1", "Архитектура плагинов", "пн", now - 3 * 86_400_000L, pinned = true, preview = "IPC Bound Service + DshUiSpec"),
            DrawerSession("s1", "Релиз DSH v2.1.1 и QA", "сейчас", now, running = true, folderId = "f1"),
            DrawerSession("s2", "Быстрый вопрос про Kotlin", drawerTime(now - 900_000L), now - 900_000L, isDirectChat = true, preview = "Отвечает за 0 мс без Linux"),
            DrawerSession("s3", "Ночной бэкап проекта", drawerTime(now - 3_600_000L), now - 3_600_000L, waiting = true),
        )
    }

    val demoFolders = listOf(
        ChatFolderInfo("f1", "Работа", "#3B82F6"),
        ChatFolderInfo("f2", "Личное", "#10B981"),
    )

    val demoBookmarks = listOf(
        BookmarkInfo("direct", "s2", "m1", "Быстрый вопрос про Kotlin", "Используйте rememberSaveable для сохранения состояния при повороте экрана.", "ASSISTANT", System.currentTimeMillis() - 600_000L),
        BookmarkInfo("local", "s1", "m2", "Релиз DSH v2.1.1 и QA", "./gradlew :app:assembleRelease --no-daemon", "ASSISTANT", System.currentTimeMillis() - 3_600_000L),
    )

    val demoFtsHits = listOf(
        FtsSearchHit("direct", "s2", "m1", "ASSISTANT", "Используйте \uE000Compose\uE001 вместе с \uE000edge-to-edge\uE001 отступами…"),
        FtsSearchHit("local", "s1", "m2", "USER", "Проверь \uE000Compose\uE001 вёрстку на ширине 360dp"),
    )

    fun demoTermModel(): TermModel {
        val esc = "\u001b"
        val m = TermModel("bash")
        fun done(code: Int) = "$esc]133;D;${m.oscNonce};$code;/root/workspace;/root\u0007"
        m.setupLine(); m.feed(done(0))
        m.submit("git status")
        m.feed("git status\r\nНа ветке main\r\n  $esc[32mчистое рабочее дерево$esc[0m\r\n")
        m.feed(done(0))
        m.submit("adb devices")
        m.feed("adb devices\r\nbash: adb: команда не найдена\r\n")
        m.feed(done(127))
        m.blocks.last().explain = Explain().apply {
            text = "Утилита adb не установлена в Linux-контейнере."
            fix = "apt install -y adb"
            done = true
        }
        return m
    }

    fun demoDevToolsState(): DevToolsState = DevToolsState().apply {
        panelOpen = true
        record(DevToolsLevel.ERROR, "Uncaught TypeError: Cannot read properties of null", "app.js", 42)
        record(DevToolsLevel.WARN, "Slow layout shift detected (CLS 0.14)", "index.html", 12)
        inspectedElement = InspectedElement("button.primary-cta", "button", "<button class=\"primary-cta\">Сохранить</button>", 20f, 40f, 120f, 44f, 360f, 740f)
    }

    val demoSettingsUi = SettingsUi(
        appVersion = "2.1.1", appBuild = 202, hostVersion = "2.0.9", sdkVersion = "2.0.9", distro = "Debian 13", androidVersion = "Android 15",
        accountName = "Михаил", keyState = KeyState.Ok, keyLast4 = "9a65", keyAdded = "14 дек",
        balance = "89,53 CNY", today = "≈ 0.12 CNY", monthSpent = "≈ 4.80 CNY", monthSpentFraction = 0.24f, balanceDays = 30,
        defaultModel = "DeepSeek-V4.1-Flash", reasoning = "Высокий", automationModel = "V4.1 · Низкий",
        models = listOf("DeepSeek-V4.1-Flash", "DeepSeek-V4-Pro", "DeepSeek R1"),
        customProviders = listOf(
            ProviderRow("anthropic", "Claude", "•••• 7Qx2", true, last4 = "7Qx2", models = 5, catalog = true),
            ProviderRow("ollama-home", "Ollama дома", "127.0.0.1:11434/v1", null),
        ),
        pluginsOn = 3, automationsOn = 2, autoApprove = false,
        theme = "dark", language = "ru", codeSize = 13,
        hostRunning = true, hostUptime = "1 ч 42 мин", hostMemory = "318 МБ", hostMemoryFraction = 0.28f, hostCpu = 4,
        remotes = listOf(RemoteHostRow("r1", "Рабочий ноутбук", "4F:9A…C2", online = true)),
        rootfsUpdated = "14 дек",
        storage = StorageUsage(linux = 1_120_000_000, projects = 840_000_000, cache = 180_000_000, other = 95_000_000, logs = 12_000_000, device = 68_719_476_736),
        biometricAvailable = true,
        limits = listOf(
            AgentLimitValue(AgentLimit.COMMAND_TIME, "bash-local", 3, 300_000, 120_000, user = true, ceiling = 600_000),
            AgentLimitValue(AgentLimit.WEB_RESULTS, "web-deepseek-api", 2, 20, 10, user = true, ceiling = 50),
        ),
        webSearch = WebSearchState(apiAvailable = true, useApi = false, sendQuestion = true, web = null, api = null),
        instructions = listOf(
            InstructionRow(InstructionScope.GLOBAL, "AGENTS.md", "~/.dsh/AGENTS.md", 1024),
            InstructionRow(InstructionScope.PROJECT, "AGENTS.md", "DSH-Workspace/AGENTS.md", 2150),
        ),
        github = GitHubUi("MikeSPL187", "14 дек"),
        memory = MemoryUi(
            on = true,
            projectName = "DSH-Workspace",
            rows = listOf(
                MemoryRow(1, "Отвечать кратко и по-русски", "14 дек", fromChat = true),
                MemoryRow(2, "Запускать agy-verify перед коммитом", "14 дек", fromChat = false, project = "DSH-Workspace", here = true),
            ),
        ),
        mcp = McpUi(
            servers = listOf(
                McpRow("github", true, "https://api.githubcopilot.com/mcp/", true, McpStatus.OK),
                McpRow("docs", false, "npx -y @modelcontextprotocol/server-filesystem /workspace", false, McpStatus.ERROR),
            ),
            restartNeeded = true,
        ),
        lsp = LspUi(
            servers = listOf(
                LspRow("kotlin", "Kotlin LSP", "kotlin-language-server", extensions = listOf(".kt", ".kts"), enabled = true, installed = true, builtin = true),
                LspRow("ts", "TypeScript", "typescript-language-server", extensions = listOf(".ts", ".tsx"), enabled = false, installed = false, builtin = true, installable = true),
            ),
            autoFeedErrors = true,
            rootfsReady = true,
        ),
        subagents = SubagentsUi(
            projectName = "DSH-Workspace",
            items = listOf(
                SubagentRow("reviewer", ConfigScope.PROJECT, "Code Reviewer", "Проверка диффов и безопасности", tools = listOf("read", "grep"), model = "DeepSeek-V4-Pro"),
            ),
            availableModels = listOf("DeepSeek-V4.1-Flash", "DeepSeek-V4-Pro"),
        ),
        hooks = HooksUi(
            projectName = "DSH-Workspace",
            rules = listOf(
                HookRow(0, HookEventName.POST_TOOL_USE, ConfigScope.PROJECT, "Edit", "./scripts/check.sh", timeoutSeconds = 30),
            ),
        ),
        skills = SkillsUi(
            projectName = "DSH-Workspace",
            items = listOf(
                SkillRow("ship-pr", ConfigScope.GLOBAL, "Ship PR", "Проверка диффа, ревью и создание PR", whenToUse = "Перед отправкой PR"),
            ),
        ),
        trusted = listOf(
            TrustedPluginRow("bridge", "Мост устройства", "М", 160f, "A1:7C:0E…54:9B", blocked = false),
        ),
    )

    val demoPlugins = listOf(
        PluginUi(
            "arch", "Archive Manager", "A", 32f, native = false, version = "0.2.1", on = true, update = "0.3.0",
            changelog = "Поддержка .7z и прогресс распаковки", by = "DSH Team", size = "1,2 МБ",
            description = "Инструменты архивов для агента.", compat = "Host 2.0.9",
            tools = listOf(PluginTool("archive.create", "Создать архив", ToolMode.Auto), PluginTool("archive.extract", "Распаковать", ToolMode.Ask)),
            perms = listOf(PluginPerm("folder", "Файлы проекта", "чтение и запись", true)),
            settings = listOf(PluginSetting("format", "Формат", listOf("tar.gz", "zip"), 0)),
            calls = 14, errors = 0, last = "10:52" to "сегодня", hasSource = true,
            log = listOf(PluginCall("archive.create", "10:52", "12 с", "ok", "archive.tar.gz")),
        ),
        PluginUi(
            "bridge", "Мост устройства", "М", 160f, native = true, version = "2.0.9", on = true, by = "DSH Team", size = "3,4 МБ", hasUi = true,
            description = "Уведомления, ссылки и состояние устройства.", compat = "SDK 2.0.9",
            tools = listOf(PluginTool("device.notify", "Показать уведомление", ToolMode.Auto)),
            perms = listOf(PluginPerm("bell", "Уведомления", "разрешено", true)),
            pkg = "dev.dsh.bridge", cert = "A1:7C:0E…54:9B", trustedAt = "14 дек", calls = 6, last = "18:04" to "вчера",
        ),
    )

    val demoCatalog = listOf(
        CatalogUi("fetch", "Web Fetch", "W", 210f, "Читает веб-страницы и документацию"),
        CatalogUi("sqlite", "SQLite Browser", "S", 190f, "Работает с локальными базами .db"),
    )

    val demoTrust = TrustCandidate(
        "wx", "Weather Widget", "W", 200f, "1.2.0", "com.acme.weather",
        "4F:9A:31:0C:7D:22:B4:01:9E:5A:63:C8:11:F0:2D:7B:A4:38:E6:90:5C:1F:72:BD:08:43:EE:61:9A:27:E8:C2",
        listOf(PluginPerm("globe", "Интернет", "", false, "Загрузка прогноза погоды")),
    )

    val demoAutomations = listOf(
        Automation(
            "arch", "Ночной архив", "box", "", true, AutoFreq.Daily, "03:00", listOf(0, 1, 2, 3, 4, 5, 6),
            charge = true, perm = "edit", notify = "err", project = "/w", model = "DeepSeek-V4.1-Flash",
            prompt = "Запусти scripts/backup.sh и проверь архив.",
            history = listOf(AutoRun(System.currentTimeMillis() - 3_600_000L, "ok", 38_000, "Архив создан, 1,2 ГБ")),
        ),
        Automation(
            "brief", "Утренняя сводка", "msg", "b", true, AutoFreq.Work, "08:45", listOf(0, 1, 2, 3, 4),
            wifi = true, perm = "read", notify = "always", project = "/w", model = "DeepSeek-V4-Pro",
            prompt = "Собери список коммитов и проблем за вчера.",
            history = listOf(AutoRun(System.currentTimeMillis() - 7_200_000L, "ok", 52_000, "3 коммита, 0 ошибок")),
        ),
    )

    val demoAutoProjects = listOf(AutoProject("DSH-Workspace", "/w"))
}
