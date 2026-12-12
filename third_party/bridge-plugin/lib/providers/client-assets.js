/**
 * `client-assets`: the web boot graph, one entry's bundle source, and a
 * package's locale dictionary.
 *
 * Everything here comes from what the Host itself serves the official shell —
 * `clientModules.graph()` and the bundle files it resolved. The provider parses
 * no React and interprets no UI; it only reports facts a native client cannot
 * see for itself, enforcing strict byte ceilings on every response and BCP-47
 * locale fallback (`ru-RU` → `ru`, `en-US` → `en`, `zh-Hans-CN` → `zh-Hans` → `zh`).
 */
import { createHash } from 'node:crypto';
import { open } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { BridgeFailure, expandBcp47Subtags, optionalLocale, requiredString, } from "../protocol/provider.js";
/** Default serialized UTF-8 byte ceiling for `boot-graph`, `loader-rows`, and `locale` responses. */
const DEFAULT_MAX_RESPONSE_BYTES = 512 * 1024;
/** Default raw file byte ceiling for one locale dictionary file. */
const DEFAULT_MAX_LOCALE_BYTES = 256 * 1024;
/** Hard upper bound for `module-source` reads regardless of caller config (16 MiB). */
const MAX_HARD_MODULE_BYTES = 16 * 1024 * 1024;
/** Maximum flattened entries in one locale dictionary. */
const MAX_LOCALE_ENTRIES = 4_096;
/** Strict BCP-47 tag pattern safe to use as a filename stem. */
const SAFE_LOCALE_TAG = /^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/;
/** Keys skipped during dictionary flattening to avoid prototype pollution. */
const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);
/** Enforce a serialized UTF-8 byte budget on one provider response. */
function assertResponseBudget(op, payload, maxBytes) {
    const bytes = Buffer.byteLength(JSON.stringify(payload), 'utf8');
    if (bytes > maxBytes) {
        throw new BridgeFailure('budget/exceeded', `client-assets/${op} response is ${bytes} bytes, above the ${maxBytes}-byte ceiling`);
    }
}
/** Read at most `limit + 1` bytes from a regular file without loading the full file into memory. */
async function readBoundedFile(path, limit) {
    const handle = await open(path, 'r');
    try {
        const stat = await handle.stat();
        if (!stat.isFile()) {
            throw new Error('path is not a regular file');
        }
        const readCap = Math.max(0, limit) + 1;
        const buffer = Buffer.allocUnsafe(readCap);
        let offset = 0;
        while (offset < readCap) {
            const { bytesRead } = await handle.read(buffer, offset, readCap - offset, offset);
            if (bytesRead === 0)
                break;
            offset += bytesRead;
        }
        const totalExceeded = offset > limit || stat.size > limit;
        const head = buffer.subarray(0, Math.min(offset, limit));
        return { head, totalExceeded };
    }
    finally {
        await handle.close();
    }
}
/**
 * Choose the best matching available locale tag using BCP-47 subtag fallback.
 *
 * Examples:
 * - `ru-RU` / `ru_RU` → `ru`
 * - `en-US` → `en`
 * - `zh-Hans-CN` → `zh-Hans` → `zh`
 *
 * Falls back to `en` (when published) and finally the first available tag.
 */
export function selectLocaleTag(requested, available) {
    const byLower = new Map();
    for (const tag of available) {
        const lower = tag.toLowerCase();
        if (!byLower.has(lower))
            byLower.set(lower, tag);
    }
    const expanded = expandBcp47Subtags(requested);
    for (const candidate of expanded) {
        const hit = byLower.get(candidate.toLowerCase());
        if (hit !== undefined)
            return hit;
    }
    // If the requested primary language exists as a regional variant (e.g. request `ru`, available `ru-RU`), match it.
    const primary = expanded[expanded.length - 1]?.toLowerCase();
    if (primary !== undefined) {
        for (const tag of available) {
            const lower = tag.toLowerCase();
            if (lower === primary || lower.startsWith(`${primary}-`))
                return tag;
        }
    }
    return byLower.get('en') ?? available[0];
}
/** Trim a truncated UTF-8 buffer back to the last complete code point boundary (DSH-205). */
function trimTrailingIncompleteUtf8(buf) {
    if (buf.byteLength === 0)
        return buf;
    let i = buf.byteLength - 1;
    while (i >= 0 && (buf[i] & 0xc0) === 0x80 && buf.byteLength - i <= 4) {
        i--;
    }
    if (i < 0)
        return buf;
    const lead = buf[i];
    let expectedLen = 1;
    if ((lead & 0x80) === 0x00)
        expectedLen = 1;
    else if ((lead & 0xe0) === 0xc0)
        expectedLen = 2;
    else if ((lead & 0xf0) === 0xe0)
        expectedLen = 3;
    else if ((lead & 0xf8) === 0xf0)
        expectedLen = 4;
    else
        return buf;
    return (buf.byteLength - i) < expectedLen ? buf.subarray(0, i) : buf;
}
/**
 * Build the `client-assets` provider.
 * @param options - service accessor and budgets.
 * @returns the provider to register.
 */
