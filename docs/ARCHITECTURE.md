# Архитектура DSH (Android)

Единый APK (`app.dsh.mobile`) для повседневного общения и программирования с прямым 0ms SSE-чатом
(без запуска Linux), локальным агентом DeepSeek Harness (`MikeSPL187/DSH-agent`, Debian 13 + Node 24 под `proot`)
и удалёнными хостами (HTTPS с обязательным TLS SHA-256 пиннингом / SSH с Ed25519-ключами в Keystore и пробросом портов).
Интерфейс — Jetpack Compose (Дизайн-система DSH 2.0: Светлая / Тёмная / Системная), данные — через мультиплексор `/api/remote.mux`
(HTTP/WS на `127.0.0.1` или удалённый Host), прямые провайдеры (`DirectChatClient`) и Room v6
(с FTS4 `unicode61`, закладками, папками и ветвлением `< 1 / N >`).

## Процессы и изоляция безопасности
- **Основной процесс** (`app.dsh.mobile`): Compose UI, `DshRepository`, Room v6, `ApiKeyVault` (Android Keystore + AES-GCM AAD), `IncognitoStore` (RAM-only с затиранием буферов и `FLAG_SECURE`), `BridgeServer`, `AgentNetworkProxy` и управление `proot`-контейнером.
- **Изолированный процесс `:browser`** (`BrowserActivity`): встроенный браузер, `Live Canvas` (HTML / SVG / Mermaid с зумом, `classDiagram` и `stateDiagram` / MathML TeX) и мобильный `DevTools Mini` со своим `WebView.setDataDirectorySuffix("browser")`, строгим CSP/CORP, origin-pinned `WebMessageChannel` (без `addJavascriptInterface`) и блокировкой внутренних портов (`localHostPort`, `bridgePort`, `proxyPort`).
- **Нативные APK-плагины**: подключаются строго через IPC `Bound Service` (`${bindPluginPermission}` + TOFU SHA-256 сертификата + декларативный `DshUiSpec` JSON), без `PathClassLoader` в адресном пространстве DSH.

## Слои и модули

Зависимости идут только сверху вниз. Модуль нижнего слоя не знает о модулях выше.

```
app                      сборка приложения: MainActivity, MainAppHost и связки (*Route, координаторы)
 ├─ feature:*            экраны: chat, sessions (меню), files, settings (Плагины, Автоматизация,
 │                        Настройки), runtime (первый запуск и экраны запуска), hosts (логика сопряжения)
 ├─ plugin:*             плагины: native-host (APK-компаньоны), surface (панели Host), runtime-web (веб-островки)
 ├─ runtime:*            host — Linux (rootfs), процесс Host, git/worktree, LSP, SSH/туннели, бэкап; bridge — мост к Host
 ├─ core:data            DshRepository и области (плагины, аккаунт, задачи…), Room v6 (FTS4, ветки, папки), настройки
 ├─ core:protocol        RemoteClient (`/api/remote.mux`) + DirectChatClient / WebSearch / DeepResearch / ImageGen / LanCleartextBridge
 ├─ core:bridge          bridge/v1: каталог плагинов, слоты
 ├─ core:designsystem    токены DSH 2.0 (`DshLight`/`DshDark`/HighContrast), шрифты Noto/Liberation, иконки Lucide, компоненты, листы, kit
 └─ core:model           модели данных, PublicNetGuard, SecretScrubber, BranchTreeResolver, ChameleonPolicy, Tr
tooling:*                проверка контракта с Host и генерация — не входят в APK
```

Правила:
- **Дизайн-система одна.** Цвета — только `Dsh.colors`, шрифты — `DshFonts`, иконки — `DshGlyphs`
  из прототипа. Каркас экранов (`SBar`, группы `Gl`/`Gr`, строки `StRow`, кнопки `KBtn`, тосты,
  листы `KSheet`) — `core.designsystem.kit`. Окна — `DshDialog`/`DshHeadlessModal`: это системный
  лист снизу. Кольцо загрузки — `DshSpinner`. Касаемые зоны — не меньше `40 dp`.
