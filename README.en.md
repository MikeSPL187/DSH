# DSH — Everyday Super-Chat & DeepSeek Harness Agentic IDE on Android

[Русский](README.md) · **English**

DSH is a single-APK Android application (`app.dsh.mobile`) built for **both instant everyday conversation and full-scale software engineering on your phone or tablet**. Chat in 0 ms via direct SSE without booting Linux, or switch seamlessly into a local Debian 13 + Node 24 `proot` runtime running the full DeepSeek Harness agent (`MikeSPL187/DSH-agent`) and remote HTTPS/SSH workspaces.

> Status: DSH 2.0 shipped in a single APK (`app.dsh.mobile`), DSH 2.0 Design System (Light / Dark / System, Noto Sans / Liberation Serif / Noto Sans Mono, Lucide icons), `:browser` process isolation for WebView / Live Canvas / DevTools Mini, and strict IPC Bound Service isolation for native APK plugins.

## What makes DSH different

- **Instant Chat + Full Agentic IDE ("Chameleon" UX).**
  - **0 ms Direct Chat & RAM-only Incognito**: talk immediately with DeepSeek, Anthropic Claude, OpenAI, Google Gemini, OpenRouter, local/LAN Ollama & LM Studio, or Custom APIs — with in-chat branching (`< 1 / N >`), dual-model Arena comparison, cited Web Search `[1]` & Deep Research, image generation/markup, and local CSV/Excel/PDF data analysis. Incognito keeps zero data on disk, wipes RAM buffers on exit, and enforces `FLAG_SECURE`.
  - **1-Tap Escalation to Linux Agent**: promote any conversation into a full DeepSeek Harness coding session with adaptive **Split-Screen IDE (`>= 600 dp`)**, hardware keyboard shortcuts (`Ctrl+Enter`, `Ctrl+K`, ``Ctrl+` ``, `Ctrl+F`), Multi-File Diff Review, Git Worktrees, `/btw` side-threads, and full-duplex **Live Voice** (`< 20 ms` VAD barge-in).
  - **Mobile `DevTools Mini` & `Live Canvas`**: inspect console/network errors and tap any DOM element on the page to send its CSS selector, bounded `outerHTML`, dimensions, and recent errors to chat in one tap — plus interactive HTML, sanitized SVG, zoomable Mermaid (`flowchart`, `sequenceDiagram`, `classDiagram`, `stateDiagram`), and MathML LaTeX previews.
- **Secure by default (single APK).**
  - Honest consent boundary (`dsh-sandbox-local` + quote-aware `android-consent-policy.mjs` + granular `allow-once` / `allow-session` / `allow-project-prefix` grants) — never `danger-full-access` by default.
  - External native APK plugins connect **strictly via IPC Bound Service** (`${bindPluginPermission}` + TOFU SHA-256 signing certificate pin + declarative `DshUiSpec` JSON), with zero in-process `PathClassLoader` DEX loading.
  - Built-in Browser, `Live Canvas`, and `DevTools Mini` run in an isolated `android:process=":browser"` with dedicated `WebView.setDataDirectorySuffix("browser")`, strict CSP/CORP, origin-pinned `WebMessageChannel` (no `addJavascriptInterface`), and blocked internal Host/Bridge/Proxy ports.
  - Secrets (API keys, MCP OAuth 2.1 PKCE tokens, remote host tokens, Ed25519 SSH private keys) are encrypted in Android Keystore (`ApiKeyVault` with AES-GCM AAD); only last 4 characters or public keys are shown in UI.
  - Remote Hosts require HTTPS with SHA-256 certificate fingerprint pinning or SSH (`Ed25519` keys + local `127.0.0.1` port forwarding). SSRF & DNS-rebinding guards (`PublicNetGuard`, `SafePublicDns`) protect all HTTP/LAN endpoints, blocking cloud metadata and link-local ranges even when LAN models are opted in.
  - Workspace `.mcp.json` and `.dsh/hooks.json` require explicit SHA-256 user trust before mounting.
  - Gradle dependency SHA-256 verification, R8 release shrinking, CycloneDX SBOM, and monotonic release checks.
- **Reliable & battery-friendly.**
  - Unified `/api/remote.mux` WebSocket multiplexer, Room v6 (offline FTS4 search, bookmarks, folders, branching), atomic stores, and streaming OOM caps across all network/file readers.
  - Atomic Debian/Node rootfs transactions with rollback on crash or power loss; idle Host auto-sleep with zero idle/network background polling (while a task is actively running, `HostService` uses only local 30-second in-process timers for task completion and `WakeLock`); runs on Android 8.0+ (API 26–35).
- **Languages:** Russian and English.

## Capabilities

| Area | Highlights |
|---|---|
| Everyday Super-Chat | 0 ms Direct SSE, RAM-only Incognito, `< 1 / N >` branching, Arena compare, cited Web Search `[1]` & Deep Research, Reply-to-Selection, Image Gen/Edit & Camera markup, local CSV/XLSX/PDF interpreter |
| Agentic IDE | Adaptive Split-Screen IDE (`>= 600 dp` + hardware hotkeys), all 7 `@`-mentions (`@diff`, `@commit`, `@terminal`, `@problems`, `@web`, `@docs`, `@clipboard`), configurable quick prompt chips, `/btw` side questions |
| Code Intelligence & Git | `ripgrep`, `universal-ctags`, LSP (`@deepseek-ai/dsh-tool-lsp` + one-tap `proot` installer + error auto-feed), Multi-File Diff Review with hunk staging/revert & inline comments, Git Worktrees |
| Customizations & MCP | Dynamic presets (`standard`, `cordis`, `ptc`, `minimal` + custom), Subagents (with `model` selector), Lifecycle Hooks (`trustedSha256`), Skills, MCP servers with Live Inspector & `OAuth 2.1` PKCE |
| Multi-Host & Local AI | Local Debian 13 `proot` Host, HTTPS Remote Host (TLS SHA-256 pinning), SSH Workspaces (`Ed25519` Keystore keys + `-L` port forwarding -> 1-tap Browser), local & opt-in LAN Ollama / LM Studio |
| Android Superpowers | System-wide `ACTION_PROCESS_TEXT` ("Ask DSH"), Home Screen Widget, Quick Settings Tile, rich Live Progress Notification (chronometer, `todos`, active tool, inline Approve/Stop), Duplex Live Voice |

## Building

Requires JDK 21 and Android SDK 35.

```bash
./gradlew test                  # unit & Robolectric tests
./gradlew :app:assembleDebug    # debug APK
./gradlew :app:assembleRelease  # R8 release APK (uses keystore.properties when present)
```

## Structure

```
app/       application shell, adaptive Split-Screen IDE, Direct/Arena/Voice/DevTools coordinators
core/      models, PublicNetGuard/SSRF guards, mux & direct protocols, Room v6 + FTS4, design system
feature/   chat, sessions/drawer, files/editor/diff-review, settings, onboarding/runtime, remote hosts
plugin/    Bound Service IPC native plugin host, surface sheets, isolated web islands
runtime/   local proot Host lifecycle, Git/Worktree, LSP & installer, Hooks, SSH keys & port forwarder
docs/      architecture, security audit reports, and design prototype
```

## Origin & License

DSH builds on ideas from [deepseek-harness-mobile](https://github.com/EricFL1998/deepseek-harness-mobile)
and pairs with the [MikeSPL187/DSH-agent](https://github.com/MikeSPL187/DSH-agent) engine fork.
First-party code is licensed under MIT (see [LICENSE](LICENSE)); third-party components in `third_party/`
and `proot` (GPL-2.0) retain their original licenses.