export function createClientAssetsProvider(options) {
    const maxResponseBytes = Math.max(1, Math.floor(Number.isFinite(options.maxResponseBytes) ? options.maxResponseBytes : DEFAULT_MAX_RESPONSE_BYTES));
    const maxLocaleBytes = Math.max(1, Math.floor(Number.isFinite(options.maxLocaleBytes) ? options.maxLocaleBytes : DEFAULT_MAX_LOCALE_BYTES));
    const maxModuleBytes = Math.max(0, Math.min(Math.floor(Number.isFinite(options.maxModuleBytes) ? options.maxModuleBytes : 0), MAX_HARD_MODULE_BYTES));
    const modules = () => {
        const face = options.clientModules();
        if (face === undefined) {
            throw new BridgeFailure('provider/unavailable', 'this Host composition has no client module registry');
        }
        return face;
    };
    return {
        id: 'client-assets',
        version: 1,
        readOnly: true,
        ops: {
            /** Report the boot graph exactly as the shell receives it, bounded in size. */
            'boot-graph': () => {
                const graph = modules().graph();
                if (graph === undefined) {
                    throw new BridgeFailure('provider/unavailable', 'the Host composes no web boot graph');
                }
                const data = {
                    rev: graph.rev,
                    release: graph.release === undefined
                        ? null
                        : {
                            version: graph.release.version,
                            ...(graph.release.commit === undefined ? {} : { commit: graph.release.commit }),
                        },
                    entries: graph.entries.map(entry => ({
                        id: entry.id,
                        url: entry.url,
                        rev: entry.rev,
                        ...(entry.inject === undefined ? {} : { inject: entry.inject }),
                        ...(entry.immediately === undefined ? {} : { immediately: entry.immediately }),
                        ...(entry.external === undefined ? {} : { external: entry.external }),
                    })),
                    batches: graph.batches.map(batch => ({
                        phase: batch.phase,
                        url: batch.url,
                        rev: batch.rev,
                        entries: batch.entries,
                    })),
                };
                assertResponseBudget('boot-graph', data, maxResponseBytes);
                return data;
            },
            /** Report the loader rows the client scan had available, bounded in size. */
            'loader-rows': () => {
                const data = { rows: options.loaderRows?.() ?? [] };
                assertResponseBudget('loader-rows', data, maxResponseBytes);
                return data;
            },
            /** Return one entry's bundle bytes, read boundedly from disk. */
            'module-source': async (args) => {
                const id = requiredString(args, 'id');
                const path = modules().clientPath(id);
                if (path === undefined) {
                    throw new BridgeFailure('args/invalid', `no client bundle is composed for ${id}`);
                }
                let head;
                let totalExceeded;
                try {
                    const read = await readBoundedFile(path, maxModuleBytes);
                    head = read.head;
                    totalExceeded = read.totalExceeded;
                }
                catch (error) {
                    throw new BridgeFailure('provider/unavailable', `cannot read the bundle for ${id}: ${error.message}`);
                }
                const aligned = totalExceeded ? trimTrailingIncompleteUtf8(head) : head;
                return {
                    id,
                    path,
                    bytes: aligned.byteLength,
                    complete: !totalExceeded,
                    sha256: createHash('sha256').update(aligned).digest('hex'),
                    source: aligned.toString('utf8'),
                };
            },
            /** Return one package's locale dictionary with BCP-47 fallback and size caps. */
            locale: async (args) => {
                const namespace = requiredString(args, 'namespace');
                const requested = optionalLocale(args, 'locale') ?? 'en';
                const bundlePath = modules().clientPath(namespace);
                if (bundlePath === undefined) {
                    throw new BridgeFailure('args/invalid', `no client package is composed for ${namespace}`);
                }
                // A client bundle lives at <package>/lib/client.js; its dictionaries sit
                // beside the package manifest, one directory above `lib`.
                const packageRoot = resolve(dirname(bundlePath), '..');
                const dictionaries = new Map();
                const oversizedTags = new Set();
                for (const rawTag of options.localeTags) {
                    const tag = rawTag.trim().replaceAll('_', '-');
                    if (!SAFE_LOCALE_TAG.test(tag))
                        continue;
                    const result = await readDictionary(join(packageRoot, 'locale', `${tag}.json`), maxLocaleBytes);
                    if (result === 'oversized') {
                        oversizedTags.add(tag);
                        continue;
                    }
                    if (result !== undefined)
                        dictionaries.set(tag, result);
                }
                if (dictionaries.size === 0) {
                    if (oversizedTags.size > 0) {
                        throw new BridgeFailure('budget/exceeded', `${namespace} locale dictionary exceeds the ${maxLocaleBytes}-byte ceiling`);
                    }
                    throw new BridgeFailure('provider/unavailable', `${namespace} publishes no locale dictionary`);
                }
                const allKnownTags = [...dictionaries.keys(), ...oversizedTags];
                const chosen = selectLocaleTag(requested, allKnownTags);
                if (oversizedTags.has(chosen)) {
                    throw new BridgeFailure('budget/exceeded', `${namespace} locale "${chosen}" exceeds the ${maxLocaleBytes}-byte ceiling`);
                }
                const available = [...dictionaries.keys()];
                const data = {
                    namespace,
                    locale: chosen,
                    available,
                    dictionary: dictionaries.get(chosen) ?? {},
                };
                assertResponseBudget('locale', data, maxResponseBytes);
                return data;
            },
        },
    };
}
/**
 * Read one locale dictionary file boundedly, flattening nested groups into dotted keys.
 * @param path - absolute dictionary path.
 * @param maxBytes - maximum raw file bytes allowed.
 * @returns the flat dictionary, `'oversized'` when over budget, or undefined when absent/unparsable.
 */
