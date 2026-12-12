# Журнал изменений DSH (Android)

В этом файле фиксируются изменения мобильного приложения DSH (`app.dsh.mobile`).
Версии `bridge-plugin` и образа `rootfs` ведутся отдельными тегами — см. [RELEASING.md](RELEASING.md).

## Unreleased (Wave 6 + Waves 5.5 — 5.7)

### Wave 6 — Повседневный Супер-Чат, Split-Screen IDE и расширенные возможности Agentic IDE
- **0ms Direct Chat SSE и Инкогнито**: мгновенное общение без запуска Linux (`DeepSeek`, `Anthropic`, `OpenAI`, `Gemini`, `OpenRouter`, локальные и opt-in LAN `Ollama` / `LM Studio :1234`, `Custom API`), офлайн-сохранение ключей каталога с предупреждением, дерево ветвления `< 1 / N >` (редактирование и перегенерация веток), параллельное сравнение моделей `Arena` (`HorizontalPager`), цитаты `Reply-to-Selection`, изолированный RAM-only режим Инкогнито (затирание байтов при выходе + `FLAG_SECURE`) и 1-тап эскалация в Linux-агент.
- **Поиск с цитированием `[1]`, Deep Research, мультимодальность и аналитика данных**: веб-поиск с карточками источников, многошаговый `DeepResearchOrchestrator`, генерация и редактирование изображений (`OpenAI gpt-image-1`, `Gemini Imagen`, `OpenRouter`), разметка фото пальцем (`ImageMarkupSheet`), быстрый локальный разбор CSV/XLSX/PDF (`OOXmlQuickReader`, `PdfQuickInspector`, `LocalDataInterpreter`).
- **Room v6 и умная навигация**: полнотекстовый офлайн-поиск `FTS4` (`unicode61` + триграммы и фоновый backfill), закладки и папки чатов, скролл к найденному сообщению с подсветкой, оглавление сессии и адаптивная политика «Хамелеон».
- **Адаптивный Split-Screen IDE (`>= 600 dp`) и аппаратные горячие клавиши**: двухпанельный режим с перетаскиваемым разделителем (`0.30..0.70` в `DshUserPrefs`), переключением вкладок (Файлы, Multi-File Diff, Терминал, Live Canvas/Браузер), палитрой `Ctrl+K` и шорткатами `Ctrl+Enter`, `Ctrl+K`, ``Ctrl+` ``, `Ctrl+F` под защитой `BiometricLock`.
- **Мобильный `DevTools Mini` и улучшенный `Live Canvas`**: кольцевой буфер ошибок консоли/сети (до 100 записей), безопасный перехват `window.onerror`, `unhandledrejection` и `fetch`/`XHR >= 400` через origin-pinned `WebMessageChannel` (без `addJavascriptInterface`), выбор DOM-элемента пальцем с 1-тап отправкой контекста в чат; зум и панорамирование Mermaid SVG (`+`/`-`/`100%` + pinch/pan), `classDiagram`/`stateDiagram` и расширенный TeX (`\begin{pmatrix}`, `\sum`, `\int`, `\lim`).
- **Контекст, голос, кастомизации и SSH/OAuth/LSP**: все 7 `@`-источников (`@diff`, `@commit`, `@terminal`, `@problems`, `@web`, `@docs`, `@clipboard`), настраиваемая полоса быстрых чипов-промптов, дуплексный режим «Живой голос» (`DuplexVoiceController` + выравнивание PCM16), все пресеты агента (`standard`, `cordis`, `ptc`, `minimal` + пользовательские), выбор `model` у субагентов, прямой переход в `MultiFileDiffReviewScreen` из карточек изменённых файлов, монтирование Lifecycle Hooks (`KIND_HOOKS` + `trustedSha256`), `@deepseek-ai/dsh-tool-lsp` + плашка/автоподача ошибок LSP + `proot`-установщик серверов, сквозной MCP `OAuth 2.1` PKCE (`app.dsh.mobile://oauth/mcp`), `QuickLlm` на всех провайдерах с активной моделью пользователя, `Ed25519` SSH-ключи в `ApiKeyVault` (`SshKeyManager`) и проброс портов `ssh -N -L` (`SshPortForwarder`) с 1-тап открытием в браузере.
- **Нативные суперспособности Android**: системное меню `ACTION_PROCESS_TEXT` («Спросить DSH»), виджет рабочего стола, плитка Quick Settings и богатые Live Progress уведомления (хронометр, шаги `todos`, активный инструмент, кнопки «Разрешить»/«Стоп»).

