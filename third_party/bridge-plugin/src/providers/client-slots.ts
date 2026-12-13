/**
 * `client-slots`: the generic compatibility primitive.
 *
 * Reads client bundle slot registrations statically (without executing untrusted
 * JavaScript in `node:vm`), resolves localized labels from inline copy tables
 * and package locale files, and serves official artwork and UI dispatch events.
 *
 * All filesystem operations are asynchronous (`node:fs/promises`), reject
 * symlinks escaping their root, and store parsed results in bounded LRU caches.
 */

import {
  BridgeFailure, optionalLocale, optionalObject, optionalPositiveInt, optionalString, preferredLocaleTags,
  requiredString, type Provider, type WarningSink,
} from '../protocol/provider.ts'
import type { DispatchData, IconSvgData, RenderTreeData, SlotListData, SlotRegistration } from '../protocol/types.ts'
import { projectJson } from '../protocol/json.ts'
import {
  extractStaticRegistrations, resolveStaticLabelFor, toSlotRegistration, type StaticRegistration,
} from '../slots/static-slots.ts'
import { bundleDictionaries } from '../slots/bundle-locale.ts'
import { HIDDEN_BUNDLES } from './bundle-policy.ts'
import { DEFAULT_RENDER_BUDGET, type RenderBudget } from '../slots/render-tree.ts'
import { createHash } from 'node:crypto'
import type { BigIntStats } from 'node:fs'
import { lstat, readdir, readFile, realpath } from 'node:fs/promises'
import { dirname, isAbsolute, join, relative, resolve } from 'node:path'
import { placementOf } from '../slot-placements.ts'
import type { ClientModulesFace } from './client-assets.ts'
import {
  OFFICIAL_ARTWORK, OFFICIAL_PLUGIN_ITEMS, readOfficialItemText,
} from '../official-items.ts'

/** The slot the Host's own Plugins page lists its official plugins in. */
const OFFICIAL_ITEM_SLOT = 'plugins.item'

/** Maximum size of a single client bundle read for static extraction (8 MiB). */
const MAX_STATIC_BUNDLE_BYTES = 8 * 1024 * 1024

/** Maximum size of a single package manifest or locale JSON file (256 KiB). */
const MAX_METADATA_FILE_BYTES = 256 * 1024

/** Default LRU capacity for parsed bundle sources. */
const DEFAULT_SOURCE_CACHE_ENTRIES = 64

/** Default LRU capacity for locale-projected registration lists. */
const DEFAULT_PROJECTION_CACHE_ENTRIES = 128

/** Bounded LRU capacity for stat-validated SHA-256 file digests (OPT-37 / AG-OPT-14). */
const FILE_DIGEST_CACHE_ENTRIES = 256

/** POSIX racy-window (2s): files modified/changed within this window are always re-hashed (DSH-202). */
const DIGEST_RACY_WINDOW_NS = 2_000_000_000n

/** Strict BCP-47 tag pattern safe to use as a filename stem. */
const SAFE_LOCALE_TAG = /^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/

/**
 * Bounded least-recently-used cache backed by JavaScript `Map` insertion order.
 */
export class LruCache<K, V> {
  private readonly entries = new Map<K, V>()
  readonly maxEntries: number

  constructor(maxEntries: number) {
    this.maxEntries = Math.max(1, Math.floor(Number.isFinite(maxEntries) ? maxEntries : 1))
  }

  get size(): number {
    return this.entries.size
  }

  has(key: K): boolean {
    return this.entries.has(key)
  }

  get(key: K): V | undefined {
    if (!this.entries.has(key)) return undefined
    const value = this.entries.get(key)!
    this.entries.delete(key)
    this.entries.set(key, value)
    return value
  }

  set(key: K, value: V): void {
    if (this.entries.has(key)) {
      this.entries.delete(key)
    }
    this.entries.set(key, value)
    while (this.entries.size > this.maxEntries) {
      const oldest = this.entries.keys().next().value as K
      this.entries.delete(oldest)
    }
  }

