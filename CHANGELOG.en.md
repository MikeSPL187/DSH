# Changelog

This file records changes to the DSH Mobile Android app. The bridge plugin and rootfs image have their own release lines; see [RELEASING.md](RELEASING.md) for the release order.

## Unreleased (Wave 6 + Waves 5.5 — 5.7)

### Wave 6 — Everyday Super-Chat, Adaptive Split-Screen IDE & Expanded Agentic Capabilities
- **0 ms Direct Chat SSE & Incognito**: instant chat without booting Linux (`DeepSeek`, `Anthropic`, `OpenAI`, `Gemini`, `OpenRouter`, local & opt-in LAN `Ollama` / `LM Studio :1234`, `Custom API`), offline catalog API key saving with warning banner, `< 1 / N >` conversation branching (edit & regenerate branches), parallel dual-model `Arena` compare (`HorizontalPager`), `Reply-to-Selection` quotes, RAM-only Incognito (byte-buffer zero-wipe on exit + `FLAG_SECURE`), and 1-tap escalation into the Linux Agent.
- **Cited Web Search `[1]`, Deep Research, Multimodality & Local Data Analytics**: Perplexity-style source carousel & footnotes, multi-step `DeepResearchOrchestrator`, image generation & editing (`OpenAI gpt-image-1`, `Gemini Imagen`, `OpenRouter`), finger photo markup (`ImageMarkupSheet`), and private local CSV/XLSX/PDF inspection (`OOXmlQuickReader`, `PdfQuickInspector`, `LocalDataInterpreter`).
- **Room v6 & Navigation**: offline `FTS4` search (`unicode61` + trigrams & cached background backfill), message bookmarks, chat folders, scroll-to-message with search query highlighting, conversation outline sheet, and adaptive Chameleon UX.
- **Adaptive Split-Screen IDE (`>= 600 dp`) & Hardware Keyboard Shortcuts**: draggable two-pane IDE (`0.30..0.70` persisted in `DshUserPrefs`) pairing Chat with Files, Multi-File Diff Review, Terminal, and Live Canvas/Browser, plus `Ctrl+K` quick-switch palette and `Ctrl+Enter`, `Ctrl+K`, ``Ctrl+` ``, `Ctrl+F` shortcuts gated behind `BiometricLock`.
- **Mobile `DevTools Mini` & Enhanced `Live Canvas`**: bounded 100-entry console/network error ring buffer, origin-pinned `WebMessageChannel` capture for `window.onerror`, `unhandledrejection`, and `fetch`/`XHR >= 400` (zero `addJavascriptInterface`), touch DOM element picker sending CSS selector, bounded `outerHTML`, dimensions, and errors to chat in one tap; Mermaid SVG zoom/pinch/pan (`+`/`-`/`100%`), offline `classDiagram` & `stateDiagram` renderers, and extended MathML/Unicode TeX (`\begin{pmatrix}`, `\sum`, `\int`, `\lim`).
- **Rich Context, Duplex Voice, Runtime Hooks/LSP/MCP OAuth & SSH**: all 7 `@`-context providers (`@diff`, `@commit`, `@terminal`, `@problems`, `@web`, `@docs`, `@clipboard`), configurable quick prompt chips bar, full-duplex Live Voice (`DuplexVoiceController` + PCM16 even-byte alignment), dynamic `standard`/`cordis`/`ptc`/`minimal` + custom presets, `model` picker for custom subagents, direct `MultiFileDiffReviewScreen` action from changed-file cards, Lifecycle Hooks runtime mounting (`KIND_HOOKS` + `trustedSha256`), `@deepseek-ai/dsh-tool-lsp` + LSP error pill/auto-feed + safe `proot` server installer, end-to-end MCP `OAuth 2.1` PKCE (`app.dsh.mobile://oauth/mcp`), `QuickLlm` across all providers using the user's active model, `Ed25519` SSH keys encrypted in `ApiKeyVault` (`SshKeyManager`), and `ssh -N -L` local port forwarding (`SshPortForwarder`) with 1-tap open in Browser.
- **Android Native Superpowers**: system-wide `ACTION_PROCESS_TEXT` popup ("Ask DSH"), Home Screen Widget, Quick Settings Tile, and rich Live Progress Notifications (chronometer, `todos` progress, active tool name, and lock-safe Approve/Stop actions).