### Безопасность и изоляция (Wave 5.5)
- Полная изоляция встроенного браузера и `Live Canvas` в процессе `:browser` (`WebView.setDataDirectorySuffix("browser")`, строгий CSP/CORP, изолированный SVG-рендер, `WebMessageChannel` вместо `addJavascriptInterface`).
- Нативные APK-плагины переведены на строгий IPC `Bound Service` (`${bindPluginPermission}` + TOFU SHA-256 + `DshUiSpec` JSON, без `PathClassLoader`).
- Усилены `android-consent-policy.mjs`, `ToolPolicyEffect`, `ApprovalRisk`, `GitConfigGuard`, `WorkspacePathGuard`, `SafeFiles`/`SafeZip`, `AgentNetworkProxy`, `ApiKeyVault`/`SecretCipher` (AES-GCM AAD), `BiometricGate` (блокировка Compose Dialogs и `VISIBILITY_PRIVATE`), `third_party/bridge-plugin` и `DSH-agent`.

### Multi-Host, надёжность и OOM-защита (Wave 5.6)
- Полная изоляция `Local ⇄ Remote Host` в `RemoteStreamMux`, `HostConnection`, `SessionsClient`, `HostEventsClient`, `DshRepository`, `HostDataSync` и `DshSettingsRoute`.
- Атомарные и устойчивые к повреждениям хранилища (`HooksStore`, `AutomationStore`, `SubagentsStore`, `SkillsStore`, `ChatRunJournal`, `ModelCatalogCacheState`, `McpServers`, `ProjectCheckpoints`, `UsageLedger`).
- Потоковые лимиты против OOM во всех сетевых/файловых клиентах (`BridgeClient`, `HostConnection`, `ChangesClient`, `MessageBlocksCodec`, `StreamingTextBuffer`, `MessageImages`, `TermEngine`, `HostProcessRunner`, `RootfsInstaller`, `AttachmentImporter`).
- Улучшения `DefaultHostRuntimeManager` (параллельный DNS, остановка `networkProxy` и `HostService` при сбое старта), `LspServers`/`StdioLspClient`/`WorkspaceCodeIntel`, `WorkspaceSearch`/`CtagsRunner` и `WorkspaceGit`.

### UI/UX, нулевой Main-Thread I/O, декомпозиция и CI (Wave 5.7)
- Вынесены все оставшиеся файловые/системные операции с Main Thread, включён `StrictMode` в debug, сужена область `installTransportEofGuard`.
- Исправлены дефекты редактора/диффа/поиска (`commitStaged`, Unicode `ripgrep` jump, `LazyColumn` в `MultiFileDiffReviewScreen`, `PdfDoc` lock), терминала, дуплексного голоса (`DuplexVoiceController`), TeX-парсера и нативных плагинов.
- Декомпозированы 9 крупнейших файлов (`< 700` строк каждый), очищен `proguard-rules.pro` от устаревших широких `-keep`, включён `Predictive Back`, добавлен корневой `LICENSE`, в релизный CI добавлены `:app:lintRelease`, проверка монотонности `versionCode`, SHA-256 и CycloneDX SBOM.

## 2.0.0 — Waves 0 — 5
- Консолидация веток и вынос агента в `MikeSPL187/DSH-agent`.
- Мультиплексор `/api/remote.mux`, Room v5 (FTS5, закладки, папки, ветвление), 120 Гц UI, Multi-Host/SSH и локальные модели (`Ollama`), `ripgrep`/`ctags`/`LSP`, Tier-1 Agentic IDE (`Live Canvas`, `DevTools Mini`, Split-Screen IDE, `@`-контексты, Subagents/Hooks/Skills/MCP, Multi-File Diff & Worktrees, `/btw`).

---

## Исторические релизы (1.0.0 — 1.0.6)

## 1.0.6 — 2026-10-23

### 修复

- **rootfs 清单改为先查 GitHub API 的最新 release**：`releases/latest/download` 的 302 会被 CDN 缓存，刚把新镜像设为 latest 后客户端可能仍拿到旧清单；现在优先从 API 找到 `rootfs-manifest.json` 的直链，API 不可用时才退回固定重定向。
- 模拟器验证：缓存清单已切到 `1.0.12-dsh0.2.1-rc.3-bridge2.0.7`（`androidPatched: true`），不再卡在 1.0.11。

## 1.0.5 — 2026-10-23

### 运行时

- **rootfs 回到“永远跟随上游”**：Android 补丁不再以整文件覆盖的方式在 App 启动时套到 DSH 上，而是改成**统一 diff（unified patch）**，在 rootfs 镜像构建阶段应用到构建时解析到的最新 DSH 版本。补丁打不上时镜像构建直接失败，不会发布“rc.3 镜像 + rc.2 文件”的混合树。
- rootfs 清单新增 `androidPatched` 标记。已烧入补丁的镜像，App 不再要求 DSH 段与内置补丁目标一致，也不会再用 APK 里的整文件补丁覆盖镜像；启动只保留 `/root/.dsh` 下的 Node preload。
- 旧镜像（没有 `androidPatched`）仍走原来的运行时整文件补丁与 DSH 版本守卫，保证升级过渡期不中断。
- rootfs 更新判断对补丁镜像只看 rootfs 段：引擎升级不再强制换 APK；未补丁镜像仍按引擎段强制更新。