  delete(key: K): boolean {
    return this.entries.delete(key)
  }

  clear(): void {
    this.entries.clear()
  }

  keys(): IterableIterator<K> {
    return this.entries.keys()
  }
}

/** Module-level bounded LRU cache of file SHA-256 digests keyed by (path, dev, ino, size, mtimeNs, ctimeNs). */
const fileDigestCache = new LruCache<string, string>(FILE_DIGEST_CACHE_ENTRIES)

/**
 * Compute or reuse the 16-hex-char SHA-256 digest of a regular file.
 * Reuses cached digest ONLY when both `mtimeNs` and `ctimeNs` are older than the 2s POSIX racy window,
 * preserving DSH-202 invalidation for same-size/same-mtime edits (ctime always advances on write/utimes).
 */
async function digestRegularFile(canonicalPath: string, info: BigIntStats): Promise<string> {
  const nowNs = BigInt(Date.now()) * 1_000_000n
  const outsideRacy = (nowNs - info.mtimeNs) > DIGEST_RACY_WINDOW_NS && (nowNs - info.ctimeNs) > DIGEST_RACY_WINDOW_NS
  const statKey = `${canonicalPath}|${info.dev}:${info.ino}:${info.size}:${info.mtimeNs}:${info.ctimeNs}`
  if (outsideRacy) {
    const cached = fileDigestCache.get(statKey)
    if (cached !== undefined) return cached
  }
  const raw = await readFile(canonicalPath)
  const digest = createHash('sha256').update(raw).digest('hex').slice(0, 16)
  if (outsideRacy) {
    fileDigestCache.set(statKey, digest)
  }
  return digest
}

/** `client-slots` configuration. */
export interface ClientSlotsOptions {
  /** Resolve the client-modules service, or undefined when absent. */
  readonly clientModules: () => ClientModulesFace | undefined
  /** Entry ids to scan from the boot graph, in order. Empty means every composed entry. */
  readonly entryIds: readonly string[]
  /** Ceilings applied to one render call. */
  readonly renderBudget: RenderBudget
  /** Largest `size` an `icon-svg` call may request. */
  readonly maxIconSize: number
  /** Coordinate space the client's icons are authored in. */
  readonly iconViewBox: string
  /** Absolute path of the Host installation's `node_modules`, or undefined when unknown. */
  readonly installModules?: () => string | undefined
  /** Directories whose packages may ship a `lib/client.js` client half. */
  readonly clientRoots?: () => readonly string[]
  /**
   * Whether scanning `clientRoots` on disk is enabled.
   *
   * Strictly opt-in (`false` by default): when disabled, the provider does not
   * walk `clientRoots` on disk and only inspects explicitly composed boot-graph
   * entries or the official roster.
   */
  readonly clientBundleScan?: boolean
  /**
   * Deprecated legacy switch for `node:vm` execution.
   *
   * Untrusted bundle execution in `node:vm` is disabled unconditionally for
   * security; passing `true` never executes JavaScript and only emits a warning.
   */
  readonly executeBundles?: boolean
  /** How many client bundles one request may scan (unused when static scan runs). */
  readonly maxClientBundles?: number
  /** Optional override for bounded LRU cache capacity (defaults to 64/128). */
  readonly maxCacheEntries?: number
  /** Locale tags to read the official roster's text with, preferred first. */
  readonly localeTags?: readonly string[]
  /**
   * Push one transient message toward the phone. `dispatch` uses it to confirm
   * an interaction reached the Host, and to surface the requested refresh so
   * the client re-pulls the component tree.
   */
  readonly notify?: (kind: 'toast' | 'client/refresh', text: string) => void
  /**
   * Deliver one UI event to a plugin through the Host event bus
   * (`ctx.emit('ui/<componentId>/<event>', payload)`), so a plugin that
   * listens with `ctx.on` learns about the interaction.
   */
  readonly emit?: (event: string, payload: Readonly<Record<string, unknown>>) => void
  /**
   * Run the action a native control reported, when the plugin registered one.
   */
  readonly runAction?: (
    componentId: string,
    actionId: string,
    payload: Readonly<Record<string, unknown>>,
  ) => Promise<boolean>
}