- **Экраны не ходят в сеть и на диск сами.** Экран получает данные параметрами и отдаёт действия
  колбэками. Логика — в координаторах/операциях приложения или в `DshRepository`; весь файловый и
  сетевой I/O вынесен с Main Thread (`StrictMode` в debug).
- **Строгий бюджет файлов (`< 700` строк на `.kt`-файл).** Крупные экраны и менеджеры разбиты на
  тематические файлы, исключая `VerifyError` ART и монолитные God-классы.
- **Секреты** — только в `ApiKeyVault` (Android Keystore + AES-GCM AAD), наружу — последние 4 символа
  (или только публичный ключ `ssh-ed25519`); в журналах и промптах `QuickLlm` — очистка через `SecretScrubber`.
- **Языки** — русский и английский (`nonTransitiveRClass=true`, синхронные `values` и `values-ru`).

## Приложение (`app`) и адаптивный интерфейс

`MainActivity` → `MainAppHost` — корневой Composable. Декомпозирован на модульные файлы (каждый `< 700` строк;
ранее монолитный `MainAppHost` упирался в лимиты ART, теперь разбит на `MainAppHost.kt`, `MainAppHostRoutes.kt`,
`MainAppHostEffects.kt`, `MainAppHostApprovals.kt`, `MainAppHostOverlays.kt` и координаторы режимов):

