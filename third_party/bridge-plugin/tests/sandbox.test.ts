/**
 * Security boundary, static extraction, SVG/render-tree hardening, and standalone carrier tests.
 */

import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createBridgeHandler } from '../src/handler.ts'
import { ProviderRegistry } from '../src/protocol/provider.ts'
import { MANIFEST_PATH, QUERY_PATH } from '../src/protocol/types.ts'
import { startStandalone } from '../src/standalone.ts'
import {
  extractStaticRegistrations, resolveStaticLabel, resolveStaticLabelFor, toSlotRegistration,
} from '../src/slots/static-slots.ts'
import { bundleDictionaries } from '../src/slots/bundle-locale.ts'
import {
  evaluateBundleFile, evaluateBundleSource, BundleEvaluationError, VM_EXECUTION_DISABLED_MESSAGE,
} from '../src/slots/evaluate.ts'
import { createReactStub } from '../src/slots/react-stub.ts'
import { parseViewBox, renderComponent, treeToSvg } from '../src/slots/render-tree.ts'
import { placementOf, PLACEMENTS } from '../src/slot-placements.ts'

test('evaluateBundleSource refuses to execute untrusted JS in node:vm', () => {
  const sentinel = Symbol('vm-never-runs')
  ;(globalThis as Record<PropertyKey, unknown>)[sentinel] = false
  try {
    assert.throws(
      () => evaluateBundleSource('probe', `
        this.constructor.constructor("return globalThis")()[Symbol.for("should-not-run")] = true;
        window.__ModuleLoader__.load({ id: "probe", factory: () => ({ name: "probe", apply: () => {} }) });
      `),
      (error: unknown) => error instanceof BundleEvaluationError
        && error.message.includes(VM_EXECUTION_DISABLED_MESSAGE),
    )
    assert.equal((globalThis as Record<PropertyKey, unknown>)[sentinel], false)
    assert.equal((globalThis as Record<PropertyKey, unknown>)[Symbol.for('should-not-run')], undefined)
  } finally {
    delete (globalThis as Record<PropertyKey, unknown>)[sentinel]
  }
})

test('evaluateBundleFile refuses to execute untrusted bundle files in node:vm', async () => {
  await assert.rejects(
    async () => evaluateBundleFile('probe', '/nonexistent/bundle.js'),
    (error: unknown) => error instanceof BundleEvaluationError
      && error.message.includes(VM_EXECUTION_DISABLED_MESSAGE),
  )
})

test('renderComponent fails closed when serialized tree exceeds maxBytes', () => {
  const react = createReactStub()
  const BigCard = () => react.createElement('div', null, 'A'.repeat(2048))
  const result = renderComponent(BigCard, {}, { maxDepth: 16, maxNodes: 500, maxBytes: 256 })
  assert.equal(result.truncated, true)
  assert.deepEqual(result.tree, { kind: 'opaque', reason: 'byte-budget' })
  assert.ok(result.warnings.some(w => w.includes('budget')))

  // Tiny budget where even the opaque marker exceeds maxBytes returns null.
  const tiny = renderComponent(BigCard, {}, { maxDepth: 16, maxNodes: 500, maxBytes: 8 })
  assert.equal(tiny.truncated, true)
  assert.equal(tiny.tree, null)
})

test('renderComponent drops prototype-polluting prop keys', () => {
  const react = createReactStub()
  const props = JSON.parse('{"__proto__":{"polluted":true},"constructor":"bad","safe":"ok"}') as Record<string, unknown>
  const Comp = () => react.createElement('div', props)
  const result = renderComponent(Comp, {}, { maxDepth: 16, maxNodes: 500, maxBytes: 8192 })
  assert.equal(result.tree?.kind, 'element')
  if (result.tree?.kind === 'element') {
    const child = result.tree.children[0]!
    assert.equal(child.kind, 'element')
    if (child.kind === 'element') {
      assert.equal(Object.hasOwn(child.props, '__proto__'), false)
      assert.equal(Object.hasOwn(child.props, 'constructor'), false)
      assert.equal(child.props.safe, 'ok')
    }
  }
})

