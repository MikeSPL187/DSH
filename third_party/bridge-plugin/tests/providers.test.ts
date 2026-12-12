/**
 * Provider behavior: what each of the four providers answers from a Host-like
 * composition, including the failure it reports when its service is absent.
 */

import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { after, test } from 'node:test'
import { mkdir, mkdtemp, rm, stat, symlink, utimes, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createClientAssetsProvider } from '../src/providers/client-assets.ts'
import { createClientSlotsProvider, dedupeRegistrations, LruCache } from '../src/providers/client-slots.ts'
import { createHostSlotsProvider } from '../src/providers/host-slots.ts'
import { createPackageInventoryProvider } from '../src/providers/package-inventory.ts'
import { createRpcProvider } from '../src/providers/rpc.ts'
import { createSettingsProvider } from '../src/providers/settings.ts'
import { BridgeFailure, type WarningSink } from '../src/protocol/provider.ts'
import { firstString, localizedString, readPath } from '../src/protocol/json.ts'
import { createEchoGateway, createFixtureComposition } from './fixtures.ts'
import { createEventQueue } from '../src/events.ts'
import { createEventsProvider } from '../src/providers/events.ts'
import { createNativePluginsProvider } from '../src/providers/native-plugins.ts'

/** A warning sink that records what a provider reported. */
function sink(): WarningSink & { readonly messages: string[] } {
  const messages: string[] = []
  return { messages, warn: (message: string) => { messages.push(message) } }
}

const cleanup: (() => Promise<void>)[] = []
after(async () => {
  for (const dispose of cleanup) await dispose()
})

test('client-assets/boot-graph reports the graph the shell receives', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['zh', 'en'],
    clientModules: () => fixture.clientModules,
  })
  const data = await provider.ops['boot-graph']!({}, sink())
  assert.deepEqual(data, {
    rev: 'rev-1',
    release: { version: '0.2.1-rc.2', commit: 'deadbeef' },
    entries: [
      { id: 'sample-plugin', url: 'plugins/??sample-plugin/client.js&rev=abc123', rev: 'abc123', immediately: true },
      { id: 'not-on-disk', url: 'plugins/??not-on-disk/client.js&rev=def456', rev: 'def456' },
    ],
    batches: [{ phase: 'bootstrap', url: 'plugins/??x', rev: 'abc123', entries: ['sample-plugin'] }],
  })
})

test('client-assets/boot-graph reports provider/unavailable without a registry', async () => {
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['en'],
    clientModules: () => undefined,
  })
  await assert.rejects(
    async () => provider.ops['boot-graph']!({}, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'provider/unavailable',
  )
})

test('client-assets/module-source bounds the bytes it returns and digests them', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const full = createClientAssetsProvider({
    maxModuleBytes: 64 * 1024,
    localeTags: ['en'],
    clientModules: () => fixture.clientModules,
  })
  const complete = await full.ops['module-source']!({ id: 'sample-plugin' }, sink()) as {
    bytes: number
    complete: boolean
    sha256: string
    source: string
  }
  assert.equal(complete.complete, true)
  assert.equal(complete.source.length > 0, true)
  assert.match(complete.sha256, /^[0-9a-f]{64}$/)

  const truncated = createClientAssetsProvider({
    maxModuleBytes: 40,
    localeTags: ['en'],
    clientModules: () => fixture.clientModules,
  })
  const head = await truncated.ops['module-source']!({ id: 'sample-plugin' }, sink()) as {
    bytes: number
    complete: boolean
    sha256: string
  }
  assert.equal(head.bytes, 40)
  assert.equal(head.complete, false)
  assert.notEqual(head.sha256, complete.sha256)
})

test('client-assets/module-source refuses an id the graph does not compose', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['en'],
    clientModules: () => fixture.clientModules,
  })
  await assert.rejects(
    async () => provider.ops['module-source']!({ id: 'not-on-disk' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('client-assets/locale flattens nested groups and honors the requested tag', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['zh', 'en'],
    clientModules: () => fixture.clientModules,
  })
  const zh = await provider.ops.locale!({ namespace: 'sample-plugin', locale: 'zh' }, sink())
  assert.deepEqual(zh, {
    namespace: 'sample-plugin',
    locale: 'zh',
    available: ['zh', 'en'],
    dictionary: { 'meta.title': '示例插件', panel: '示例', 'nested.label': '嵌套标签' },
  })
  const fallback = await provider.ops.locale!({ namespace: 'sample-plugin', locale: 'fr' }, sink()) as {
    locale: string
  }
  assert.equal(fallback.locale, 'en')
})

test('package-inventory/bundles passes meta.icon and rows through untouched', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createPackageInventoryProvider({
    pluginManager: () => fixture.pluginManager,
    pluginInventory: () => fixture.pluginInventory,
  })
  const data = await provider.ops.bundles!({}, sink()) as {
    managementAvailable: boolean
    bundles: Record<string, unknown>[]
  }
  assert.equal(data.managementAvailable, true)
  assert.deepEqual(data.bundles[0], {
    name: 'sample-plugin',
    profileRoot: false,
    pinned: false,
    order: 4,
    hidden: false,
    market: false,
    locked: false,
    official: false,
    optional: false,
    removable: true,
    enabled: true,
    installed: true,
    availability: 'profile',
    version: '1.2.3',
    title: 'Sample plugin',
    description: 'A sample',
    icon: 'data:image/png;base64,AAAA',
    rows: [{ rowId: 'sample-row', moduleName: 'sample-plugin', entryId: 'include:sample-row', enabled: false, title: 'Row title' }],
  })
  assert.deepEqual(data.bundles[1], {
    name: 'broken-plugin',
    profileRoot: false,
    pinned: false,
    order: 4,
    hidden: false,
    market: false,
    locked: false,
    official: true,
    optional: true,
    removable: false,
    enabled: false,
    installed: false,
    availability: 'missing',
    errorCode: 'not-bundle',
    rows: [],
  })
})

test('package-inventory/bundles narrows to one name when asked', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createPackageInventoryProvider({
    pluginManager: () => fixture.pluginManager,
    pluginInventory: () => fixture.pluginInventory,
  })
  const data = await provider.ops.bundles!({ name: 'broken-plugin' }, sink()) as {
    bundles: { name: string }[]
  }
  assert.deepEqual(data.bundles.map(bundle => bundle.name), ['broken-plugin'])
})

