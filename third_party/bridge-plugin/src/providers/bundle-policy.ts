/**
 * Official plugin-page policy, owned by the bridge instead of the phone client.
 *
 * The official web client decides on its own which optional bundles sit in the
 * main Experimental group, their order, which ones are folded into "More", which
 * bundles are profile roots rather than plugins, and which single bundle gates
 * the market tab. Carrying that policy here keeps the native client a pure
 * projection of Host data, and updates it with the plugin release instead of an
 * APK rebuild.
 */

/** Bundles that are profile roots (patch layers), not user-installable plugins. */
export const PROFILE_ROOT_BUNDLES: ReadonlySet<string> = new Set([
  '@deepseek-ai/dsh-base',
  '@deepseek-ai/dsh-web-app',
  '@deepseek-ai/dsh-headless',
  '@deepseek-ai/dsh-sdk-app',
  '@deepseek-ai/dsh-acp-app',
  '@deepseek-ai/dsh-sdk-minimal',
])

/** Optional bundles pinned to the main Experimental group, in display order. */
export const PINNED_BUNDLES: readonly string[] = [
  '@deepseek-ai/dsh-experimental-agent-team-profile',
  '@deepseek-ai/dsh-experimental-voice-input-bundle',
  '@deepseek-ai/dsh-experimental-auto-review',
  '@deepseek-ai/dsh-experimental-inspector-profile',
]

/** Optional bundles folded into "More plugins", in display order. */
export const MORE_BUNDLES: readonly string[] = [
  '@deepseek-ai/dsh-experimental-tool-worktree',
  '@deepseek-ai/dsh-experimental-cot-translation-bundle',
  '@deepseek-ai/dsh-experimental-terminal-bundle',
  '@deepseek-ai/dsh-experimental-session-search',
  '@deepseek-ai/dsh-experimental-session-titles-bundle',
  '@deepseek-ai/dsh-experimental-badge-skill-bundle',
  '@deepseek-ai/dsh-experimental-ralph-bundle',
  '@deepseek-ai/dsh-experimental-plugin-market-bundle',
  '@deepseek-ai/dsh-subagent-codex',
  '@deepseek-ai/dsh-subagent-claude-code',
]

/** Bundles that never appear in the phone plugin list. */
export const HIDDEN_BUNDLES: ReadonlySet<string> = new Set([
  '@deepseek-ai/dsh-cordis-client-runner',
])

/** The bundle whose enablement shows the Plugin Market tab. */
export const MARKET_BUNDLE = '@deepseek-ai/dsh-experimental-plugin-market-bundle'

/** Bundles the app must not let the user disable or uninstall. */
export const LOCKED_BUNDLES: ReadonlySet<string> = new Set([
  'dsh-mobile-bridge-plugin',
])

/**
 * Core Host / system settings namespaces that must never be mutated through
 * the bridge's `settings/update` operation.
 */
export const SYSTEM_SETTINGS_NAMESPACES: ReadonlySet<string> = new Set([
  'system',
  'host',
  'dsh',
  'dsh-base',
  'dsh-mobile-bridge',
  'dsh-mobile-bridge-plugin',
  'connection',
  'remote-access',
  'remoteaccess',
  'auth',
  'security',
  'sandbox',
  'loader',
  'profile',
  'plugin-manager',
  'pluginmanager',
  'plugin-inventory',
  'plugininventory',
  'webserver',
  'web-server',
  'typertgateway',
  'typert-gateway',
  'gateway',
  '@deepseek-ai/dsh',
  '@deepseek-ai/dsh-remote-access',
  '@deepseek-ai/dsh-plugin-manager',
  '@deepseek-ai/dsh-server',
  '@deepseek-ai/dsh-host',
])

/** Check whether a bundle name is locked against disabling or uninstalling. */
export function isLockedBundle(name: string): boolean {
  return LOCKED_BUNDLES.has(name)
}

/**
 * Whether a settings namespace belongs to a locked bundle, a profile root, a
 * hidden bundle, or a Host system namespace and therefore must be rejected by
 * `settings/update`.
 *
 * Matches raw names as well as Loader-prefixed (`include:<ns>`), bundle-qualified
 * (`<bundle>#<row>`), and sub-namespace (`<sys>.<child>`, `<sys>:<child>`,
 * `<sys>/<child>`) forms so callers cannot bypass the lock via aliasing.
 */
export function isProtectedSettingsNamespace(ns: string): boolean {
  const trimmed = ns.trim()
  if (trimmed === '') return true
  const candidates = new Set<string>([trimmed])
  if (trimmed.startsWith('include:')) {
    candidates.add(trimmed.slice('include:'.length))
  }
  const hashAt = trimmed.indexOf('#')
  if (hashAt > 0) {
    candidates.add(trimmed.slice(0, hashAt))
    candidates.add(trimmed.slice(hashAt + 1))
  }

  for (const candidate of candidates) {
    if (
      LOCKED_BUNDLES.has(candidate)
      || PROFILE_ROOT_BUNDLES.has(candidate)
      || HIDDEN_BUNDLES.has(candidate)
    ) {
      return true
    }
    const lower = candidate.toLowerCase()
    if (SYSTEM_SETTINGS_NAMESPACES.has(lower)) return true
    for (const locked of LOCKED_BUNDLES) {
      const lockedLower = locked.toLowerCase()
      if (
        lower === lockedLower
        || lower.startsWith(`${lockedLower}.`)
        || lower.startsWith(`${lockedLower}:`)
        || lower.startsWith(`${lockedLower}/`)
      ) {
        return true
      }
    }
    for (const sys of SYSTEM_SETTINGS_NAMESPACES) {
      if (
        lower.startsWith(`${sys}.`)
        || lower.startsWith(`${sys}:`)
        || lower.startsWith(`${sys}/`)
      ) {
        return true
      }
    }
  }
  return false
}

/** Policy facts projected onto one bundle row. */
export interface BundlePolicy {
  readonly profileRoot: boolean
  readonly pinned: boolean
  readonly order: number
  readonly hidden: boolean
  readonly market: boolean
  readonly locked: boolean
}

/** Resolve the policy for one bundle name. */
export function bundlePolicy(name: string): BundlePolicy {
  const pinnedIndex = PINNED_BUNDLES.indexOf(name)
  const moreIndex = MORE_BUNDLES.indexOf(name)
  const order = pinnedIndex >= 0
    ? pinnedIndex
    : moreIndex >= 0 ? PINNED_BUNDLES.length + 1 + moreIndex : PINNED_BUNDLES.length
  return {
    profileRoot: PROFILE_ROOT_BUNDLES.has(name),
    pinned: pinnedIndex >= 0,
    order,
    hidden: HIDDEN_BUNDLES.has(name),
    market: name === MARKET_BUNDLE,
    locked: LOCKED_BUNDLES.has(name),
  }
}
