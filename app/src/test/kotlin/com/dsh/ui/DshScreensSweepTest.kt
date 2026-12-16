package com.dsh.ui

import com.dsh.feature.sessions.SessionSheetBody
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNavItem
import com.dsh.core.designsystem.DshNavRail
import com.dsh.core.designsystem.DshTheme
import org.junit.Assert.assertEquals
import com.dsh.feature.settings.ui.CatalogUi
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.PluginCall
import com.dsh.feature.settings.ui.PluginPerm
import com.dsh.feature.settings.ui.PluginSetting
import com.dsh.feature.settings.ui.PluginTool
import com.dsh.feature.settings.ui.PluginUi
import com.dsh.feature.settings.ui.PluginsHomeScreen
import com.dsh.feature.settings.ui.ToolMode
import com.dsh.feature.settings.ui.TrustCandidate
import com.dsh.feature.settings.ui.RemoteHostRow
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.StorageUsage
import com.dsh.feature.settings.ui.TrustedPluginRow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Полный обход экранов Дизайн-системы DSH 2.0 (`docs/design/DSH2.html`, `DSH2-System.html`):
 * - мобильные ширины 320 / 360 / 390 / 400 / 412 dp и адаптивные брейкпоинты 600 / 840 / 1200 dp;
 * - Светлая и Тёмная темы (без AMOLED), масштабы шрифта 100% / 130% / 200%;
 * - сохранение снимков в `app/build/ui-sweep/<экран>-<ширина>[-fs<масштаб>]-<тема>.png`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w412dp-h2400dp-xxhdpi")
class DshScreensSweepTest {
    private val mcpDemo = com.dsh.feature.settings.ui.McpUi(
        listOf(
            com.dsh.feature.settings.ui.McpRow("github", true, "https://api.githubcopilot.com/mcp/", true, com.dsh.feature.settings.ui.McpStatus.OK),
            com.dsh.feature.settings.ui.McpRow("docs", false, "npx -y @modelcontextprotocol/server-filesystem /workspace/docs", false, com.dsh.feature.settings.ui.McpStatus.ERROR),
            com.dsh.feature.settings.ui.McpRow("linear", true, "https://mcp.linear.app/mcp", false, com.dsh.feature.settings.ui.McpStatus.PENDING),
        ),
        restartNeeded = true,
    )


    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dir = File(System.getProperty("user.dir"), "build/ui-sweep").apply { mkdirs() }

    private class Frame(
        val width: Int,
        val dark: Boolean,
        val name: String,
        val fontScale: Float = 1.0f,
        val explicitHeight: Int? = null,
        val content: @Composable () -> Unit,
    ) {
        /** Листы снимаем в высоту телефона: их место — у нижнего края экрана. */
        val height: Int
            get() = explicitHeight
                ?: if (name.startsWith("term") || name.startsWith("chat") || name.startsWith("start") || name.startsWith("d2-") || name.contains("sheet") || name.endsWith("-add") || name.endsWith("-trust")) {
                    when {
                        width <= 320 -> 640
                        width <= 360 -> 740
                        width <= 390 -> 844
                        else -> 915
                    }
                } else {
                    2400
                }
    }