test('parseViewBox accepts only four finite numbers with non-negative dimensions', () => {
  assert.equal(parseViewBox('0 0 24 24'), '0 0 24 24')
  assert.equal(parseViewBox('  -10.5, 2.25, 100, 50  '), '-10.5 2.25 100 50')
  assert.equal(parseViewBox('0 0 24 24" onload="alert(1)'), null)
  assert.equal(parseViewBox('0 0 NaN 24'), null)
  assert.equal(parseViewBox('0 0 Infinity 24'), null)
  assert.equal(parseViewBox('0 0 24'), null)
  assert.equal(parseViewBox('0 0 24 24 1'), null)
  assert.equal(parseViewBox('0 0 -1 24'), null)
  assert.equal(parseViewBox(''), null)
})

test('treeToSvg blocks XML/SVG attribute-name injection, event handlers, unsafe URIs, and invalid viewBox', () => {
  const maliciousTree = {
    kind: 'element' as const,
    type: 'svg',
    key: null,
    props: {},
    children: [{
      kind: 'element' as const,
      type: 'path',
      key: null,
      props: {
        d: 'M0 0h10v10H0z',
        fillRule: 'evenodd',
        'd="x" onload="alert(1)" x': 'injected',
        '"><script>alert(1)</script><path a': 'xss',
        onload: 'alert(1)',
        onClick: 'alert(1)',
        xmlns: 'http://evil.example',
        xlinkHref: 'javascript:alert(1)',
        fill: 'url(javascript:alert(1))',
        id: `a'b"c<d>e&f\u0000`,
      },
      children: [],
    }],
  }

  const out = treeToSvg(maliciousTree, 24, '0 0 24 24')
  assert.ok(out.svg !== null)
  assert.equal(out.svg!.includes('onload'), false)
  assert.equal(out.svg!.includes('onClick'), false)
  assert.equal(out.svg!.includes('<script'), false)
  assert.equal(out.svg!.includes('javascript:'), false)
  assert.equal(out.svg!.includes('evil.example'), false)
  assert.match(out.svg!, /d="M0 0h10v10H0z"/)
  assert.match(out.svg!, /fill-rule="evenodd"/)
  assert.match(out.svg!, /id="a&#39;b&quot;c&lt;d&gt;e&amp;f"/)
  assert.ok(out.warnings.length >= 6)

  // Invalid viewBox fails closed.
  const badViewBox = treeToSvg(maliciousTree, 24, '0 0 24 24" onload="alert(1)')
  assert.equal(badViewBox.svg, null)
  assert.ok(badViewBox.warnings.some(w => w.includes('viewBox')))

  // Oversized SVG fails closed against maxBytes.
  const overBudget = treeToSvg(maliciousTree, 24, '0 0 24 24', 32)
  assert.equal(overBudget.svg, null)
  assert.ok(overBudget.warnings.some(w => w.includes('budget')))
})

test('treeToSvg allows safe local fragment href on <use>', () => {
  const tree = {
    kind: 'element' as const,
    type: 'use',
    key: null,
    props: { xlinkHref: '#icon-star' },
    children: [],
  }
  const out = treeToSvg(tree, 24, '0 0 24 24')
  assert.equal(
    out.svg,
    '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><use href="#icon-star" /></svg>',
  )
})

test('placementOf ignores prototype properties via Object.hasOwn', () => {
  assert.deepEqual(placementOf('toString'), PLACEMENTS.other)
  assert.deepEqual(placementOf('constructor'), PLACEMENTS.other)
  assert.deepEqual(placementOf('__proto__'), PLACEMENTS.other)
  assert.deepEqual(placementOf('valueOf'), PLACEMENTS.other)
  assert.deepEqual(placementOf('settings.section'), PLACEMENTS.settings)
})

