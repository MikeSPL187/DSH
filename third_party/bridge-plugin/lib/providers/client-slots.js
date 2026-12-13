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
import { BridgeFailure, optionalLocale, optionalObject, optionalPositiveInt, optionalString, preferredLocaleTags, requiredString, } from "../protocol/provider.js";
import { projectJson } from "../protocol/json.js";
import { extractStaticRegistrations, resolveStaticLabelFor, toSlotRegistration, } from "../slots/static-slots.js";
import { bundleDictionaries } from "../slots/bundle-locale.js";
import { HIDDEN_BUNDLES } from "./bundle-policy.js";
import { DEFAULT_RENDER_BUDGET } from "../slots/render-tree.js";
import { createHash } from 'node:crypto';
import { lstat, readdir, readFile, realpath } from 'node:fs/promises';
import { dirname, isAbsolute, join, relative, resolve } from 'node:path';
import { placementOf } from "../slot-placements.js";
import { OFFICIAL_ARTWORK, OFFICIAL_PLUGIN_ITEMS, readOfficialItemText, } from "../official-items.js";
/** The slot the Host's own Plugins page lists its official plugins in. */
const OFFICIAL_ITEM_SLOT = 'plugins.item';
/** Maximum size of a single client bundle read for static extraction (8 MiB). */
const MAX_STATIC_BUNDLE_BYTES = 8 * 1024 * 1024;
/** Maximum size of a single package manifest or locale JSON file (256 KiB). */
const MAX_METADATA_FILE_BYTES = 256 * 1024;
/** Default LRU capacity for parsed bundle sources. */
const DEFAULT_SOURCE_CACHE_ENTRIES = 64;
/** Default LRU capacity for locale-projected registration lists. */
const DEFAULT_PROJECTION_CACHE_ENTRIES = 128;
/** Bounded LRU capacity for stat-validated SHA-256 file digests (OPT-37 / AG-OPT-14). */
const FILE_DIGEST_CACHE_ENTRIES = 256;
/** POSIX racy-window (2s): files modified/changed within this window are always re-hashed (DSH-202). */
const DIGEST_RACY_WINDOW_NS = 2_000_000_000n;
/** Strict BCP-47 tag pattern safe to use as a filename stem. */
const SAFE_LOCALE_TAG = /^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/;
/**
 * Bounded least-recently-used cache backed by JavaScript `Map` insertion order.
 */
export class LruCache {
    entries = new Map();
    maxEntries;
    constructor(maxEntries) {
        this.maxEntries = Math.max(1, Math.floor(Number.isFinite(maxEntries) ? maxEntries : 1));
    }
    get size() {
        return this.entries.size;
    }
    has(key) {
        return this.entries.has(key);
    }
    get(key) {
        if (!this.entries.has(key))
            return undefined;
        const value = this.entries.get(key);
        this.entries.delete(key);
        this.entries.set(key, value);
        return value;
    }
    set(key, value) {
        if (this.entries.has(key)) {
            this.entries.delete(key);
        }
        this.entries.set(key, value);
        while (this.entries.size > this.maxEntries) {
            const oldest = this.entries.keys().next().value;
            this.entries.delete(oldest);
        }
    }
    delete(key) {
        return this.entries.delete(key);
    }
    clear() {
        this.entries.clear();
    }
    keys() {
        return this.entries.keys();
    }
}
/** Module-level bounded LRU cache of file SHA-256 digests keyed by (path, dev, ino, size, mtimeNs, ctimeNs). */
const fileDigestCache = new LruCache(FILE_DIGEST_CACHE_ENTRIES);
/**
 * Compute or reuse the 16-hex-char SHA-256 digest of a regular file.
 * Reuses cached digest ONLY when both `mtimeNs` and `ctimeNs` are older than the 2s POSIX racy window,
 * preserving DSH-202 invalidation for same-size/same-mtime edits (ctime always advances on write/utimes).
 */
