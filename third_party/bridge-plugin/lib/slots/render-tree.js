/**
 * Serialize a component's output into a JSON element tree, and turn that tree
 * into SVG for image slots.
 *
 * A client component renders against the React stub, so its output is a tree of
 * stub elements whose `type` is either a host tag name (`'div'`, `'path'`) or a
 * captured component function. Serialization resolves component types by
 * calling them, which is safe because the stub's hooks resolve once and never
 * schedule work. Depth and node budgets keep a recursive component from
 * exhausting the Host.
 */
import { isStubElement, isStubFragment } from "./react-stub.js";
/** Default render ceilings: deep enough for real cards, small enough to answer promptly. */
export const DEFAULT_RENDER_BUDGET = { maxDepth: 24, maxNodes: 4_000, maxBytes: 512 * 1024 };
/** Host tags a native client can turn into widgets or SVG shapes. */
const KNOWN_HOST_TAGS = new Set([
    'a', 'circle', 'clipPath', 'defs', 'div', 'ellipse', 'g', 'image', 'line', 'linearGradient',
    'mask', 'path', 'polygon', 'polyline', 'radialGradient', 'rect', 'span', 'stop', 'svg',
    'text', 'tspan', 'use',
]);
/**
 * Render one captured component into a serialized tree.
 * @param component - the component function, or a stub element already.
 * @param props - props to render it with.
 * @param budget - ceilings for this render.
 * @returns the serialized tree and any warnings.
 */