test('the React stub resolves hooks once and numbers ids deterministically', () => {
  const stub = createReactStub()
  const [state] = stub.useState(7)
  assert.equal(state, 7)
  const [lazy] = stub.useState(() => 'computed')
  assert.equal(lazy, 'computed')
  assert.equal(stub.useMemo(() => 'memoized'), 'memoized')
  assert.equal(stub.useId(), 'dsh-stub-1')
  assert.equal(stub.useId(), 'dsh-stub-2')
  assert.equal(stub.isValidElement(stub.createElement('div', null, 'x')), true)
  assert.equal(stub.isValidElement({}), false)
  assert.equal(stub.Children.count(['a', ['b', 'c'], null]), 3)
})

test('the standalone carrier serves the same handler over a socket', async () => {
  const registry = new ProviderRegistry()
  registry.add({ id: 'demo', version: 3, readOnly: true, ops: { ping: () => 'pong' } })
  const handler = createBridgeHandler({ registry, pluginVersion: () => '1.1.0', dshVersion: () => '1.2.3', assemblyWarnings: [] })
  const server = await startStandalone({ handler })
  try {
    const manifest = await fetch(`${server.origin}${MANIFEST_PATH}`)
    assert.equal(manifest.status, 200)
    const manifestBody = await manifest.json() as { bridgeVersion: string; dshVersion: string }
    assert.equal(manifestBody.bridgeVersion, '1.0.0')
    assert.equal(manifestBody.dshVersion, '1.2.3')

    const query = await fetch(`${server.origin}${QUERY_PATH}`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ provider: 'demo', op: 'ping' }),
    })
    assert.equal(query.status, 200)
    assert.deepEqual(await query.json(), {
      ok: true,
      provider: 'demo',
      version: 3,
      data: 'pong',
      warnings: [],
    })
  } finally {
    await server.close()
  }
})

test('the standalone carrier refuses a non-loopback bind', async () => {
  await assert.rejects(
    async () => startStandalone({
      handler: createBridgeHandler({
        registry: new ProviderRegistry(),
        pluginVersion: () => '1.1.0', dshVersion: () => null,
        assemblyWarnings: [],
      }),
      host: '0.0.0.0',
    }),
    /loopback only/,
  )
})

test('static extraction reads registrations without running the bundle', () => {
  const source = `
    var A = class {
      apply(t) {
        t.slots.register({ name: "plugins.item", id: "agent-loop", order: 30 }, X)
        t.slots.register({ name: "settings.section", key: "general", order: 10, locale: "ns" }, Y)
        t.slots.register({ name: "not a slot" }, Z)
      }
    };
  `
  const found = extractStaticRegistrations(source)
  assert.deepEqual(found, [
    { slot: 'plugins.item', id: 'agent-loop', order: 30 },
    { slot: 'settings.section', key: 'general', order: 10, locale: 'ns' },
  ])
})

test('static extraction reads registerFactory calls and astral codePoint labels', () => {
  const source = `
    function apply(ctx) {
      ctx.slots.registerFactory({ name: "sample.factory", id: "rocket", label: "🚀 Launch \\u{1F680} \\uD83D\\uDE00" }, Factory);
    }
  `
  const found = extractStaticRegistrations(source)
  assert.deepEqual(found, [
    { slot: 'sample.factory', id: 'rocket', label: '🚀 Launch 🚀 😀', kind: 'factory' },
  ])
  const projected = toSlotRegistration('pkg', found[0]!)
  assert.equal(projected.render?.kind, 'factory')
})

test('a static registration lands in the native placement its slot names', () => {
  const projected = toSlotRegistration('@deepseek-ai/dsh-client-x', { slot: 'sidebar.panellist', id: 'p' })
  assert.equal(projected.placement, 'drawer')
  assert.equal(projected.package, '@deepseek-ai/dsh-client-x')
})