async function digestRegularFile(canonicalPath, info) {
    const nowNs = BigInt(Date.now()) * 1_000_000n;
    const outsideRacy = (nowNs - info.mtimeNs) > DIGEST_RACY_WINDOW_NS && (nowNs - info.ctimeNs) > DIGEST_RACY_WINDOW_NS;
    const statKey = `${canonicalPath}|${info.dev}:${info.ino}:${info.size}:${info.mtimeNs}:${info.ctimeNs}`;
    if (outsideRacy) {
        const cached = fileDigestCache.get(statKey);
        if (cached !== undefined)
            return cached;
    }
    const raw = await readFile(canonicalPath);
    const digest = createHash('sha256').update(raw).digest('hex').slice(0, 16);
    if (outsideRacy) {
        fileDigestCache.set(statKey, digest);
    }
    return digest;
}
/**
 * Build the `client-slots` provider.
 * @param options - service accessor, entry selection, and budgets.
 * @returns the provider to register.
 */
export function createClientSlotsProvider(options) {
    const sourceLimit = options.maxCacheEntries ?? DEFAULT_SOURCE_CACHE_ENTRIES;
    const projectionLimit = options.maxCacheEntries ?? DEFAULT_PROJECTION_CACHE_ENTRIES;
    /** Per-version-and-locale bounded LRU cache of projected registrations. */
    const staticCache = new LruCache(projectionLimit);
    /** Per-version bounded LRU cache of static parse + inline dictionaries. */
    const staticSources = new LruCache(sourceLimit);
    /** Warn callers if legacy VM execution was requested; never run untrusted JS in node:vm. */
    const warnIfVmRequested = (warnings) => {
        if (options.executeBundles === true) {
            warnings.warn('client-slots: VM bundle execution is disabled for security; using static extraction only');
        }
    };
    /** Entries named by the Host's composed boot graph, verified as non-symlink files. */
    const entriesFromGraph = async (warnings) => {
        const face = options.clientModules();
        const graph = face?.graph();
        if (face === undefined || graph === undefined)
            return [];
        const wanted = options.entryIds.length === 0
            ? graph.entries
            : graph.entries.filter(entry => options.entryIds.includes(entry.id));
        const rows = [];
        for (const entry of wanted) {
            const bundlePath = face.clientPath(entry.id);
            if (bundlePath === undefined)
                continue;
            try {
                const info = await lstat(bundlePath, { bigint: true });
                if (info.isSymbolicLink() || !info.isFile()) {
                    warnings.warn(`${entry.id}: skipped client bundle because path is not a regular file`);
                    continue;
                }
                if (info.size > BigInt(MAX_STATIC_BUNDLE_BYTES)) {
                    warnings.warn(`${entry.id}: skipped client bundle (${info.size} bytes exceeds ${MAX_STATIC_BUNDLE_BYTES}-byte ceiling)`);
                    continue;
                }
                const canonicalBundle = await realpath(bundlePath);
                const digest = await digestRegularFile(canonicalBundle, info);
                // A composed bundle lives at <package>/lib/client.js; its package dir is one level above `lib`.
                const packageDir = resolve(dirname(canonicalBundle), '..');
                rows.push({
                    id: entry.id,
                    dir: packageDir,
                    path: canonicalBundle,
                    rev: `${entry.rev}:${info.mtimeMs}:${info.size}:${digest}`,
                });
            }
            catch {
                // An entry the Host composes but cannot read on disk is skipped.
            }
        }
        return rows;
    };
    /** Static registrations from composed graph entries and (if opted in) configured roots. */
    const staticRegistrations = async (localeTags, warnings) => {
        const all = [];
        const scanned = new Set();
        // 1. Composed boot graph entries are explicitly registered by the Host.
        const graphBundles = await entriesFromGraph(warnings);
        for (const bundle of graphBundles) {
            if (HIDDEN_BUNDLES.has(bundle.id))
                continue;
            const extracted = await extractBundleRegistrations(bundle, staticSources, staticCache, scanned, warnings, localeTags);
            all.push(...extracted);
        }
        // 2. Disk scan of `clientRoots` is strictly gated on `clientBundleScan === true`.
        if (options.clientBundleScan === true) {
            const fromRoots = await staticRegistrationsFor(options.clientRoots?.() ?? [], staticSources, staticCache, scanned, warnings, localeTags);
            all.push(...fromRoots);
        }
        return dedupeRegistrations(all);
    };
    /**
     * The official roster, as registrations the client can render.
     */
    const officialItems = async (localeTags, warnings) => {
        const modules = options.installModules?.();
        if (modules === undefined)
            return [];
        const tags = localeTags.length === 0 ? ['zh', 'en', 'ru'] : localeTags;
        const registrations = [];
        for (const item of OFFICIAL_PLUGIN_ITEMS) {
            let text;
            for (const tag of tags) {
                text = await readOfficialItemText(modules, item, tag);
                if (text !== undefined)
                    break;
            }
            if (text === undefined) {
                warnings.warn(`official plugin ${item.id} has no readable locale; skipped`);
                continue;
            }
            registrations.push({
                slot: OFFICIAL_ITEM_SLOT,
                id: item.id,
                order: item.order,
                label: text.title,
                package: item.packageName,
            });
        }
        return registrations;
    };
    return {
        id: 'client-slots',
        version: 1,
        readOnly: true,
        ops: {
            /** Every statically captured registration, optionally narrowed to one slot. */
            list: async (args, warnings) => {
                const slot = optionalString(args, 'slot');
                const localeTags = preferredLocaleTags(optionalLocale(args), options.localeTags ?? []);
                warnIfVmRequested(warnings);
                const collected = await staticRegistrations(localeTags, warnings);
                const occupiedAll = new Set(collected.map(registration => registration.slot));
                const registrations = collected
                    .filter(registration => slot === undefined || registration.slot === slot);
                const occupied = new Set(registrations.map(registration => registration.slot));
                const asksOfficial = slot === undefined || slot === OFFICIAL_ITEM_SLOT;
                if (asksOfficial && !occupied.has(OFFICIAL_ITEM_SLOT)) {
                    for (const registration of await officialItems(localeTags, warnings)) {
                        registrations.push(registration);
                        occupied.add(registration.slot);
                        occupiedAll.add(registration.slot);
                    }
                }
                const emptySlots = slot !== undefined
                    ? (occupied.has(slot) ? [] : [slot])
                    : [...occupiedAll].filter(name => !occupied.has(name)).sort();
                return {
                    slot: slot ?? null,
                    registrations: dedupeRegistrations(registrations).sort(compareRegistrations),
                    emptySlots,
                };
            },
            /** One registration's complete contribution metadata. */
            describe: async (args, warnings) => {
                const slot = requiredString(args, 'slot');
                const id = requiredString(args, 'id');
                const localeTags = preferredLocaleTags(optionalLocale(args), options.localeTags ?? []);
                warnIfVmRequested(warnings);
                for (const registration of await staticRegistrations(localeTags, warnings)) {
                    if (registration.slot !== slot)
                        continue;
                    if (registration.id !== id && registration.key !== id
                        && registration.render?.componentId !== id)
                        continue;
                    return registration;
                }
                throw new BridgeFailure('args/invalid', `no registration ${slot}/${id}`);
            },
            /** Fail closed: component rendering requires untrusted VM execution, which is disabled. */
            'render-tree': async (args, warnings) => {
                requiredString(args, 'componentId');
                optionalObject(args, 'props');
                warnIfVmRequested(warnings);
                throw new BridgeFailure('provider/unavailable', 'render-tree is unavailable because untrusted bundle VM execution is disabled for security');
            },
            /** Return official artwork for known items, or null when no static artwork exists. */
            'icon-svg': async (args, warnings) => {
                const componentId = requiredString(args, 'componentId');
                const size = optionalPositiveInt(args, 'size', 24, options.maxIconSize);
                const artworkKey = componentId.slice(componentId.lastIndexOf('#') + 1);
                const artwork = Object.hasOwn(OFFICIAL_ARTWORK, componentId)
                    ? OFFICIAL_ARTWORK[componentId]
                    : Object.hasOwn(OFFICIAL_ARTWORK, artworkKey)
                        ? OFFICIAL_ARTWORK[artworkKey]
                        : undefined;
                if (artwork !== undefined) {
                    return { componentId, size, svg: artwork };
                }
                warnIfVmRequested(warnings);
                return { componentId, size, svg: null };
            },
            /**
             * Deliver one native UI event to the plugin.
             */
            dispatch: async (args, warnings) => {
                const componentId = requiredString(args, 'componentId');
                const event = requiredString(args, 'event');
                if (!EVENT_NAMES.has(event)) {
                    throw new BridgeFailure('args/invalid', `event must be one of ${[...EVENT_NAMES].join(', ')}`, 200, {
                        known: [...EVENT_NAMES].sort(),
                    });
                }
                const payload = optionalObject(args, 'payload') ?? {};
                const projected = projectJson(payload, 'payload');
                let handled = false;
                for (const path of projected.dropped)
                    warnings.warn(`dropped payload member ${path}`);
                const body = (projected.value ?? {});
                const actionId = Object.hasOwn(body, 'actionId') && typeof body.actionId === 'string'
                    ? body.actionId
                    : '';
                if (options.runAction !== undefined && actionId.length > 0) {
                    try {
                        const ran = await options.runAction(componentId, actionId, body);
                        if (ran) {
                            handled = true;
                            options.notify?.('client/refresh', componentId);
                            return { ok: true, handled: true };
                        }
                    }
                    catch (error) {
                        warnings.warn(`plugin action ${actionId} failed: ${error.message}`);
                    }
                }
                if (options.emit !== undefined) {
                    try {
                        options.emit(`ui/${componentId}/${event}`, body);
                    }
                    catch (error) {
                        warnings.warn(`ui event delivery failed: ${error.message}`);
                    }
                }
                else {
                    warnings.warn('this Host composition has no event bus; the plugin was not notified');
                }
                options.notify?.('client/refresh', componentId);
                return { ok: true, handled };
            },
        },
    };
}
/** Events a native renderer may send back through `dispatch`. */
const EVENT_NAMES = new Set(['press', 'input', 'toggle', 'submit']);
/**
 * Order registrations the way the client dispatches them: slot, then declared
 * order, then id, so two calls return the same sequence.
 */