| Файл | Что делает |
|---|---|
| `SplitScreenIdeLayout.kt` | адаптивный двухпанельный Split-Screen IDE (`>= 600 dp` при `effectiveCodingMode`): перетаскиваемый разделитель (`0.30..0.70`), слева чат, справа Файлы / Multi-File Diff / Терминал / Live Canvas; палитра `Ctrl+K` и горячие клавиши (`Ctrl+Enter`, `Ctrl+K`, ``Ctrl+` ``, `Ctrl+F`) под защитой `BiometricLock` |
| `BrowserScreen.kt`, `BrowserDevTools.kt`, `CanvasStage*.kt` | встроенный браузер, `Live Canvas` (Mermaid zoom + `classDiagram`/`stateDiagram`, MathML TeX) и мобильный `DevTools Mini` (кольцевой буфер ошибок консоли/сети, origin-pinned `WebMessageChannel` без `addJavascriptInterface`, выбор DOM-элемента пальцем с отправкой селектора/`outerHTML`/ошибок в чат) |
| `DirectChatCoordinator.kt`, `DirectProfileResolver.kt`, `IncognitoStore.kt`, `ArenaCoordinator.kt` | 0ms Direct Chat SSE без запуска Linux (DeepSeek, Claude, OpenAI, Gemini, OpenRouter, локальные и LAN Ollama / LM Studio, Custom API), ветвление `< 1 / N >`, RAM-only Инкогнито с затиранием памяти, параллельное сравнение двух моделей Arena, Web Search `[1]` / Deep Research, Image Gen/Edit и локальный разбор таблиц/документов |
| `DirectEscalation.kt`, `StartupGate.kt` | мгновенный старт в режиме общения (0ms обход `StartupGate`) и бесшовная эскалация Direct/Incognito → Linux Agent с дожиданием `RuntimePhase.RUNNING` |
| `ChatRoute.kt`, `ChatRouteWave6.kt`, `ChatRouteMentions.kt`, `ChatDiagnosticsHelper.kt` | страница чата: связка режимов `DIRECT`/`INCOGNITO`/`AGENT`, все 7 `@`-контекстов (`@diff`, `@commit`, `@terminal`, `@problems`, `@web`, `@docs`, `@clipboard`), настраиваемая полоса быстрых промптов, плашка и автоподача ошибок LSP, эфемерный `/btw` |
| `VoiceInput.kt`, `DirectVoiceRecognizer.kt`, `voice/DuplexVoiceController.kt` | голосовой ввод (0ms системный `SpeechRecognizer` и Host STT) и полнодуплексный режим «Живой голос» (`VoiceVad` 20 мс + barge-in `< 20 мс` + `ON_STOP` защита) |
| `ProcessTextActivity.kt`, `widget/DshQuickWidgetProvider.kt`, `tile/DshQuickTileService.kt`, `DshNotifications.kt` | системное меню `ACTION_PROCESS_TEXT` («Спросить DSH»), виджет рабочего стола, плитка Quick Settings и богатые Live Progress уведомления (хронометр, шаги `todos`, активный инструмент, кнопки «Разрешить»/«Стоп» с проверкой блокировки экрана) |
| `DshSettingsRoute.kt`, `DshSettings*Actions.kt` | связки Настроек: провайдеры (включая офлайн-сохранение и opt-in LAN), MCP (`OAuth 2.1` PKCE `app.dsh.mobile://oauth/mcp` + `.mcp.json` SHA-256 trust), Lifecycle Hooks (`KIND_HOOKS` + `trustedSha256`), LSP (`@deepseek-ai/dsh-tool-lsp` + `proot`-установщик), Субагенты (выбор `model`), Удалённые хосты и SSH (`SshKeyManager` Ed25519 + `SshPortForwarder`) |
| `ai/QuickLlm.kt`, `ai/CommitMessageWriter.kt`, `ai/PullTextWriter.kt`, `terminal/*` | быстрые запросы на всех подключённых провайдерах с учётом активной модели пользователя, постоянный `TerminalHub` с защитой от утечки секретов |

## Протокол (`core:protocol`)

- **Host API (`DshClientProtocol`)**: собран из доменных интерфейсов (`SessionsApi`, `AccountApi`, `PluginsApi`, `SettingsApi`, `TeamApi`, `JobsApi`, `TerminalApi`, `ChangesApi`, `HostEventsApi`, `HostRpcApi`) поверх мультиплексора `/api/remote.mux` и `HostConnection` (строгая изоляция `Local ⇄ Remote`, TLS SHA-256 SPKI пиннинг в `HostTransportFactory`, потоковые лимиты против OOM).
- **Direct & Web клиенты**: `DirectChatClient` (OpenAI-совместимый, Anthropic, Gemini, OpenRouter, Ollama, LM Studio), `LanCleartextBridge` (локальный сокет-мост для opt-in RFC1918 LAN моделей без ослабления глобального `network_security_config.xml`), `SafePublicDns` (защита от DNS-rebinding и блокировка link-local / cloud metadata), `WebSearchClient`, `SafeWebFetcher`, `DeepResearchOrchestrator` и `ImageGenClient`.

## Данные (`core:data`)

`DshRepository` объединяет Room v6 (сессии, типизированные `MessageBlock`, полнотекстовый индекс `messages_fts` `unicode61`, закладки, папки чатов, дерево веток `< 1 / N >`) и доменные репозитории Host (`plugins`, `account`, `tasks`, `terminals`, `commands`, `approvals`, `hostSettings`, `speech`, `translation`, `context`). Политика «Хамелеон» (`ChameleonPolicy`) автоматически скрывает IDE-элементы в повседневных чатах и раскрывает полный инструментарий (Split-Screen IDE, Файлы, Diff Review, Терминал, LSP, Плагины) в кодовых проектах и сессиях Агента.

## Тестирование и верификация

- **Модульные JVM-тесты** охватывают `core:model`, `core:protocol` (`MockWebServer`), `core:data`, `core:designsystem`, `runtime:host`, `feature:chat`, `feature:sessions`, `feature:settings`, `feature:files`, `feature:hosts`, `plugin:native-host` и `app`.
- **Robolectric / Compose UI-тесты** в `app/src/test/.../ui/` проверяют галерею экранов, регрессии верстки, блокировку экрана, Split-Screen IDE и Wave 4–6 сценарии (исключены из `testReleaseUnitTest`, где `ui-test-manifest` отсутствует по дизайну).
- **Контрактные и статические проверки**: `scripts/check-module-boundaries.py` (19 модулей), `scripts/tests/*-test.py`, `scripts/tests/android-consent-policy.test.mjs`, `infra/rootfs/prepare-bridge.sh` и тесты `DSH-agent` (`node --experimental-transform-types --test`).
