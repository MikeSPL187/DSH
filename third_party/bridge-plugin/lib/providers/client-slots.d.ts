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
import { type Provider } from '../protocol/provider.ts';
import type { SlotRegistration } from '../protocol/types.ts';
import { DEFAULT_RENDER_BUDGET, type RenderBudget } from '../slots/render-tree.ts';
import type { ClientModulesFace } from './client-assets.ts';
/**
 * Bounded least-recently-used cache backed by JavaScript `Map` insertion order.
 */
export declare class LruCache<K, V> {
    private readonly entries;
    readonly maxEntries: number;
    constructor(maxEntries: number);
    get size(): number;
    has(key: K): boolean;
    get(key: K): V | undefined;
    set(key: K, value: V): void;
    delete(key: K): boolean;
    clear(): void;
    keys(): IterableIterator<K>;
}
/** `client-slots` configuration. */
export interface ClientSlotsOptions {
    /** Resolve the client-modules service, or undefined when absent. */
    readonly clientModules: () => ClientModulesFace | undefined;
    /** Entry ids to scan from the boot graph, in order. Empty means every composed entry. */
    readonly entryIds: readonly string[];
    /** Ceilings applied to one render call. */
    readonly renderBudget: RenderBudget;
    /** Largest `size` an `icon-svg` call may request. */
    readonly maxIconSize: number;
    /** Coordinate space the client's icons are authored in. */
    readonly iconViewBox: string;
    /** Absolute path of the Host installation's `node_modules`, or undefined when unknown. */
    readonly installModules?: () => string | undefined;
    /** Directories whose packages may ship a `lib/client.js` client half. */
    readonly clientRoots?: () => readonly string[];
    /**
     * Whether scanning `clientRoots` on disk is enabled.
     *
     * Strictly opt-in (`false` by default): when disabled, the provider does not
     * walk `clientRoots` on disk and only inspects explicitly composed boot-graph
     * entries or the official roster.
     */
    readonly clientBundleScan?: boolean;
    /**
     * Deprecated legacy switch for `node:vm` execution.
     *
     * Untrusted bundle execution in `node:vm` is disabled unconditionally for
     * security; passing `true` never executes JavaScript and only emits a warning.
     */
    readonly executeBundles?: boolean;
    /** How many client bundles one request may scan (unused when static scan runs). */
    readonly maxClientBundles?: number;
    /** Optional override for bounded LRU cache capacity (defaults to 64/128). */
    readonly maxCacheEntries?: number;
    /** Locale tags to read the official roster's text with, preferred first. */
    readonly localeTags?: readonly string[];
    /**
     * Push one transient message toward the phone. `dispatch` uses it to confirm
     * an interaction reached the Host, and to surface the requested refresh so
     * the client re-pulls the component tree.
     */
    readonly notify?: (kind: 'toast' | 'client/refresh', text: string) => void;
    /**
     * Deliver one UI event to a plugin through the Host event bus
     * (`ctx.emit('ui/<componentId>/<event>', payload)`), so a plugin that
     * listens with `ctx.on` learns about the interaction.
     */
    readonly emit?: (event: string, payload: Readonly<Record<string, unknown>>) => void;
    /**
     * Run the action a native control reported, when the plugin registered one.
     */
    readonly runAction?: (componentId: string, actionId: string, payload: Readonly<Record<string, unknown>>) => Promise<boolean>;
}
/**
 * Build the `client-slots` provider.
 * @param options - service accessor, entry selection, and budgets.
 * @returns the provider to register.
 */
export declare function createClientSlotsProvider(options: ClientSlotsOptions): Provider;
/** Re-exported so the plugin assembly can share one budget default. */
export { DEFAULT_RENDER_BUDGET };
/**
 * Remove the duplicate registrations one bundle contributes through more than one root.
 */
export declare function dedupeRegistrations(registrations: readonly SlotRegistration[]): SlotRegistration[];