function compareRegistrations(left, right) {
    if (left.slot !== right.slot)
        return left.slot < right.slot ? -1 : 1;
    const leftOrder = left.order ?? 0;
    const rightOrder = right.order ?? 0;
    if (leftOrder !== rightOrder)
        return leftOrder - rightOrder;
    const leftId = left.id ?? left.key ?? '';
    const rightId = right.id ?? right.key ?? '';
    return leftId < rightId ? -1 : leftId > rightId ? 1 : 0;
}
/** Re-exported so the plugin assembly can share one budget default. */
export { DEFAULT_RENDER_BUDGET };
/** Whether `target` resolves strictly inside `root`. */
function isPathInside(root, target) {
    const rel = relative(root, target);
    return rel !== '' && !rel.startsWith('..') && !isAbsolute(rel);
}
/**
 * Resolve a candidate directory inside `canonicalRoot`, rejecting symlinks that
 * escape `canonicalRoot` or targets that are not directories.
 */
async function resolveContainedDir(canonicalRoot, candidatePath) {
    try {
        const info = await lstat(candidatePath);
        if (info.isSymbolicLink()) {
            const target = await realpath(candidatePath);
            if (!isPathInside(canonicalRoot, target))
                return undefined;
            const targetInfo = await lstat(target);
            if (!targetInfo.isDirectory())
                return undefined;
            return target;
        }
        if (!info.isDirectory())
            return undefined;
        const canonical = await realpath(candidatePath);
        return isPathInside(canonicalRoot, canonical) ? canonical : undefined;
    }
    catch {
        return undefined;
    }
}
/**
 * Verify a regular non-symlink file inside `containerDir` (and optional outer root)
 * within `maxBytes`.
 */