/** One bundle parsed statically: its registrations and the copy tables they resolve through. */
interface StaticBundleSource {
  readonly registrations: readonly StaticRegistration[]
  readonly dictionaries: ReadonlyMap<string, ReadonlyMap<string, string>>
}

/** One discovered bundle file ready for static extraction. */
interface DiscoveredBundle {
  readonly id: string
  readonly dir?: string
  readonly path: string
  readonly rev: string
}

/**
 * Build the `client-slots` provider.
 * @param options - service accessor, entry selection, and budgets.
 * @returns the provider to register.
 */
export function createClientSlotsProvider(options: ClientSlotsOptions): Provider {
  const sourceLimit = options.maxCacheEntries ?? DEFAULT_SOURCE_CACHE_ENTRIES
  const projectionLimit = options.maxCacheEntries ?? DEFAULT_PROJECTION_CACHE_ENTRIES
  /** Per-version-and-locale bounded LRU cache of projected registrations. */
  const staticCache = new LruCache<string, SlotRegistration[]>(projectionLimit)
  /** Per-version bounded LRU cache of static parse + inline dictionaries. */
  const staticSources = new LruCache<string, StaticBundleSource>(sourceLimit)

  /** Warn callers if legacy VM execution was requested; never run untrusted JS in node:vm. */
  const warnIfVmRequested = (warnings: WarningSink): void => {
    if (options.executeBundles === true) {
      warnings.warn('client-slots: VM bundle execution is disabled for security; using static extraction only')
    }
  }

  /** Entries named by the Host's composed boot graph, verified as non-symlink files. */
  const entriesFromGraph = async (warnings: WarningSink): Promise<DiscoveredBundle[]> => {
    const face = options.clientModules()
    const graph = face?.graph()
    if (face === undefined || graph === undefined) return []
    const wanted = options.entryIds.length === 0
      ? graph.entries
      : graph.entries.filter(entry => options.entryIds.includes(entry.id))
    const rows: DiscoveredBundle[] = []
    for (const entry of wanted) {
      const bundlePath = face.clientPath(entry.id)
      if (bundlePath === undefined) continue
      try {
        const info = await lstat(bundlePath, { bigint: true })
        if (info.isSymbolicLink() || !info.isFile()) {
          warnings.warn(`${entry.id}: skipped client bundle because path is not a regular file`)
          continue
        }
        if (info.size > BigInt(MAX_STATIC_BUNDLE_BYTES)) {
          warnings.warn(`${entry.id}: skipped client bundle (${info.size} bytes exceeds ${MAX_STATIC_BUNDLE_BYTES}-byte ceiling)`)
          continue
        }
        const canonicalBundle = await realpath(bundlePath)
        const digest = await digestRegularFile(canonicalBundle, info)
        // A composed bundle lives at <package>/lib/client.js; its package dir is one level above `lib`.
        const packageDir = resolve(dirname(canonicalBundle), '..')
        rows.push({
          id: entry.id,
          dir: packageDir,
          path: canonicalBundle,
          rev: `${entry.rev}:${info.mtimeMs}:${info.size}:${digest}`,
        })
      } catch {
        // An entry the Host composes but cannot read on disk is skipped.
      }
    }
    return rows
  }

  /** Static registrations from composed graph entries and (if opted in) configured roots. */
  const staticRegistrations = async (
    localeTags: readonly string[],
    warnings: WarningSink,
  ): Promise<SlotRegistration[]> => {
    const all: SlotRegistration[] = []
    const scanned = new Set<string>()

    // 1. Composed boot graph entries are explicitly registered by the Host.
    const graphBundles = await entriesFromGraph(warnings)
    for (const bundle of graphBundles) {
      if (HIDDEN_BUNDLES.has(bundle.id)) continue
      const extracted = await extractBundleRegistrations(
        bundle, staticSources, staticCache, scanned, warnings, localeTags,
      )
      all.push(...extracted)
    }

    // 2. Disk scan of `clientRoots` is strictly gated on `clientBundleScan === true`.
    if (options.clientBundleScan === true) {
      const fromRoots = await staticRegistrationsFor(
        options.clientRoots?.() ?? [], staticSources, staticCache, scanned, warnings, localeTags,
      )
      all.push(...fromRoots)
    }

    return dedupeRegistrations(all)
  }

  /**
   * The official roster, as registrations the client can render.
   */
  const officialItems = async (
    localeTags: readonly string[],
    warnings: WarningSink,
  ): Promise<SlotRegistration[]> => {
    const modules = options.installModules?.()
    if (modules === undefined) return []
    const tags = localeTags.length === 0 ? ['zh', 'en', 'ru'] : localeTags
    const registrations: SlotRegistration[] = []
    for (const item of OFFICIAL_PLUGIN_ITEMS) {
      let text
      for (const tag of tags) {
        text = await readOfficialItemText(modules, item, tag)
        if (text !== undefined) break
      }
      if (text === undefined) {
        warnings.warn(`official plugin ${item.id} has no readable locale; skipped`)
        continue
      }
      registrations.push({
        slot: OFFICIAL_ITEM_SLOT,
        id: item.id,
        order: item.order,
        label: text.title,
        package: item.packageName,
      })
    }
    return registrations
  }

  return {
    id: 'client-slots',
    version: 1,
    readOnly: true,
    ops: {
      /** Every statically captured registration, optionally narrowed to one slot. */
      list: async (args, warnings): Promise<SlotListData> => {
        const slot = optionalString(args, 'slot')
        const localeTags = preferredLocaleTags(optionalLocale(args), options.localeTags ?? [])
        warnIfVmRequested(warnings)
        const collected = await staticRegistrations(localeTags, warnings)
        // Строим occupied по всем собранным слотам до фильтрации и вычисляем emptySlots только для запрошенного слота (DSH-200).
        const occupiedAll = new Set(collected.map(registration => registration.slot))
        const registrations = collected
          .filter(registration => slot === undefined || registration.slot === slot)
        const occupied = new Set(registrations.map(registration => registration.slot))
        const asksOfficial = slot === undefined || slot === OFFICIAL_ITEM_SLOT
        if (asksOfficial && !occupied.has(OFFICIAL_ITEM_SLOT)) {
          for (const registration of await officialItems(localeTags, warnings)) {
            registrations.push(registration)
            occupied.add(registration.slot)
            occupiedAll.add(registration.slot)
          }
        }
        const emptySlots = slot !== undefined
          ? (occupied.has(slot) ? [] : [slot])
          : [...occupiedAll].filter(name => !occupied.has(name)).sort()
        return {
          slot: slot ?? null,
          registrations: dedupeRegistrations(registrations).sort(compareRegistrations),
          emptySlots,
        }
      },

      /** One registration's complete contribution metadata. */
      describe: async (args, warnings): Promise<SlotRegistration> => {
        const slot = requiredString(args, 'slot')
        const id = requiredString(args, 'id')
        const localeTags = preferredLocaleTags(optionalLocale(args), options.localeTags ?? [])
        warnIfVmRequested(warnings)
        for (const registration of await staticRegistrations(localeTags, warnings)) {
          if (registration.slot !== slot) continue
          if (registration.id !== id && registration.key !== id
            && registration.render?.componentId !== id) continue
          return registration
        }
        throw new BridgeFailure('args/invalid', `no registration ${slot}/${id}`)
      },

      /** Fail closed: component rendering requires untrusted VM execution, which is disabled. */
      'render-tree': async (args, warnings): Promise<RenderTreeData> => {
        requiredString(args, 'componentId')
        optionalObject(args, 'props')
        warnIfVmRequested(warnings)
        throw new BridgeFailure(
          'provider/unavailable',
          'render-tree is unavailable because untrusted bundle VM execution is disabled for security',
        )
      },

      /** Return official artwork for known items, or null when no static artwork exists. */
      'icon-svg': async (args, warnings): Promise<IconSvgData> => {
        const componentId = requiredString(args, 'componentId')
        const size = optionalPositiveInt(args, 'size', 24, options.maxIconSize)
        const artworkKey = componentId.slice(componentId.lastIndexOf('#') + 1)
        const artwork = Object.hasOwn(OFFICIAL_ARTWORK, componentId)
          ? OFFICIAL_ARTWORK[componentId]
          : Object.hasOwn(OFFICIAL_ARTWORK, artworkKey)
            ? OFFICIAL_ARTWORK[artworkKey]
            : undefined
        if (artwork !== undefined) {
          return { componentId, size, svg: artwork }
        }
        warnIfVmRequested(warnings)
        return { componentId, size, svg: null }
      },

      /**
       * Deliver one native UI event to the plugin.
       */
      dispatch: async (args, warnings): Promise<DispatchData> => {
        const componentId = requiredString(args, 'componentId')
        const event = requiredString(args, 'event')
        if (!EVENT_NAMES.has(event)) {
          throw new BridgeFailure('args/invalid', `event must be one of ${[...EVENT_NAMES].join(', ')}`, 200, {
            known: [...EVENT_NAMES].sort(),
          })
        }
        const payload = optionalObject(args, 'payload') ?? {}
        const projected = projectJson(payload, 'payload')
        let handled = false
        for (const path of projected.dropped) warnings.warn(`dropped payload member ${path}`)
        const body = (projected.value ?? {}) as Readonly<Record<string, unknown>>
        const actionId = Object.hasOwn(body, 'actionId') && typeof body.actionId === 'string'
          ? body.actionId
          : ''
        if (options.runAction !== undefined && actionId.length > 0) {
          try {
            const ran = await options.runAction(componentId, actionId, body)
            if (ran) {
              handled = true
              options.notify?.('client/refresh', componentId)
              return { ok: true, handled: true }
            }
          } catch (error) {
            warnings.warn(`plugin action ${actionId} failed: ${(error as Error).message}`)
          }
        }
        if (options.emit !== undefined) {
          try {
            options.emit(`ui/${componentId}/${event}`, body)
          } catch (error) {
            warnings.warn(`ui event delivery failed: ${(error as Error).message}`)
          }
        } else {
          warnings.warn('this Host composition has no event bus; the plugin was not notified')
        }
        options.notify?.('client/refresh', componentId)
        return { ok: true, handled }
      },
    },
  }
}