test('static extraction reads template-literal registrations (minified bundles)', () => {
  const source = `
    function apply(e) {
      e.slots.inject(\`tool.call.toolview\`, () => e.slots.register({ name: \`tool.call.toolview\`, key: \`render_ui\` }, X));
      e.slots.inject(\`conversation.input.dock\`, () => e.slots.register({ name: \`conversation.input.dock\`, id: \`genui-panel\`, order: 50 }, Y));
    }
  `
  const found = extractStaticRegistrations(source)
  assert.deepEqual(found, [
    { slot: 'tool.call.toolview', key: 'render_ui' },
    { slot: 'conversation.input.dock', id: 'genui-panel', order: 50 },
  ])
})

test('a keyed registration gets its keyed component identity', () => {
  const projected = toSlotRegistration('@changfenhuang/dsh-genui', {
    slot: 'tool.call.toolview',
    key: 'render_ui',
  })
  assert.equal(projected.render?.componentId, '@changfenhuang/dsh-genui#render_ui')
})

test('static extraction captures literal and thunk labels', () => {
  const source = `
    var A = class {
      apply(t) {
        t.slots.register({ name: "settings.section", id: "subscriptions", order: 92,
                           label: () => t("nav") }, X)
        t.slots.register({ name: "plugins.item", id: "literal", label: "Sample One" }, Y)
        t.slots.register({ name: "plugins.item", id: "text-thunk", label: () => "Sample Two" }, Z)
        t.slots.register({
          name: "plugins.item",
          id: "computed",
          label: () => names[kind],
          inject: () => ({ label: "not this one" })
        }, W)
        t.slots.register({ name: "plugins.item", id: "minified",
                           label: () => (0, x.t)("nav") }, V)
      }
    };
  `
  const found = extractStaticRegistrations(source)
  assert.deepEqual(found, [
    { slot: 'settings.section', id: 'subscriptions', order: 92, labelKey: 'nav' },
    { slot: 'plugins.item', id: 'literal', label: 'Sample One' },
    { slot: 'plugins.item', id: 'text-thunk', label: 'Sample Two' },
    { slot: 'plugins.item', id: 'computed' },
    { slot: 'plugins.item', id: 'minified', labelKey: 'nav' },
  ])
})

test('a thunk label resolves through the bundle inline dictionaries per language', () => {
  const source = `
    window.__ModuleLoader__.load({ id: "probe", factory: (require) => {
      const en = { nav: "Subscriptions", a: "a", b: "b", c: "c", d: "d", e: "e" };
      const zh = { nav: "订阅", a: "a", b: "b", c: "c", d: "d", e: "e" };
      return { apply(ctx) {
        ctx.slots.register({ name: "settings.section", id: "subscriptions",
                             label: () => t("nav") }, X);
      } };
    } });
  `
  const dictionaries = bundleDictionaries(source)
  const [registration] = extractStaticRegistrations(source)
  assert.equal(
    resolveStaticLabelFor(registration!, dictionaries, [], ['zh-Hans-CN', 'zh']),
    '订阅',
  )
  assert.equal(
    resolveStaticLabelFor(registration!, dictionaries, [], ['en-US', 'en']),
    'Subscriptions',
  )
  assert.equal(
    resolveStaticLabelFor({ slot: 'settings.section', id: 'x', labelKey: 'absent' }, dictionaries, [], ['en']),
    undefined,
  )
})

test('a registration label is read from the package locale dictionary without prototype leakage', () => {
  const zh = { items: { 'agent-loop': { title: '智能体运行设置' } }, meta: { title: '包名' } }
  assert.equal(resolveStaticLabel([zh], 'agent-loop'), '智能体运行设置')
  assert.equal(resolveStaticLabel([zh], 'unknown-id'), '包名')
  assert.equal(resolveStaticLabel([{}], 'unknown-id'), undefined)
  assert.equal(resolveStaticLabel([{}], 'toString'), undefined)
  assert.equal(resolveStaticLabel([{}], 'constructor'), undefined)
  assert.equal(resolveStaticLabel([{}], '__proto__'), undefined)
  assert.equal(resolveStaticLabel([zh], undefined), undefined)
})