export function renderComponent(component, props, budget = DEFAULT_RENDER_BUDGET) {
    const warnings = [];
    const maxBytes = Number.isFinite(budget.maxBytes) && budget.maxBytes >= 0 ? budget.maxBytes : 0;
    const counter = { nodes: 0, approxBytes: 0, truncated: false, byteBudgetExceeded: false };
    const chargeBytes = (delta) => {
        counter.approxBytes += delta;
        if (counter.approxBytes > maxBytes) {
            counter.truncated = true;
            counter.byteBudgetExceeded = true;
            return false;
        }
        return true;
    };
    const callComponent = (fn, callProps, depth) => {
        if (typeof fn !== 'function')
            return null;
        if (depth > budget.maxDepth) {
            counter.truncated = true;
            warnings.push(`render stopped at depth ${budget.maxDepth}`);
            return { kind: 'opaque', reason: 'depth-budget' };
        }
        let output;
        try {
            output = fn(callProps);
        }
        catch (error) {
            warnings.push(`component threw: ${error.message}`);
            return { kind: 'opaque', reason: 'component-threw' };
        }
        return serialize(output, depth + 1);
    };
    const serialize = (value, depth) => {
        counter.nodes += 1;
        if (counter.nodes > budget.maxNodes) {
            counter.truncated = true;
            return { kind: 'opaque', reason: 'node-budget' };
        }
        if (counter.byteBudgetExceeded || !chargeBytes(32)) {
            return { kind: 'opaque', reason: 'byte-budget' };
        }
        if (value === null || value === undefined || typeof value === 'boolean')
            return null;
        if (typeof value === 'string') {
            if (!chargeBytes(Buffer.byteLength(value, 'utf8'))) {
                return { kind: 'opaque', reason: 'byte-budget' };
            }
            return { kind: 'text', value };
        }
        if (typeof value === 'number') {
            const text = String(value);
            if (!chargeBytes(Buffer.byteLength(text, 'utf8'))) {
                return { kind: 'opaque', reason: 'byte-budget' };
            }
            return { kind: 'text', value: text };
        }
        if (Array.isArray(value)) {
            // An array is several siblings; the caller flattens them into its own
            // children list, so a bare array at the root is reported as a fragment.
            const children = [];
            for (const item of value) {
                const child = serialize(item, depth);
                if (child !== null)
                    children.push(child);
            }
            return { kind: 'element', type: 'fragment', key: null, props: {}, children };
        }
        if (isStubFragment(value)) {
            return { kind: 'element', type: 'fragment', key: null, props: {}, children: [] };
        }
        if (isStubElement(value))
            return serializeElement(value, depth);
        if (typeof value === 'object') {
            // An arbitrary object is not renderable; reporting it as opaque keeps the
            // rest of the tree usable.
            return { kind: 'opaque', reason: 'object-child' };
        }
        return { kind: 'opaque', reason: typeof value };
    };
    const serializeElement = (element, depth) => {
        const type = element.type;
        const childrenOf = (props, nextDepth) => {
            const raw = Object.hasOwn(props, 'children') ? props.children : undefined;
            if (raw === undefined)
                return [];
            const list = [];
            for (const item of Array.isArray(raw) ? raw : [raw]) {
                const child = serialize(item, nextDepth);
                if (child !== null)
                    list.push(child);
                if (counter.byteBudgetExceeded)
                    break;
            }
            return list;
        };
        if (typeof type === 'string') {
            const props = projectProps(element.props, warnings);
            if (!chargeBytes(Buffer.byteLength(JSON.stringify(props), 'utf8'))) {
                return { kind: 'opaque', reason: 'byte-budget' };
            }
            const known = KNOWN_HOST_TAGS.has(type);
            return {
                kind: 'element',
                type: known ? type : `unknown:${type}`,
                key: element.key,
                props,
                children: childrenOf(element.props, depth + 1),
            };
        }
        if (isStubFragment(type)) {
            return { kind: 'element', type: 'fragment', key: element.key, props: {}, children: childrenOf(element.props, depth + 1) };
        }
        if (typeof type === 'function') {
            const name = type.displayName
                ?? type.name
                ?? 'anonymous';
            const inner = callComponent(type, element.props, depth + 1);
            const projected = projectProps(element.props, warnings);
            if (!chargeBytes(Buffer.byteLength(JSON.stringify(projected), 'utf8'))) {
                return { kind: 'opaque', reason: 'byte-budget' };
            }
            return {
                kind: 'element',
                type: `component:${name}`,
                key: element.key,
                props: projected,
                children: inner === null ? [] : [inner],
            };
        }
        if (typeof type === 'symbol') {
            // A React builtin (Fragment/StrictMode) reached through a stub namespace
            // the bundle resolved itself; treat it as a transparent group.
            return { kind: 'element', type: 'fragment', key: element.key, props: {}, children: childrenOf(element.props, depth + 1) };
        }
        return { kind: 'opaque', reason: 'element-type' };
    };
    // The root keeps the component's own identity: a client reading the tree can
    // tell which component drew it, and the rendered element becomes its child.
    const root = serialize(typeof component === 'function'
        ? {
            $$dshElement: true,
            type: component,
            key: null,
            ref: null,
            props: props,
        }
        : component, 0);
    let finalTree = root;
    if (finalTree !== null) {
        const bytes = Buffer.byteLength(JSON.stringify(finalTree), 'utf8');
        if (counter.byteBudgetExceeded || bytes > maxBytes) {
            counter.truncated = true;
            warnings.push(`serialized tree is ${bytes} bytes, above the ${maxBytes}-byte budget`);
            // Fail closed: never return an oversized tree.
            const fallback = { kind: 'opaque', reason: 'byte-budget' };
            finalTree = Buffer.byteLength(JSON.stringify(fallback), 'utf8') <= maxBytes ? fallback : null;
        }
    }
    return { tree: finalTree, warnings, truncated: counter.truncated };
}
/** Property names skipped when projecting props to prevent prototype pollution. */
const FORBIDDEN_PROP_KEYS = new Set(['__proto__', 'constructor', 'prototype']);
/**
 * Copy element props into JSON, dropping functions, symbols, and cycles.
 * @param props - the element's props.
 * @param warnings - sink for dropped-member notes.
 * @returns a JSON-safe prop map.
 */