async function resolveSafeRegularFile(filePath, containerDir, maxBytes, outerRoot) {
    try {
        const info = await lstat(filePath, { bigint: true });
        if (info.isSymbolicLink() || !info.isFile() || info.size > BigInt(maxBytes)) {
            return undefined;
        }
        const canonical = await realpath(filePath);
        if (!isPathInside(containerDir, canonical))
            return undefined;
        if (outerRoot !== undefined && !isPathInside(outerRoot, canonical))
            return undefined;
        const digest = await digestRegularFile(canonical, info);
        return { path: canonical, rev: `${info.mtimeMs}:${info.size}:${digest}` };
    }
    catch {
        return undefined;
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
async function listClientBundles(root) {
    const rows = [];
    let canonicalRoot;
    try {
        canonicalRoot = await realpath(root);
    }
    catch {
        return rows;
    }
    let entries;
    try {
        entries = await readdir(canonicalRoot, { withFileTypes: true });
    }
    catch {
        return rows;
    }
    for (const entry of entries) {
        if (!isDirectoryEntry(entry))
            continue;
        const scoped = entry.name.startsWith('@');
        const packages = [];
        if (scoped) {
            const scopeDir = await resolveContainedDir(canonicalRoot, join(canonicalRoot, entry.name));
            if (scopeDir === undefined)
                continue;
            let children;
            try {
                children = await readdir(scopeDir, { withFileTypes: true });
            }
            catch {
                continue;
            }
            for (const child of children) {
                if (!isDirectoryEntry(child))
                    continue;
                packages.push({ id: `${entry.name}/${child.name}`, dir: join(scopeDir, child.name) });
            }
        }
        else {
            packages.push({ id: entry.name, dir: join(canonicalRoot, entry.name) });
        }
        for (const candidate of packages) {
            const realPkgDir = await resolveContainedDir(canonicalRoot, candidate.dir);
            if (realPkgDir === undefined)
                continue;
            // Ensure `lib` itself is a real directory inside the package, not a symlink.
            try {
                const libStat = await lstat(join(realPkgDir, 'lib'));
                if (libStat.isSymbolicLink() || !libStat.isDirectory())
                    continue;
            }
            catch {
                continue;
            }
            const clientFile = await resolveSafeRegularFile(join(realPkgDir, 'lib', 'client.js'), realPkgDir, MAX_STATIC_BUNDLE_BYTES, canonicalRoot);
            if (clientFile === undefined)
                continue;
            if (!(await isUiClientPackage(realPkgDir, canonicalRoot, candidate.id)))
                continue;
            rows.push({
                id: candidate.id,
                dir: realPkgDir,
                path: clientFile.path,
                rev: clientFile.rev,
            });
        }
    }
    return rows;
}
/** Whether a directory entry is a directory or symbolic link (further validated via lstat/realpath). */
function isDirectoryEntry(entry) {
    return entry.isDirectory() || entry.isSymbolicLink();
}
/**
 * Whether a package contributes browser UI rather than a Host service.
 */
async function isUiClientPackage(dir, canonicalRoot, id) {
    if (id.startsWith('@deepseek-ai/dsh-client-'))
        return true;
    const manifestFile = await resolveSafeRegularFile(join(dir, 'package.json'), dir, MAX_METADATA_FILE_BYTES, canonicalRoot);
    if (manifestFile === undefined)
        return false;
    try {
        const manifest = JSON.parse(await readFile(manifestFile.path, 'utf8'));
        return manifest.dsh?.client !== undefined;
    }
    catch {
        return false;
    }
}
/**
 * Remove the duplicate registrations one bundle contributes through more than one root.
 */
export function dedupeRegistrations(registrations) {
    const seen = new Set();
    const unique = [];
    for (const registration of registrations) {
        const identity = `${registration.slot}|${registration.id ?? registration.key ?? ''}|${registration.package ?? ''}`;
        if (seen.has(identity))
            continue;
        seen.add(identity);
        unique.push(registration);
    }
    return unique;
}
/**
 * The roots to scan, with textual and symlink duplicates resolved away asynchronously.
 */
async function uniqueRoots(roots) {
    const seen = new Set();
    const unique = [];
    for (const root of roots) {
        let key = root;
        try {
            key = await realpath(root);
        }
        catch {
            // Keep the literal path; the scanner reports an unreadable root by finding nothing.
        }
        if (seen.has(key))
            continue;
        seen.add(key);
        unique.push(root);
    }
    return unique;
}
/** Extract and cache registrations for one discovered bundle. */
async function extractBundleRegistrations(bundle, sources, cache, scanned, warnings, localeTags) {
    const versionKey = `${bundle.id}@${bundle.rev}`;
    if (scanned.has(versionKey))
        return [];
    scanned.add(versionKey);
    const localeRev = await localeRevisionFor(bundle.dir, localeTags);
    const cacheKey = `${versionKey}@${localeTags.join(',')}@${localeRev}`;
    const cached = cache.get(cacheKey);
    if (cached !== undefined)
        return cached;
    try {
        let scan = sources.get(versionKey);
        if (scan === undefined) {
            const source = await readFile(bundle.path, 'utf8');
            scan = {
                registrations: extractStaticRegistrations(source),
                dictionaries: bundleDictionaries(source),
            };
            sources.set(versionKey, scan);
        }
        const locales = await localeDictionaries(bundle.dir, localeTags);
        const registrations = scan.registrations.map(registration => {
            const projected = toSlotRegistration(bundle.id, registration);
            const label = resolveStaticLabelFor(registration, scan.dictionaries, locales, localeTags);
            return label === undefined ? projected : { ...projected, label };
        });
        cache.set(cacheKey, registrations);
        return registrations;
    }
    catch (error) {
        warnings.warn(`${bundle.id}: cannot read its client bundle (${error.message})`);
        return [];
    }
}
/**
 * Registrations read from every UI client bundle's source across configured roots.
 */
async function staticRegistrationsFor(roots, sources, cache, scanned, warnings, localeTags) {
    const all = [];
    for (const root of await uniqueRoots(roots)) {
        for (const bundle of await listClientBundles(root)) {
            if (HIDDEN_BUNDLES.has(bundle.id))
                continue;
            const extracted = await extractBundleRegistrations(bundle, sources, cache, scanned, warnings, localeTags);
            all.push(...extracted);
        }
    }
    return dedupeRegistrations(all);
}
/** Compute a combined revision token for a bundle's candidate locale files (DSH-201). */
async function localeRevisionFor(dir, tags) {
    if (dir === undefined)
        return '';
    let realDir;
    try {
        realDir = await realpath(dir);
        const localeDirStat = await lstat(join(realDir, 'locale'));
        if (localeDirStat.isSymbolicLink() || !localeDirStat.isDirectory())
            return '';
    }
    catch {
        return '';
    }
    const parts = [];
    for (const tag of tags.length === 0 ? ['zh', 'en', 'ru'] : tags) {
        const normalized = tag.trim().replaceAll('_', '-');
        if (!SAFE_LOCALE_TAG.test(normalized))
            continue;
        const candidate = await resolveSafeRegularFile(join(realDir, 'locale', `${normalized}.json`), realDir, MAX_METADATA_FILE_BYTES);
        if (candidate !== undefined) {
            parts.push(`${normalized}=${candidate.rev}`);
        }
    }
    return parts.join('|');
}
/**
 * The package's own locale dictionaries, most preferred tag first, with symlink
 * and containment checks.
 */
async function localeDictionaries(dir, tags) {
    if (dir === undefined)
        return [];
    let realDir;
    try {
        realDir = await realpath(dir);
        const localeDirStat = await lstat(join(realDir, 'locale'));
        if (localeDirStat.isSymbolicLink() || !localeDirStat.isDirectory())
            return [];
    }
    catch {
        return [];
    }
    const out = [];
    for (const tag of tags.length === 0 ? ['zh', 'en', 'ru'] : tags) {
        const normalized = tag.trim().replaceAll('_', '-');
        if (!SAFE_LOCALE_TAG.test(normalized))
            continue;
        const candidate = await resolveSafeRegularFile(join(realDir, 'locale', `${normalized}.json`), realDir, MAX_METADATA_FILE_BYTES);
        if (candidate === undefined)
            continue;
        try {
            const parsed = JSON.parse(await readFile(candidate.path, 'utf8'));
            if (typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed)) {
                out.push(parsed);
            }
        }
        catch {
            // Malformed dictionary: try the next tag.
        }
    }
    return out;
}
