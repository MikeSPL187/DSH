package com.dsh

import com.dsh.core.model.Tr
import com.dsh.feature.chat.TexUnicodeFallback

/**
 * Автономные HTML/SVG/MathML рендереры для Live Canvas (`https://dsh.canvas/`):
 * - Mermaid: зум (`-`, `100%`, `+`, 1-пальцевый пан, 2-пальцевый pinch-zoom `0.25x..4.0x`, колесо)
 *   + офлайн SVG-рендереры `sequenceDiagram`, `classDiagram`, `stateDiagram` / `stateDiagram-v2`, `flowchart`;
 * - LaTeX/TeX: MathML-рендерер матриц (`pmatrix`, `bmatrix`, `Bmatrix`, `vmatrix`, `Vmatrix`, `matrix`, `cases`),
 *   операторов (`\sum`, `\prod`, `\int`, `\oint`, `\lim`) с `<munder>`/`<mover>`/`<munderover>`/`<msub>`/`<msubsup>`.
 */
internal object CanvasStageZoomAndTex {

    fun buildMermaidDocument(rawMermaid: String, title: String, dark: Boolean): String {
        val encoded = CanvasHtmlBuilder.jsonJsString(rawMermaid)
        val safeTitle = CanvasHtmlBuilder.escapeHtml(title.ifBlank { "Mermaid" })
        val rawSrc = Tr.t("Source", "Исходник")
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="${if (dark) "dark light" else "light dark"}">
              <title>$safeTitle</title>
              <style>
                ${CanvasHtmlBuilder.themeCss(dark)}
                body { display: flex; flex-direction: column; height: 100dvh; overflow: hidden; }
                .bar { display: flex; gap: 8px; align-items: center; padding: 8px 12px; border-bottom: 1px solid var(--line); background: var(--s1); flex-wrap: wrap; }
                .bar button { min-width: 40px; min-height: 40px; border: 1px solid var(--line); border-radius: 10px; background: var(--s2); color: var(--t1); font-size: 13px; font-weight: 600; padding: 0 12px; cursor: pointer; }
                .bar button[aria-pressed="true"] { background: var(--accent); color: #fff; border-color: var(--accent); }
                .bar .spacer { flex: 1; }
                .stage { flex: 1; position: relative; overflow: hidden; touch-action: none; }
                #viewport { width: 100%; height: 100%; transform-origin: 0 0; display: flex; align-items: flex-start; justify-content: center; padding: 20px; }
                pre.src { display: none; margin: 16px; background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 14px; overflow: auto; max-height: calc(100dvh - 88px); font-size: 13px; line-height: 1.5; }
                .show-src pre.src { display: block; }
                .show-src .stage { overflow: auto; touch-action: auto; }
                .show-src #viewport, .show-src .zoom-btn { display: none; }
                svg { display: block; overflow: visible; }
              </style>
            </head>
            <body>
              <div class="bar">
                <button type="button" id="toggleSrc" aria-pressed="false">${CanvasHtmlBuilder.escapeHtml(rawSrc)}</button>
                <div class="spacer"></div>
                <button type="button" id="zoomOut" class="zoom-btn" aria-label="${CanvasHtmlBuilder.escapeHtml(Tr.t("Zoom out", "Уменьшить"))}">−</button>
                <button type="button" id="zoomReset" class="zoom-btn" aria-label="${CanvasHtmlBuilder.escapeHtml(Tr.t("Reset zoom", "Сбросить масштаб"))}">100%</button>
                <button type="button" id="zoomIn" class="zoom-btn" aria-label="${CanvasHtmlBuilder.escapeHtml(Tr.t("Zoom in", "Увеличить"))}">+</button>
              </div>
              <div class="stage" id="stage">
                <div id="viewport"><div id="diagram"></div></div>
                <pre class="src" id="source"></pre>
              </div>
              <script>
                (function() {
                  var src = $encoded;
                  document.getElementById('source').textContent = src;
                  var toggleBtn = document.getElementById('toggleSrc'), zoomBtns = document.querySelectorAll('.zoom-btn');
                  var lblSrc = ${CanvasHtmlBuilder.jsonJsString(rawSrc)}, lblDiag = ${CanvasHtmlBuilder.jsonJsString(Tr.t("Diagram", "Диаграмма"))};
                  function syncSrc() { var on = document.body.classList.contains('show-src'); toggleBtn.setAttribute('aria-pressed', String(on)); toggleBtn.textContent = on ? lblDiag : lblSrc; for (var z = 0; z < zoomBtns.length; z++) zoomBtns[z].disabled = on; }
                  toggleBtn.onclick = function() { document.body.classList.toggle('show-src'); syncSrc(); };
                  var scale = 1, panX = 0, panY = 0, MIN_Z = 0.25, MAX_Z = 4.0;
                  var vp = document.getElementById('viewport'), stage = document.getElementById('stage'), resetBtn = document.getElementById('zoomReset');
                  function clampZ(z) { return Math.min(MAX_Z, Math.max(MIN_Z, z)); }
                  function applyTransform() {
                    vp.style.transform = 'translate(' + panX + 'px,' + panY + 'px) scale(' + scale + ')';
                    resetBtn.textContent = Math.round(scale * 100) + '%';
                  }
                  function zoomAt(factor, cx, cy) {
                    var next = clampZ(scale * factor), ratio = next / scale;
                    panX = cx - (cx - panX) * ratio; panY = cy - (cy - panY) * ratio; scale = next;
                    applyTransform();
                  }
                  document.getElementById('zoomIn').onclick = function() { zoomAt(1.25, stage.clientWidth / 2, stage.clientHeight / 2); };
                  document.getElementById('zoomOut').onclick = function() { zoomAt(0.8, stage.clientWidth / 2, stage.clientHeight / 2); };
                  resetBtn.onclick = function() { scale = 1; panX = 0; panY = 0; applyTransform(); };

                  var drag = null, pinch = null;
                  stage.addEventListener('touchstart', function(e) {
                    if (document.body.classList.contains('show-src')) return;
                    if (e.touches.length === 1) {
                      pinch = null; drag = { x: e.touches[0].clientX - panX, y: e.touches[0].clientY - panY };
                    } else if (e.touches.length === 2) {
                      drag = null;
                      var dx = e.touches[1].clientX - e.touches[0].clientX, dy = e.touches[1].clientY - e.touches[0].clientY;
                      pinch = { dist: Math.max(1, Math.hypot(dx, dy)), scale: scale, panX: panX, panY: panY,
                        mx: (e.touches[0].clientX + e.touches[1].clientX) / 2, my: (e.touches[0].clientY + e.touches[1].clientY) / 2 };
                    }
                  }, { passive: true });
                  stage.addEventListener('touchmove', function(e) {
                    if (document.body.classList.contains('show-src')) return;
                    if (e.touches.length === 1 && drag) {
                      e.preventDefault();
                      panX = e.touches[0].clientX - drag.x; panY = e.touches[0].clientY - drag.y; applyTransform();
                    } else if (e.touches.length === 2 && pinch) {
                      e.preventDefault();
                      var dx = e.touches[1].clientX - e.touches[0].clientX, dy = e.touches[1].clientY - e.touches[0].clientY;
                      var next = clampZ(pinch.scale * (Math.max(1, Math.hypot(dx, dy)) / pinch.dist));
                      var r = stage.getBoundingClientRect(), cx = pinch.mx - r.left, cy = pinch.my - r.top, ratio = next / pinch.scale;
                      scale = next; panX = cx - (cx - pinch.panX) * ratio; panY = cy - (cy - pinch.panY) * ratio; applyTransform();
                    }
                  }, { passive: false });
                  stage.addEventListener('touchend', function() { drag = null; pinch = null; }, { passive: true });
                  stage.addEventListener('wheel', function(e) {
                    if (document.body.classList.contains('show-src')) return;
                    e.preventDefault();
                    var r = stage.getBoundingClientRect();
                    zoomAt(e.deltaY < 0 ? 1.12 : 0.89, e.clientX - r.left, e.clientY - r.top);
                  }, { passive: false });

                  var lines = src.split(/\r?\n/).map(function(l) { return l.trim(); }).filter(function(l) { return l && l.indexOf('%%') !== 0; });
                  var header = (lines[0] || '').toLowerCase(), ns = 'http://www.w3.org/2000/svg';
                  function el(tag, attrs, text) {
                    var n = document.createElementNS(ns, tag);
                    for (var k in attrs) if (attrs[k] !== '') n.setAttribute(k, String(attrs[k]));
                    if (text !== undefined) n.textContent = text;
                    return n;
                  }
                  function arrowHead(svg, x1, y1, x2, y2, kind) {
                    var ang = Math.atan2(y2 - y1, x2 - x1), c = Math.cos(ang), s = Math.sin(ang);
                    function pt(px, py) { return (x2 + px * c - py * s).toFixed(1) + ',' + (y2 + px * s + py * c).toFixed(1); }
                    if (kind === 'inherit') svg.appendChild(el('polygon', { points: pt(0,0) + ' ' + pt(-11,-6) + ' ' + pt(-11,6), fill: 'var(--bg)', stroke: 'var(--accent)', 'stroke-width': 1.6 }));
                    else if (kind === 'comp' || kind === 'agg') svg.appendChild(el('polygon', { points: pt(0,0) + ' ' + pt(-7,-5) + ' ' + pt(-14,0) + ' ' + pt(-7,5), fill: kind === 'comp' ? 'var(--accent)' : 'var(--bg)', stroke: 'var(--accent)', 'stroke-width': 1.5 }));
                    else if (kind === 'arrow') svg.appendChild(el('polygon', { points: pt(0,0) + ' ' + pt(-9,-4.5) + ' ' + pt(-9,4.5), fill: 'var(--accent)' }));
                  }
                  var target = document.getElementById('diagram');

                  if (header.indexOf('sequencediagram') === 0) {
                    var actors = [], actorIdx = {}, actorLabels = {}, msgs = [];
                    function ensureActor(a, lbl) {
                      if (actorIdx[a] === undefined) { actorIdx[a] = actors.length; actors.push(a); }
                      if (lbl) actorLabels[a] = lbl;
                    }
                    for (var i = 1; i < lines.length; i++) {
                      var pm = lines[i].match(/^(?:participant|actor)\s+([A-Za-z0-9_.-]+)(?:\s+as\s+(.+))?$/i);
                      if (pm) { ensureActor(pm[1], (pm[2] || '').replace(/^"|"$/g, '')); continue; }
                      var mm = lines[i].match(/^([A-Za-z0-9_.-]+)\s*(-+>+|--+>+)\s*([A-Za-z0-9_.-]+)\s*:\s*(.*)$/);
                      if (mm) { ensureActor(mm[1]); ensureActor(mm[3]); msgs.push({ from: mm[1], to: mm[3], dashed: mm[2].indexOf('--') === 0, label: mm[4] }); }
                    }
                    if (actors.length === 0) { document.body.classList.add('show-src'); syncSrc(); return; }
                    var colW = 156, padX = 40, topY = 24, rowH = 52;
                    var w = Math.max(320, actors.length * colW + padX * 2), h = topY + 64 + Math.max(1, msgs.length) * rowH + 32;
                    var svg = el('svg', { viewBox: '0 0 ' + w + ' ' + h, width: w, height: h });
                    actors.forEach(function(a, idx) {
                      var x = padX + idx * colW + colW / 2;
                      svg.appendChild(el('line', { x1: x, y1: topY + 36, x2: x, y2: h - 20, stroke: 'var(--line)', 'stroke-width': 1.5, 'stroke-dasharray': '4 4' }));
                      svg.appendChild(el('rect', { x: x - 60, y: topY, width: 120, height: 34, rx: 10, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.5 }));
                      svg.appendChild(el('text', { x: x, y: topY + 21, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13 }, (actorLabels[a] || a).slice(0, 18)));
                    });
                    msgs.forEach(function(m, idx) {
                      var y = topY + 68 + idx * rowH, x1 = padX + actorIdx[m.from] * colW + colW / 2, x2 = padX + actorIdx[m.to] * colW + colW / 2;
                      svg.appendChild(el('line', { x1: x1, y1: y, x2: x2, y2: y, stroke: 'var(--accent)', 'stroke-width': 1.8, 'stroke-dasharray': m.dashed ? '5 4' : '' }));
                      arrowHead(svg, x1, y, x2, y, 'arrow');
                      svg.appendChild(el('text', { x: (x1 + x2) / 2, y: y - 8, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 12 }, m.label));
                    });
                    target.appendChild(svg);
                    return;
                  }

                  if (header.indexOf('classdiagram') === 0) {
                    var clsMap = {}, clsOrder = [], rels = [], curCls = null;
                    function ensureCls(rawName) {
                      var clean = rawName.replace(/~[^~]*~/g, '').trim();
                      if (!clean) return null;
                      if (!clsMap[clean]) { clsMap[clean] = { id: clean, title: rawName.trim(), stereo: '', fields: [], methods: [] }; clsOrder.push(clean); }
                      return clsMap[clean];
                    }
                    function addMember(c, mem) {
                      var t = mem.trim();
                      if (!t || t === '{' || t === '}') return;
                      var sm = t.match(/^<<([^>]+)>>$/);
                      if (sm) { c.stereo = '«' + sm[1] + '»'; return; }
                      if (t.indexOf('(') >= 0) c.methods.push(t); else c.fields.push(t);
                    }
                    for (var ci = 1; ci < lines.length; ci++) {
                      var ln = lines[ci];
                      if (curCls) { if (ln === '}') curCls = null; else addMember(curCls, ln); continue; }
                      var openM = ln.match(/^class\s+([A-Za-z0-9_~.-]+)(?:\s*\["?([^"\]]+)"?\])?\s*(\{)?$/);
                      if (openM) { var co = ensureCls(openM[1]); if (co && openM[2]) co.title = openM[2]; if (co && openM[3]) curCls = co; continue; }
                      var stM = ln.match(/^<<([^>]+)>>\s+([A-Za-z0-9_.-]+)$/);
                      if (stM) { var sc = ensureCls(stM[2]); if (sc) sc.stereo = '«' + stM[1] + '»'; continue; }
                      var relM = ln.match(/^([A-Za-z0-9_.-]+)(?:\s+"[^"]*")?\s+(<\|--|--\|>|<\|\.\.|\.\.\|>|\*--|--\*|o--|--o|<--|-->|<\.\.|\.\.>|--|\.\.)\s+(?:"[^"]*"\s+)?([A-Za-z0-9_.-]+)(?:\s*:\s*(.+))?$/);
                      if (relM) { var ca = ensureCls(relM[1]), cb = ensureCls(relM[3]); if (ca && cb) rels.push({ a: ca.id, op: relM[2], b: cb.id, label: (relM[4] || '').trim() }); continue; }
                      var memM = ln.match(/^([A-Za-z0-9_.-]+)\s*:\s*(.+)$/);
                      if (memM) { var mc = ensureCls(memM[1]); if (mc) addMember(mc, memM[2]); }
                    }
                    if (clsOrder.length === 0) { document.body.classList.add('show-src'); syncSrc(); return; }
                    var cols = Math.min(3, Math.max(1, Math.ceil(Math.sqrt(clsOrder.length))));
                    var cw = 200, gx = 64, gy = 56, padC = 32, cPos = {}, rowTops = [padC], rowHeights = [];
                    clsOrder.forEach(function(id, idx) {
                      var c = clsMap[id];
                      c.h = (c.stereo ? 46 : 32) + (c.fields.length ? c.fields.length * 18 + 10 : 8) + (c.methods.length ? c.methods.length * 18 + 10 : 8);
                      var r = Math.floor(idx / cols);
                      rowHeights[r] = Math.max(rowHeights[r] || 60, c.h);
                    });
                    for (var rIdx = 1; rIdx < rowHeights.length; rIdx++) rowTops[rIdx] = rowTops[rIdx - 1] + rowHeights[rIdx - 1] + gy;
                    var maxCW = 340, maxCH = 200;
                    clsOrder.forEach(function(id, idx) {
                      var col = idx % cols, r = Math.floor(idx / cols), x = padC + col * (cw + gx), y = rowTops[r];
                      cPos[id] = { x: x, y: y, w: cw, h: clsMap[id].h };
                      maxCW = Math.max(maxCW, x + cw + padC); maxCH = Math.max(maxCH, y + clsMap[id].h + padC);
                    });
                    var csvg = el('svg', { viewBox: '0 0 ' + maxCW + ' ' + maxCH, width: maxCW, height: maxCH });
                    rels.forEach(function(rel) {
                      var p1 = cPos[rel.a], p2 = cPos[rel.b];
                      var c1x = p1.x + p1.w / 2, c1y = p1.y + p1.h / 2, c2x = p2.x + p2.w / 2, c2y = p2.y + p2.h / 2;
                      var horiz = Math.abs(c2x - c1x) > Math.abs(c2y - c1y);
                      var x1 = horiz ? (c2x >= c1x ? p1.x + p1.w : p1.x) : c1x, y1 = horiz ? c1y : (c2y >= c1y ? p1.y + p1.h : p1.y);
                      var x2 = horiz ? (c2x >= c1x ? p2.x : p2.x + p2.w) : c2x, y2 = horiz ? c2y : (c2y >= c1y ? p2.y : p2.y + p2.h);
                      csvg.appendChild(el('line', { x1: x1, y1: y1, x2: x2, y2: y2, stroke: 'var(--accent)', 'stroke-width': 1.7, 'stroke-dasharray': rel.op.indexOf('..') >= 0 ? '5 4' : '' }));
                      var op = rel.op;
                      if (op === '<|--' || op === '<|..') arrowHead(csvg, x2, y2, x1, y1, 'inherit');
                      else if (op === '--|>' || op === '..|>') arrowHead(csvg, x1, y1, x2, y2, 'inherit');
                      else if (op === '*--') arrowHead(csvg, x2, y2, x1, y1, 'comp');
                      else if (op === '--*') arrowHead(csvg, x1, y1, x2, y2, 'comp');
                      else if (op === 'o--') arrowHead(csvg, x2, y2, x1, y1, 'agg');
                      else if (op === '--o') arrowHead(csvg, x1, y1, x2, y2, 'agg');
                      else if (op === '-->' || op === '..>') arrowHead(csvg, x1, y1, x2, y2, 'arrow');
                      else if (op === '<--' || op === '<..') arrowHead(csvg, x2, y2, x1, y1, 'arrow');
                      if (rel.label) csvg.appendChild(el('text', { x: (x1 + x2) / 2, y: (y1 + y2) / 2 - 6, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 11.5 }, rel.label.slice(0, 24)));
                    });
                    clsOrder.forEach(function(id) {
                      var c = clsMap[id], p = cPos[id], cy = p.y + 18;
                      csvg.appendChild(el('rect', { x: p.x, y: p.y, width: p.w, height: p.h, rx: 10, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.6 }));
                      if (c.stereo) { csvg.appendChild(el('text', { x: p.x + p.w / 2, y: cy - 2, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 10.5 }, c.stereo)); cy += 16; }
                      csvg.appendChild(el('text', { x: p.x + p.w / 2, y: cy + 2, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13, 'font-weight': '700' }, c.title.slice(0, 24)));
                      var sep1 = cy + 12, fy = sep1 + 16;
                      csvg.appendChild(el('line', { x1: p.x, y1: sep1, x2: p.x + p.w, y2: sep1, stroke: 'var(--line)', 'stroke-width': 1 }));
                      c.fields.forEach(function(f) { csvg.appendChild(el('text', { x: p.x + 10, y: fy, fill: 'var(--t2)', 'font-size': 11.5, 'font-family': 'monospace' }, f.slice(0, 26))); fy += 18; });
                      var sep2 = c.fields.length ? fy - 6 : sep1 + 8, my = sep2 + 16;
                      csvg.appendChild(el('line', { x1: p.x, y1: sep2, x2: p.x + p.w, y2: sep2, stroke: 'var(--line)', 'stroke-width': 1 }));
                      c.methods.forEach(function(m) { csvg.appendChild(el('text', { x: p.x + 10, y: my, fill: 'var(--t1)', 'font-size': 11.5, 'font-family': 'monospace' }, m.slice(0, 26))); my += 18; });
                    });
                    target.appendChild(csvg);
                    return;
                  }

                  if (header.indexOf('statediagram') === 0) {
                    var stMap = {}, stOrder = [], stEdges = [];
                    function ensureSt(id, label, kind) {
                      if (!stMap[id]) { stMap[id] = { id: id, label: label || id, desc: [], kind: kind || 'state' }; stOrder.push(id); }
                      else if (label && stMap[id].label === id) stMap[id].label = label;
                      return id;
                    }
                    for (var si = 1; si < lines.length; si++) {
                      var sl = lines[si];
                      if (sl === '}' || /^direction\s+/i.test(sl)) continue;
                      var asM = sl.match(/^state\s+"([^"]+)"\s+as\s+([A-Za-z0-9_.-]+)\s*\{?$/);
                      if (asM) { ensureSt(asM[2], asM[1]); continue; }
                      var blkM = sl.match(/^state\s+([A-Za-z0-9_.-]+)\s*\{$/);
                      if (blkM) { ensureSt(blkM[1], blkM[1]); continue; }
                      var trM = sl.match(/^(\[\*\]|[A-Za-z0-9_.-]+)\s*--+>\s*(\[\*\]|[A-Za-z0-9_.-]+)(?:\s*:\s*(.+))?$/);
                      if (trM) {
                        var fromId = trM[1] === '[*]' ? ensureSt('__start__', '', 'start') : ensureSt(trM[1]);
                        var toId = trM[2] === '[*]' ? ensureSt('__end__', '', 'end') : ensureSt(trM[2]);
                        stEdges.push({ from: fromId, to: toId, label: (trM[3] || '').trim() }); continue;
                      }
                      var descM = sl.match(/^([A-Za-z0-9_.-]+)\s*:\s*(.+)$/);
                      if (descM) { ensureSt(descM[1]); stMap[descM[1]].desc.push(descM[2]); }
                    }
                    if (stOrder.length === 0) { document.body.classList.add('show-src'); syncSrc(); return; }
                    var sPos = {}, curY = 28, centerX = 190;
                    stOrder.forEach(function(id, idx) {
                      var st = stMap[id];
                      if (st.kind !== 'state') { sPos[id] = { cx: centerX, cy: curY + 14, w: 28, h: 28, x: centerX - 14, y: curY }; curY += 68; }
                      else {
                        var bh = 42 + (st.desc.length ? st.desc.length * 16 + 10 : 0), bw = 176, ox = centerX + ((idx % 2 === 0) ? -16 : 16) - bw / 2;
                        sPos[id] = { cx: ox + bw / 2, cy: curY + bh / 2, w: bw, h: bh, x: ox, y: curY }; curY += bh + 48;
                      }
                    });
                    var sw = 380, sh = Math.max(180, curY + 16), ssvg = el('svg', { viewBox: '0 0 ' + sw + ' ' + sh, width: sw, height: sh });
                    stEdges.forEach(function(e) {
                      var a = sPos[e.from], b = sPos[e.to], down = b.cy >= a.cy;
                      var x1 = a.cx, y1 = down ? a.y + a.h : a.y, x2 = b.cx, y2 = down ? b.y : b.y + b.h;
                      ssvg.appendChild(el('line', { x1: x1, y1: y1, x2: x2, y2: y2, stroke: 'var(--accent)', 'stroke-width': 1.8 }));
                      arrowHead(ssvg, x1, y1, x2, y2, 'arrow');
                      if (e.label) ssvg.appendChild(el('text', { x: (x1 + x2) / 2 + 8, y: (y1 + y2) / 2, fill: 'var(--t2)', 'font-size': 11.5 }, e.label.slice(0, 28)));
                    });
                    stOrder.forEach(function(id) {
                      var st = stMap[id], p = sPos[id];
                      if (st.kind === 'start') ssvg.appendChild(el('circle', { cx: p.cx, cy: p.cy, r: 10, fill: 'var(--accent)' }));
                      else if (st.kind === 'end') {
                        ssvg.appendChild(el('circle', { cx: p.cx, cy: p.cy, r: 12, fill: 'var(--bg)', stroke: 'var(--accent)', 'stroke-width': 2 }));
                        ssvg.appendChild(el('circle', { cx: p.cx, cy: p.cy, r: 6.5, fill: 'var(--accent)' }));
                      } else {
                        ssvg.appendChild(el('rect', { x: p.x, y: p.y, width: p.w, height: p.h, rx: 14, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.6 }));
                        ssvg.appendChild(el('text', { x: p.cx, y: p.y + 25, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13, 'font-weight': '600' }, st.label.slice(0, 22)));
                        if (st.desc.length) {
                          ssvg.appendChild(el('line', { x1: p.x, y1: p.y + 36, x2: p.x + p.w, y2: p.y + 36, stroke: 'var(--line)', 'stroke-width': 1 }));
                          st.desc.forEach(function(d, di) { ssvg.appendChild(el('text', { x: p.x + 12, y: p.y + 52 + di * 16, fill: 'var(--t2)', 'font-size': 11.5 }, d.slice(0, 24))); });
                        }
                      }
                    });
                    target.appendChild(ssvg);
                    return;
                  }

                  var nodes = {}, nodeOrder = [], edges = [], isLR = /\b(lr|rl)\b/.test(header);
                  function parseNode(tok) {
                    var m = tok.trim().match(/^([A-Za-z0-9_.-]+)\s*(?:\[\"?([^\"]+?)\"?\]|\(\"?([^\"]+?)\"?\)|\{\"?([^\"]+?)\"?\})?$/);
                    if (!m) return null;
                    var id = m[1], lbl = m[2] || m[3] || m[4] || id;
                    if (!nodes[id]) { nodes[id] = { id: id, label: lbl }; nodeOrder.push(id); }
                    else if (m[2] || m[3] || m[4]) nodes[id].label = lbl;
                    return id;
                  }
                  for (var j = 1; j < lines.length; j++) {
                    var em = lines[j].match(/^(.+?)\s*(?:-->|==>|-.->|---)\s*(?:\|([^|]+)\|\s*)?(.+)$/);
                    if (em) { var a = parseNode(em[1]), b = parseNode(em[3]); if (a && b) edges.push({ from: a, to: b, label: (em[2] || '').trim() }); }
                  }
                  if (nodeOrder.length === 0) { document.body.classList.add('show-src'); syncSrc(); return; }
                  var boxW = 160, boxH = 44, gapX = 56, gapY = 54, pad = 28, pos = {}, maxX = 320, maxY = 180;
                  nodeOrder.forEach(function(id, idx) {
                    pos[id] = isLR ? { x: pad + idx * (boxW + gapX), y: pad + (idx % 2) * 32 } : { x: pad + (idx % 2) * 36, y: pad + idx * (boxH + gapY) };
                    maxX = Math.max(maxX, pos[id].x + boxW + pad); maxY = Math.max(maxY, pos[id].y + boxH + pad);
                  });
                  var fsvg = el('svg', { viewBox: '0 0 ' + maxX + ' ' + maxY, width: maxX, height: maxY });
                  edges.forEach(function(e) {
                    var p1 = pos[e.from], p2 = pos[e.to];
                    var x1 = isLR ? p1.x + boxW : p1.x + boxW / 2, y1 = isLR ? p1.y + boxH / 2 : p1.y + boxH;
                    var x2 = isLR ? p2.x : p2.x + boxW / 2, y2 = isLR ? p2.y + boxH / 2 : p2.y;
                    fsvg.appendChild(el('line', { x1: x1, y1: y1, x2: x2, y2: y2, stroke: 'var(--accent)', 'stroke-width': 1.8 }));
                    arrowHead(fsvg, x1, y1, x2, y2, 'arrow');
                    if (e.label) fsvg.appendChild(el('text', { x: (x1 + x2) / 2, y: (y1 + y2) / 2 - 6, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 11.5 }, e.label));
                  });
                  nodeOrder.forEach(function(id) {
                    var p = pos[id];
                    fsvg.appendChild(el('rect', { x: p.x, y: p.y, width: boxW, height: boxH, rx: 12, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.5 }));
                    fsvg.appendChild(el('text', { x: p.x + boxW / 2, y: p.y + 26, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13 }, nodes[id].label.slice(0, 22)));
                  });
                  target.appendChild(fsvg);
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun buildLatexDocument(rawLatex: String, title: String, dark: Boolean): String {
        val unicode = TexUnicodeFallback.render(rawLatex)
        val safeUnicode = CanvasHtmlBuilder.escapeHtml(unicode)
        val safeRaw = CanvasHtmlBuilder.escapeHtml(rawLatex)
        val stripped = TexUnicodeFallback.stripDelimiters(rawLatex)
        val mathMl = renderLatexToMathMl(stripped)
        val safeTitle = CanvasHtmlBuilder.escapeHtml(title.ifBlank { "LaTeX" })
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="${if (dark) "dark light" else "light dark"}">
              <title>$safeTitle</title>
              <style>
                ${CanvasHtmlBuilder.themeCss(dark)}
                body { padding: 20px 16px; display: flex; flex-direction: column; gap: 16px; }
                .card { background: var(--s1); border: 1px solid var(--line); border-radius: 16px; padding: 20px; overflow-x: auto; }
                .math-display { font-size: clamp(1.25rem, 1rem + 2vw, 1.85rem); line-height: 1.6; text-align: center; }
                .math-display mtd { padding: 0.15em 0.45em; }
                .unicode-fallback { font-family: ui-serif, Georgia, serif; font-size: 1.25rem; color: var(--t1); text-align: center; white-space: pre-wrap; }
                details { background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 10px 14px; }
                summary { cursor: pointer; color: var(--t2); font-size: 13px; min-height: 40px; display: flex; align-items: center; }
                pre { margin: 8px 0 0; overflow-x: auto; font-size: 12.5px; color: var(--t2); }
              </style>
            </head>
            <body>
              <div class="card">
                <div id="mathOut" class="math-display">$mathMl</div>
                <div id="unicodeOut" class="unicode-fallback" style="display:none">$safeUnicode</div>
              </div>
              <details><summary>TeX</summary><pre>$safeRaw</pre></details>
              <script>
                if (typeof MathMLElement === 'undefined') {
                  document.getElementById('mathOut').style.display = 'none';
                  document.getElementById('unicodeOut').style.display = 'block';
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private val TEX_SYMS = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π", "rho" to "ρ", "sigma" to "σ",
        "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω", "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±",
        "mp" to "∓", "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "propto" to "∝", "infty" to "∞", "partial" to "∂",
        "nabla" to "∇", "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⇔", "mapsto" to "↦",
        "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆", "cup" to "∪", "cap" to "∩",
        "emptyset" to "∅", "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to "∧", "lor" to "∨",
        "oplus" to "⊕", "otimes" to "⊗", "dots" to "…", "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
    )
    private val UNDER_OVER_OPS = mapOf(
        "sum" to "∑", "prod" to "∏", "bigcup" to "⋃", "bigcap" to "⋂",
        "lim" to "lim", "limsup" to "lim sup", "liminf" to "lim inf",
        "max" to "max", "min" to "min", "sup" to "sup", "inf" to "inf",
    )
    private val INTEGRAL_OPS = mapOf("int" to "∫", "oint" to "∮", "iint" to "∬", "iiint" to "∭")
    private val FUNC_OPS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan",
        "sinh", "cosh", "tanh", "log", "ln", "exp", "det", "arg", "ker", "dim", "gcd",
    )
    private val BBOARD = mapOf('N' to "ℕ", 'Z' to "ℤ", 'Q' to "ℚ", 'R' to "ℝ", 'C' to "ℂ", 'H' to "ℍ", 'P' to "ℙ", 'E' to "𝔼")
    private val MAT_ENVS = mapOf(
        "pmatrix" to ("(" to ")"), "smallmatrix" to ("(" to ")"), "bmatrix" to ("[" to "]"),
        "Bmatrix" to ("{" to "}"), "vmatrix" to ("|" to "|"), "Vmatrix" to ("‖" to "‖"),
        "matrix" to ("" to ""), "cases" to ("{" to ""),
    )
    private val IGNORED_TEX_CMDS = setOf("left", "right", "big", "Big", "bigg", "Bigg", "displaystyle", "textstyle", "limits", "nolimits")

    private data class TexScripts(val sub: String?, val sup: String?, val next: Int)

    internal fun renderLatexToMathMl(tex: String): String =
        "<math xmlns=\"http://www.w3.org/1998/Math/MathML\" display=\"block\">${parseTexRow(tex, 0)}</math>"

    private fun mTag(tag: String, text: String, attrs: String = ""): String =
        "<$tag$attrs>${CanvasHtmlBuilder.escapeHtml(text)}</$tag>"

    private fun skipWs(s: String, start: Int): Int {
        var idx = start
        while (idx < s.length && s[idx].isWhitespace()) idx++
        return idx
    }

    private fun readGrp(s: String, start: Int): Pair<String, Int> {
        val idx = skipWs(s, start)
        if (idx >= s.length) return "" to idx
        if (s[idx] != '{') {
            if (s[idx] == '\\') {
                var e = idx + 1
                while (e < s.length && s[e].isLetter()) e++
                if (e == idx + 1 && e < s.length) e++
                return s.substring(idx, e) to e
            }
            return s[idx].toString() to (idx + 1)
        }
        var d = 0
        var i = idx
        while (i < s.length) {
            if (s[i] == '\\') { i += 2; continue }
            if (s[i] == '{') d++
            else if (s[i] == '}') {
                d--
                if (d == 0) return s.substring(idx + 1, i) to (i + 1)
            }
            i++
        }
        return s.substring(idx + 1) to s.length
    }

    private fun isCmdAt(s: String, pos: Int, cmd: String): Boolean =
        s.startsWith(cmd, pos) && (pos + cmd.length >= s.length || !s[pos + cmd.length].isLetter())

    private fun findEnvEnd(s: String, start: Int, env: String): Pair<String, Int>? {
        var cur = start
        var nest = 1
        while (cur < s.length) {
            val sl = s.indexOf('\\', cur)
            if (sl < 0) return null
            if (isCmdAt(s, sl, "\\begin")) {
                val (name, next) = readGrp(s, sl + 6)
                if (name.trim() == env) nest++
                cur = next
            } else if (isCmdAt(s, sl, "\\end")) {
                val (name, next) = readGrp(s, sl + 4)
                if (name.trim() == env && --nest == 0) return s.substring(start, sl) to next
                cur = next
            } else {
                cur = (sl + 2).coerceAtMost(s.length)
            }
        }
        return null
    }

    private fun splitEnv(body: String): List<List<String>> {
        val rows = mutableListOf<String>()
        var rStart = 0
        var bi = 0
        var bd = 0
        var ed = 0
        while (bi < body.length) {
            when (body[bi]) {
                '{' -> { bd++; bi++ }
                '}' -> { if (bd > 0) bd--; bi++ }
                '\\' -> {
                    if (bd == 0 && ed == 0 && bi + 1 < body.length && body[bi + 1] == '\\') {
                        rows += body.substring(rStart, bi)
                        bi += 2
                        val op = skipWs(body, bi)
                        if (op < body.length && body[op] == '[') {
                            val cb = body.indexOf(']', op + 1)
                            if (cb > op) bi = cb + 1
                        }
                        rStart = bi
                    } else if (isCmdAt(body, bi, "\\begin")) {
                        ed++; bi = readGrp(body, bi + 6).second
                    } else if (isCmdAt(body, bi, "\\end")) {
                        if (ed > 0) ed--; bi = readGrp(body, bi + 4).second
                    } else {
                        bi = (bi + 2).coerceAtMost(body.length)
                    }
                }
                else -> bi++
            }
        }
        if (rStart < body.length) rows += body.substring(rStart)
        return rows.map { r ->
            val cells = mutableListOf<String>()
            var cStart = 0
            var ci = 0
            var cbd = 0
            var ced = 0
            while (ci < r.length) {
                when (r[ci]) {
                    '{' -> { cbd++; ci++ }
                    '}' -> { if (cbd > 0) cbd--; ci++ }
                    '\\' -> {
                        if (isCmdAt(r, ci, "\\begin")) { ced++; ci = readGrp(r, ci + 6).second }
                        else if (isCmdAt(r, ci, "\\end")) { if (ced > 0) ced--; ci = readGrp(r, ci + 4).second }
                        else ci = (ci + 2).coerceAtMost(r.length)
                    }
                    '&' -> if (cbd == 0 && ced == 0) { cells += r.substring(cStart, ci); ci++; cStart = ci } else ci++
                    else -> ci++
                }
            }
            cells += r.substring(cStart)
            cells
        }.filter { cells -> cells.any { it.trim().isNotEmpty() } }
    }

    private fun readScripts(s: String, start: Int, depth: Int): TexScripts {
        var idx = start
        var sub: String? = null
        var sup: String? = null
        repeat(2) {
            var p = skipWs(s, idx)
            if (p < s.length && isCmdAt(s, p, "\\limits")) {
                idx = p + 7
                p = skipWs(s, idx)
            }
            if (p < s.length && s[p] == '_' && sub == null) {
                val (g, next) = readGrp(s, p + 1)
                sub = parseTexRow(g, depth + 1)
                idx = next
            } else if (p < s.length && s[p] == '^' && sup == null) {
                val (g, next) = readGrp(s, p + 1)
                sup = parseTexRow(g, depth + 1)
                idx = next
            } else {
                return TexScripts(sub, sup, idx)
            }
        }
        return TexScripts(sub, sup, idx)
    }

    private fun attachScripts(base: String, sub: String?, sup: String?, underOver: Boolean): String {
        if (sub == null && sup == null) return base
        val tag = if (underOver) {
            if (sub != null && sup != null) "munderover" else if (sub != null) "munder" else "mover"
        } else {
            if (sub != null && sup != null) "msubsup" else if (sub != null) "msub" else "msup"
        }
        return buildString {
            append('<').append(tag).append('>').append(base)
            if (sub != null) append(sub)
            if (sup != null) append(sup)
            append("</").append(tag).append('>')
        }
    }

    private fun parseTexRow(s: String, depth: Int): String {
        if (depth > 14) return "<mrow>${mTag("mi", s)}</mrow>"
        val nodes = mutableListOf<String>()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch.isWhitespace()) { i++; continue }
            if (ch == '\\') {
                if (i + 1 < s.length && !s[i + 1].isLetter()) {
                    val esc = s[i + 1]
                    if (esc == '|') nodes += mTag("mo", "‖")
                    else if (esc in "{}%\$&#_") nodes += mTag("mo", esc.toString())
                    i += 2
                    continue
                }
                var j = i + 1
                while (j < s.length && s[j].isLetter()) j++
                val cmd = s.substring(i + 1, j)
                i = j
                when {
                    cmd == "begin" -> {
                        val (rawEnv, afterEnv) = readGrp(s, i)
                        val env = rawEnv.trim()
                        i = afterEnv
                        val fences = MAT_ENVS[env]
                        val found = if (fences != null) findEnvEnd(s, i, env) else null
                        if (fences != null && found != null) {
                            i = found.second
                            val tdAttr = if (env == "cases") " columnalign=\"left\"" else ""
                            val tbl = buildString {
                                append("<mrow>")
                                if (fences.first.isNotEmpty()) append(mTag("mo", fences.first, " stretchy=\"true\""))
                                append("<mtable>")
                                for (rCells in splitEnv(found.first)) {
                                    append("<mtr>")
                                    for (cellTxt in rCells) {
                                        append("<mtd$tdAttr>").append(parseTexRow(cellTxt.trim(), depth + 1)).append("</mtd>")
                                    }
                                    append("</mtr>")
                                }
                                append("</mtable>")
                                if (fences.second.isNotEmpty()) append(mTag("mo", fences.second, " stretchy=\"true\""))
                                append("</mrow>")
                            }
                            nodes += tbl
                        }
                    }
                    cmd == "end" -> i = readGrp(s, i).second
                    cmd == "frac" || cmd == "dfrac" || cmd == "tfrac" -> {
                        val (n1, p1) = readGrp(s, i)
                        val (n2, p2) = readGrp(s, p1)
                        i = p2
                        nodes += "<mfrac>${parseTexRow(n1, depth + 1)}${parseTexRow(n2, depth + 1)}</mfrac>"
                    }
                    cmd == "sqrt" -> {
                        var pSq = skipWs(s, i)
                        var deg: String? = null
                        if (pSq < s.length && s[pSq] == '[') {
                            val cbSq = s.indexOf(']', pSq + 1)
                            if (cbSq > pSq) { deg = s.substring(pSq + 1, cbSq); pSq = cbSq + 1 }
                        }
                        val (arg, next) = readGrp(pSq.let { s }, pSq)
                        i = next
                        nodes += if (deg != null) {
                            "<mroot>${parseTexRow(arg, depth + 1)}${parseTexRow(deg, depth + 1)}</mroot>"
                        } else {
                            "<msqrt>${parseTexRow(arg, depth + 1)}</msqrt>"
                        }
                    }
                    cmd in UNDER_OVER_OPS || cmd in INTEGRAL_OPS -> {
                        val opSym = UNDER_OVER_OPS[cmd] ?: INTEGRAL_OPS.getValue(cmd)
                        val sc = readScripts(s, i, depth)
                        i = sc.next
                        nodes += attachScripts(mTag("mo", opSym), sc.sub, sc.sup, cmd in UNDER_OVER_OPS)
                    }
                    cmd in FUNC_OPS -> {
                        val sc = readScripts(s, i, depth)
                        i = sc.next
                        nodes += attachScripts(mTag("mi", cmd, " mathvariant=\"normal\""), sc.sub, sc.sup, false)
                    }
                    cmd == "mathbb" -> {
                        val (gb, next) = readGrp(s, i)
                        i = next
                        nodes += mTag("mi", gb.map { BBOARD[it] ?: it.toString() }.joinToString(""))
                    }
                    cmd in TEX_SYMS -> nodes += mTag("mo", TEX_SYMS.getValue(cmd))
                    cmd == "text" || cmd == "textrm" || cmd == "mathrm" -> {
                        val (gt, next) = readGrp(s, i)
                        i = next
                        nodes += mTag("mtext", gt)
                    }
                    cmd.isNotEmpty() && cmd !in IGNORED_TEX_CMDS -> nodes += mTag("mi", cmd)
                }
            } else if ((ch == '^' || ch == '_') && nodes.isNotEmpty()) {
                val base = nodes.removeAt(nodes.lastIndex)
                val sc = readScripts(s, i, depth)
                i = sc.next
                nodes += attachScripts(base, sc.sub, sc.sup, false)
            } else if (ch.isDigit() || ch == '.') {
                var k = i
                while (k < s.length && (s[k].isDigit() || s[k] == '.')) k++
                nodes += mTag("mn", s.substring(i, k))
                i = k
            } else if (ch in "+-*/=<>(),[]|!:") {
                nodes += mTag("mo", ch.toString())
                i++
            } else if (ch == '{') {
                val (grp, next) = readGrp(s, i)
                i = next
                nodes += parseTexRow(grp, depth + 1)
            } else if (ch == '}') {
                i++
            } else {
                nodes += mTag("mi", ch.toString())
                i++
            }
        }
        return "<mrow>${nodes.joinToString("")}</mrow>"
    }
}