/** Events a native renderer may send back through `dispatch`. */
const EVENT_NAMES = new Set(['press', 'input', 'toggle', 'submit'])

/**
 * Order registrations the way the client dispatches them: slot, then declared
 * order, then id, so two calls return the same sequence.
 */
function compareRegistrations(left: SlotRegistration, right: SlotRegistration): number {
  if (left.slot !== right.slot) return left.slot < right.slot ? -1 : 1
  const leftOrder = left.order ?? 0
  const rightOrder = right.order ?? 0
  if (leftOrder !== rightOrder) return leftOrder - rightOrder
  const leftId = left.id ?? left.key ?? ''
  const rightId = right.id ?? right.key ?? ''
  return leftId < rightId ? -1 : leftId > rightId ? 1 : 0
}

/** Re-exported so the plugin assembly can share one budget default. */
export { DEFAULT_RENDER_BUDGET }

/** Whether `target` resolves strictly inside `root`. */
function isPathInside(root: string, target: string): boolean {
  const rel = relative(root, target)
  return rel !== '' && !rel.startsWith('..') && !isAbsolute(rel)
}

/**
 * Resolve a candidate directory inside `canonicalRoot`, rejecting symlinks that
 * escape `canonicalRoot` or targets that are not directories.
 */
async function resolveContainedDir(canonicalRoot: string, candidatePath: string): Promise<string | undefined> {
  try {
    const info = await lstat(candidatePath)
    if (info.isSymbolicLink()) {
      const target = await realpath(candidatePath)
      if (!isPathInside(canonicalRoot, target)) return undefined
      const targetInfo = await lstat(target)
      if (!targetInfo.isDirectory()) return undefined
      return target
    }
    if (!info.isDirectory()) return undefined
    const canonical = await realpath(candidatePath)
    return isPathInside(canonicalRoot, canonical) ? canonical : undefined
  } catch {
    return undefined
  }
}