function projectProps(props, warnings) {
    const out = {};
    for (const [key, value] of Object.entries(props)) {
        // Children are serialized into their own field; keeping the raw value here
        // would duplicate the subtree in a form a client cannot read.
        if (key === 'children' || FORBIDDEN_PROP_KEYS.has(key))
            continue;
        switch (typeof value) {
            case 'string':
            case 'number':
            case 'boolean':
                Object.defineProperty(out, key, { value, enumerable: true, configurable: true, writable: true });
                break;
            case 'undefined':
                break;
            case 'function':
                // A callback is not renderable data; a client supplies its own handler.
                Object.defineProperty(out, key, {
                    value: `<function:${value.name ?? 'anonymous'}>`,
                    enumerable: true,
                    configurable: true,
                    writable: true,
                });
                break;
            case 'object':
                if (value === null) {
                    Object.defineProperty(out, key, { value: null, enumerable: true, configurable: true, writable: true });
                    break;
                }
                if (isStubElement(value)) {
                    // Children are serialized separately; a nested element in a prop
                    // (a slot prop, an icon prop) keeps only its type name.
                    Object.defineProperty(out, key, {
                        value: `<element:${describeType(value.type)}>`,
                        enumerable: true,
                        configurable: true,
                        writable: true,
                    });
                    break;
                }
                try {
                    Object.defineProperty(out, key, {
                        value: JSON.parse(JSON.stringify(value)),
                        enumerable: true,
                        configurable: true,
                        writable: true,
                    });
                }
                catch {
                    warnings.push(`prop ${key} is not JSON-serializable and was dropped`);
                }
                break;
            default:
                warnings.push(`prop ${key} of type ${typeof value} was dropped`);
        }
    }
    return out;
}
/** Readable name of one element type, for prop placeholders. */
function describeType(type) {
    if (typeof type === 'string')
        return type;
    if (typeof type === 'function') {
        return type.displayName
            ?? type.name
            ?? 'anonymous';
    }
    return typeof type;
}
/**
 * Validate and normalize an SVG `viewBox` string to strictly four finite numbers.
 * Returns `null` when the input is malformed, non-finite, or has negative dimensions.
 */
export function parseViewBox(raw) {
    if (typeof raw !== 'string')
        return null;
    const trimmed = raw.trim();
    if (trimmed === '' || trimmed.length > 128)
        return null;
    const parts = trimmed.split(/[\s,]+/);
    if (parts.length !== 4)
        return null;
    const numbers = [];
    for (const part of parts) {
        if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(part))
            return null;
        const value = Number(part);
        if (!Number.isFinite(value))
            return null;
        numbers.push(value);
    }
    if (numbers[2] < 0 || numbers[3] < 0)
        return null;
    return `${numbers[0]} ${numbers[1]} ${numbers[2]} ${numbers[3]}`;
}
/**
 * Convert a serialized tree into one standalone SVG document.
 *
 * Only shape-bearing tags contribute; layout wrappers are transparent, because a
 * native client places the artwork itself. Text is not converted: a slot icon
 * that draws letters would need font metrics the bridge does not have, so the
 * caller learns that through `warnings`.
 * @param tree - the serialized tree.
 * @param size - the requested square edge in pixels.
 * @param viewBox - the coordinate space the shapes were drawn in (strictly 4 finite numbers).
 * @param maxBytes - maximum UTF-8 bytes of the resulting SVG document (fail-closed).
 * @returns the SVG document text, or null when the tree drew nothing or failed validation.
 */