    /** Отрисовать по очереди каждый кадр и сохранить его, обрезав пустой низ. */
    private fun sweep(frames: List<Frame>) {
        com.dsh.core.designsystem.ScreenLockState.locked = false
        var current by mutableStateOf(frames.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val f = current
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, f.fontScale)) {
                DshTheme(darkTheme = f.dark) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        Box(Modifier.requiredSize(f.width.dp, f.height.dp).background(com.dsh.core.designsystem.Dsh.colors.bg)) {
                            key(f.name, f.width, f.dark, f.fontScale) { f.content() }
                        }
                    }
                }
            }
        }
        frames.forEach { f ->
            compose.runOnUiThread { current = f }
            repeat(4) {
                compose.mainClock.advanceTimeBy(700)
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            save(f)
        }
    }

    private fun save(f: Frame) {
        val root = compose.activity.window.decorView
        val full = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(full))
        val density = compose.activity.resources.displayMetrics.density
        val w = (f.width * density).toInt().coerceIn(1, full.width)
        val h = if (f.height < 2400) {
            (f.height * density).toInt().coerceIn(1, full.height)
        } else {
            // Низ без содержимого (цвет фона) отрезаем, оставляя поле 28 dp.
            val bg = full.getPixel(w - 1, full.height - 1)
            var bottom = full.height - 1
            scan@ while (bottom > 0) {
                for (x in 0 until w step 3) if (full.getPixel(x, bottom) != bg) break@scan
                bottom--
            }
            (bottom + (28 * density).toInt()).coerceIn((600 * density).toInt().coerceAtMost(full.height), full.height)
        }
        val out = android.graphics.Bitmap.createBitmap(full, 0, 0, w, h)
        val scaleSuffix = if (f.fontScale != 1.0f) "-fs${(f.fontScale * 100).toInt()}" else ""
        File(dir, "${f.name}-${f.width}${scaleSuffix}-${if (f.dark) "dark" else "light"}.png").outputStream().use {
            out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun matrix(names: List<Pair<String, @Composable () -> Unit>>): List<Frame> =
        listOf(360, 390, 412).flatMap { w -> listOf(false, true).flatMap { d -> names.map { (n, c) -> Frame(w, d, n, content = c) } } }

    // ---------- Настройки ----------

    private val memDemo = com.dsh.feature.settings.ui.MemoryUi(
        on = true, projectName = "DSH-Workspace",
        rows = listOf(
            com.dsh.feature.settings.ui.MemoryRow(1, "Пишет на Kotlin и Compose; ответы — коротко и по-русски", "12 окт", fromChat = true),
            com.dsh.feature.settings.ui.MemoryRow(2, "Проект DSH собирается командой ./gradlew :app:assembleDebug, тесты — ./gradlew test перед каждым коммитом", "20 окт", fromChat = false, project = "DSH-Workspace", here = true),
            com.dsh.feature.settings.ui.MemoryRow(3, "Не трогать scripts/backup.sh без вопроса", "24 окт", fromChat = true, project = "DSH-Workspace", here = true),
            com.dsh.feature.settings.ui.MemoryRow(4, "Сайт выкладывается через Netlify, ветка main", "2 окт", fromChat = true, project = "landing", here = false),
        ),
    )
    private val memMany = memDemo.copy(auto = true, rows = memDemo.rows + (5L..9L).map { com.dsh.feature.settings.ui.MemoryRow(it, "Факт номер $it", "сегодня", fromChat = false) })

    private val provDemo = listOf(
        com.dsh.feature.settings.ui.ProviderRow("anthropic", "Claude", "•••• 7Qx2", true, last4 = "7Qx2", models = 9, catalog = true),
        com.dsh.feature.settings.ui.ProviderRow("openrouter", "OpenRouter", "•••• k4Lm", true, last4 = "k4Lm", catalog = true),
        com.dsh.feature.settings.ui.ProviderRow("ollama-home", "Ollama дома", "192.168.1.20:11434/v1", null),
    )

    private val st = SettingsUi(
        appVersion = "1.1.0", appBuild = 110, hostVersion = "0.2.1", sdkVersion = "0.2.1-rc.3", distro = "Debian 12", androidVersion = "Android 14",
        accountName = "Михаил", keyState = KeyState.Ok, keyLast4 = "9a65", keyAdded = "12 окт",
        balance = "12,40 $", today = "0,38 $", monthSpent = "7,60 $", monthSpentFraction = 0.38f, balanceDays = 30,
        defaultModel = "DeepSeek V4", reasoning = "Высокий", automationModel = "V4 · Низкий",
        pluginsOn = 3, automationsOn = 3, autoApprove = false,
        theme = "light", language = "ru", codeSize = 13,
        hostRunning = true, hostUptime = "2 ч 14 мин", hostMemory = "412 МБ", hostMemoryFraction = 0.34f, hostCpu = 6,
        remotes = listOf(RemoteHostRow("r1", "Рабочий ноутбук", "4F:9A…C2", online = false)), rootfsUpdated = "20 окт",
        storage = StorageUsage(linux = 1_288_490_188, projects = 1_395_864_371, cache = 429_916_160, other = 251_658_240, logs = 39_845_888, device = 68_719_476_736),
        biometricAvailable = true,
        limits = listOf(
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.COMMAND_TIME, "bash-local", 3, 300_000, 120_000, user = true, ceiling = 600_000),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.COMMAND_OUTPUT, "bash-local", 3, 64_000, 64_000, user = false),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.SUBAGENT_DEPTH, "subagent", 1, 1, 1, user = false),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.SUBAGENT_ACTIVE, "subagent", 1, 8, 8, user = false),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.PARALLEL_CALLS, "agent-loop", 0, 10, 10, user = false),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.WEB_RESULTS, "web-deepseek-api", 2, 20, 10, user = true, ceiling = 50),
            com.dsh.core.data.AgentLimitValue(com.dsh.core.data.AgentLimit.WEB_SEARCHES, "web-search-deepseek", 2, 5, 5, user = false),
        ),
        webSearch = com.dsh.core.data.WebSearchState(apiAvailable = true, useApi = false, sendQuestion = true, web = null, api = null),
        instructions = listOf(
            com.dsh.feature.settings.ui.InstructionRow(com.dsh.feature.settings.logic.InstructionScope.GLOBAL, "AGENTS.md", "~/.dsh/AGENTS.md", null),
            com.dsh.feature.settings.ui.InstructionRow(com.dsh.feature.settings.logic.InstructionScope.PROJECT, "AGENTS.md", "DSH-Workspace/AGENTS.md", 2150),
            com.dsh.feature.settings.ui.InstructionRow(com.dsh.feature.settings.logic.InstructionScope.LOCAL, "AGENTS.local.md", "AGENTS.local.md · вне git", null),
        ),
        trusted = listOf(
            TrustedPluginRow("bridge", "Мост устройства", "М", 160f, "A1:7C:0E…54:9B", blocked = false),
            TrustedPluginRow("md", "Markdown Preview", "M", 280f, "9D:22:B4…01:7F", blocked = true),
        ),
    )

    @Test
    fun settings() = sweep(
        matrix(
            StPage.entries.map { p ->
                "st-${p.name.lowercase()}" to @Composable {
                    SettingsHomeScreen(st.copy(theme = if (com.dsh.core.designsystem.Dsh.colors.isDark) "dark" else "light"), onClose = {}, initialPage = p)
                }
            } + listOf(
                "st-nokey" to @Composable { SettingsHomeScreen(SettingsUi(appVersion = "1.1.0", androidVersion = "Android 14"), onClose = {}) },
                "st-provadd" to @Composable { SettingsHomeScreen(st.copy(customProviders = provDemo), onClose = {}, initialPage = StPage.ProvAdd) },
                "st-provkey-oauth" to @Composable {
                    SettingsHomeScreen(st, onClose = {}, initialPage = StPage.ProvKey, initialProvider = "anthropic", initialProviderKey = "sk-ant-oat01-demo-subscription-token")
                },
                "st-provkey-format" to @Composable {
                    SettingsHomeScreen(st, onClose = {}, initialPage = StPage.ProvKey, initialProvider = "google", initialProviderKey = "sk-proj-wrong-provider-key")
                },
                "st-root-mem" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo), onClose = {}) },
                "st-models-prov" to @Composable { SettingsHomeScreen(st.copy(customProviders = provDemo), onClose = {}, initialPage = StPage.Models) },
                "st-prov-sheet" to @Composable { SettingsHomeScreen(st.copy(customProviders = provDemo), onClose = {}, initialPage = StPage.Models, initialSheet = "prov:anthropic") },
                "st-mem-list" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo), onClose = {}, initialPage = StPage.Memory) },
                "st-mem-off" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo.copy(on = false)), onClose = {}, initialPage = StPage.Memory) },
                "st-mem-sheet" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo), onClose = {}, initialPage = StPage.Memory, initialSheet = "mem:2") },
                "st-mem-many" to @Composable { SettingsHomeScreen(st.copy(memory = memMany), onClose = {}, initialPage = StPage.Memory) },
                "st-mem-new-proj" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo), onClose = {}, initialPage = StPage.Memory, initialSheet = "mem:newp") },
                "st-mem-new" to @Composable { SettingsHomeScreen(st.copy(memory = memDemo), onClose = {}, initialPage = StPage.Memory, initialSheet = "mem:new") },
                "st-host-off" to @Composable { SettingsHomeScreen(st.copy(hostRunning = false), onClose = {}, initialPage = StPage.Host) },
                "st-agent-net" to @Composable {
                    SettingsHomeScreen(
                        st.copy(
                            networkBlocked = listOf("openrouter.ai", "artifacts.very-long-internal-registry-name.corp.example.com"),
                            networkAllowed = listOf("api.moonshot.cn"),
                        ),
                        onClose = {}, initialPage = StPage.Agent,
                    )
                },
                "st-agent-web-api" to @Composable {
                    SettingsHomeScreen(st.copy(webSearch = st.webSearch!!.copy(useApi = true, sendQuestion = false)), onClose = {}, initialPage = StPage.Agent)
                },
                "st-mcp" to @Composable { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.Mcp) },
                "st-mcp-empty" to @Composable { SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Mcp) },
                "st-mcp-sheet" to @Composable { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.Mcp, initialSheet = "mcp:github") },
                "st-mcp-sheet-err" to @Composable { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.Mcp, initialSheet = "mcp:docs") },
                "st-mcp-add" to @Composable { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.McpAdd) },
                "st-github-in" to @Composable { SettingsHomeScreen(st.copy(github = com.dsh.feature.settings.ui.GitHubUi("mikespl187", "28 окт")), onClose = {}, initialPage = StPage.GitHub) },
                "st-gh-sheet" to @Composable {
                    SettingsHomeScreen(
                        st, onClose = {}, initialPage = StPage.GitHub, initialSheet = "github",
                        actions = object : com.dsh.feature.settings.ui.SettingsActions {
                            override suspend fun gitHubBegin() = Result.success(com.dsh.core.designsystem.kit.DeviceCodeView("WDJB-MJHT", "https://github.com/login/device", 899))
                            override suspend fun gitHubAwait(): Result<String> = kotlinx.coroutines.awaitCancellation()
                        },
                    )
                },
                "st-inst-edit" to @Composable {
                    SettingsHomeScreen(
                        st, onClose = {}, initialPage = StPage.Instructions,
                        actions = object : com.dsh.feature.settings.ui.SettingsActions {
                            override suspend fun readInstruction(scope: com.dsh.feature.settings.logic.InstructionScope) =
                                Result.success<String?>("# DSH-Workspace\n\nРабочая папка агента на телефоне.\n\n## Как собрать и проверить\n- Сборка: `./gradlew :app:assembleDebug`\n- Тесты: `./gradlew test` — перед каждым коммитом.\n")
                        },
                    )
                },
                "st-agent-limits-off" to @Composable { SettingsHomeScreen(st.copy(limits = emptyList(), webSearch = null), onClose = {}, initialPage = StPage.Agent) },
                "st-limit-sheet" to @Composable { SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Agent, initialSheet = "limit:COMMAND_TIME") },
                "st-agent-net-full" to @Composable { SettingsHomeScreen(st.copy(networkFull = true, networkAllowed = listOf("api.moonshot.cn")), onClose = {}, initialPage = StPage.Agent) },
                "st-host-stop-sheet" to @Composable {
                    SettingsHomeScreen(
                        st.copy(
                            hostRunning = true,
                            runningHostJobs = listOf(com.dsh.feature.settings.ui.HostRunningJobUi("j1", "vite dev", "localhost:5173")),
                        ),
                        onClose = {},
                        initialPage = StPage.Host,
                        initialSheet = "host_stop",
                    )
                },
                "st-a11y-shortcuts" to @Composable {
                    SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Accessibility, initialSheet = "a11y_shortcuts")
                },
                "st-tools-log-sheet" to @Composable {
                    SettingsHomeScreen(
                        st.copy(
                            toolLogCount = 1,
                            recentToolCalls = listOf(com.dsh.feature.settings.ui.ToolCallUi("git_status", "Host", 42L, true, "14:20", "clean")),
                        ),
                        onClose = {},
                        initialPage = StPage.Tools,
                        initialSheet = "tool_log",
                    )
                },
            ),
        ),
    )

    // ---------- Плагины ----------

    private val pl = listOf(
        PluginUi(
            "arch", "Archive Manager", "A", 32f, native = false, version = "0.2.1", on = true, update = "0.3.0", changelog = "Поддержка .7z и прогресс распаковки",
            by = "DSH Team", size = "1,2 МБ", description = "Даёт агенту инструменты для архивов: создать, распаковать, посмотреть содержимое.", compat = "Host 0.2.1 · нужен ≥ 0.2",
            tools = listOf(PluginTool("archive.create", "Создать архив из папки", ToolMode.Auto), PluginTool("archive.extract", "Распаковать в проект", ToolMode.Ask), PluginTool("archive.list", "Показать содержимое", ToolMode.Auto)),
            perms = listOf(PluginPerm("folder", "Файлы проекта", "чтение и запись", true)),
            settings = listOf(PluginSetting("format", "Формат", listOf("tar.gz", "zip", "7z"), 0), PluginSetting("level", "Сжатие", listOf("Быстрое", "Обычное", "Сильное"), 1)),
            calls = 14, errors = 0, last = "10:52" to "сегодня", hasSource = true,
            log = listOf(PluginCall("archive.create", "10:52", "38 с", "ok", "~/backups/DSH-2026-10-24.tar.gz"), PluginCall("archive.list", "10:51", "0,2 с", "ok", "47 файлов"), PluginCall("archive.extract", "вчера", "—", "ask", "Вы отклонили")),
        ),
        PluginUi(
            "git", "Git Tools", "G", 12f, native = false, version = "1.4.0", on = true, by = "DSH Team", size = "640 КБ",
            description = "История, авторство строк и сравнение веток прямо в ответах агента.", compat = "Host 0.2.1 · нужен ≥ 0.2",
            tools = listOf(PluginTool("git.log", "История коммитов", ToolMode.Auto), PluginTool("git.blame", "Кто менял строки", ToolMode.Auto), PluginTool("git.compare", "Сравнить ветки", ToolMode.Auto)),
            calls = 31, errors = 1, last = "09:20" to "сегодня", hasSource = true,
            log = listOf(PluginCall("git.log", "09:20", "0,3 с", "ok", "50 коммитов"), PluginCall("git.compare", "09:18", "1,1 с", "err", "Ветка feature/ui не найдена"), PluginCall("git.blame", "вчера", "0,4 с", "ok", "MainActivity.kt")),
        ),
        PluginUi(
            "bridge", "Мост устройства", "М", 160f, native = true, version = "2.0.1", on = true, by = "DSH Team", size = "3,4 МБ", hasUi = true,
            description = "Агент может показывать уведомления, открывать ссылки и узнавать заряд батареи.", compat = "SDK 0.2.1-rc.3 · совместим",
            tools = listOf(PluginTool("device.notify", "Показать уведомление", ToolMode.Auto), PluginTool("device.open", "Открыть ссылку или приложение", ToolMode.Ask), PluginTool("device.battery", "Заряд и питание", ToolMode.Auto)),
            perms = listOf(PluginPerm("bell", "Уведомления", "разрешено", true), PluginPerm("copy", "Буфер обмена", "закрыт", false)),
            pkg = "dev.dsh.bridge", cert = "A1:7C:0E…54:9B", trustedAt = "12 окт", calls = 6, last = "18:04" to "вчера",
        ),
        PluginUi(
            "md", "Markdown Preview", "M", 280f, native = true, version = "1.1.0", on = false, blocked = true, by = "example.dev", size = "2,1 МБ", hasUi = true,
            description = "Предпросмотр Markdown-файлов с оглавлением.", compat = "SDK 0.2.1 · совместим",
            tools = listOf(PluginTool("md.preview", "Открыть предпросмотр", ToolMode.Off)), perms = listOf(PluginPerm("folder", "Файлы проекта", "только чтение", true)),
            pkg = "com.example.mdpreview", cert = "9D:22:B4…01:7F", certWas = "C3:10:8A…E2:44", trustedAt = "3 окт",
        ),
    )
    private val cat = listOf(
        CatalogUi("fetch", "Web Fetch", "W", 210f, "Читает страницы и документацию по ссылке"),
        CatalogUi("sqlite", "SQLite Browser", "S", 190f, "Агент смотрит и меняет базы .db"),
        CatalogUi("ktlint", "ktlint", "K", 265f, "Проверка и автоформат Kotlin"),
    )
    private val wx = TrustCandidate(
        "wx", "Weather Widget", "W", 200f, "1.2.0", "com.acme.weather",
        "4F:9A:31:0C:7D:22:B4:01:9E:5A:63:C8:11:F0:2D:7B:A4:38:E6:90:5C:1F:72:BD:08:43:EE:61:9A:27:E8:C2",
        listOf(PluginPerm("globe", "Интернет", "", false, "Загрузка прогноза погоды"), PluginPerm("bell", "Уведомления", "", false)),
    )

    @Test
    fun plugins() = sweep(
        matrix(
            listOf(
                "pl-list" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}) },
                "pl-detail-arch" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialPlugin = "arch") },
                "pl-detail-bridge" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialPlugin = "bridge") },
                "pl-blocked" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialPlugin = "md") },
                "pl-log" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialPlugin = "arch", initialLog = true) },
                "pl-log-git" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialPlugin = "git", initialLog = true) },
                "pl-add" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, initialSheet = "add") },
                "pl-trust" to @Composable { PluginsHomeScreen(pl, cat, onClose = {}, trust = wx) },
                "pl-empty" to @Composable { PluginsHomeScreen(emptyList(), cat, onClose = {}) },
            ),
        ),
    )

    // ---------- Автоматизация ----------

    private val zone = java.time.ZoneId.systemDefault()
    private fun t(day: Int, h: Int, m: Int = 0) = java.time.ZonedDateTime.of(2026, 10, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val auNow = t(24, 12, 38)
    private val au = listOf(
        com.dsh.feature.settings.logic.Automation(
            "arch", "Ночной архив", "box", "", true, com.dsh.feature.settings.logic.AutoFreq.Daily, "03:00", listOf(0, 1, 2, 3, 4, 5, 6), charge = true, perm = "edit", notify = "err",
            project = "/w", model = "DeepSeek V4 · Низкий", prompt = "Запусти scripts/backup.sh и проверь, что архив создан. Удали копии старше 7 дней.",
            history = listOf(
                com.dsh.feature.settings.logic.AutoRun(t(24, 3), "ok", 38_000, "Архив 1,9 ГБ, удалена 1 старая копия"),
                com.dsh.feature.settings.logic.AutoRun(t(23, 3), "ok", 41_000, "Архив 1,9 ГБ"),
                com.dsh.feature.settings.logic.AutoRun(t(22, 3), "skip", null, "Пропущен: телефон не заряжался"),
            ),
        ),
        com.dsh.feature.settings.logic.Automation(
            "brief", "Утренняя сводка", "msg", "b", true, com.dsh.feature.settings.logic.AutoFreq.Work, "08:45", listOf(0, 1, 2, 3, 4), wifi = true, perm = "read", notify = "always",
            project = "/w", model = "DeepSeek V4 · Высокий", prompt = "Посмотри коммиты и изменения за вчера.",
            history = listOf(com.dsh.feature.settings.logic.AutoRun(t(24, 8, 45), "ok", 72_000, "3 коммита, 1 упавший тест")),
        ),
        com.dsh.feature.settings.logic.Automation(
            "deps", "Проверка зависимостей", "shield", "o", true, com.dsh.feature.settings.logic.AutoFreq.Week, "09:00", listOf(0), wifi = true, perm = "read", notify = "changes",
            project = "/w", model = "DeepSeek V4 · Высокий", prompt = "Проверь gradle/libs.versions.toml на обновления и известные уязвимости.",
            history = listOf(
                com.dsh.feature.settings.logic.AutoRun(t(20, 9), "err", 4_000, "Нет сети — повторю при подключении к Wi‑Fi"),
                com.dsh.feature.settings.logic.AutoRun(t(13, 9), "ok", 120_000, "2 обновления, уязвимостей нет"),
            ),
        ),
        com.dsh.feature.settings.logic.Automation(
            "tests", "Прогон тестов", "check", "g", false, com.dsh.feature.settings.logic.AutoFreq.Hour, "", emptyList(), charge = true, perm = "read", notify = "err",
            project = "/w", model = "DeepSeek V4 · Низкий", prompt = "Запусти ./gradlew test.",
            history = listOf(com.dsh.feature.settings.logic.AutoRun(t(17, 14), "ok", 180_000, "349 тестов, 0 ошибок")),
        ),
    )
    private val projects = listOf(com.dsh.feature.settings.ui.AutoProject("DSH-Workspace", "/w"))

    @Test
    fun automation() = sweep(
        matrix(
            listOf(
                "au-list" to @Composable { com.dsh.feature.settings.ui.AutomationHomeScreen(au, onClose = {}, projects = projects, now = auNow) },
                "au-edit" to @Composable { com.dsh.feature.settings.ui.AutomationHomeScreen(au, onClose = {}, projects = projects, now = auNow, initialEdit = "arch") },
                "au-edit-week" to @Composable { com.dsh.feature.settings.ui.AutomationHomeScreen(au, onClose = {}, projects = projects, now = auNow, initialEdit = "deps") },
                "au-new" to @Composable { com.dsh.feature.settings.ui.AutomationHomeScreen(au, onClose = {}, projects = projects, now = auNow, initialTemplate = 3, defaultModel = "DeepSeek V4 · Высокий" to 0) },
                "au-empty" to @Composable { com.dsh.feature.settings.ui.AutomationHomeScreen(emptyList(), onClose = {}, projects = projects, now = auNow) },
            ),
        ),
    )

    // ---------- Терминал ----------

    private val esc = "\u001b"
    private fun done(nonce: String, code: Int, cwd: String = "/root/workspace") = "$esc]133;D;$nonce;$code;$cwd;/root\u0007"

    /** Вкладка bash как в прототипе: поток собран так, как его печатает bash с метками. */
    private fun bashModel(withExplain: Boolean = false, busy: Boolean = false): com.dsh.terminal.TermModel {
        var now = System.currentTimeMillis() - 120_000
        val m = com.dsh.terminal.TermModel("bash", { now })
        m.setupLine(); m.feed(done(m.oscNonce, 0))
        fun run(cmd: String, out: String, code: Int, ms: Long) { m.submit(cmd); m.feed("$cmd\r\n$out"); now += ms; m.feed(done(m.oscNonce, code)) }
        run("git status", "На ветке main\r\nИзменения, не проиндексированные для коммита:\r\n  $esc[31mизменено:      gradle/libs.versions.toml$esc[m\r\n", 0, 40)
        run("./gradlew :app:assembleDebug", "$esc[2m> Task :app:compileDebugKotlin\r\n> Task :app:packageDebug$esc[0m\r\n$esc[32mBUILD SUCCESSFUL in 41s$esc[0m\r\n", 0, 41_200)
        m.blocks.last().folded = true
        run("adb devices", "bash: adb: команда не найдена\r\n", 127, 10)
        if (withExplain) m.blocks.last().explain = com.dsh.terminal.Explain().apply {
            text = "В Linux-окружении нет adb. Поставьте пакет — или работайте с устройством через мост DSH, он уже подключён."
            fix = "apt install -y adb"; done = true
        }
        if (busy) {
            now = System.currentTimeMillis() - 1_000
            m.submit("./gradlew test"); m.feed("./gradlew test\r\n$esc[2m> Task :core:model:test\r\n> Task :core:protocol:test$esc[0m\r\n")
        }
        return m
    }

    private fun gradleModel(): com.dsh.terminal.TermModel {
        val m = com.dsh.terminal.TermModel("gradle", { System.currentTimeMillis() - 3_000 })
        m.setupLine(); m.feed(done(m.oscNonce, 0))
        m.submit("./gradlew test --continuous")
        m.feed("./gradlew test --continuous\r\n$esc[2mОжидание изменений в исходниках…\r\n> Task :core:protocol:test$esc[0m\r\n$esc[32mBUILD SUCCESSFUL$esc[0m · 182 теста\r\n")
        return m
    }

    private val termTabs = listOf(com.dsh.TermTab("bash", "bash", false), com.dsh.TermTab("gradle", "gradle test", true))
    private val termHistory = listOf("git status", "./gradlew :app:assembleDebug", "adb devices")

    @Composable
    private fun term(
        model: com.dsh.terminal.TermModel?,
        status: com.dsh.TermStatus = com.dsh.TermStatus.Ready,
        active: String = "bash",
        tabs: List<com.dsh.TermTab> = termTabs,
        font: Float = 12.5f,
    ) = com.dsh.TerminalScreen(
        tabs = tabs, activeId = active, model = model, status = status,
        subtitle = if (status == com.dsh.TermStatus.Ready) "Debian 12 · ~/workspace" else if (status == com.dsh.TermStatus.Connecting) "Подключение…" else "Нет подключения",
        connected = status == com.dsh.TermStatus.Ready, writable = status == com.dsh.TermStatus.Ready,
        history = termHistory, fontSize = font, toast = com.dsh.core.designsystem.kit.rememberToast(), onBack = {},
        onFont = {}, onClear = {}, onSelectTab = {}, onAddTab = {}, onCloseTab = {}, onRun = {}, onStdin = {}, onRaw = {},
        onExplain = {}, onCopy = {}, onRetryStatus = {}, onResize = { _, _ -> },
    )

    @Test
    fun terminal() = sweep(
        matrix(
            listOf(
                "term-main" to @Composable { term(androidx.compose.runtime.remember { bashModel() }) },
                "term-explain" to @Composable { term(androidx.compose.runtime.remember { bashModel(withExplain = true) }) },
                "term-gradle" to @Composable { term(androidx.compose.runtime.remember { gradleModel() }, active = "gradle") },
                "term-busy" to @Composable { term(androidx.compose.runtime.remember { bashModel(busy = true) }, tabs = listOf(com.dsh.TermTab("bash", "bash", true), termTabs[1])) },
                "term-font" to @Composable { term(androidx.compose.runtime.remember { bashModel() }, font = 14f) },
                "term-empty" to @Composable { term(androidx.compose.runtime.remember { com.dsh.terminal.TermModel("bash") }) },
                "term-connecting" to @Composable { term(null, com.dsh.TermStatus.Connecting, tabs = emptyList()) },
                "term-nosession" to @Composable { term(null, com.dsh.TermStatus.NoSession, tabs = emptyList()) },
                "term-closed" to @Composable { term(androidx.compose.runtime.remember { bashModel() }, com.dsh.TermStatus.Closed) },
            ),
        ),
    )

    // ---------- Чат ----------

    @Composable
    private fun chatTop(scrolled: Boolean) = com.dsh.ModernTopAppBar(title = "", workspace = "DSH-Workspace", scrolled = scrolled, onMenuClick = {})

    private fun msg(id: String, role: com.dsh.core.model.MessageRole, content: String, at: Long) =
        com.dsh.core.model.ChatMessage("h", "s", id, role, content, createdAt = at)

    private fun tool(id: String, name: String, status: String, body: String, args: String, at: Long) =
        msg("tool_$id", com.dsh.core.model.MessageRole.TOOL, "\u0002TOOL\u0002$id\u0002$name\u0002$status\u0002$body\u0002$args", at)

    /** Запрос из прототипа: чтение, сборка с ошибкой; готово — с ответом. */
    private fun agentMessages(done: Boolean): List<com.dsh.core.model.ChatMessage> {
        val t0 = 1_700_000_000_000L
        val log = "> Configure project :app\n> Task :app:preBuild UP-TO-DATE\n> Task :app:compileDebugKotlin\ne: This version (1.7.3) of the Compose Compiler\n   requires Kotlin 2.0.21 but you appear to be using 2.0.0\nBUILD FAILED in 12s"
        val list = mutableListOf(
            msg("u1", com.dsh.core.model.MessageRole.USER, "Сборка падает после обновления Compose. Найди причину и исправь.", t0),
            tool("c1", "read", "ok", "...", "{\"path\":\"app/build.gradle.kts, gradle/libs.versions.toml\"}", t0 + 1_000),
            tool("c2", "bash", "error", log, "{\"command\":\"./gradlew :app:assembleDebug\"}", t0 + 14_000),
        )
        if (done) {
            list += tool("c3", "edit", "ok", "ok", "{\"path\":\"gradle/libs.versions.toml\"}", t0 + 20_000)
            list += tool("c4", "bash", "ok", "> Task :app:compileDebugKotlin\n> Task :app:packageDebug\nBUILD SUCCESSFUL in 41s", "{\"command\":\"./gradlew :app:assembleDebug\"}", t0 + 62_000)
            list += msg("a1", com.dsh.core.model.MessageRole.ASSISTANT, "Причина — несовместимые версии: компилятор Compose 1.7.3 требует Kotlin 2.0.21, а в проекте стоял 2.0.0. Я обновил версию в `gradle/libs.versions.toml` и пересобрал проект — сборка проходит.\n\n```bash\n./gradlew :app:assembleDebug\n```", t0 + 64_000)
        }
        return list
    }

    private val approveEdit = com.dsh.feature.chat.ChatApproval(
        eventId = "e1", toolName = "edit", callId = "c9",
        reason = "Версия Kotlin не подходит компилятору Compose. Агент изменит одну строку.",
        args = "{\"file_path\":\"gradle/libs.versions.toml\",\"old_string\":\"kotlin = \\\"2.0.0\\\"\",\"new_string\":\"kotlin = \\\"2.0.21\\\"\"}",
        onAllow = {}, onReject = {},
    )

    private val approveDelete = com.dsh.feature.chat.ChatApproval(
        eventId = "e2", toolName = "bash", callId = "c9",
        reason = "Для ночного архива не хватает 1,2 ГБ. Эти файлы занимают больше всего места и пересоздаются при сборке.",
        args = "{\"command\":\"rm -rf build/ ~/.gradle/caches\"}",
        onAllow = {}, onReject = {},
        inspect = { paths ->
            com.dsh.feature.chat.DangerInfo(
                listOf(
                    com.dsh.feature.chat.DangerTarget(paths[0], 327_155_712, false),
                    com.dsh.feature.chat.DangerTarget(paths[1], 1_180_696_576, true),
                ),
                966_367_641,
            )
        },
    )

    @Composable
    private fun ctxStats(used: Long) = com.dsh.core.model.ComposerStats(
        contextPercent = (used * 100 / 1_000_000).toInt(), contextUsed = used, contextWindow = 1_000_000,
        systemTokens = 11_800, toolsTokens = 23_400, messageTokens = used - 35_200,
        uncachedInputTokens = 182_000, cacheReadTokens = 640_000, outputTokens = 46_000,
    )

    private val rewindDemo = com.dsh.feature.chat.RewindPlan(
        true, listOf("gradle/libs.versions.toml" to com.dsh.feature.chat.RewindChange.MODIFIED, "scripts/backup.sh" to com.dsh.feature.chat.RewindChange.REMOVED),
    )
    private val rewindMany = com.dsh.feature.chat.RewindPlan(
        true,
        listOf(
            "app/src/main/kotlin/com/dsh/feature/chat/very/long/path/ChatScreen.kt" to com.dsh.feature.chat.RewindChange.MODIFIED,
            "scripts/backup.sh" to com.dsh.feature.chat.RewindChange.REMOVED,
            "docs/old-notes.md" to com.dsh.feature.chat.RewindChange.RESTORED,
            "README.md" to com.dsh.feature.chat.RewindChange.MODIFIED,
            "build.gradle.kts" to com.dsh.feature.chat.RewindChange.MODIFIED,
            "settings.gradle.kts" to com.dsh.feature.chat.RewindChange.MODIFIED,
        ),
    )

    @Composable
    private fun withVariants(point: Boolean, content: @Composable () -> Unit) {
        val services = object : com.dsh.feature.chat.ChatServices {
            override suspend fun variantPlan(message: com.dsh.core.model.ChatMessage) =
                com.dsh.feature.chat.VariantPlan(2, if (point) listOf("gradle/libs.versions.toml", "scripts/backup.sh") else null)
            override fun variantsInfo() = com.dsh.feature.chat.VariantsInfo(1, 3)
            override suspend fun variantRows() = listOf(
                com.dsh.feature.chat.VariantRow(1, listOf("gradle/libs.versions.toml", "scripts/backup.sh"), false),
                com.dsh.feature.chat.VariantRow(2, listOf("gradle/libs.versions.toml"), true),
                com.dsh.feature.chat.VariantRow(3, listOf("gradle/libs.versions.toml", "app/build.gradle.kts", "scripts/backup.sh", "README.md"), false),
            )
        }
        androidx.compose.runtime.CompositionLocalProvider(com.dsh.feature.chat.LocalChatServices provides services, content = content)
    }

    @Composable
    private fun withRewind(plan: com.dsh.feature.chat.RewindPlan, content: @Composable () -> Unit) {
        val services = object : com.dsh.feature.chat.ChatServices {
            override suspend fun rewindPlan(message: com.dsh.core.model.ChatMessage) = plan
            override fun canUndoRewind() = true
        }
        androidx.compose.runtime.CompositionLocalProvider(com.dsh.feature.chat.LocalChatServices provides services, content = content)
    }

    @Composable
    private fun chatAgent(
        done: Boolean, approval: com.dsh.feature.chat.ChatApproval? = null, online: Boolean = true,
        stats: com.dsh.core.model.ComposerStats = ctxStats(412_000), sheet: String? = null, spent: String? = "0.38 USD",
    ) = androidx.compose.runtime.CompositionLocalProvider(com.dsh.feature.chat.LocalRunInTerminal provides { _: String -> }) { com.dsh.feature.chat.ModernChatScreen(
        messages = agentMessages(done), onSendMessage = {}, isThinking = !done, isSending = !done, approval = approval, online = online,
        stats = stats, initialSheet = sheet, spentToday = spent,
        sessionTitle = "Скрипт резервного копирования",
        topBar = { sc, ctx -> com.dsh.ModernTopAppBar(title = "Сборка падает после обновления Compose", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
        filesBadge = 2, onOpenTerminal = {}, voiceEnabled = true,
        selectedModel = "DeepSeek V4", availableModels = listOf("DeepSeek V4"),
    ) }

    /** Агент предложил запомнить правило: карточка «Запомнить?» ([saved] — уже «В памяти»). */
    @Composable
    private fun chatMemory(saved: Boolean, sheet: String? = null, project: Boolean = false, auto: Boolean = false) {
        val fact = "Деплой — только по пятницам после 18:00, предупреждать в #releases"
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "DSH-Workspace")
        androidx.compose.runtime.remember(saved, project, auto) {
            com.dsh.core.data.AgentMemory.setOn(true); com.dsh.core.data.AgentMemory.clear()
            com.dsh.core.data.AgentMemory.setAuto(auto)
            com.dsh.core.data.AgentMemory.setProject(if (project) dir.also { it.mkdirs() } else null)
            if (saved) com.dsh.core.data.AgentMemory.add(fact, fromChat = true, project = if (project) dir.absolutePath else null)
            saved
        }
        val tag = if (project) "<dsh-memory scope=\"project\">" else "<dsh-memory>"
        val t0 = 1_700_000_000_000L
        com.dsh.feature.chat.ModernChatScreen(
            messages = listOf(
                msg("u1", com.dsh.core.model.MessageRole.USER, "Запомни: деплоим только по пятницам после 18:00 и всегда пишем в #releases", t0),
                msg("a1", com.dsh.core.model.MessageRole.ASSISTANT, "Хорошо. Предлагаю сохранить это в память — тогда я буду учитывать правило в каждой новой сессии.\n$tag$fact</dsh-memory>", t0 + 4_000),
            ),
            onSendMessage = {}, initialSheet = sheet, sessionTitle = "Правило деплоя", online = true,
            topBar = { sc, ctx -> com.dsh.ModernTopAppBar(title = "Правило деплоя", workspace = "DSH-Workspace", scrolled = sc, context = ctx, onMenuClick = {}) },
            selectedModel = "DeepSeek V4", availableModels = listOf("DeepSeek V4"),
        )
    }

    private val models = listOf(
        com.dsh.core.model.ModelProviderGroup(
            "deepseek-official", "DeepSeek",
            listOf(
                com.dsh.core.model.ModelItem("deepseek-v4", "DeepSeek V4", "Основная модель: код, тексты, анализ."),
                com.dsh.core.model.ModelItem("custom", "Свой провайдер", "Любой OpenAI-совместимый API по вашему ключу."),
            ),
        ),
    )

    private val efforts = listOf(
        com.dsh.feature.chat.ReasoningOption("low", "Низкий", "Отвечает почти сразу. Для простых вопросов, коротких правок и команд."),
        com.dsh.feature.chat.ReasoningOption("high", "Высокий", "Рассуждает перед ответом. Лучший выбор для большинства задач с кодом."),
        com.dsh.feature.chat.ReasoningOption("max", "Макс.", "Самый глубокий анализ: сложная отладка, архитектура, большие изменения. Медленнее и дороже."),
    )

    @Composable
    private fun chatHome(sheet: String? = null) = com.dsh.feature.chat.ModernChatScreen(
        initialSheet = sheet, modelGroups = models, online = true, defaultModelId = "deepseek-v4", reasoningOptions = efforts, selectedReasoningId = "high",
        terminalContext = com.dsh.feature.chat.ChatTerminalContext("adb devices", 127, "bash: adb: команда не найдена"), onTakePhoto = {},
        messages = emptyList(), onSendMessage = {}, topBar = { sc, _ -> chatTop(sc) }, userName = "Михаил",
        resume = com.dsh.feature.chat.ChatResume("s1", "Сборка падает после обновления Compose", 3, 5),
        filesBadge = 2, onOpenTerminal = {}, voiceEnabled = true,
        selectedModel = "DeepSeek V4", availableModels = listOf("DeepSeek V4"),
    )

    @Test
    fun chat() = sweep(
        matrix(
            listOf(
                "chat-home" to @Composable { chatHome() },
                "chat-agent" to @Composable { chatAgent(done = false) },
                "chat-done" to @Composable { chatAgent(done = true) },
                "chat-approve" to @Composable { chatAgent(done = false, approval = approveEdit) },
                "chat-danger" to @Composable { chatAgent(done = false, approval = approveDelete) },
                "chat-offline" to @Composable { chatAgent(done = false, online = false) },
                "chat-model" to @Composable { chatHome(sheet = "model") },
                "chat-plus" to @Composable { chatHome(sheet = "plus") },
                "chat-perm" to @Composable { chatHome(sheet = "permission") },
                "chat-ctx-sheet" to @Composable { chatAgent(done = true, sheet = "context") },
                "chat-ctx-warn-sheet" to @Composable { chatAgent(done = true, stats = ctxStats(850_000), sheet = "context", spent = null) },
                "chat-ctx-danger" to @Composable { chatAgent(done = true, stats = ctxStats(968_000)) },
                "chat-ctx-danger-sheet" to @Composable { chatAgent(done = true, stats = ctxStats(968_000), sheet = "context") },
                "chat-msg-sheet" to @Composable { withRewind(rewindDemo) { chatAgent(done = true, sheet = "msg") } },
                "chat-msg-ai-sheet" to @Composable { chatAgent(done = true, sheet = "msg-ai") },
                "chat-mem" to @Composable { chatMemory(saved = false) },
                "chat-mem-done" to @Composable { chatMemory(saved = true) },
                "chat-mem-project" to @Composable { chatMemory(saved = false, project = true) },
                "chat-mem-auto" to @Composable { chatMemory(saved = true, project = true, auto = true) },
                "chat-mem-sheet" to @Composable { chatMemory(saved = false, sheet = "remember") },
                "chat-mem-actions" to @Composable { chatMemory(saved = false, sheet = "msg") },
                "chat-select-sheet" to @Composable { chatAgent(done = true, sheet = "select") },
                "chat-rewind-sheet" to @Composable { withRewind(rewindDemo) { chatAgent(done = true, sheet = "rewind") } },
                "chat-rewind-many-sheet" to @Composable { withRewind(rewindMany) { chatAgent(done = true, sheet = "rewind") } },
                "chat-share-sheet" to @Composable { chatAgent(done = true, sheet = "share") },
                "chat-variant-sheet" to @Composable { withVariants(point = true) { chatAgent(done = true, sheet = "variant") } },
                "chat-variant-nopoint-sheet" to @Composable { withVariants(point = false) { chatAgent(done = true, sheet = "variant") } },
                "chat-variants-bar" to @Composable { withVariants(point = true) { chatAgent(done = true) } },
                "chat-variants-sheet" to @Composable { withVariants(point = true) { chatAgent(done = true, sheet = "variants") } },
                "chat-rewind-none-sheet" to @Composable { withRewind(com.dsh.feature.chat.RewindPlan(false, emptyList())) { chatAgent(done = true, sheet = "rewind") } },
            ),
        ),
    )

    private fun at(day: Int, h: Int, m: Int): Long = java.util.Calendar.getInstance().apply {
        add(java.util.Calendar.DAY_OF_YEAR, -day); set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m)
    }.timeInMillis

    /** Сессии из прототипа (`#drawer`). */
    private fun drawerSessions(): List<com.dsh.feature.sessions.DrawerSession> {
        val monday = java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.DAY_OF_YEAR, -3); set(java.util.Calendar.HOUR_OF_DAY, 12)
        }.timeInMillis
        fun s(id: String, title: String, time: Long, preview: String? = null, running: Boolean = false, waiting: Boolean = false, pinned: Boolean = false) =
            com.dsh.feature.sessions.DrawerSession(
                id, title, if (running) "сейчас" else com.dsh.feature.sessions.drawerTime(time), time,
                running = running, waiting = waiting, pinned = pinned, preview = preview,
            )
        return listOf(
            s("p1", "Архитектура плагинов", monday, "Схема загрузки и проверки подписи", pinned = true),
            s("s1", "Сборка падает после обновления Compose", at(0, 11, 2), running = true),
            s("s2", "Скрипт резервного копирования", at(0, 10, 52), waiting = true),
            s("s3", "Разбор протокола bridge", at(0, 9, 20), "Ответ: JSON-RPC поверх loopback"),
            s("s4", "Тесты для semver", at(1, 18, 4), "Добавлено 12 тестов, все проходят"),
            s("s5", "Почему не приходят уведомления", at(1, 9, 12), "Причина в канале уведомлений"),
        )
    }

    @Composable
    private fun drawer(list: List<com.dsh.feature.sessions.DrawerSession> = drawerSessions(), query: String = "") {
        val state = androidx.compose.runtime.remember { com.dsh.feature.sessions.DshDrawerState().apply { open() } }
        com.dsh.feature.sessions.DshPushDrawer(
            state,
            drawer = {
                com.dsh.feature.sessions.DshDrawerContent(
                    hostLive = true, project = "DSH-Workspace", projectLetter = "D", onProject = {},
                    sessions = list, selectedId = "s1", onSelect = {}, onSessionMenu = {}, onNew = {},
                    query = query, onQuery = {}, searchHits = emptyList(), pluginsOn = 3, automationsOn = 2,
                    onPlugins = {}, onAutomation = {}, userName = "Михаил", footerSub = "Настройки · свой ключ DeepSeek", onSettings = {},
                )
            },
        ) { chatHome() }
    }

    @Test
    fun menu() = sweep(
        matrix(
            listOf(
                "chat-drawer" to @Composable { drawer() },
                "chat-drawer-empty" to @Composable { drawer(emptyList()) },
                "chat-drawer-search" to @Composable { drawer(query = "сборка") },
                "chat-sess-sheet" to @Composable {
                    com.dsh.core.designsystem.DshSheetScaffold(
                        sheet = {
                            SessionSheetBody(
                                drawerSessions()[2], onRename = {}, onPin = {}, onFork = {}, onArchive = {}, onShare = {},
                            )
                        },
                        onDismiss = {},
                    ) { chatHome() }
                },
            ),
        ),
    )

    @Test
    fun startup() = sweep(
        matrix(
            listOf(
                "start-loading" to @Composable { com.dsh.feature.runtime.HostStartScreen(status = "Запуск локального Host…") },
                "start-failed" to @Composable {
                    com.dsh.feature.runtime.HostStartScreen(
                        status = "", failed = true, detail = "Локальный Host не запустился за 90 с",
                        logTail = listOf(
                            "[host] loading plugins from /data/dsh/plugins",
                            "[host] node: v22.11.0",
                            "Error: listen EADDRINUSE: address already in use 127.0.0.1:7461",
                            "    at Server.setupListenHandle (node:net:1817:16)",
                        ),
                        onCopyReport = {}, onContinue = {},
                    )
                },
                "start-access" to @Composable { com.dsh.feature.runtime.StorageAccessScreen(onAllow = {}, onPrivate = {}) },
            ),
        ),
    )

    // ---------- Матрица приёмки Дизайн-системы 2.0 (Wave 7) ----------

    @Composable
    private fun moreHubDemo() = com.dsh.MoreHubContent(
        workspaceLabel = "DSH-Workspace",
        gitBranch = "main",
        hostStatusText = "Host подключён",
        enabledPluginsCount = 3,
        memoryFactCount = 4,
        bookmarkCount = 2,
        versionName = "1.1.0",
        onOpenDrawer = {},
        onOpenExtensions = {},
        onOpenCommands = {},
        onOpenMemory = {},
        onOpenBookmarks = {},
        onOpenSettings = {},
    )

    @Composable
    private fun continueWorkDemo() = com.dsh.feature.sessions.ContinueWorkScreen(
        featured = com.dsh.feature.sessions.ContinueWorkCardState(
            kind = com.dsh.feature.sessions.ContinueWorkCardKind.REVIEW_CHANGES,
            projectName = "DSH-Workspace",
            title = "Миграция на Дизайн-систему 2.0",
            subtitle = "3 изменённых файла · тесты зелёные",
            timeText = "5 мин назад",
            sessionId = "s1",
            changedFilesCount = 3,
        ),
        recentProjects = listOf(
            com.dsh.feature.sessions.WorkspaceFolder("p1", "DSH-Workspace", "/w/dsh", branch = "main", updatedAt = auNow),
            com.dsh.feature.sessions.WorkspaceFolder("p2", "docs-site", "/w/docs", branch = "feat/nav", updatedAt = auNow - 3_600_000L),
        ),
        displayProjectName = { it },
        projectTimeLabel = { "сегодня" },
        onFeaturedAction = {},
        onOpenProject = {},
        onNewChat = {},
        onOpenSearch = {},
        onOpenSettings = {},
    )

    @Composable
    private fun backgroundTasksDemo() = com.dsh.BackgroundTasksPane(
        items = listOf(
            com.dsh.BackgroundTaskItem(
                id = "t1",
                kind = com.dsh.BackgroundTaskKind.AGENT_RUN,
                title = "Сборка и проверка UI-матрицы",
                subtitle = "Шаг 12 из 18 · :app:testDebugUnitTest",
                active = true,
                progressFraction = 0.67f,
                elapsedText = "02:18",
                sessionId = "s1",
            ),
            com.dsh.BackgroundTaskItem(
                id = "t2",
                kind = com.dsh.BackgroundTaskKind.DEV_SERVER,
                title = "vite dev",
                subtitle = "http://localhost:5173",
                active = true,
                elapsedText = "14:05",
                devServerUrl = "http://localhost:5173",
            ),
            com.dsh.BackgroundTaskItem(
                id = "t3",
                kind = com.dsh.BackgroundTaskKind.AUTOMATION,
                title = "Ночной архив",
                subtitle = "Завершено без ошибок",
                active = false,
                elapsedText = "00:38",
                sessionId = "s2",
            ),
        ),
        pendingActions = listOf(
            com.dsh.PendingTaskAction("a1", "Одобрить запись файла", "app/build.gradle.kts", "s1"),
        ),
        onOpenSession = {},
        onOpenUrl = {},
        onOpenJobOutput = {},
        onKillJob = {},
        onOpenPendingAction = {},
        onOpenNotificationSettings = {},
    )

    private fun expensesDemo(): SettingsUi = st.copy(
        expenses = com.dsh.feature.settings.ui.ExpensesUi(
            today = com.dsh.feature.settings.ui.ExpensesPeriodUi(
                totalLabel = "≈ $0.42 USD",
                tokensLabel = "12.0K",
                requests = 3,
                providers = listOf(
                    com.dsh.feature.settings.ui.ExpensesProviderUi("DeepSeek", "≈ $0.30 USD", "9.0K tok", 0.71f),
                    com.dsh.feature.settings.ui.ExpensesProviderUi("Claude", "≈ $0.12 USD", "3.0K tok", 0.29f),
                ),
                sessions = listOf(
                    com.dsh.feature.settings.ui.ExpensesSessionUi("s1", "Миграция DS 2.0", "3 req · 12:15", "≈ $0.42 USD", "12.0K tok"),
                ),
            ),
        ),
    )

    @Test
    fun design2NewScreensAndFontScales() {
        val coreScreens: List<Pair<String, @Composable () -> Unit>> = listOf(
            "d2-more-hub" to @Composable { moreHubDemo() },
            "d2-continue-work" to @Composable { continueWorkDemo() },
            "d2-bg-tasks" to @Composable { backgroundTasksDemo() },
            "d2-queue-steer" to @Composable {
                com.dsh.feature.chat.QueueOrSteerSheet(
                    initialText = "Проверь контраст в тёмной теме",
                    onConfirm = { _, _ -> },
                    onDismiss = {},
                )
            },
            "d2-term-secret" to @Composable {
                com.dsh.TerminalSecretInputDock(
                    inputText = "secret-passphrase",
                    revealed = false,
                    canType = true,
                    busy = false,
                    canExitManual = true,
                    placeholderRes = com.dsh.R.string.tm_input_secret,
                    onSecretValueChange = {},
                    onToggleReveal = {},
                    onExitManual = {},
                    onSubmit = {},
                )
            },
            "d2-settings-look" to @Composable {
                SettingsHomeScreen(
                    st.copy(theme = if (com.dsh.core.designsystem.Dsh.colors.isDark) "dark" else "light"),
                    onClose = {},
                    initialPage = StPage.Look,
                )
            },
            "d2-settings-a11y" to @Composable { SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Accessibility) },
            "d2-settings-tools" to @Composable { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.Tools) },
            "d2-settings-expenses" to @Composable { SettingsHomeScreen(expensesDemo(), onClose = {}, initialPage = StPage.Expenses) },
        )

        val frames = buildList {
            // Полная проверка новых экранов DS 2.0 на 360dp в Светлой и Тёмной темах.
            for (dark in listOf(false, true)) {
                for ((name, content) in coreScreens) {
                    add(Frame(width = 360, dark = dark, name = name, fontScale = 1.0f, explicitHeight = 760, content = content))
                }
            }
            // Матрица узкого экрана 320dp и стандартного 400dp при масштабах шрифта 100%, 130% и 200%.
            val scaleScreens = listOf(
                "d2-more-hub" to @Composable { moreHubDemo() },
                "d2-continue-work" to @Composable { continueWorkDemo() },
                "d2-settings-a11y" to @Composable { SettingsHomeScreen(st, onClose = {}, initialPage = StPage.Accessibility) },
                "d2-settings-expenses" to @Composable { SettingsHomeScreen(expensesDemo(), onClose = {}, initialPage = StPage.Expenses) },
            )
            for (w in listOf(320, 400)) {
                for (scale in listOf(1.0f, 1.3f, 2.0f)) {
                    for (dark in listOf(false, true)) {
                        for ((name, content) in scaleScreens) {
                            add(Frame(width = w, dark = dark, name = name, fontScale = scale, explicitHeight = 820, content = content))
                        }
                    }
                }
            }
        }
        sweep(frames)
    }

    @Test
    @Config(sdk = [34], qualifiers = "ru-w1280dp-h900dp-mdpi")
    fun design2AdaptiveBreakpoints600_840_1200() {
        assertEquals(com.dsh.DshWindowClass.COMPACT, com.dsh.resolveWindowClass(320.dp, 640.dp))
        assertEquals(com.dsh.DshWindowClass.RAIL, com.dsh.resolveWindowClass(600.dp, 800.dp))
        assertEquals(com.dsh.DshWindowClass.IDE_TWO_PANE, com.dsh.resolveWindowClass(840.dp, 800.dp))
        assertEquals(com.dsh.DshWindowClass.IDE_THREE_PANE, com.dsh.resolveWindowClass(1200.dp, 800.dp))

        val navItems = listOf(
            DshNavItem("chat", "Чаты", DshGlyphs.Chats),
            DshNavItem("files", "Файлы", DshGlyphs.FileText, badgeCount = 2),
            DshNavItem("term", "Терминал", DshGlyphs.Term),
            DshNavItem("tasks", "Задачи", DshGlyphs.Bolt, badgeCount = 1),
            DshNavItem("more", "Ещё", DshGlyphs.More),
        )

        val frames = buildList {
            for (dark in listOf(false, true)) {
                add(
                    Frame(width = 600, dark = dark, name = "d2-bp-rail", explicitHeight = 800) {
                        Row(Modifier.fillMaxSize()) {
                            DshNavRail(items = navItems, selectedId = "chat", onSelect = {})
                            Box(Modifier.weight(1f).fillMaxHeight()) { continueWorkDemo() }
                        }
                    },
                )
                add(
                    Frame(width = 840, dark = dark, name = "d2-bp-2pane", explicitHeight = 800) {
                        Row(Modifier.fillMaxSize()) {
                            DshNavRail(items = navItems, selectedId = "tasks", onSelect = {})
                            Box(Modifier.weight(1f).fillMaxHeight()) { chatHome() }
                            Box(Modifier.width(340.dp).fillMaxHeight()) { backgroundTasksDemo() }
                        }
                    },
                )
                add(
                    Frame(width = 1200, dark = dark, name = "d2-bp-3pane", explicitHeight = 800) {
                        Row(Modifier.fillMaxSize()) {
                            DshNavRail(items = navItems, selectedId = "more", onSelect = {})
                            Box(Modifier.width(260.dp).fillMaxHeight()) { moreHubDemo() }
                            Box(Modifier.weight(1f).fillMaxHeight()) { chatHome() }
                            Box(Modifier.width(340.dp).fillMaxHeight()) { SettingsHomeScreen(st.copy(mcp = mcpDemo), onClose = {}, initialPage = StPage.Tools) }
                        }
                    },
                )
            }
        }
        sweep(frames)
    }
}
