package com.dsh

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
                .bar .spacer { flex: 1; }
                .stage { flex: 1; position: relative; overflow: hidden; touch-action: none; }
                #viewport { width: 100%; height: 100%; transform-origin: 0 0; display: flex; align-items: flex-start; justify-content: center; padding: 20px; }
                pre.src { display: none; margin: 16px; background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 14px; overflow: auto; max-height: calc(100dvh - 88px); font-size: 13px; line-height: 1.5; }
                .show-src pre.src { display: block; }
                .show-src .stage { overflow: auto; touch-action: auto; }
                .show-src #viewport { display: none; }
                svg { display: block; overflow: visible; }
              </style>
            </head>
            <body>
              <div class="bar">
                <button type="button" id="toggleSrc">Source</button>
                <div class="spacer"></div>
                <button type="button" id="zoomOut" aria-label="Zoom out">−</button>
                <button type="button" id="zoomReset" aria-label="Reset zoom">100%</button>
                <button type="button" id="zoomIn" aria-label="Zoom in">+</button>
              </div>
              <div class="stage" id="stage">
                <div id="viewport"><div id="diagram"></div></div>
                <pre class="src" id="source"></pre>
              </div>
              <script>
                (function() {
                  var src = $encoded;
                  document.getElementById('source').textContent = src;
                  document.getElementById('toggleSrc').onclick = function() { document.body.classList.toggle('show-src'); };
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
                    if (clsOrder.length === 0) { document.body.classList.add('show-src'); return; }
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
                    if (stOrder.length === 0) { document.body.classList.add('show-src'); return; }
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
                  if (nodeOrder.length === 0) { document.body.classList.add('show-src'); return; }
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
        val encoded = CanvasHtmlBuilder.jsonJsString(TexUnicodeFallback.stripDelimiters(rawLatex))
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
                <div id="mathOut" class="math-display"></div>
                <div id="unicodeOut" class="unicode-fallback">$safeUnicode</div>
              </div>
              <details><summary>TeX</summary><pre>$safeRaw</pre></details>
              <script>
                (function() {
                  var src = $encoded, mathNs = 'http://www.w3.org/1998/Math/MathML';
                  function mEl(tag, text) { var n = document.createElementNS(mathNs, tag); if (text !== undefined) n.textContent = text; return n; }
                  var syms = {
                    alpha:'α',beta:'β',gamma:'γ',delta:'δ',epsilon:'ε',varepsilon:'ε',zeta:'ζ',eta:'η',theta:'θ',vartheta:'ϑ',
                    iota:'ι',kappa:'κ',lambda:'λ',mu:'μ',nu:'ν',xi:'ξ',pi:'π',rho:'ρ',sigma:'σ',tau:'τ',upsilon:'υ',phi:'φ',
                    varphi:'ϕ',chi:'χ',psi:'ψ',omega:'ω',Gamma:'Γ',Delta:'Δ',Theta:'Θ',Lambda:'Λ',Xi:'Ξ',Pi:'Π',Sigma:'Σ',
                    Phi:'Φ',Psi:'Ψ',Omega:'Ω',times:'×',cdot:'·',div:'÷',pm:'±',mp:'∓',le:'≤',leq:'≤',ge:'≥',geq:'≥',ne:'≠',
                    neq:'≠',approx:'≈',equiv:'≡',sim:'∼',propto:'∝',infty:'∞',partial:'∂',nabla:'∇',to:'→',rightarrow:'→',
                    leftarrow:'←',leftrightarrow:'↔',Rightarrow:'⇒',Leftarrow:'⇐',Leftrightarrow:'⇔',iff:'⇔',mapsto:'↦',
                    in:'∈',notin:'∉',subset:'⊂',subseteq:'⊆',cup:'∪',cap:'∩',emptyset:'∅',forall:'∀',exists:'∃',neg:'¬',
                    land:'∧',lor:'∨',oplus:'⊕',otimes:'⊗',dots:'…',ldots:'…',cdots:'⋯',vdots:'⋮',ddots:'⋱'
                  };
                  var underOverOps = { sum:'∑', prod:'∏', bigcup:'⋃', bigcap:'⋂', lim:'lim', limsup:'lim sup', liminf:'lim inf', max:'max', min:'min', sup:'sup', inf:'inf' };
                  var integralOps = { int:'∫', oint:'∮', iint:'∬', iiint:'∭' };
                  var funcOps = { sin:1,cos:1,tan:1,cot:1,sec:1,csc:1,arcsin:1,arccos:1,arctan:1,sinh:1,cosh:1,tanh:1,log:1,ln:1,exp:1,det:1,arg:1,ker:1,dim:1,gcd:1 };
                  var bboard = { N:'ℕ',Z:'ℤ',Q:'ℚ',R:'ℝ',C:'ℂ',H:'ℍ',P:'ℙ',E:'𝔼' };
                  var matEnvs = { pmatrix:['(',')'], smallmatrix:['(',')'], bmatrix:['[',']'], Bmatrix:['{','}'], vmatrix:['|','|'], Vmatrix:['‖','‖'], matrix:['',''], cases:['{',''] };
                  function skipWs(s, idx) { while (idx < s.length && /\s/.test(s[idx])) idx++; return idx; }
                  function readGrp(s, idx) {
                    idx = skipWs(s, idx);
                    if (idx >= s.length) return ['', idx];
                    if (s[idx] !== '{') {
                      if (s[idx] === '\\') {
                        var e = idx + 1; while (e < s.length && /[A-Za-z]/.test(s[e])) e++;
                        if (e === idx + 1 && e < s.length) e++;
                        return [s.slice(idx, e), e];
                      }
                      return [s[idx], idx + 1];
                    }
                    var d = 0, i = idx;
                    while (i < s.length) {
                      if (s[i] === '\\') { i += 2; continue; }
                      if (s[i] === '{') d++; else if (s[i] === '}') { d--; if (d === 0) return [s.slice(idx + 1, i), i + 1]; }
                      i++;
                    }
                    return [s.slice(idx + 1), s.length];
                  }
                  function findEnvEnd(s, start, env) {
                    var cur = start, nest = 1;
                    while (cur < s.length) {
                      var sl = s.indexOf('\\', cur); if (sl < 0) return null;
                      if (s.slice(sl, sl + 6) === '\\begin' && !/[A-Za-z]/.test(s[sl + 6] || '')) {
                        var gB = readGrp(s, sl + 6); if (gB[0].trim() === env) nest++; cur = gB[1];
                      } else if (s.slice(sl, sl + 4) === '\\end' && !/[A-Za-z]/.test(s[sl + 4] || '')) {
                        var gE = readGrp(s, sl + 4); if (gE[0].trim() === env && --nest === 0) return [s.slice(start, sl), gE[1]]; cur = gE[1];
                      } else cur = sl + 2;
                    }
                    return null;
                  }
                  function splitEnv(body) {
                    var rows = [], rStart = 0, bi = 0, bd = 0, ed = 0;
                    while (bi < body.length) {
                      var c = body[bi];
                      if (c === '{') { bd++; bi++; } else if (c === '}') { if (bd > 0) bd--; bi++; }
                      else if (c === '\\') {
                        if (bd === 0 && ed === 0 && body[bi + 1] === '\\') {
                          rows.push(body.slice(rStart, bi)); bi += 2;
                          var op = skipWs(body, bi); if (body[op] === '[') { var cb = body.indexOf(']', op + 1); if (cb > op) bi = cb + 1; }
                          rStart = bi;
                        } else if (body.slice(bi, bi + 6) === '\\begin' && !/[A-Za-z]/.test(body[bi + 6] || '')) { ed++; bi = readGrp(body, bi + 6)[1]; }
                        else if (body.slice(bi, bi + 4) === '\\end' && !/[A-Za-z]/.test(body[bi + 4] || '')) { if (ed > 0) ed--; bi = readGrp(body, bi + 4)[1]; }
                        else bi += 2;
                      } else bi++;
                    }
                    if (rStart < body.length) rows.push(body.slice(rStart));
                    return rows.map(function(r) {
                      var cells = [], cStart = 0, ci = 0, cbd = 0, ced = 0;
                      while (ci < r.length) {
                        var rc = r[ci];
                        if (rc === '{') { cbd++; ci++; } else if (rc === '}') { if (cbd > 0) cbd--; ci++; }
                        else if (rc === '\\') {
                          if (r.slice(ci, ci + 6) === '\\begin' && !/[A-Za-z]/.test(r[ci + 6] || '')) { ced++; ci = readGrp(r, ci + 6)[1]; }
                          else if (r.slice(ci, ci + 4) === '\\end' && !/[A-Za-z]/.test(r[ci + 4] || '')) { if (ced > 0) ced--; ci = readGrp(r, ci + 4)[1]; }
                          else ci += 2;
                        } else if (rc === '&' && cbd === 0 && ced === 0) { cells.push(r.slice(cStart, ci)); ci++; cStart = ci; }
                        else ci++;
                      }
                      cells.push(r.slice(cStart));
                      return cells;
                    }).filter(function(cells) { return cells.some(function(x) { return x.trim().length > 0; }); });
                  }
                  function readScripts(s, idx, depth) {
                    var sub = null, sup = null;
                    for (var pass = 0; pass < 2; pass++) {
                      var p = skipWs(s, idx);
                      if (p < s.length && s.slice(p, p + 7) === '\\limits' && !/[A-Za-z]/.test(s[p + 7] || '')) { idx = p + 7; p = skipWs(s, idx); }
                      if (p < s.length && s[p] === '_' && !sub) { var gs = readGrp(s, p + 1); sub = parse(gs[0], depth + 1); idx = gs[1]; }
                      else if (p < s.length && s[p] === '^' && !sup) { var gp = readGrp(s, p + 1); sup = parse(gp[0], depth + 1); idx = gp[1]; }
                      else break;
                    }
                    return { sub: sub, sup: sup, next: idx };
                  }
                  function attachScripts(base, sub, sup, underOver) {
                    if (!sub && !sup) return base;
                    var tag = underOver ? (sub && sup ? 'munderover' : (sub ? 'munder' : 'mover')) : (sub && sup ? 'msubsup' : (sub ? 'msub' : 'msup'));
                    var n = mEl(tag); n.appendChild(base); if (sub) n.appendChild(sub); if (sup) n.appendChild(sup); return n;
                  }
                  function parse(s, depth) {
                    var row = mEl('mrow');
                    if (depth > 14) { row.appendChild(mEl('mi', s)); return row; }
                    var i = 0;
                    while (i < s.length) {
                      var ch = s[i];
                      if (/\s/.test(ch)) { i++; continue; }
                      if (ch === '\\') {
                        if (i + 1 < s.length && !/[A-Za-z]/.test(s[i + 1])) {
                          var esc = s[i + 1];
                          if (esc === '|') row.appendChild(mEl('mo', '‖'));
                          else if ('{}%$&#_'.indexOf(esc) >= 0) row.appendChild(mEl('mo', esc));
                          i += 2; continue;
                        }
                        var j = i + 1; while (j < s.length && /[A-Za-z]/.test(s[j])) j++;
                        var cmd = s.slice(i + 1, j); i = j;
                        if (cmd === 'begin') {
                          var ge = readGrp(s, i), env = ge[0].trim(); i = ge[1];
                          var found = matEnvs[env] ? findEnvEnd(s, i, env) : null;
                          if (found) {
                            i = found[1];
                            var wrap = mEl('mrow'), fences = matEnvs[env], tbl = mEl('mtable');
                            if (fences[0]) { var lo = mEl('mo', fences[0]); lo.setAttribute('stretchy', 'true'); wrap.appendChild(lo); }
                            splitEnv(found[0]).forEach(function(rCells) {
                              var tr = mEl('mtr');
                              rCells.forEach(function(cellTxt) {
                                var td = mEl('mtd');
                                if (env === 'cases') td.setAttribute('columnalign', 'left');
                                td.appendChild(parse(cellTxt.trim(), depth + 1)); tr.appendChild(td);
                              });
                              tbl.appendChild(tr);
                            });
                            wrap.appendChild(tbl);
                            if (fences[1]) { var ro = mEl('mo', fences[1]); ro.setAttribute('stretchy', 'true'); wrap.appendChild(ro); }
                            row.appendChild(wrap);
                          }
                        } else if (cmd === 'end') { i = readGrp(s, i)[1]; }
                        else if (cmd === 'frac' || cmd === 'dfrac' || cmd === 'tfrac') {
                          var g1 = readGrp(s, i), g2 = readGrp(s, g1[1]); i = g2[1];
                          var mf = mEl('mfrac'); mf.appendChild(parse(g1[0], depth + 1)); mf.appendChild(parse(g2[0], depth + 1)); row.appendChild(mf);
                        } else if (cmd === 'sqrt') {
                          var pSq = skipWs(s, i), deg = null;
                          if (s[pSq] === '[') { var cbSq = s.indexOf(']', pSq + 1); if (cbSq > pSq) { deg = s.slice(pSq + 1, cbSq); pSq = cbSq + 1; } }
                          var gs = readGrp(s, pSq); i = gs[1];
                          if (deg !== null) { var mr = mEl('mroot'); mr.appendChild(parse(gs[0], depth + 1)); mr.appendChild(parse(deg, depth + 1)); row.appendChild(mr); }
                          else { var ms = mEl('msqrt'); ms.appendChild(parse(gs[0], depth + 1)); row.appendChild(ms); }
                        } else if (underOverOps[cmd] || integralOps[cmd]) {
                          var opNode = mEl('mo', underOverOps[cmd] || integralOps[cmd]), sc = readScripts(s, i, depth); i = sc.next;
                          row.appendChild(attachScripts(opNode, sc.sub, sc.sup, Boolean(underOverOps[cmd])));
                        } else if (funcOps[cmd]) {
                          var fnNode = mEl('mi', cmd); fnNode.setAttribute('mathvariant', 'normal');
                          var fsc = readScripts(s, i, depth); i = fsc.next;
                          row.appendChild(attachScripts(fnNode, fsc.sub, fsc.sup, false));
                        } else if (cmd === 'mathbb') {
                          var gb = readGrp(s, i); i = gb[1];
                          row.appendChild(mEl('mi', gb[0].split('').map(function(c) { return bboard[c] || c; }).join('')));
                        } else if (syms[cmd]) { row.appendChild(mEl('mo', syms[cmd])); }
                        else if (cmd === 'text' || cmd === 'textrm' || cmd === 'mathrm') { var gt = readGrp(s, i); i = gt[1]; row.appendChild(mEl('mtext', gt[0])); }
                        else if (cmd && !/^(left|right|big|Big|bigg|Bigg|displaystyle|textstyle|limits|nolimits)$/.test(cmd)) { row.appendChild(mEl('mi', cmd)); }
                      } else if ((ch === '^' || ch === '_') && row.lastChild) {
                        var base = row.removeChild(row.lastChild), bsc = readScripts(s, i, depth); i = bsc.next;
                        row.appendChild(attachScripts(base, bsc.sub, bsc.sup, false));
                      } else if (/[0-9.]/.test(ch)) {
                        var k = i; while (k < s.length && /[0-9.]/.test(s[k])) k++;
                        row.appendChild(mEl('mn', s.slice(i, k))); i = k;
                      } else if (/[+\-*/=<>(),\[\]|!:]/.test(ch)) { row.appendChild(mEl('mo', ch)); i++; }
                      else if (ch === '{') { var grp = readGrp(s, i); i = grp[1]; row.appendChild(parse(grp[0], depth + 1)); }
                      else if (ch === '}') { i++; }
                      else { row.appendChild(mEl('mi', ch)); i++; }
                    }
                    return row;
                  }
                  var math = mEl('math'); math.setAttribute('display', 'block'); math.appendChild(parse(src, 0));
                  document.getElementById('mathOut').appendChild(math);
                  document.getElementById('unicodeOut').style.display = 'none';
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
