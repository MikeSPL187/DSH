# Генерирует core/designsystem/src/main/kotlin/com/dsh/core/designsystem/DshGlyphs.kt
# из Lucide 24x24 SVG и 7-лепесткового логотипа DSH (40x40) в docs/design/DSH2.html.
# Запуск из корня репозитория: python3 docs/design/tools/glyphs.py
import base64
import gzip
import json
import re

HTML_PATH = 'docs/design/DSH2.html'
OUT_PATH = 'core/designsystem/src/main/kotlin/com/dsh/core/designsystem/DshGlyphs.kt'


def load_dsh2_screens(path):
    html = open(path, encoding='utf-8').read()
    m = re.search(r"atob\('([^']+)'\)", html)
    if not m:
        raise RuntimeError(f'Embedded gzip payload not found in {path}')
    return json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode('utf-8'))


def extract_svgs(screens):
    svgs24 = set()
    logo40 = None
    pat24 = re.compile(r'<svg[^>]*viewBox="0 0 24 24"[^>]*>(.*?)</svg>', re.S)
    pat40 = re.compile(r'<svg[^>]*viewBox="0 0 40 40"[^>]*>(.*?)</svg>', re.S)
    for val in screens.values():
        body = val[-1] if isinstance(val, list) else str(val)
        for sm in pat24.finditer(body):
            svgs24.add(sm.group(1).strip())
        if logo40 is None:
            lm = pat40.search(body)
            if lm:
                logo40 = lm.group(1).strip()
    if not logo40:
        raise RuntimeError('40x40 DSH logo SVG not found in DSH2.html')
    return sorted(svgs24), logo40


def attrs(tag):
    return dict(re.findall(r'([\w-]+)="([^"]*)"', tag))


def fmt_num(v):
    s = f'{v:.4f}'.rstrip('0').rstrip('.')
    return '0' if s == '-0' else s


def to_d(kind, a):
    if kind == 'path':
        return a['d']
    if kind in ('circle', 'ellipse'):
        cx, cy = float(a['cx']), float(a['cy'])
        rx = float(a.get('r', a.get('rx', 0)))
        ry = float(a.get('r', a.get('ry', rx)))
        return (
            f'M{fmt_num(cx - rx)},{fmt_num(cy)}'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 1,0 {fmt_num(2 * rx)},0'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 1,0 {fmt_num(-2 * rx)},0Z'
        )
    if kind == 'rect':
        x = float(a.get('x', 0))
        y = float(a.get('y', 0))
        w = float(a['width'])
        h = float(a['height'])
        rx = float(a.get('rx', a.get('ry', 0)))
        ry = float(a.get('ry', rx))
        if rx == 0:
            return f'M{fmt_num(x)},{fmt_num(y)}h{fmt_num(w)}v{fmt_num(h)}h{fmt_num(-w)}Z'
        rx = min(rx, w / 2.0)
        ry = min(ry, h / 2.0)
        return (
            f'M{fmt_num(x + rx)},{fmt_num(y)}h{fmt_num(w - 2 * rx)}'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 0 1 {fmt_num(rx)},{fmt_num(ry)}'
            f'v{fmt_num(h - 2 * ry)}'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 0 1 {fmt_num(-rx)},{fmt_num(ry)}'
            f'h{fmt_num(-(w - 2 * rx))}'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 0 1 {fmt_num(-rx)},{fmt_num(-ry)}'
            f'v{fmt_num(-(h - 2 * ry))}'
            f'a{fmt_num(rx)},{fmt_num(ry)} 0 0 1 {fmt_num(rx)},{fmt_num(-ry)}Z'
        )
    if kind == 'line':
        x1, y1 = float(a['x1']), float(a['y1'])
        x2, y2 = float(a['x2']), float(a['y2'])
        return f'M{fmt_num(x1)},{fmt_num(y1)}L{fmt_num(x2)},{fmt_num(y2)}'
    if kind in ('polyline', 'polygon'):
        nums = [float(n) for n in re.findall(r'-?\d*\.?\d+', a['points'])]
        pts = [f'{fmt_num(nums[i])},{fmt_num(nums[i + 1])}' for i in range(0, len(nums), 2)]
        d = 'M' + 'L'.join(pts)
        return d + ('Z' if kind == 'polygon' else '')
    raise ValueError(f'Unsupported SVG primitive: {kind}')