test('package-inventory/rows reports the Loader inventory', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createPackageInventoryProvider({
    pluginManager: () => fixture.pluginManager,
    pluginInventory: () => fixture.pluginInventory,
  })
  const data = await provider.ops.rows!({}, sink()) as { rows: Record<string, unknown>[] }
  assert.deepEqual(data.rows, [
    {
      entryId: 'sample-plugin',
      moduleName: 'sample-plugin',
      enabled: true,
      fiberPhase: 'active',
      title: 'Sample plugin',
      icon: 'data:image/png;base64,BBBB',
    },
    { entryId: 'silent', moduleName: 'silent', enabled: false, fiberPhase: null },
    { entryId: 'include:sample-row', moduleName: 'sample-plugin', enabled: false, fiberPhase: 'active' },
  ])
})

test('package-inventory/meta-icon resolves a bundle first and a row second', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createPackageInventoryProvider({
    pluginManager: () => fixture.pluginManager,
    pluginInventory: () => fixture.pluginInventory,
  })
  assert.deepEqual(
    await provider.ops['meta-icon']!({ name: 'sample-plugin' }, sink()),
    { name: 'sample-plugin', icon: 'data:image/png;base64,AAAA' },
  )
  assert.deepEqual(
    await provider.ops['meta-icon']!({ name: 'silent' }, sink()),
    { name: 'silent', icon: null },
  )
  await assert.rejects(
    async () => provider.ops['meta-icon']!({ name: 'absent' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('package-inventory reports provider/unavailable with no manager', async () => {
  const provider = createPackageInventoryProvider({
    pluginManager: () => undefined,
    pluginInventory: () => undefined,
  })
  await assert.rejects(
    async () => provider.ops.bundles!({}, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'provider/unavailable',
  )
  await assert.rejects(
    async () => provider.ops.rows!({}, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'provider/unavailable',
  )
})

test('client-slots/list captures composed bundle registrations statically without VM execution', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    localeTags: ['en'],
  })
  const data = await provider.ops.list!({}, sink()) as {
    registrations: Record<string, unknown>[]
    emptySlots: string[]
  }
  assert.deepEqual(data.registrations, [
    {
      slot: 'plugins.item',
      id: 'sample-two',
      order: 5,
      label: 'Sample Two',
      package: 'sample-plugin',
      placement: 'plugins.item',
      origin: 'static',
      render: { kind: 'component', componentId: 'sample-plugin#sample-two' },
    },
    {
      slot: 'plugins.item',
      id: 'sample-one',
      order: 10,
      label: 'Sample One',
      package: 'sample-plugin',
      placement: 'plugins.item',
      origin: 'static',
      locale: 'sample',
      render: { kind: 'component', componentId: 'sample-plugin#sample-one' },
    },
    {
      slot: 'sample.factory',
      id: 'sample-factory',
      label: 'Sample plugin',
      package: 'sample-plugin',
      // An unmapped slot stays visible under `other` instead of being dropped.
      placement: 'other',
      origin: 'static',
      render: { kind: 'factory', componentId: 'sample-plugin#sample-factory' },
    },
  ])
  assert.deepEqual(data.emptySlots, [])
})

test('client-slots/list narrows to one slot and preserves registerFactory kind', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    localeTags: ['en'],
  })
  const data = await provider.ops.list!({ slot: 'sample.factory' }, sink()) as {
    slot: string
    registrations: { slot: string; render: { kind: string } }[]
  }
  assert.equal(data.slot, 'sample.factory')
  assert.equal(data.registrations.length, 1)
  assert.equal(data.registrations[0]!.render.kind, 'factory')
})

test('client-slots/describe returns one static registration or fails', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    localeTags: ['en'],
  })
  const described = await provider.ops.describe!({ slot: 'plugins.item', id: 'sample-one' }, sink()) as {
    label: string
  }
  assert.equal(described.label, 'Sample One')
  await assert.rejects(
    async () => provider.ops.describe!({ slot: 'plugins.item', id: 'absent' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('client-slots/render-tree fails closed with provider/unavailable because VM execution is disabled', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const warnings = sink()
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    executeBundles: true,
  })
  await assert.rejects(
    async () => provider.ops['render-tree']!({ componentId: 'sample-one', props: { view: 'summary' } }, warnings),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'provider/unavailable',
  )
  assert.ok(warnings.messages.some(message => message.includes('VM bundle execution is disabled')))
})

test('client-slots/icon-svg serves official artwork, returns null for static-only components, and blocks prototype keys', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 64,
    iconViewBox: '0 0 24 24',
  })
  // Official artwork is served without any VM execution.
  const official = await provider.ops['icon-svg']!({ componentId: 'shell', size: 4096 }, sink()) as {
    size: number
    svg: string | null
  }
  assert.equal(official.size, 64)
  assert.match(official.svg!, /^<svg /)

  // Non-official component returns null SVG (static extraction does not execute component code).
  const nonOfficial = await provider.ops['icon-svg']!({ componentId: 'sample-factory', size: 32 }, sink()) as {
    size: number
    svg: string | null
  }
  assert.equal(nonOfficial.size, 32)
  assert.equal(nonOfficial.svg, null)

  // Prototype keys must never resolve on OFFICIAL_ARTWORK.
  for (const protoKey of ['toString', 'constructor', '__proto__', 'valueOf', 'pkg#toString']) {
    const proto = await provider.ops['icon-svg']!({ componentId: protoKey, size: 24 }, sink()) as {
      svg: string | null
    }
    assert.equal(proto.svg, null, `prototype key "${protoKey}" must not return artwork`)
  }
})

test('client-slots never executes throwing or malicious bundle JS even if executeBundles:true is passed', async () => {
  const fixture = await createFixtureComposition({
    bundleId: 'broken-plugin',
    bundleSource: `
globalThis.__dsh_should_not_run = true;
window.__ModuleLoader__.load({ id: "broken-plugin", factory: () => ({
  name: "broken-plugin", apply: () => { throw new Error("apply exploded") },
}) });
`,
  })
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const warnings = sink()
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    executeBundles: true,
  })
  const data = await provider.ops.list!({}, warnings) as { registrations: unknown[] }
  assert.deepEqual(data.registrations, [])
  assert.equal((globalThis as Record<string, unknown>).__dsh_should_not_run, undefined)
  assert.ok(warnings.messages.some(message => message.includes('VM bundle execution is disabled')))
})