### Waves 5.5 — 5.7 — Security Hardening, Multi-Host Isolation, OOM Bounds & Decomposition
- Isolated Browser & `Live Canvas` in `:browser` process with dedicated WebView storage, strict CSP/CORP, and Bound Service IPC for native APK plugins (removing `PathClassLoader`).
- Hardened `android-consent-policy.mjs`, `ApprovalRisk`, `GitConfigGuard`, `WorkspacePathGuard`, `SafeFiles`/`SafeZip`, `AgentNetworkProxy`, `ApiKeyVault`/`SecretCipher` (AES-GCM AAD), `BiometricGate`, `third_party/bridge-plugin`, and `DSH-agent`.
- Full `Local ⇄ Remote Host` isolation in `RemoteStreamMux`/`HostConnection`/`SessionsClient`, atomic JSON stores, streaming OOM caps across all network/file clients, zero Main-Thread I/O (`StrictMode` in debug), decomposition of all God-files `< 700` lines, R8 rule cleanup, `Predictive Back`, root MIT `LICENSE`, and release CI (`:app:lintRelease`, monotonic `versionCode`, SHA-256, CycloneDX SBOM).

## 2.0.0 — Waves 0 — 5
- Branch consolidation and extraction of agent fork to `MikeSPL187/DSH-agent`.
- Unified `/api/remote.mux` protocol, 120 Hz streaming UI, Multi-Host TLS SHA-256 pinning & SSH workspaces, `ripgrep`/`ctags`/LSP code intelligence, `Live Canvas`, Subagents/Hooks/Skills/MCP, Multi-File Diff & Git Worktrees, `/btw` side-threads, and VAD duplex voice engine.

## 1.1.4 — historical QA rounds

- QA round 4: protect Replace key from IME overlap and stale validation, inherit the automation model, keep Host tasks through UI recreation, distinguish Host authorization from offline errors, preserve Debian accounts and cancel Android subprocess descendants by identity. New rootfs candidates include curl.
- Restore dpkg status backups with PRoot hardlink emulation, while the Host Node preload publishes via COPYFILE_EXCL before emulation can relocate temporary sources. Cover sync/callback/promise file writes, ESM aliases and refusing existing targets.
- Fix Android dpkg-deb ENOSYS: translate libc creat/creat64 to equivalent openat calls; include the narrow compatibility library and source/checksum in the Linux image. Verify permissions, umask, truncation and errno under a simulated Android seccomp filter.
- Pin the immutable Linux 2.0.3 candidate with curl, repaired Debian package operations, complete-word session titles and the source-built agent. The prepared rootfs assets remain in a private release draft; online installation requires their publication.
- Start the canonical Host CLI so profile reloads and provider settings use the same bootstrap state. Bypass the system proxy for literal loopback endpoints while retaining it for external requests.
- Map selected Android project directories to the Host workspace for automations. Preserve current font scale, orientation and night mode when an app language is selected on Android 8–12.
- Reconnect a recreated screen to a session whose creation finishes after the old screen is destroyed, without replacing a new chat or another selected session. Schedule IME-related scrolling for the next layout instead of forcing a nested measurement.
- Keep cached chats and Settings visible while account and plugin data load; Host readiness no longer replaces an already visible screen with another loading gate.
- Roll back API-key metadata and ciphertext when persistence fails. Estimate spending from recorded usage and verified CNY tariffs; unknown prices remain unavailable instead of appearing as zero.
- Track implementation and actual Android verification separately in the [rounds 1–4 matrix](docs/qa/rounds-1-4.md). Live-provider checks and the SwiftShader performance finding remain unconfirmed.

- QA round 3: commit IME input before Continue, retain Settings when returning from Plugins, preserve backup preparation across Activity recreation and grant the recipient access to the ZIP.
- Show scheduled automation waiting/failure reasons, match real Wi-Fi transport, cancel stopped jobs, prevent duplicate occurrences and retain pending jobs across application starts.
- Resolve automation models consistently by provider/model IDs; reject ambiguous names and remove silent first-model fallback. See [round 3 verification](docs/qa/QA_ROUND3_1.1.4.ru.md).

- Protect revealed API keys and MCP tokens from accessibility text; remove persisted MCP token suffixes.
- Preserve outgoing chat requests and partial replies across process death, with explicit interruption and retry; keep rapid sends in one conversation.
- Apply themes offline, restore settings navigation, follow the theme in system bars, and open the terminal instead of redirecting to chat.
- Settle automation runs from durable outcomes, fail clearly without a read-only sandbox, and require consent for potentially destructive workspace commands.
- Reconcile MCP configuration after restart; record provider token usage instead of treating account balance as spending.
- Improve accessibility labels, Markdown newlines, keyboard/landscape insets, automation validation and model persistence.
- See [QA round 2 implementation and remaining device checks](docs/qa/QA_ROUND2_1.1.4.ru.md).

## 1.0.6 — 2026-10-23

### Fixed

- **Resolve the rootfs manifest through the GitHub release API first**: the `releases/latest/download` 302 is CDN-cached, so a client could still see the previous manifest right after a new image was promoted. The App now resolves the `rootfs-manifest.json` asset URL via the API and only falls back to the fixed redirect when the API is unavailable.
- Emulator verification: the cached manifest now points at `1.0.12-dsh0.2.1-rc.3-bridge2.0.7` (`androidPatched: true`) instead of staying on 1.0.11.