### 验证

- 12 个 Android 补丁已转成 unified diff，并在 DSH 0.2.1-rc.3 的包上逐个验证可应用；`apply-patches.sh` 在 WSL 里对 rc.3 完整跑通。
- `runtime:host` 单测全部通过（含补丁镜像的更新判断）。

## 1.0.4 — 2026-10-23

### 修复

- **bash 工具回到 Host 容器**：移除 `android_exec_shell` 设备桥分支，改由 DSH 自己的 `ctx.shell` 在 proot 内执行。恢复 `run_in_background`、sandbox policy、`shellEnv`、取消与 jobs 语义，不再让 App 侧再起一个 proot。
- **proot 参数对齐**：Host 启动补上 `-L`、`--kill-on-exit`、`-0`，并绑定 `/system`、`/apex`、`/proc/self/fd`、`/dev/urandom → /dev/random`；缺失的 bind 源自动跳过。
- **阻止不兼容的 DSH 引擎镜像**：rootfs 清单源忽略 DSH 段与 APK 内置清单不一致的远端/缓存清单；Host 启动拒绝已安装的不兼容 rootfs；`decideRootfsUpdateKind` 在引擎段不一致时强制更新（即使已装 rootfs 段更大）。
- `rootfs-v1.0.12`（DSH 0.2.1-rc.3）标记为 prerelease，`releases/latest` 回到兼容的 `rootfs-v1.0.11`（DSH 0.2.1-rc.2）。

### 验证

- 模拟器：bash 在 Host 内执行（Debian 12 / Android 16 内核 / uid=0），后台任务与 fs-search 设备桥正常；rc.3 的运行时更新被守卫拦截。
- 新增 rootfs 版本兼容测试与 proot 构建测试；修复测试里过时的 `--link2symlink` 断言。

## 1.0.3 — 2026-10-23

### 安全

- **设备桥本地鉴权**：BridgeServer 每次 Host 启动轮换 256 位 token，写入 guest 的 `/root/.dsh/.bridge_token`；每个 JSON-RPC 请求必须携带 `auth`，缺失或错误返回 `-32001` 并断开连接（fail closed）。
- 修复 BridgeServer 默认绑定所有网卡的问题，显式绑定 `127.0.0.1`。
- bash / fs-search 的设备桥请求携带 token（patch revision 38）。

### 发版

- APK tag 增加 bridge / rootfs release 守卫：bridge 版本未发布时可通过 `BRIDGE_RELEASE_TOKEN` 自动补发，否则失败。
- 内置 rootfs 清单更新到 `rootfs-v1.0.11` / bridge 2.0.7。
- 新增 [RELEASING.md](RELEASING.md)，记录 bridge → rootfs → APK 的发版链。

### 文档

- 新增 DSHA 对比报告（设备操控、工作区、bash、proot）。

## 1.0.2 — 2026-10-23

### 修复

- 启动前修复损坏的 profile `cordis.patch.yml`，避免 Host 因 Loader 配置错误起不来。

### 文档 / 站点

- README 产品页横幅与链接更新；产品页头部布局、语言切换和 CTA 文案修复。

## 1.0.1 — 2026-10-23

### 修复

- 插件商店详情页重复返回入口、操作按钮位置、英文标题换行问题。

### 构建 / 发布

- release APK 使用本地 keystore 签名；CI 在配置签名 secrets 时构建并发布签名 APK。

### 文档 / 站点

- 新增产品介绍页与英文页面，部署到 GitHub Pages；README 链接与横幅更新。

## 1.0.0 — 2026-10-23

### 首个正式版

- **完整 DSH 本地运行**：Android 内置 Debian + proot + Node，启动真实 DSH Host；会话、Agent、工具、审批、定时任务、Agent Team 都由真实 Host 处理。
- **原生 Compose 界面**：聊天、会话、文件、审批、设置、右侧栏、插件商店原生渲染。
- **插件体系**：Host 插件与 `bridge/v1` 协议保留；官方 client slot 映射到原生界面，复杂页面进 Web 岛；提供 Native UI SDK 与伴生原生插件 APK。
- **本地工作区**：默认共享存储 `Documents/DSH-Workspace`，文件管理器可见；rootfs 首次安装与更新。
- **多主机与远程**：本地 Host 与远程 Host 的入口、设置与凭据隔离（远程连接能力仍在持续完善）。