/**
 * Verify a regular non-symlink file inside `containerDir` (and optional outer root)
 * within `maxBytes`.
 */
async function resolveSafeRegularFile(
  filePath: string,
  containerDir: string,
  maxBytes: number,
  outerRoot?: string,
): Promise<{ path: string; rev: string } | undefined> {
  try {
    const info = await lstat(filePath, { bigint: true })
    if (info.isSymbolicLink() || !info.isFile() || info.size > BigInt(maxBytes)) {
      return undefined
    }
    const canonical = await realpath(filePath)
    if (!isPathInside(containerDir, canonical)) return undefined
    if (outerRoot !== undefined && !isPathInside(outerRoot, canonical)) return undefined
    // Включаем контентный SHA-256 дайджест в ревизию (с stat-кэшем вне 2с racy-окна, DSH-202 / OPT-37).
    const digest = await digestRegularFile(canonical, info)
    return { path: canonical, rev: `${info.mtimeMs}:${info.size}:${digest}` }
  } catch {
    return undefined
  }
}

/**
 * Every safe `lib/client.js` under one `node_modules` root, discovered
 * asynchronously with symlink-escape protection.
 *
 * Package directories may be symlinks only when they resolve inside the same
 * `node_modules` root (such as pnpm's `.pnpm/` store). Symlinks escaping the
 * root, or symlinks at `lib/`, `lib/client.js`, or `package.json`, are rejected.
 * @param root absolute `node_modules` directory.
 * @returns entry ids and canonical paths, in directory order.
 */