async function readDictionary(path, maxBytes) {
    let text;
    try {
        const { head, totalExceeded } = await readBoundedFile(path, maxBytes);
        if (totalExceeded)
            return 'oversized';
        text = head.toString('utf8');
    }
    catch {
        // A missing dictionary is an ordinary absence: the package simply does not
        // publish this tag.
        return undefined;
    }
    let parsed;
    try {
        parsed = JSON.parse(text);
    }
    catch {
        // A malformed dictionary is not usable data; reporting it as absent keeps
        // the remaining tags readable.
        return undefined;
    }
    const flat = {};
    const counter = { entries: 0, exceeded: false };
    flatten(parsed, '', flat, 0, counter);
    if (counter.exceeded)
        return 'oversized';
    return flat;
}
const MAX_FLATTEN_DEPTH = 32;
/** Flatten nested locale groups into `group.key` entries, keeping leaf strings only. */
function flatten(value, prefix, out, depth, counter) {
    if (depth > MAX_FLATTEN_DEPTH || counter.exceeded)
        return;
    if (typeof value === 'string') {
        if (prefix !== '') {
            counter.entries += 1;
            if (counter.entries > MAX_LOCALE_ENTRIES) {
                counter.exceeded = true;
                return;
            }
            Object.defineProperty(out, prefix, {
                value,
                enumerable: true,
                configurable: true,
                writable: true,
            });
        }
        return;
    }
    if (typeof value !== 'object' || value === null || Array.isArray(value))
        return;
    for (const [key, child] of Object.entries(value)) {
        if (counter.exceeded)
            return;
        if (FORBIDDEN_KEYS.has(key))
            continue;
        const nextKey = prefix === '' ? key : `${prefix}.${key}`;
        if (typeof child === 'string') {
            counter.entries += 1;
            if (counter.entries > MAX_LOCALE_ENTRIES) {
                counter.exceeded = true;
                return;
            }
            Object.defineProperty(out, nextKey, {
                value: child,
                enumerable: true,
                configurable: true,
                writable: true,
            });
        }
        else if (typeof child === 'object' && child !== null && !Array.isArray(child)) {
            flatten(child, nextKey, out, depth + 1, counter);
        }
    }
}