def parse_parts(inner_svg):
    items = []
    for kind, tag in re.findall(r'<(\w+)([^>]*?)/?>', inner_svg):
        if kind in ('g', 'defs'):
            continue
        a = attrs(tag)
        filled = a.get('fill', 'none') != 'none'
        stroked = a.get('stroke', '') != 'none'
        sw = a.get('stroke-width')
        items.append((to_d(kind, a), filled, stroked, sw))
    return items


# Каноническая карта всех иконок DS 2.0 -> точная сигнатура Lucide SVG в DSH2.html.
# Первые 64 имени сохраняют 100% обратную совместимость со всеми существующими экранами.
ICON_SIGNATURES = [
    # --- Core 64 (обновлены на Lucide 2.0 из DSH2.html) ---
    ('menu', '<path d="M21 5H3"/><path d="M15 12H3"/><path d="M17 19H3"/>'),
    ('new', 'M18.375 2.625a1 1 0 0 1 3 3l-9.013 9.014'),
    ('plus', '<path d="M5 12h14"/><path d="M12 5v14"/>'),
    ('mic', '<path d="M12 19v3"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><rect x="9" y="2" width="6" height="13" rx="3"/>'),
    ('up', '<path d="m5 12 7-7 7 7"/><path d="M12 19V5"/>'),
    ('stop', '<rect width="18" height="18" x="3" y="3" rx="2"/>'),
    ('folder', '<path d="M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z"/>'),
    ('term', '<path d="m7 11 2-2-2-2"/><path d="M11 13h4"/><rect width="18" height="18" x="3" y="3" rx="2" ry="2"/>'),
    ('tasks', '<path d="M13 5h8"/><path d="M13 12h8"/><path d="M13 19h8"/><path d="m3 17 2 2 4-4"/><path d="m3 7 2 2 4-4"/>'),
    ('chev', '<path d="m6 9 6 6 6-6"/>'),
    ('right', '<path d="m9 18 6-6-6-6"/>'),
    ('search', '<path d="m21 21-4.34-4.34"/><circle cx="11" cy="11" r="8"/>'),
    ('file', '<path d="M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z"/><path d="M14 2v5a1 1 0 0 0 1 1h5"/>'),
    ('check', '<path d="M20 6 9 17l-5-5"/>'),
    ('pause', '<rect x="14" y="3" width="5" height="18" rx="1"/><rect x="5" y="3" width="5" height="18" rx="1"/>'),
    ('x', '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>'),
    ('alert', '<path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3"/><path d="M12 9v4"/><path d="M12 17h.01"/>'),
    ('copy', '<rect width="14" height="14" x="8" y="8" rx="2" ry="2"/><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/>'),
    ('redo', '<path d="M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8"/><path d="M21 3v5h-5"/>'),
    ('share', '<circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><line x1="8.59" x2="15.42" y1="13.51" y2="17.49"/>'),
    ('bug', 'M14 7a4 4 0 0 1 4 4v3a6 6 0 0 1-12 0v-3a4 4 0 0 1 4-4z'),
    ('code', '<path d="m18 16 4-4-4-4"/><path d="m6 8-4 4 4 4"/><path d="m14.5 4-5 16"/>'),
    ('book', '<path d="M12 7v14"/><path d="M3 18a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h5a4 4 0 0 1 4 4 4 4 0 0 1 4-4h5a1 1 0 0 1 1 1v13'),
    ('flow', '<rect width="8" height="8" x="3" y="3" rx="2"/><path d="M7 11v4a2 2 0 0 0 2 2h4"/><rect width="8" height="8" x="13" y="13" rx="2"/>'),
    ('camera', 'M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20'),
    ('image', '<rect width="18" height="18" x="3" y="3" rx="2" ry="2"/><circle cx="9" cy="9" r="2"/><path d="m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21"/>'),
    ('at', '<circle cx="12" cy="12" r="4"/><path d="M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8"/>'),
    ('spark', 'M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z"/><path d="M20 2v4"/>'),
    ('shield', '<path d="M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z"/>'),
    ('trash', '<path d="M10 11v6"/><path d="M14 11v6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6"/><path d="M3 6h18"/>'),
    ('puzzle', '<path d="M10 22V7a1 1 0 0 0-1-1H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5a1 1 0 0 0-1-1H2"/><rect x="14" y="2" width="8" height="8" rx="1"/>'),
    ('clock', '<circle cx="12" cy="12" r="10"/><path d="M12 6v6l4 2"/>'),
    ('gear', '<path d="M14 17H5"/><path d="M19 7h-9"/><circle cx="17" cy="17" r="3"/><circle cx="7" cy="7" r="3"/>'),
    ('play', '<path d="M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z"/>'),
    ('sliders', '<path d="M10 5H3"/><path d="M12 19H3"/><path d="M14 3v4"/><path d="M16 17v4"/>'),
    ('cpu', '<rect x="4" y="4" width="16" height="16" rx="2"/><rect x="8" y="8" width="8" height="8" rx="1"/>'),
    ('updown', '<path d="m21 16-4 4-4-4"/><path d="M17 20V4"/><path d="m3 8 4-4 4 4"/><path d="M7 4v16"/>'),
    ('left', '<path d="m12 19-7-7 7-7"/><path d="M19 12H5"/>'),
    ('more', '<circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/><circle cx="5" cy="12" r="1"/>'),
    ('arrow', '<path d="M5 12h14"/><path d="m12 5 7 7-7 7"/>'),
    ('text', '<path d="M12 4v16"/><path d="M4 7V5a1 1 0 0 1 1-1h14a1 1 0 0 1 1 1v2"/><path d="M9 20h6"/>'),
    ('mem', '<path d="M12 18V5"/><path d="M15 13a4.17 4.17 0 0 1-3-4 4.17 4.17 0 0 1-3 4"/>'),
    ('pin', '<path d="M12 17v5"/><path d="M9 10.76a2 2 0 0 1-1.11 1.79'),
    ('link', '<path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71"/>'),
    ('globe', '<circle cx="12" cy="12" r="10"/><path d="M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20"/><path d="M2 12h20"/>'),
    ('lock', '<rect width="18" height="11" x="3" y="11" rx="2" ry="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/>'),
    ('key', 'M2.586 17.414A2 2 0 0 0 2 18.828V21a1 1 0 0 0 1 1h3'),
    ('bell', '<path d="M10.268 21a2 2 0 0 0 3.464 0"/><path d="M3.262 15.326A1 1 0 0 0 4 17h16'),
    ('speaker', 'M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587'),
    ('down', '<path d="M12 15V3"/><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="m7 10 5 5 5-5"/>'),
    ('box', 'M11 21.73a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16V8a2 2 0 0 0-1-1.73'),
    ('git', '<path d="M15 6a9 9 0 0 0-9 9V3"/><circle cx="18" cy="6" r="3"/><circle cx="6" cy="18" r="3"/>'),
    ('msg', 'M2.992 16.342a2 2 0 0 1 .094 1.167l-1.065 3.29'),
    ('undo', '<path d="M9 14 4 9l5-5"/><path d="M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5'),
    ('pencil', '<path d="M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z"/><path d="m15 5 4 4"/>'),
    ('bolt', 'M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02'),
    ('sun', '<circle cx="12" cy="12" r="4"/><path d="M12 2v2"/><path d="M12 20v2"/>'),
    ('moon', 'M20.985 12.486a9 9 0 1 1-9.473-9.472'),
    ('phone', '<rect width="14" height="20" x="5" y="2" rx="2" ry="2"/><path d="M12 18h.01"/>'),
    ('server', '<rect width="20" height="8" x="2" y="2" rx="2" ry="2"/><rect width="20" height="8" x="2" y="14" rx="2" ry="2"/>'),
    ('hdd2', '<ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M3 5V19A9 3 0 0 0 21 19V5"/>'),
    ('info', '<circle cx="12" cy="12" r="10"/><path d="M12 16v-4"/><path d="M12 8h.01"/>'),
    ('eye', '<path d="M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0"/><circle cx="12" cy="12" r="3"/>'),

    # --- Новые иконки Дизайн-системы 2.0 (Lucide из DSH2.html) ---
    ('layout-grid', '<rect width="7" height="7" x="3" y="3" rx="1"/><rect width="7" height="7" x="14" y="3" rx="1"/>'),
    ('chats', 'M16 10a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 14.286V4'),
    ('msg-square', 'M22 17a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 21.286V5'),
    ('arrow-up-right', '<path d="M7 7h10v10"/><path d="M7 17 17 7"/>'),
    ('arrow-down', '<path d="M12 5v14"/><path d="m19 12-7 7-7-7"/>'),
    ('chevron-left', '<path d="m15 18-6-6 6-6"/>'),
    ('chevron-up', '<path d="m18 15-6-6-6 6"/>'),
    ('minus', '<path d="M5 12h14"/>'),
    ('waveform', '<path d="M2 10v3"/><path d="M6 6v11"/><path d="M10 3v18"/><path d="M14 8v7"/>'),
    ('bookmark', '<path d="M17 3a2 2 0 0 1 2 2v15a1 1 0 0 1-1.496.868l-4.512-2.578a2 2 0 0 0-1.984 0l-4.512 2.578A1 1 0 0 1 5 20V5a2 2 0 0 1 2-2z"/>'),
    ('bookmark-check', 'l-4.512 2.578A1 1 0 0 1 5 20V5a2 2 0 0 1 2-2z"/><path d="m9 10 2 2 4-4"/>'),
    ('user', '<circle cx="12" cy="8" r="5"/><path d="M20 21a8 8 0 0 0-16 0"/>'),
    ('users', '<path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2"/><path d="M16 3.128a4 4 0 0 1 0 7.744"/>'),
    ('contrast', '<circle cx="12" cy="12" r="10"/><path d="M12 18a6 6 0 0 0 0-12v12z"/>'),
    ('minimize', '<path d="m14 10 7-7"/><path d="M20 10h-6V4"/><path d="m3 21 7-7"/><path d="M4 14h6v6"/>'),
    ('maximize', '<path d="M15 3h6v6"/><path d="m21 3-7 7"/><path d="m3 21 7-7"/><path d="M9 21H3v-6"/>'),
    ('log-out', '<path d="m16 17 5-5-5-5"/><path d="M21 12H9"/><path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/>'),
    ('plug', '<path d="M12 22v-5"/><path d="M15 8V2"/><path d="M17 8a1 1 0 0 1 1 1v4a4 4 0 0 1-4 4h-4'),
    ('power', '<path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.77.04"/>'),
    ('wrench', 'M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.106-3.105'),
    ('git-pull-request', '<circle cx="18" cy="18" r="3"/><circle cx="6" cy="6" r="3"/><path d="M13 6h3a2 2 0 0 1 2 2v7"/><line x1="6" x2="6" y1="9" y2="21"/>'),
    ('git-compare', '<circle cx="18" cy="18" r="3"/><circle cx="6" cy="6" r="3"/><path d="M13 6h3a2 2 0 0 1 2 2v7"/><path d="M11 18H8a2 2 0 0 1-2-2V9"/>'),
    ('git-commit', '<circle cx="12" cy="12" r="3"/><line x1="3" x2="9" y1="12" y2="12"/><line x1="15" x2="21" y1="12" y2="12"/>'),
    ('git-fork', '<circle cx="12" cy="18" r="3"/><circle cx="6" cy="6" r="3"/><circle cx="18" cy="6" r="3"/><path d="M18 9v2c0 .6-.4 1-1 1H7'),
    ('git-merge', '<circle cx="5" cy="6" r="3"/><path d="M5 9v6"/><circle cx="5" cy="18" r="3"/><path d="M12 3v18"/>'),
    ('eye-off', 'M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575'),
    ('file-code', 'M4 12.15V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.706.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12'),
    ('file-text', 'M10 9H8"/><path d="M16 13H8"/><path d="M16 17H8"/>'),
    ('file-plus', 'M14 2v5a1 1 0 0 0 1 1h5"/><path d="M9 15h6"/><path d="M12 18v-6"/>'),
    ('file-pen', 'M12.659 22H18a2 2 0 0 0 2-2V8'),
    ('file-diff', 'M10 12.5 8 15l2 2.5"/><path d="m14 12.5 2 2.5-2 2.5"/>'),
    ('folder-open', 'm6 14 1.5-2.9A2 2 0 0 1 9.24 10H20'),
    ('folder-plus', '<path d="M12 10v6"/><path d="M9 13h6"/><path d="M20 20a2 2 0 0 0 2-2V8'),
    ('folder-git', 'M18 19a5 5 0 0 1-5-5v8"/><path d="M9 20H4a2 2 0 0 1-2-2V5'),
    ('list-end', '<path d="M16 5H3"/><path d="M16 12H3"/><path d="M9 19H3"/><path d="m16 16-3 3 3 3"/>'),
    ('corner-down-left', '<path d="M20 4v7a4 4 0 0 1-4 4H4"/><path d="m9 10-5 5 5 5"/>'),
    ('upload', '<path d="M12 3v12"/><path d="m17 8-5-5-5 5"/><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>'),
    ('archive', '<rect width="20" height="5" x="2" y="3" rx="1"/><path d="M4 8v11a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8"/><path d="M10 12h4"/>'),
    ('star', 'M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679'),
    ('thumbs-up', 'M15 5.88 14 10h5.83a2 2 0 0 1 1.92 2.56'),
    ('thumbs-down', 'M9 18.12 10 14H4.17a2 2 0 0 1-1.92-2.56'),
    ('wifi', '<path d="M12 20h.01"/><path d="M2 8.82a15 15 0 0 1 20 0"/><path d="M5 12.859a10 10 0 0 1 14 0"/>'),
    ('wifi-off', '<path d="M22 8.82a15 15 0 0 0-11.288-3.764"/><path d="m2 2 20 20"/>'),
    ('layers', 'M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83'),
    ('panel-left', '<rect width="18" height="18" x="3" y="3" rx="2"/><path d="M9 3v18"/>'),
    ('layout-panel', '<rect width="18" height="18" x="3" y="3" rx="2"/><path d="M3 9h18"/><path d="M9 21V9"/>'),
    ('wallet', 'M19 7V4a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15'),
    ('activity', 'M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36'),
    ('refresh', '<path d="M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8"/><path d="M21 3v5h-5"/><path d="M21 12a9 9 0 0 1-9 9'),
    ('circle-check', '<circle cx="12" cy="12" r="10"/><path d="m9 12 2 2 4-4"/>'),
    ('circle-alert', '<circle cx="12" cy="12" r="10"/><line x1="12" x2="12" y1="8" y2="12"/><line x1="12" x2="12.01" y1="16" y2="16"/>'),
    ('circle-x', '<circle cx="12" cy="12" r="10"/><path d="m15 9-6 6"/><path d="m9 9 6 6"/>'),
    ('help-circle', '<circle cx="12" cy="12" r="10"/><path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3"/><path d="M12 17h.01"/>'),
    ('external-link', '<path d="M15 3h6v6"/><path d="M10 14 21 3"/><path d="M18 13v6a2 2 0 0 1-2 2H5'),
    ('keyboard', '<path d="M10 8h.01"/><path d="M12 12h.01"/><path d="M14 8h.01"/><path d="M16 12h.01"/><path d="M18 8h.01"/><path d="M6 8h.01"/>'),
    ('vibrate', '<path d="m2 8 2 2-2 2 2 2-2 2"/><path d="m22 8-2 2 2 2-2 2 2 2"/>'),
    ('move', '<path d="M12 2v20"/><path d="m15 19-3 3-3-3"/><path d="m19 9 3 3-3 3"/><path d="M2 12h20"/>'),
    ('split', '<rect width="18" height="18" x="3" y="3" rx="2"/><path d="M12 3v18"/>'),
    ('shield-check', 'C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z"/><path d="m9 12 2 2 4-4"/>'),
    ('shield-alert', 'C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z"/><path d="M12 8v4"/><path d="M12 16h.01"/>'),
    ('shield-off', 'M5 5a1 1 0 0 0-1 1v7c0 5 3.5 7.5 7.67 8.94'),
    ('tag', 'M13.172 2a2 2 0 0 1 1.414.586l6.71 6.71'),
    ('table', '<path d="M12 3v18"/><rect width="18" height="18" x="3" y="3" rx="2"/><path d="M3 9h18"/><path d="M3 15h18"/>'),
    ('bar-chart', '<path d="M3 3v16a2 2 0 0 0 2 2h16"/><path d="M18 17V9"/><path d="M13 17V5"/><path d="M8 17v-3"/>'),
    ('fingerprint', 'M12 10a2 2 0 0 0-2 2c0 1.02-.1 2.51-.26 4'),
    ('history', '<path d="M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/><path d="M12 7v5l4 2"/>'),
    ('filter', '<path d="M2 5h20"/><path d="M6 12h12"/><path d="M9 19h6"/>'),
    ('palette', 'M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5'),
    ('monitor', '<rect width="20" height="14" x="2" y="3" rx="2"/><line x1="8" x2="16" y1="21" y2="21"/>'),
    ('laptop', 'M18 5a2 2 0 0 1 2 2v8.526a2 2 0 0 0 .212.897'),
    ('bot', '<path d="M12 8V4H8"/><rect width="16" height="12" x="4" y="8" rx="2"/>'),
    ('paperclip', 'm16 6-8.414 8.586a2 2 0 0 0 2.829 2.829'),
    ('webhook', 'M18 16.98h-5.99c-1.1 0-1.95.94-2.48 1.9'),
    ('save', 'M15.2 3a2 2 0 0 1 1.4.6l3.8 3.8a2 2 0 0 1 .6 1.4V19'),
    ('clipboard', '<rect width="8" height="4" x="8" y="2" rx="1" ry="1"/><path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2"/>'),
    ('bell-off', 'M17 17H4a1 1 0 0 1-.74-1.673C4.59 13.956'),
    ('check-check', '<path d="M18 6 7 17l-5-5"/><path d="m22 10-7.5 7.5L13 16"/>'),
    ('incognito', 'M14 18a2 2 0 0 0-4 0"/><path d="m19 11-2.11-6.657'),
    ('loader', '<path d="M12 2v4"/><path d="m16.2 7.8 2.9-2.9"/><path d="M18 12h4"/>'),
    ('mic-off', '<path d="M15 9.34V5a3 3 0 0 0-5.68-1.33"/>'),
    ('terminal-prompt', '<path d="M12 19h8"/><path d="m4 17 6-6-6-6"/>'),
    ('languages', '<path d="m5 8 6 6"/><path d="m4 14 6-6 2-3"/><path d="M2 5h12"/>'),
    ('hard-drive', 'M2.212 11.577a2 2 0 0 0-.212.896V18a2 2 0 0 0 2 2h16'),
    ('repeat', '<path d="m17 2 4 4-4 4"/><path d="M3 11v-1a4 4 0 0 1 4-4h14"/>'),
    ('timer', '<line x1="10" x2="14" y1="2" y2="2"/><line x1="12" x2="15" y1="14" y2="11"/><circle cx="12" cy="14" r="8"/>'),
    ('cloud', '<path d="M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z"/>'),
    ('zoom-in', '<circle cx="11" cy="11" r="8"/><line x1="21" x2="16.65" y1="21" y2="16.65"/><line x1="11" x2="11" y1="8" y2="14"/>'),
    ('zoom-out', '<circle cx="11" cy="11" r="8"/><line x1="21" x2="16.65" y1="21" y2="16.65"/><line x1="8" x2="14" y1="11" y2="11"/>'),
    ('orbit', 'M20.341 6.484A10 10 0 0 1 10.266 21.85'),
    ('square-check', '<rect width="18" height="18" x="3" y="3" rx="2"/><path d="m9 12 2 2 4-4"/>'),
    ('list', '<path d="M3 5h.01"/><path d="M3 12h.01"/><path d="M3 19h.01"/><path d="M8 5h13"/>'),
    ('gift', 'M7.5 7a1 1 0 0 1 0-5A4.8 8 0 0 1 12 7'),
    ('file-stack', 'M15 2h-4a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h8'),
    ('redo-2', '<path d="m15 14 5-5-5-5"/><path d="M20 9H9.5A5.5 5.5 0 0 0 4 14.5'),
    ('square-code', '<path d="m10 9-3 3 3 3"/><path d="m14 15 3-3-3-3"/><rect x="3" y="3" width="18" height="18" rx="2"/>'),
]