async function listClientBundles(root: string): Promise<DiscoveredBundle[]> {
  const rows: DiscoveredBundle[] = []
  let canonicalRoot: string
  try {
    canonicalRoot = await realpath(root)
  } catch {
    return rows
  }
  let entries
  try {
    entries = await readdir(canonicalRoot, { withFileTypes: true })
  } catch {
    return rows
  }
  for (const entry of entries) {
    if (!isDirectoryEntry(entry)) continue
    const scoped = entry.name.startsWith('@')
    const packages: { id: string; dir: string }[] = []
    if (scoped) {
      const scopeDir = await resolveContainedDir(canonicalRoot, join(canonicalRoot, entry.name))
      if (scopeDir === undefined) continue
      let children
      try {
        children = await readdir(scopeDir, { withFileTypes: true })
      } catch {
        continue
      }
      for (const child of children) {
        if (!isDirectoryEntry(child)) continue
        packages.push({ id: `${entry.name}/${child.name}`, dir: join(scopeDir, child.name) })
      }
    } else {
      packages.push({ id: entry.name, dir: join(canonicalRoot, entry.name) })
    }

    for (const candidate of packages) {
      const realPkgDir = await resolveContainedDir(canonicalRoot, candidate.dir)
      if (realPkgDir === undefined) continue
      // Ensure `lib` itself is a real directory inside the package, not a symlink.
      try {
        const libStat = await lstat(join(realPkgDir, 'lib'))
        if (libStat.isSymbolicLink() || !libStat.isDirectory()) continue
      } catch {
        continue
      }
      const clientFile = await resolveSafeRegularFile(
        join(realPkgDir, 'lib', 'client.js'),
        realPkgDir,
        MAX_STATIC_BUNDLE_BYTES,
        canonicalRoot,
      )
      if (clientFile === undefined) continue
      if (!(await isUiClientPackage(realPkgDir, canonicalRoot, candidate.id))) continue
      rows.push({
        id: candidate.id,
        dir: realPkgDir,
        path: clientFile.path,
        rev: clientFile.rev,
      })
    }
  }
  return rows
}