## 1.0.5 — 2026-10-23

### Runtime

- **The rootfs can follow upstream again**: Android patches are no longer whole-file copies applied by the App at boot. They are now unified diffs applied during the rootfs image build against the DSH version that build resolved. If a patch no longer applies, the image build fails instead of publishing a mixed "rc.3 image + rc.2 files" tree.
- The rootfs manifest gained an `androidPatched` flag. For an image with baked-in patches, the App no longer requires the DSH segment to match its bundled patch target and does not overwrite image files with the App's version-pinned copies; only the `/root/.dsh` Node preloads are kept.
- Legacy images (without `androidPatched`) keep the old runtime whole-file patching and DSH version guard, so the transition does not break existing installs.
- Rootfs update decisions for patched images only compare the rootfs segment: an engine bump no longer forces an App update. Unpatched images keep the mandatory engine-mismatch update.

### Verified

- All 12 Android patches were converted to unified diffs and verified against DSH 0.2.1-rc.3 packages; `apply-patches.sh` ran end-to-end against rc.3 in WSL.
- All `runtime:host` unit tests pass, including the patched-image update decisions.

## 1.0.4 — 2026-10-23

### Fixed

- **The bash tool runs inside the Host again**: removed the `android_exec_shell` device-bridge branch; DSH's own `ctx.shell` now executes inside the Host proot. This restores `run_in_background`, sandbox policy, `shellEnv`, cancellation and jobs semantics instead of starting a second App-side proot per command.
- **proot flags aligned with DSHA**: Host startup now passes `-L`, `--kill-on-exit`, `-0`, and binds `/system`, `/apex`, `/proc/self/fd`, `/dev/urandom → /dev/random`; missing bind sources are skipped.
- **Reject rootfs images built for another DSH engine**: the manifest source ignores remote/cached manifests whose DSH segment differs from the APK's bundled manifest; Host startup refuses an installed incompatible rootfs; `decideRootfsUpdateKind` treats an engine mismatch as mandatory even when the installed rootfs segment is newer.
- `rootfs-v1.0.12` (DSH 0.2.1-rc.3) is marked as a prerelease, so `releases/latest` points back to the compatible `rootfs-v1.0.11` (DSH 0.2.1-rc.2).

### Verified

- Emulator: bash runs inside the Host (Debian 12 / Android 16 kernel / uid=0); background jobs and the fs-search device bridge work; the rc.3 runtime update is blocked by the guard.
- Added rootfs version-compatibility tests and proot command tests; fixed the stale `--link2symlink` assertion in the old test.

## 1.0.3 — 2026-10-23

### Security

- **Local authentication for the device bridge**: BridgeServer rotates a 256-bit token on every Host start and writes it to the guest's `/root/.dsh/.bridge_token`; every JSON-RPC request must carry `auth`, otherwise it gets `-32001` and the connection is closed (fail closed).
- Fixed BridgeServer binding every interface by default; it now binds `127.0.0.1` explicitly.
- bash / fs-search device-bridge requests carry the token (patch revision 38).

### Release

- APK tags now verify the bridge / rootfs releases. A missing bridge release can be dispatched automatically with `BRIDGE_RELEASE_TOKEN`, otherwise the build fails.
- Bundled rootfs manifest refreshed to `rootfs-v1.0.11` / bridge 2.0.7.
- Added [RELEASING.md](RELEASING.md) documenting the bridge → rootfs → APK release chain.

### Docs

- Added a DSHA comparison report (device control, workspace, bash, proot).

## 1.0.2 — 2026-10-23

### Fixed

- Repair a malformed profile `cordis.patch.yml` before Host startup, so the Host no longer fails on a Loader configuration error.

### Docs / site

- README product-page banner and links; product page header layout, language switch and CTA copy fixes.

## 1.0.1 — 2026-10-23

### Fixed

- Plugin-store detail page: duplicated back link, action-button placement, and English title wrapping.

### Build / release

- Release APKs are signed with the local keystore; CI builds and publishes a signed APK when signing secrets are present.

### Docs / site

- Added the product page and English page, deployed to GitHub Pages; README link and banner updates.

## 1.0.0 — 2026-10-23

### First stable release

- **Full DSH running locally**: shipped Debian + proot + Node inside the APK, booting a real DSH Host; sessions, agents, tools, approvals, schedules and Agent Team all run through the real Host.
- **Native Compose UI**: chat, sessions, files, approvals, settings, right sidebar and plugin store are rendered natively.
- **Plugin system**: Host plugins and the `bridge/v1` protocol are preserved; official client slots map to native UI, complex pages use the web island; the Native UI SDK and companion native plugin APKs are supported.
- **Local workspace**: defaults to the shared `Documents/DSH-Workspace`, visible to system file managers; includes rootfs install and update flows.
- **Multi-host and remote**: entries, settings and credential isolation for local and remote hosts (remote connectivity is still being completed).