test('rpc/invoke reaches an allowlisted method and refuses everything else', async () => {
  const gateway = createEchoGateway()
  const provider = createRpcProvider({
    gateway: () => gateway,
    allowlist: [{ namespace: 'settings', method: 'describe' }],
    maxResultBytes: 4096,
    timeoutMs: 1_000,
    peer: undefined,
  })
  const data = await provider.ops.invoke!(
    { namespace: 'settings', method: 'describe', args: { scope: 'all' } },
    sink(),
  )
  assert.deepEqual(data, { namespace: 'settings', method: 'describe', result: { echoed: { scope: 'all' } } })
  assert.deepEqual(gateway.calls, [{ namespace: 'settings', method: 'describe', args: { scope: 'all' } }])

  await assert.rejects(
    async () => provider.ops.invoke!({ namespace: 'settings', method: 'write' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('rpc/invoke refuses every call when the allowlist is empty', async () => {
  const provider = createRpcProvider({
    gateway: () => createEchoGateway(),
    allowlist: [],
    maxResultBytes: 4096,
    timeoutMs: 1_000,
    peer: undefined,
  })
  await assert.rejects(
    async () => provider.ops.invoke!({ namespace: 'settings', method: 'describe' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'provider/unavailable',
  )
})

test('rpc/invoke refuses a result above the byte ceiling', async () => {
  const provider = createRpcProvider({
    gateway: () => ({ invoke: async () => ({ payload: 'x'.repeat(2048) }) }),
    allowlist: [{ namespace: 'settings', method: 'describe' }],
    maxResultBytes: 1024,
    timeoutMs: 1_000,
    peer: undefined,
  })
  await assert.rejects(
    async () => provider.ops.invoke!({ namespace: 'settings', method: 'describe' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'budget/exceeded',
  )
})

/**
 * A compiled client bundle whose label is a thunk over the copy tables it ships.
 *
 * This is the shape the real subscription plugin uses (`label: () => t("nav")` +
 * `ctx.locale.register(NS, { zh, en })`), with no `locale/` directory on disk.
 */
const INLINE_LOCALE_BUNDLE = `(() => { window.__ModuleLoader__.load({ id: '@deepseek-ai/dsh-client-labelled#lib/client.js', factory: (require) => {
var jsx = require('react/jsx-runtime').jsx;
const en = { nav: 'Subscriptions', intro: 'i', connect: 'Connect', edit: 'Edit', cancel: 'Cancel', close: 'Close' };
const zh = { nav: '订阅', intro: 'i', connect: '连接', edit: '编辑', cancel: '取消', close: '关闭' };
function Section() { return jsx('div', {}); }
return { apply(ctx) {
  ctx.locale.register('settings.subscriptions', { zh, en });
  const t = ctx.locale.bind('settings.subscriptions');
  ctx.slots.register({ name: 'settings.section', id: 'subscriptions', order: 92, label: () => t('nav') }, Section);
  ctx.slots.register({ name: 'conversation.composer.dock', id: 'subscription-usage', order: 10 }, Section);
} };
} }); })();`

/** One registration row as the wire carries it. */
interface LabelledRow {
  id?: string
  label?: string
  labelKey?: string
  origin?: string
  package?: string
  render?: { componentId: string }
}

/** A `client-slots` provider over one bundle on disk, never executing it. */
async function labelledSlots(): Promise<{ provider: ReturnType<typeof createClientSlotsProvider>; root: string }> {
  const fixture = await createFixtureComposition({
    bundleSource: INLINE_LOCALE_BUNDLE,
    bundleId: '@deepseek-ai/dsh-client-labelled',
  })
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    // No composed entry graph: the static read is the phone's only source.
    clientModules: () => undefined,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    clientBundleScan: true,
    clientRoots: () => [join(fixture.root, 'node_modules')],
    // The Host's own preference: English. A request may override it.
    localeTags: ['en'],
  })
  return { provider, root: fixture.root }
}

test('client-slots/list resolves a thunk label from the bundle inline dictionaries', async () => {
  const { provider } = await labelledSlots()
  const list = async (args: Record<string, unknown> = {}): Promise<LabelledRow[]> => {
    const data = await provider.ops.list!({ slot: 'settings.section', ...args }, sink()) as {
      registrations: LabelledRow[]
    }
    return data.registrations
  }

  const zh = await list({ locale: 'zh-Hans-CN' })
  assert.deepEqual(zh.map(({ id, label, labelKey }) => ({ id, label, labelKey })), [
    // The registration id is unchanged; only the label is localized.
    { id: 'subscriptions', label: '订阅', labelKey: 'nav' },
  ])
  assert.equal(zh[0]!.origin, 'static')
  assert.equal(zh[0]!.package, '@deepseek-ai/dsh-client-labelled')

  const en = await list({ locale: 'en-US' })
  assert.equal(en[0]!.label, 'Subscriptions')

  // No `locale` arg: the Host's configured tags decide.
  const hostDefault = await list()
  assert.equal(hostDefault[0]!.label, 'Subscriptions')

  // The second registration declares no label at all. This fixture package ships a
  // `locale/<tag>.json`, whose `meta.title` is the documented last resort; a package
  // without one (the real subscription plugin) keeps the id instead.
  const chip = await provider.ops.list!({ slot: 'conversation.composer.dock' }, sink()) as {
    registrations: LabelledRow[]
  }
  assert.deepEqual(chip.registrations.map(({ id, label }) => ({ id, label })), [
    { id: 'subscription-usage', label: 'Sample plugin' },
  ])
})

test('client-slots/describe resolves the same label for a requested locale', async () => {
  const { provider } = await labelledSlots()
  const zh = await provider.ops.describe!(
    { slot: 'settings.section', id: 'subscriptions', locale: 'zh' },
    sink(),
  ) as LabelledRow
  assert.equal(zh.label, '订阅')
  assert.equal(zh.labelKey, 'nav')
  const en = await provider.ops.describe!(
    { slot: 'settings.section', id: 'subscriptions', locale: 'en' },
    sink(),
  ) as LabelledRow
  assert.equal(en.label, 'Subscriptions')
  // A malformed locale is refused rather than silently ignored.
  await assert.rejects(
    async () => provider.ops.describe!(
      { slot: 'settings.section', id: 'subscriptions', locale: 'zh CN' },
      sink(),
    ),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

/** Stage the labelled bundle under `<root>/<package>/lib/client.js` plus its manifest. */
async function stageLabelledBundle(root: string, packageName = 'dsh-plugin-labelled'): Promise<void> {
  const dir = join(root, 'node_modules', packageName)
  await mkdir(join(dir, 'lib'), { recursive: true })
  await writeFile(join(dir, 'package.json'), JSON.stringify({ name: packageName, dsh: { client: {} } }), 'utf8')
  await writeFile(join(dir, 'lib', 'client.js'), INLINE_LOCALE_BUNDLE, 'utf8')
}

/** A provider over several roots, as the phone Host locates its `node_modules`. */
function providerOverRoots(roots: readonly string[], clientBundleScan = true): ReturnType<typeof createClientSlotsProvider> {
  return createClientSlotsProvider({
    clientModules: () => undefined,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    clientBundleScan,
    clientRoots: () => [...roots],
    localeTags: ['en'],
  })
}

test('dedupeRegistrations keeps one row per contribution identity, first occurrence wins', () => {
  const rows = [
    { slot: 'settings.section', id: 'subscriptions', package: 'pkg', label: '订阅', labelKey: 'nav' },
    // The same contribution found through another root.
    { slot: 'settings.section', id: 'subscriptions', package: 'pkg', label: 'Subscriptions', labelKey: 'nav' },
    // A different package's same id is a different contribution.
    { slot: 'settings.section', id: 'subscriptions', package: 'other-pkg' },
    // A keyed slot identifies by its key when it has no id.
    { slot: 'plugins.item', key: 'archive-sessions', package: 'archive-plugin' },
    { slot: 'plugins.item', key: 'archive-sessions', package: 'archive-plugin', label: '归档会话' },
    // An id is a separate identity from a key, so this one is kept.
    { slot: 'plugins.item', id: 'archived-sessions', package: 'archive-plugin' },
  ]
  const unique = dedupeRegistrations(rows)
  assert.deepEqual(
    unique.map(row => `${row.slot}|${row.id ?? row.key ?? ''}|${row.package}`),
    [
      'settings.section|subscriptions|pkg',
      'settings.section|subscriptions|other-pkg',
      'plugins.item|archive-sessions|archive-plugin',
      'plugins.item|archived-sessions|archive-plugin',
    ],
  )
  // The install-first copy supplies the row, including its localized label.
  assert.equal(unique[0]!.label, '订阅')
})

test('client-slots/list returns one row per contribution when two roots hold the same bundle', async () => {
  const first = await mkdtemp(join(tmpdir(), 'bridge-roots-a-'))
  const second = await mkdtemp(join(tmpdir(), 'bridge-roots-b-'))
  cleanup.push(() => rm(first, { recursive: true, force: true }))
  cleanup.push(() => rm(second, { recursive: true, force: true }))
  await stageLabelledBundle(first)
  await stageLabelledBundle(second)
  const provider = providerOverRoots([join(first, 'node_modules'), join(second, 'node_modules')])

  const sections = await provider.ops.list!({ slot: 'settings.section', locale: 'zh-Hans-CN' }, sink()) as {
    registrations: LabelledRow[]
  }
  // This is the deployed bug: the phone listed "归档会话" three times because every
  // contribution arrived once per root.
  assert.equal(sections.registrations.length, 1)
  assert.equal(sections.registrations[0]!.label, '订阅')

  // Every contribution in the bundle appears exactly once, not once per root.
  const all = await provider.ops.list!({}, sink()) as { registrations: LabelledRow[] }
  assert.deepEqual(
    all.registrations.map(row => `${row.slot}/${row.id ?? ''}`),
    ['conversation.composer.dock/subscription-usage', 'settings.section/subscriptions'],
  )
})

test('client-slots/list collapses a bundle reached through a symlinked root', async (t) => {
  const first = await mkdtemp(join(tmpdir(), 'bridge-link-a-'))
  const second = await mkdtemp(join(tmpdir(), 'bridge-link-b-'))
  cleanup.push(() => rm(first, { recursive: true, force: true }))
  await stageLabelledBundle(first)
  const linkedModules = join(second, 'node_modules')
  const linkedPackage = join(linkedModules, 'dsh-plugin-labelled')
  await mkdir(linkedModules, { recursive: true })
  cleanup.push(async () => {
    // Unlink first: a recursive remove that walks through the link would touch the
    // authoritative copy.
    await rm(linkedPackage, { force: true })
    await rm(second, { recursive: true, force: true })
  })
  try {
    // A junction needs no elevation on Windows; POSIX ignores the type argument.
    await symlink(join(first, 'node_modules', 'dsh-plugin-labelled'), linkedPackage, 'junction')
  } catch (error) {
    // A sandbox that forbids links cannot reproduce this shape; the two-roots test
    // above still covers the identity dedupe that is mandatory either way.
    t.skip(`symlinks unavailable: ${(error as Error).message}`)
    return
  }
  const provider = providerOverRoots([join(first, 'node_modules'), linkedModules])
  const all = await provider.ops.list!({ slot: 'settings.section' }, sink()) as {
    registrations: LabelledRow[]
  }
  assert.equal(all.registrations.length, 1)
  assert.equal(all.registrations[0]!.id, 'subscriptions')
})

test('client-slots/list falls back to the official roster when the graph composes nothing', async () => {
  // A prebuilt web client composes no entry graph, so plugins.item would be empty
  // even though the page has an Official group. The roster's text comes from the
  // installed packages' own locale files, never from strings inside the bridge.
  const root = await mkdtemp(join(tmpdir(), 'bridge-official-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  const modules = join(root, 'node_modules')
  for (const [pkg, title, description] of [
    ['dsh-client-ui-settings-agent-loop', '智能体运行设置', '配置同时执行的工具调用数量上限。'],
    ['dsh-client-ui-settings-shell', '命令执行设置', '配置命令执行超时和输出长度上限。'],
  ] as const) {
    const locale = join(modules, '@deepseek-ai', pkg, 'locale')
    await mkdir(locale, { recursive: true })
    await writeFile(join(locale, 'zh.json'), JSON.stringify({ meta: { title, description } }))
  }

  const provider = createClientSlotsProvider({
    // A prebuilt web client: the service exists, its graph is simply empty.
    clientModules: () => ({
      graph: () => ({ rev: 'empty', entries: [], batches: [] }),
      clientPath: () => undefined,
    }),
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    installModules: () => modules,
    localeTags: ['zh'],
  })
  const warningSink = sink()
  const data = await provider.ops.list!({ slot: 'plugins.item' }, warningSink) as {
    registrations: { id?: string; label?: string; order?: number; package?: string }[]
  }

  assert.deepEqual(data.registrations.map(({ id, label, order }) => ({ id, label, order })), [
    { id: 'agent-loop', label: '智能体运行设置', order: 30 },
    { id: 'shell', label: '命令执行设置', order: 40 },
  ])
  // The two packages that are not installed contribute nothing.
  assert.ok(warningSink.messages.some(message => message.includes('subagent')))

  const shell = data.registrations.find(registration => registration.id === 'shell')!
  assert.equal(shell.package, '@deepseek-ai/dsh-client-ui-settings-shell')

  // Artwork is available by the same id the registration carries.
  const icon = await provider.ops['icon-svg']!({ componentId: 'shell', size: 36 }, sink()) as { svg: string }
  assert.match(icon.svg, /^<svg viewBox="0 0 36 36"/)
})

test('client-slots/list prefers real registrations over the official roster', async () => {
  const fixture = await createFixtureComposition()
  cleanup.push(() => rm(fixture.root, { recursive: true, force: true }))
  const provider = createClientSlotsProvider({
    clientModules: () => fixture.clientModules,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    installModules: () => fixture.root,
    localeTags: ['zh'],
  })
  const data = await provider.ops.list!({ slot: 'plugins.item' }, sink()) as {
    registrations: { id?: string }[]
  }
  assert.deepEqual(data.registrations.map(registration => registration.id), ['sample-two', 'sample-one'])
})

test('host-slots lists plugin-declared settings pages with their own titles', async () => {
  const provider = createHostSlotsProvider({
    settings: () => ({
      // Two active namespaces; the second has no Loader row meta, so it falls back
      // to the namespace instead of disappearing.
      describe: () => [{ ns: 'agent-loop' }, { ns: 'orphan-ns' }],
    }),
    pluginInventory: () => ({
      list: async () => ({
        entries: [
          {
            entryId: 'agent-loop',
            moduleName: '@deepseek-ai/dsh-client-ui-settings-agent-loop',
            enabled: true,
            meta: { title: { zh: '智能体循环', en: 'Agent loop' }, description: { zh: '控制派发方式' } },
          },
        ],
      }),
    }),
    localeTags: ['zh'],
  })
  const data = await provider.ops.list!({}, sink()) as {
    surfaces: { slot: string; id: string; title: string; description?: string; module?: string }[]
  }
  assert.deepEqual(data.surfaces, [
    {
      slot: 'settings.page',
      id: 'agent-loop',
      title: '智能体循环',
      description: '控制派发方式',
      module: '@deepseek-ai/dsh-client-ui-settings-agent-loop',
    },
    { slot: 'settings.page', id: 'orphan-ns', title: 'orphan-ns' },
  ])
})

test('host-slots reports no surfaces when the composition has no settings service', async () => {
  const provider = createHostSlotsProvider({ settings: () => undefined, pluginInventory: () => undefined })
  const data = await provider.ops.list!({}, sink()) as { surfaces: unknown[] }
  assert.deepEqual(data.surfaces, [])
})

test('events drain delivers each toast once and keeps only the newest few', async () => {
  const queue = createEventQueue()
  for (let index = 0; index < 20; index += 1) queue.push('toast', `m${index}`)
  const provider = createEventsProvider({ drain: () => queue.drain() })
  const first = await provider.ops.pending!({}, sink()) as { events: { text: string; seq: number }[] }
  // The cap keeps the queue bounded: a stale toast is not worth replaying.
  assert.equal(first.events.length, 16)
  assert.equal(first.events.at(-1)!.text, 'm19')
  const second = await provider.ops.pending!({}, sink()) as { events: unknown[] }
  assert.deepEqual(second.events, [])
})

test('client-slots/dispatch re-broadcasts the event and queues a refresh', async () => {
  const queue = createEventQueue()
  const emitted: { name: string; payload: unknown }[] = []
  const provider = createClientSlotsProvider({
    clientModules: () => undefined,
    entryIds: [],
    renderBudget: { maxDepth: 16, maxNodes: 500, maxBytes: 64 * 1024 },
    maxIconSize: 256,
    iconViewBox: '0 0 24 24',
    notify: (kind, text) => { queue.push(kind, text) },
    emit: (name, payload) => { emitted.push({ name, payload }) },
  })
  const answer = await provider.ops.dispatch!(
    { componentId: 'sample-plugin#sample-page', event: 'press', payload: { id: 'login' } },
    sink(),
  ) as { ok: boolean }
  assert.equal(answer.ok, true)
  assert.deepEqual(emitted, [{ name: 'ui/sample-plugin#sample-page/press', payload: { id: 'login' } }])
  const pending = queue.drain()
  assert.equal(pending.length, 1)
  assert.equal(pending[0]!.kind, 'client/refresh')
  assert.equal(pending[0]!.text, 'sample-plugin#sample-page')
  await assert.rejects(
    async () => provider.ops.dispatch!({ componentId: 'x#y', event: 'explode' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('native-plugins/list answers every declared native companion', async () => {
  const provider = createNativePluginsProvider({
    companions: {
      list: () => [
        { pluginId: 'changfenhuang.kimi-oauth', name: 'Kimi 登录', apiVersion: 1, minAppVersion: 12, capabilities: ['openUrl', 'storage'] },
        { pluginId: 'no-native' },
      ],
    },
  })
  const answer = await provider.ops.list!({}, sink()) as { companions: { pluginId: string }[] }
  assert.deepEqual(answer.companions.map((c) => c.pluginId), ['changfenhuang.kimi-oauth', 'no-native'])
})

test('native-plugins/for finds one companion or answers null', async () => {
  const provider = createNativePluginsProvider({
    companions: {
      list: () => [
        { pluginId: 'changfenhuang.kimi-oauth', name: 'Kimi 登录', capabilities: ['openUrl'] },
      ],
    },
  })
  const hit = await provider.ops.for!({ pluginId: 'changfenhuang.kimi-oauth' }, sink()) as { companion: { name: string } | null }
  assert.equal(hit.companion?.name, 'Kimi 登录')
  const miss = await provider.ops.for!({ pluginId: 'plain-js-plugin' }, sink()) as { companion: unknown }
  assert.equal(miss.companion, null)
  const absent = await provider.ops.for!({}, sink()) as { companion: unknown }
  assert.equal(absent.companion, null)
})

test('native-plugins supports async companion sources', async () => {
  const provider = createNativePluginsProvider({
    companions: {
      list: async () => [
        { pluginId: 'async.companion', name: 'Async Companion', capabilities: ['storage'] },
      ],
    },
  })
  const listed = await provider.ops.list!({}, sink()) as { companions: { pluginId: string }[] }
  assert.deepEqual(listed.companions.map(c => c.pluginId), ['async.companion'])
  const found = await provider.ops.for!({ pluginId: 'async.companion' }, sink()) as { companion: { name: string } | null }
  assert.equal(found.companion?.name, 'Async Companion')
})

test('client-assets/locale flattens nested objects without top-level leaf strings and supports ru tag', async () => {
  const { mkdtemp, mkdir, writeFile } = await import('node:fs/promises')
  const { tmpdir } = await import('node:os')
  const { join } = await import('node:path')
  const root = await mkdtemp(join(tmpdir(), 'dsh-bridge-locale-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  await mkdir(join(root, 'lib'), { recursive: true })
  await mkdir(join(root, 'locale'), { recursive: true })
  await writeFile(join(root, 'lib', 'client.js'), 'export {}')
  await writeFile(join(root, 'locale', 'ru.json'), JSON.stringify({
    section: {
      nested: {
        title: 'Заголовок',
        subtitle: 'Подзаголовок',
      },
    },
  }))
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['zh', 'en', 'ru'],
    clientModules: () => ({
      graph: () => undefined,
      clientPath: (id) => (id === 'nested-plugin' ? join(root, 'lib', 'client.js') : undefined),
    }),
  })
  const ru = await provider.ops.locale!({ namespace: 'nested-plugin', locale: 'ru' }, sink()) as {
    locale: string
    available: string[]
    dictionary: Record<string, string>
  }
  assert.equal(ru.locale, 'ru')
  assert.deepEqual(ru.available, ['ru'])
  assert.deepEqual(ru.dictionary, {
    'section.nested.title': 'Заголовок',
    'section.nested.subtitle': 'Подзаголовок',
  })
})


test('settings/update blocks LOCKED_BUNDLES and system namespaces', async () => {
  const updates: { ns: string; patch: object; expectedRevision?: number }[] = []
  const provider = createSettingsProvider({
    settings: () => ({
      describe: () => [
        { ns: 'dsh-mobile-bridge-plugin', revision: 1 },
        { ns: 'include:dsh-mobile-bridge-plugin', revision: 1 },
        { ns: 'dsh-mobile-bridge-plugin#main', revision: 1 },
        { ns: '@deepseek-ai/dsh-base', revision: 1 },
        { ns: 'system', revision: 1 },
        { ns: 'system.security', revision: 1 },
        { ns: 'connection', revision: 1 },
        { ns: 'remote-access', revision: 1 },
        { ns: 'auth.session', revision: 1 },
        { ns: 'sandbox', revision: 1 },
        { ns: 'sandbox.policy', revision: 1 },
        { ns: 'plugin-manager', revision: 1 },
        { ns: 'loader.entries', revision: 1 },
      ],
      update: async (ns, patch, expectedRevision) => {
        updates.push({ ns, patch, expectedRevision })
      },
    }),
  })
  for (const ns of [
    'dsh-mobile-bridge-plugin',
    'include:dsh-mobile-bridge-plugin',
    'dsh-mobile-bridge-plugin#main',
    '@deepseek-ai/dsh-base',
    'system',
    'system.security',
    'connection',
    'remote-access',
    'auth.session',
    'sandbox',
    'sandbox.policy',
    'plugin-manager',
    'loader.entries',
  ]) {
    await assert.rejects(
      async () => provider.ops.update!({ ns, patch: { enabled: false }, expectedRevision: 1 }, sink()),
      (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
      `expected settings/update to block protected namespace "${ns}"`,
    )
  }
  assert.equal(updates.length, 0)
})

test('settings/update requires expectedRevision, rejects stale revisions and prototype keys, and accepts valid writes', async () => {
  const updates: { ns: string; patch: object; expectedRevision?: number }[] = []
  const provider = createSettingsProvider({
    settings: () => ({
      describe: () => [{ ns: 'agent-loop', revision: 4 }],
      update: async (ns, patch, expectedRevision) => {
        updates.push({ ns, patch, expectedRevision })
      },
    }),
  })

  // Missing expectedRevision -> rejected.
  await assert.rejects(
    async () => provider.ops.update!({ ns: 'agent-loop', patch: { maxConcurrency: 2 } }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )

  // Non-integer or negative expectedRevision -> rejected.
  for (const badRev of ['4', 4.5, -1, Number.NaN]) {
    await assert.rejects(
      async () => provider.ops.update!({ ns: 'agent-loop', patch: { maxConcurrency: 2 }, expectedRevision: badRev }, sink()),
      (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
    )
  }

  // Stale revision -> rejected with currentRevision detail.
  await assert.rejects(
    async () => provider.ops.update!({ ns: 'agent-loop', patch: { maxConcurrency: 2 }, expectedRevision: 3 }, sink()),
    (error: unknown) => error instanceof BridgeFailure
      && error.code === 'args/invalid'
      && (error.details as { currentRevision?: number })?.currentRevision === 4,
  )

  // Unknown namespace -> rejected.
  await assert.rejects(
    async () => provider.ops.update!({ ns: 'missing-plugin', patch: { a: 1 }, expectedRevision: 1 }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )

  // Prototype-polluting key in patch -> rejected.
  const evilPatch = JSON.parse('{"__proto__":{"polluted":true}}') as Record<string, unknown>
  await assert.rejects(
    async () => provider.ops.update!({ ns: 'agent-loop', patch: evilPatch, expectedRevision: 4 }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )

  // Matching expectedRevision on non-protected namespace -> succeeds.
  const ok = await provider.ops.update!(
    { ns: 'agent-loop', patch: { maxConcurrency: 3 }, expectedRevision: 4 },
    sink(),
  )
  assert.deepEqual(ok, { ns: 'agent-loop', updated: true })
  assert.deepEqual(updates, [{ ns: 'agent-loop', patch: { maxConcurrency: 3 }, expectedRevision: 4 }])
})

test('package-inventory/bundles forces locked bundles to removable:false', async () => {
  const provider = createPackageInventoryProvider({
    pluginManager: () => ({
      listBundles: async () => [{
        name: 'dsh-mobile-bridge-plugin',
        official: false,
        optional: true,
        removable: true,
        enabled: true,
        installed: true,
        availability: 'profile',
      }],
    }),
    pluginInventory: () => undefined,
  })
  const data = await provider.ops.bundles!({}, sink()) as {
    bundles: { name: string; locked: boolean; removable: boolean }[]
  }
  assert.equal(data.bundles[0]!.locked, true)
  assert.equal(data.bundles[0]!.removable, false)
})

test('client-slots enforces clientBundleScan:false by default and skips disk scanning', async () => {
  const root = await mkdtemp(join(tmpdir(), 'bridge-scan-policy-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  await stageLabelledBundle(root)

  const disabled = providerOverRoots([join(root, 'node_modules')], false)
  const empty = await disabled.ops.list!({ slot: 'settings.section' }, sink()) as {
    registrations: LabelledRow[]
  }
  assert.deepEqual(empty.registrations, [])

  const enabled = providerOverRoots([join(root, 'node_modules')], true)
  const found = await enabled.ops.list!({ slot: 'settings.section' }, sink()) as {
    registrations: LabelledRow[]
  }
  assert.equal(found.registrations.length, 1)
  assert.equal(found.registrations[0]!.id, 'subscriptions')
})

test('client-slots blocks symlinks escaping the scanned root and file symlinks at lib/client.js', async (t) => {
  const root = await mkdtemp(join(tmpdir(), 'bridge-sym-root-'))
  const outside = await mkdtemp(join(tmpdir(), 'bridge-sym-outside-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  cleanup.push(() => rm(outside, { recursive: true, force: true }))

  // Outside bundle that must never be readable through a symlink inside `root/node_modules`.
  await stageLabelledBundle(outside, 'outside-plugin')
  const nodeModules = join(root, 'node_modules')
  await mkdir(nodeModules, { recursive: true })

  // 1. Package directory symlink pointing outside `node_modules`.
  const escapedPkg = join(nodeModules, 'escaped-pkg')
  // 2. Real package directory whose `lib/client.js` is a symlink pointing outside.
  const symFilePkg = join(nodeModules, 'sym-file-pkg')
  await mkdir(join(symFilePkg, 'lib'), { recursive: true })
  await writeFile(join(symFilePkg, 'package.json'), JSON.stringify({ name: 'sym-file-pkg', dsh: { client: {} } }), 'utf8')
  // 3. Legitimate pnpm-style symlink resolving inside the same `node_modules` root.
  const pnpmStorePkg = join(nodeModules, '.pnpm', 'internal-pkg@1.0.0', 'node_modules', 'internal-pkg')
  await mkdir(join(pnpmStorePkg, 'lib'), { recursive: true })
  await writeFile(join(pnpmStorePkg, 'package.json'), JSON.stringify({ name: 'internal-pkg', dsh: { client: {} } }), 'utf8')
  await writeFile(join(pnpmStorePkg, 'lib', 'client.js'), INLINE_LOCALE_BUNDLE, 'utf8')
  const internalLink = join(nodeModules, 'internal-pkg')

  try {
    await symlink(join(outside, 'node_modules', 'outside-plugin'), escapedPkg, 'junction')
    await symlink(join(outside, 'node_modules', 'outside-plugin', 'lib', 'client.js'), join(symFilePkg, 'lib', 'client.js'))
    await symlink(pnpmStorePkg, internalLink, 'junction')
  } catch (error) {
    t.skip(`symlinks unavailable: ${(error as Error).message}`)
    return
  }

  const provider = providerOverRoots([nodeModules], true)
  const listed = await provider.ops.list!({ slot: 'settings.section' }, sink()) as {
    registrations: LabelledRow[]
  }
  // Only the internal pnpm-contained package is accepted; escaped symlinks are rejected.
  assert.deepEqual(listed.registrations.map(r => r.package), ['internal-pkg'])
})

test('LruCache bounds size and evicts the least-recently-used entry', () => {
  const cache = new LruCache<string, number>(2)
  cache.set('a', 1)
  cache.set('b', 2)
  // Touch 'a' so 'b' becomes least-recently-used.
  assert.equal(cache.get('a'), 1)
  cache.set('c', 3)
  assert.equal(cache.size, 2)
  assert.equal(cache.has('b'), false)
  assert.equal(cache.get('a'), 1)
  assert.equal(cache.get('c'), 3)
})

test('json helpers ignore prototype properties via Object.hasOwn', () => {
  assert.equal(readPath({}, 'toString'), undefined)
  assert.equal(readPath({}, 'constructor.prototype'), undefined)
  assert.equal(firstString({}, ['toString', 'constructor']), undefined)
  assert.equal(localizedString({ title: {} }, ['title'], ['toString', 'constructor']), undefined)
})

test('client-assets/locale supports BCP-47 fallback (ru-RU -> ru, en-US -> en, zh-Hans-CN -> zh) and rejects invalid tags', async () => {
  const root = await mkdtemp(join(tmpdir(), 'dsh-bridge-bcp47-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  await mkdir(join(root, 'lib'), { recursive: true })
  await mkdir(join(root, 'locale'), { recursive: true })
  await writeFile(join(root, 'lib', 'client.js'), 'export {}')
  await writeFile(join(root, 'locale', 'ru.json'), JSON.stringify({ title: 'Привет' }))
  await writeFile(join(root, 'locale', 'en.json'), JSON.stringify({ title: 'Hello' }))
  await writeFile(join(root, 'locale', 'zh.json'), JSON.stringify({ title: '你好' }))

  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['zh', 'en', 'ru'],
    clientModules: () => ({
      graph: () => undefined,
      clientPath: (id) => (id === 'bcp47-plugin' ? join(root, 'lib', 'client.js') : undefined),
    }),
  })

  for (const tag of ['ru-RU', 'ru_RU', 'RU-ru', 'ru-Cyrl-RU']) {
    const res = await provider.ops.locale!({ namespace: 'bcp47-plugin', locale: tag }, sink()) as {
      locale: string
      dictionary: Record<string, string>
    }
    assert.equal(res.locale, 'ru', `expected ${tag} to fall back to ru`)
    assert.equal(res.dictionary.title, 'Привет')
  }

  const enUs = await provider.ops.locale!({ namespace: 'bcp47-plugin', locale: 'en-US' }, sink()) as {
    locale: string
    dictionary: Record<string, string>
  }
  assert.equal(enUs.locale, 'en')
  assert.equal(enUs.dictionary.title, 'Hello')

  const zhHansCn = await provider.ops.locale!({ namespace: 'bcp47-plugin', locale: 'zh-Hans-CN' }, sink()) as {
    locale: string
    dictionary: Record<string, string>
  }
  assert.equal(zhHansCn.locale, 'zh')
  assert.equal(zhHansCn.dictionary.title, '你好')

  await assert.rejects(
    async () => provider.ops.locale!({ namespace: 'bcp47-plugin', locale: '../etc/passwd' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'args/invalid',
  )
})

test('client-assets enforces response size ceilings across boot-graph, loader-rows, and locale', async () => {
  const root = await mkdtemp(join(tmpdir(), 'dsh-bridge-limits-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  await mkdir(join(root, 'lib'), { recursive: true })
  await mkdir(join(root, 'locale'), { recursive: true })
  await writeFile(join(root, 'lib', 'client.js'), 'export {}')
  await writeFile(join(root, 'locale', 'en.json'), JSON.stringify({ big: 'x'.repeat(2048) }))

  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    maxResponseBytes: 128,
    maxLocaleBytes: 512,
    localeTags: ['en'],
    loaderRows: () => Array.from({ length: 50 }, (_, i) => `row-${i}-padding`),
    clientModules: () => ({
      graph: () => ({
        rev: 'rev-big',
        entries: Array.from({ length: 20 }, (_, i) => ({
          id: `entry-${i}`,
          url: `plugins/entry-${i}.js`,
          rev: 'r1',
        })),
        batches: [],
      }),
      clientPath: (id) => (id === 'limits-plugin' ? join(root, 'lib', 'client.js') : undefined),
    }),
  })

  await assert.rejects(
    async () => provider.ops['boot-graph']!({}, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'budget/exceeded',
  )
  await assert.rejects(
    async () => provider.ops['loader-rows']!({}, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'budget/exceeded',
  )
  await assert.rejects(
    async () => provider.ops.locale!({ namespace: 'limits-plugin', locale: 'en' }, sink()),
    (error: unknown) => error instanceof BridgeFailure && error.code === 'budget/exceeded',
  )
})

test('client-slots/list scopes emptySlots to requested slot filter and invalidates cache on locale or same-size bundle edits', async () => {
  const root = await mkdtemp(join(tmpdir(), 'dsh-bridge-cache-inv-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  const pkgDir = join(root, 'node_modules', 'test-plug')
  await mkdir(join(pkgDir, 'lib'), { recursive: true })
  await mkdir(join(pkgDir, 'locale'), { recursive: true })
  await writeFile(join(pkgDir, 'package.json'), JSON.stringify({ name: 'test-plug', dsh: { client: {} } }), 'utf8')
  await writeFile(join(pkgDir, 'locale', 'en.json'), JSON.stringify({ meta: { title: 'Alpha' } }), 'utf8')
  const makeBody = (id: string) => `function Section() {}
export function apply(ctx) {
  ctx.slots.register({ name: "settings.section", id: "${id}", order: 1 }, Section);
  ctx.slots.register({ name: "conversation.composer.dock", id: "dock-1", order: 2 }, Section);
}`
  const clientJs = join(pkgDir, 'lib', 'client.js')
  const body1 = makeBody('item-a')
  await writeFile(clientJs, body1, 'utf8')
  const st1 = await stat(clientJs)

  const provider = providerOverRoots([join(root, 'node_modules')], true)

  // DSH-200: emptySlots reflects only the requested slot when slot filter is set.
  const filtered = await provider.ops.list!({ slot: 'settings.section' }, sink()) as {
    registrations: LabelledRow[]
    emptySlots: string[]
  }
  assert.equal(filtered.registrations.length, 1)
  assert.deepEqual(filtered.emptySlots, [])
  const missing = await provider.ops.list!({ slot: 'plugins.missing' }, sink()) as {
    registrations: LabelledRow[]
    emptySlots: string[]
  }
  assert.deepEqual(missing.emptySlots, ['plugins.missing'])

  // DSH-201: editing locale/en.json invalidates cached labels even when lib/client.js is untouched.
  const beforeLocaleEdit = await provider.ops.list!({}, sink()) as { registrations: LabelledRow[] }
  assert.equal(beforeLocaleEdit.registrations.find((r) => r.id === 'item-a')?.label, 'Alpha')
  await writeFile(join(pkgDir, 'locale', 'en.json'), JSON.stringify({ meta: { title: 'Bravo' } }), 'utf8')
  const afterLocaleEdit = await provider.ops.list!({}, sink()) as { registrations: LabelledRow[] }
  assert.equal(afterLocaleEdit.registrations.find((r) => r.id === 'item-a')?.label, 'Bravo')

  // DSH-202: same-size, same-mtime edit to lib/client.js invalidates staticCache via content digest.
  const body2 = makeBody('item-b')
  assert.equal(Buffer.byteLength(body1), Buffer.byteLength(body2))
  await writeFile(clientJs, body2, 'utf8')
  await utimes(clientJs, st1.atime, st1.mtime)
  const afterBundleEdit = await provider.ops.list!({}, sink()) as { registrations: LabelledRow[] }
  assert.ok(afterBundleEdit.registrations.find((r) => r.id === 'item-b'))
})

test('client-assets/module-source truncates on UTF-8 code-point boundary before computing bytes and sha256', async () => {
  const root = await mkdtemp(join(tmpdir(), 'dsh-bridge-utf8-'))
  cleanup.push(() => rm(root, { recursive: true, force: true }))
  const bundle = join(root, 'emoji.js')
  const prefix = 'a'.repeat(1022)
  await writeFile(bundle, `${prefix}🚀tail`, 'utf8')
  const provider = createClientAssetsProvider({
    maxModuleBytes: 1024,
    localeTags: ['en'],
    clientModules: () => ({
      graph: () => undefined,
      clientPath: (id) => (id === 'emoji-plug' ? bundle : undefined),
    }),
  })
  const mod = await provider.ops['module-source']!({ id: 'emoji-plug' }, sink()) as {
    bytes: number
    complete: boolean
    sha256: string
    source: string
  }
  assert.equal(mod.complete, false)
  assert.equal(mod.source.includes('\uFFFD'), false)
  assert.equal(mod.source, prefix)
  assert.equal(mod.bytes, Buffer.byteLength(mod.source, 'utf8'))
  assert.equal(mod.sha256, createHash('sha256').update(mod.source, 'utf8').digest('hex'))
})