/** Whether a directory entry is a directory or symbolic link (further validated via lstat/realpath). */
function isDirectoryEntry(entry: { isDirectory(): boolean; isSymbolicLink(): boolean }): boolean {
  return entry.isDirectory() || entry.isSymbolicLink()
}

/**
 * Whether a package contributes browser UI rather than a Host service.
 */
async function isUiClientPackage(dir: string, canonicalRoot: string, id: string): Promise<boolean> {
  if (id.startsWith('@deepseek-ai/dsh-client-')) return true
  const manifestFile = await resolveSafeRegularFile(
    join(dir, 'package.json'),
    dir,
    MAX_METADATA_FILE_BYTES,
    canonicalRoot,
  )
  if (manifestFile === undefined) return false
  try {
    const manifest = JSON.parse(await readFile(manifestFile.path, 'utf8')) as { dsh?: { client?: unknown } }
    return manifest.dsh?.client !== undefined
  } catch {
    return false
  }
}

/**
 * Remove the duplicate registrations one bundle contributes through more than one root.
 */
export function dedupeRegistrations(
  registrations: readonly SlotRegistration[],
): SlotRegistration[] {
  const seen = new Set<string>()
  const unique: SlotRegistration[] = []
  for (const registration of registrations) {
    const identity = `${registration.slot}|${registration.id ?? registration.key ?? ''}|${registration.package ?? ''}`
    if (seen.has(identity)) continue
    seen.add(identity)
    unique.push(registration)
  }
  return unique
}

/**
 * The roots to scan, with textual and symlink duplicates resolved away asynchronously.
 */
async function uniqueRoots(roots: readonly string[]): Promise<string[]> {
  const seen = new Set<string>()
  const unique: string[] = []
  for (const root of roots) {
    let key = root
    try {
      key = await realpath(root)
    } catch {
      // Keep the literal path; the scanner reports an unreadable root by finding nothing.
    }
    if (seen.has(key)) continue
    seen.add(key)
    unique.push(root)
  }
  return unique
}

/** Extract and cache registrations for one discovered bundle. */
async function extractBundleRegistrations(
  bundle: DiscoveredBundle,
  sources: LruCache<string, StaticBundleSource>,
  cache: LruCache<string, SlotRegistration[]>,
  scanned: Set<string>,
  warnings: WarningSink,
  localeTags: readonly string[],
): Promise<SlotRegistration[]> {
  const versionKey = `${bundle.id}@${bundle.rev}`
  if (scanned.has(versionKey)) return []
  scanned.add(versionKey)
  // Учитываем ревизии файлов locale/*.json в ключе кэша, чтобы правки словарей сразу обновляли подписи (DSH-201).
  const localeRev = await localeRevisionFor(bundle.dir, localeTags)
  const cacheKey = `${versionKey}@${localeTags.join(',')}@${localeRev}`
  const cached = cache.get(cacheKey)
  if (cached !== undefined) return cached
  try {
    let scan = sources.get(versionKey)
    if (scan === undefined) {
      const source = await readFile(bundle.path, 'utf8')
      scan = {
        registrations: extractStaticRegistrations(source),
        dictionaries: bundleDictionaries(source),
      }
      sources.set(versionKey, scan)
    }
    const locales = await localeDictionaries(bundle.dir, localeTags)
    const registrations = scan.registrations.map(registration => {
      const projected = toSlotRegistration(bundle.id, registration)
      const label = resolveStaticLabelFor(registration, scan.dictionaries, locales, localeTags)
      return label === undefined ? projected : { ...projected, label }
    })
    cache.set(cacheKey, registrations)
    return registrations
  } catch (error) {
    warnings.warn(`${bundle.id}: cannot read its client bundle (${(error as Error).message})`)
    return []
  }
}