# Единственная короткая геометрическая иконка `/`, которой нет в Lucide DSH2.html (команды `/`).
EXTRA_ICONS = {
    'slash': [('M15 4 9 20', False, True, None)],
}


def find_match(svgs24, sig, name):
    # Сначала точное совпадение, затем подстрочное (самое короткое)
    exact = [s for s in svgs24 if s == sig]
    if exact:
        return exact[0]
    matches = [s for s in svgs24 if sig in s]
    if not matches:
        raise RuntimeError(f'No Lucide SVG match in DSH2.html for "{name}" (sig={sig!r})')
    matches.sort(key=len)
    return matches[0]


def main():
    screens = load_dsh2_screens(HTML_PATH)
    svgs24, logo40 = extract_svgs(screens)

    entries = []
    props = []
    for name, sig in ICON_SIGNATURES:
        inner = find_match(svgs24, sig, name)
        parts = parse_parts(inner)
        items = [
            f'P("{d}", {str(filled).lower()}, {str(stroked).lower()}, {sw + "f" if sw else "null"})'
            for d, filled, stroked, sw in parts
        ]
        entries.append(f'        "{name}" to listOf({", ".join(items)}),')
        kname = ''.join(w.capitalize() for w in name.split('-'))
        props.append(f'    val {kname}: ImageVector get() = get("{name}")')

    for name, parts in EXTRA_ICONS.items():
        items = [
            f'P("{d}", {str(filled).lower()}, {str(stroked).lower()}, {sw + "f" if sw else "null"})'
            for d, filled, stroked, sw in parts
        ]
        entries.append(f'        "{name}" to listOf({", ".join(items)}),')
        kname = ''.join(w.capitalize() for w in name.split('-'))
        props.append(f'    val {kname}: ImageVector get() = get("{name}")')

    # Извлечь 7 лепестков логотипа DSH (40x40)
    petals = re.findall(r'transform="rotate\(([-\d.]+) 20 20\)"\s+d="([^"]+)"', logo40)
    if len(petals) != 7:
        raise RuntimeError(f'Expected 7 petals in 40x40 DSH logo, got {len(petals)}')
    petal_lines = [f'        {float(deg):g}f to "{d}",' for deg, d in petals]

    kt = '''package com.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * Иконки Дизайн-системы DSH 2.0 — полный набор Lucide (сетка 24 dp, контур 1,75 dp,
 * скруглённые концы и углы) и 7-лепестковый векторный логотип DSH (`viewBox 0 0 40 40`).
 * Сгенерировано из `docs/design/DSH2.html` скриптом `docs/design/tools/glyphs.py`, руками не править.
 */
object DshGlyphs {
    private class P(val d: String, val fill: Boolean, val stroke: Boolean, val width: Float?)

    private val cache = HashMap<String, ImageVector>()

    /** 7-лепестковый логотип DSH 2.0 (`viewBox 0 0 40 40`, контур 1,85). */
    val Dsh: ImageVector by lazy {
        ImageVector.Builder(
            name = "dsh-logo-2",
            defaultWidth = 40.dp,
            defaultHeight = 40.dp,
            viewportWidth = 40f,
            viewportHeight = 40f,
        ).apply {
            for ((deg, pathData) in logoPetals) {
                group(rotate = deg, pivotX = 20f, pivotY = 20f) {
                    addPath(
                        pathData = addPathNodes(pathData),
                        fill = null,
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = 1.85f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }
        }.build()
    }

    /** Символ Lucide [name] с толщиной контура [stroke] (по умолчанию 1,75 dp). */
    fun get(name: String, stroke: Float = 1.75f): ImageVector = synchronized(cache) {
        if (name == "dsh") return@synchronized Dsh
        val resolved = if (parts.containsKey(name)) name else "info"
        cache.getOrPut("$resolved@$stroke") {
            val b = ImageVector.Builder(
                name = "dsh-$resolved",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            for (p in parts.getValue(resolved)) {
                b.addPath(
                    pathData = addPathNodes(p.d),
                    fill = if (p.fill) SolidColor(Color.Black) else null,
                    stroke = if (p.stroke) SolidColor(Color.Black) else null,
                    strokeLineWidth = p.width ?: stroke,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
            b.build()
        }
    }

    /** Мелкая иконка (15–16 dp): чуть более плотная линия для читаемости. */
    fun xs(name: String): ImageVector = get(name, 2f)

''' + '\n'.join(props) + '''

    private val logoPetals: List<Pair<Float, String>> = listOf(
''' + '\n'.join(petal_lines) + '''
    )

    private val parts: Map<String, List<P>> = mapOf(
''' + '\n'.join(entries) + '''
    )
}
'''
    open(OUT_PATH, 'w', encoding='utf-8').write(kt)
    lines = kt.count('\n') + 1
    print(f'Generated {OUT_PATH}: {len(entries)} Lucide glyphs + 7-petal Dsh logo ({lines} lines)')
    assert lines < 700, f'DshGlyphs.kt exceeded 700 lines ({lines})!'


if __name__ == '__main__':
    main()