export function treeToSvg(tree, size, viewBox = '0 0 24 24', maxBytes = DEFAULT_RENDER_BUDGET.maxBytes) {
    const warnings = [];
    if (!Number.isFinite(size) || size <= 0) {
        warnings.push('invalid SVG size: must be a positive finite number');
        return { svg: null, warnings };
    }
    const normalizedViewBox = parseViewBox(viewBox);
    if (normalizedViewBox === null) {
        warnings.push('invalid SVG viewBox: must be 4 finite numbers');
        return { svg: null, warnings };
    }
    const byteCeiling = Number.isFinite(maxBytes) && maxBytes >= 0 ? maxBytes : 0;
    const shapes = [];
    let sawSvgRoot = false;
    const walk = (node) => {
        if (node === null)
            return;
        if (node.kind === 'text')
            return;
        if (node.kind === 'opaque') {
            warnings.push(`dropped an opaque node (${node.reason})`);
            return;
        }
        if (node.type === 'svg') {
            sawSvgRoot = true;
            for (const child of node.children)
                walk(child);
            return;
        }
        if (node.type === 'text' || node.type === 'tspan') {
            warnings.push('text nodes are not converted to SVG paths');
            return;
        }
        if (node.type === 'fragment' || node.type === 'div' || node.type === 'span') {
            for (const child of node.children)
                walk(child);
            return;
        }
        if (node.type.startsWith('component:')) {
            for (const child of node.children)
                walk(child);
            return;
        }
        if (node.type.startsWith('unknown:')) {
            warnings.push(`dropped an unknown element type ${node.type.slice('unknown:'.length)}`);
            return;
        }
        if (isValidSvgShapeTag(node.type)) {
            shapes.push({ tag: node.type, props: node.props });
            return;
        }
        warnings.push(`dropped ${node.type}, which draws no shape`);
    };
    walk(tree);
    if (shapes.length === 0) {
        return { svg: null, warnings: sawSvgRoot ? warnings : [...warnings, 'the component drew no SVG shapes'] };
    }
    const body = shapes.map(shape => `<${shape.tag}${attributesOf(shape.props, warnings)} />`).join('');
    const escapedSize = escapeAttribute(String(size));
    const escapedViewBox = escapeAttribute(normalizedViewBox);
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${escapedSize}" height="${escapedSize}" viewBox="${escapedViewBox}" fill="currentColor">${body}</svg>`;
    const svgBytes = Buffer.byteLength(svg, 'utf8');
    if (svgBytes > byteCeiling) {
        warnings.push(`serialized SVG is ${svgBytes} bytes, above the ${byteCeiling}-byte budget`);
        return { svg: null, warnings };
    }
    return { svg, warnings };
}
/** SVG tags that draw something on their own. */
const SHAPE_TAGS = new Set([
    'circle', 'ellipse', 'line', 'path', 'polygon', 'polyline', 'rect',
    'g', 'defs', 'linearGradient', 'radialGradient', 'mask', 'clipPath', 'use', 'stop',
]);
/** Strict XML local-name check for SVG tags. */
const SAFE_SVG_TAG_NAME = /^[a-z][a-zA-Z0-9]*$/;
/** Strict XML attribute-name check (no whitespace, quotes, angle brackets, colons, or `=`). */
const SAFE_SVG_ATTR_NAME = /^[a-zA-Z][a-zA-Z0-9-]*$/;
/** Allowlisted safe SVG attributes for icon shapes. */
const ALLOWED_SVG_ATTRIBUTES = new Set([
    'id', 'd', 'fill', 'fill-rule', 'fill-opacity',
    'stroke', 'stroke-width', 'stroke-linecap', 'stroke-linejoin',
    'stroke-dasharray', 'stroke-dashoffset', 'stroke-miterlimit', 'stroke-opacity',
    'opacity', 'color',
    'cx', 'cy', 'r', 'rx', 'ry', 'x', 'y', 'x1', 'y1', 'x2', 'y2',
    'width', 'height', 'points', 'transform', 'viewBox', 'preserveAspectRatio',
    'offset', 'stop-color', 'stop-opacity',
    'clip-path', 'clip-rule', 'clipPathUnits',
    'mask', 'maskUnits', 'maskContentUnits',
    'gradientUnits', 'gradientTransform', 'spreadMethod', 'fx', 'fy', 'fr',
    'patternUnits', 'marker-end', 'marker-start', 'marker-mid',
    'vector-effect', 'paint-order', 'shape-rendering', 'pathLength',
    'href',
]);
/** Local fragment reference pattern for safe `<use href="#id">`. */
const SAFE_FRAGMENT_HREF = /^#[A-Za-z_][A-Za-z0-9_.:-]*$/;
/** Reject unsafe URI schemes inside SVG attribute values. */
const UNSAFE_URI_SCHEME = /\b(?:javascript|vbscript|data)\s*:/i;
/** Tags whose props are element references, not shapes, and are dropped from output. */
const DROPPED_ATTRIBUTES = new Set(['children', 'key', 'ref', 'className', 'style', 'dangerouslySetInnerHTML']);
/** Verify a tag is both in the allowlist and syntactically a safe XML tag name. */
function isValidSvgShapeTag(tag) {
    return SHAPE_TAGS.has(tag) && SAFE_SVG_TAG_NAME.test(tag);
}
/**
 * Render one prop map as SVG attributes, strictly validating attribute names
 * and escaping all values.
 * @param props - the element props.
 * @param warnings - sink for dropped unsafe attributes.
 * @returns the attribute text, including a leading space per attribute.
 */