/**
 * Registrations read from every UI client bundle's source across configured roots.
 */
async function staticRegistrationsFor(
  roots: readonly string[],
  sources: LruCache<string, StaticBundleSource>,
  cache: LruCache<string, SlotRegistration[]>,
  scanned: Set<string>,
  warnings: WarningSink,
  localeTags: readonly string[],
): Promise<SlotRegistration[]> {
  const all: SlotRegistration[] = []
  for (const root of await uniqueRoots(roots)) {
    for (const bundle of await listClientBundles(root)) {
      if (HIDDEN_BUNDLES.has(bundle.id)) continue
      const extracted = await extractBundleRegistrations(
        bundle, sources, cache, scanned, warnings, localeTags,
      )
      all.push(...extracted)
    }
  }
  return dedupeRegistrations(all)
}

/** Compute a combined revision token for a bundle's candidate locale files (DSH-201). */
async function localeRevisionFor(
  dir: string | undefined,
  tags: readonly string[],
): Promise<string> {
  if (dir === undefined) return ''
  let realDir: string
  try {
    realDir = await realpath(dir)
    const localeDirStat = await lstat(join(realDir, 'locale'))
    if (localeDirStat.isSymbolicLink() || !localeDirStat.isDirectory()) return ''
  } catch {
    return ''
  }
  const parts: string[] = []
  for (const tag of tags.length === 0 ? ['zh', 'en', 'ru'] : tags) {
    const normalized = tag.trim().replaceAll('_', '-')
    if (!SAFE_LOCALE_TAG.test(normalized)) continue
    const candidate = await resolveSafeRegularFile(
      join(realDir, 'locale', `${normalized}.json`),
      realDir,
      MAX_METADATA_FILE_BYTES,
    )
    if (candidate !== undefined) {
      parts.push(`${normalized}=${candidate.rev}`)
    }
  }
  return parts.join('|')
}

/**
 * The package's own locale dictionaries, most preferred tag first, with symlink
 * and containment checks.
 */
async function localeDictionaries(
  dir: string | undefined,
  tags: readonly string[],
): Promise<readonly Readonly<Record<string, unknown>>[]> {
  if (dir === undefined) return []
  let realDir: string
  try {
    realDir = await realpath(dir)
    const localeDirStat = await lstat(join(realDir, 'locale'))
    if (localeDirStat.isSymbolicLink() || !localeDirStat.isDirectory()) return []
  } catch {
    return []
  }
  const out: Readonly<Record<string, unknown>>[] = []
  for (const tag of tags.length === 0 ? ['zh', 'en', 'ru'] : tags) {
    const normalized = tag.trim().replaceAll('_', '-')
    if (!SAFE_LOCALE_TAG.test(normalized)) continue
    const candidate = await resolveSafeRegularFile(
      join(realDir, 'locale', `${normalized}.json`),
      realDir,
      MAX_METADATA_FILE_BYTES,
    )
    if (candidate === undefined) continue
    try {
      const parsed = JSON.parse(await readFile(candidate.path, 'utf8'))
      if (typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed)) {
        out.push(parsed as Record<string, unknown>)
      }
    } catch {
      // Malformed dictionary: try the next tag.
    }
  }
  return out
}