function attributesOf(props, warnings) {
    const parts = [];
    for (const [key, value] of Object.entries(props)) {
        if (DROPPED_ATTRIBUTES.has(key))
            continue;
        if (value === null || value === undefined)
            continue;
        if (typeof value === 'function' || typeof value === 'object')
            continue;
        const name = SVG_ATTRIBUTE_NAMES.get(key) ?? key;
        if (!SAFE_SVG_ATTR_NAME.test(name) || /^on/i.test(name) || !ALLOWED_SVG_ATTRIBUTES.has(name)) {
            warnings.push(`dropped unsafe or unsupported SVG attribute "${key}"`);
            continue;
        }
        const rawValue = String(value);
        if (name === 'href') {
            if (!SAFE_FRAGMENT_HREF.test(rawValue)) {
                warnings.push('dropped unsafe SVG href attribute');
                continue;
            }
        }
        else if (UNSAFE_URI_SCHEME.test(rawValue)) {
            warnings.push(`dropped SVG attribute "${name}" with unsafe URI scheme`);
            continue;
        }
        if (name === 'viewBox') {
            const normalized = parseViewBox(rawValue);
            if (normalized === null) {
                warnings.push('dropped invalid SVG viewBox attribute');
                continue;
            }
            parts.push(` viewBox="${escapeAttribute(normalized)}"`);
            continue;
        }
        parts.push(` ${name}="${escapeAttribute(rawValue)}"`);
    }
    return parts.join('');
}
/** React prop names that differ from their SVG attribute spelling. */
const SVG_ATTRIBUTE_NAMES = new Map([
    ['fillRule', 'fill-rule'],
    ['clipRule', 'clip-rule'],
    ['strokeWidth', 'stroke-width'],
    ['strokeLinecap', 'stroke-linecap'],
    ['strokeLinejoin', 'stroke-linejoin'],
    ['strokeDasharray', 'stroke-dasharray'],
    ['strokeDashoffset', 'stroke-dashoffset'],
    ['strokeMiterlimit', 'stroke-miterlimit'],
    ['strokeOpacity', 'stroke-opacity'],
    ['fillOpacity', 'fill-opacity'],
    ['stopColor', 'stop-color'],
    ['stopOpacity', 'stop-opacity'],
    ['clipPath', 'clip-path'],
    ['clipPathUnits', 'clipPathUnits'],
    ['gradientUnits', 'gradientUnits'],
    ['gradientTransform', 'gradientTransform'],
    ['patternUnits', 'patternUnits'],
    ['maskUnits', 'maskUnits'],
    ['markerEnd', 'marker-end'],
    ['markerStart', 'marker-start'],
    ['markerMid', 'marker-mid'],
    ['xlinkHref', 'href'],
]);
/** Escape one attribute value for XML and strip invalid XML 1.0 control characters. */
function escapeAttribute(value) {
    return value
        .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, '')
        .replaceAll('&', '&amp;')
        .replaceAll('<', '&lt;')
        .replaceAll('>', '&gt;')
        .replaceAll('"', '&quot;')
        .replaceAll("'", '&#39;');
}
