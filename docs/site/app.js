(() => {
'use strict';
const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];
const root = document.documentElement;
const fine = matchMedia('(hover:hover) and (pointer:fine)').matches;
const calm = matchMedia('(prefers-reduced-motion:reduce)').matches;
const store = { get: k => { try { return localStorage.getItem(k); } catch { return null; } }, set: (k, v) => { try { localStorage.setItem(k, v); } catch {} } };
const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
const css = n => getComputedStyle(root).getPropertyValue(n).trim();
const mouse = { x: -999, y: -999, vx: 0, vy: 0, at: 0 };
const NOTE = 'M42,38.2a2.6,2.6 0 0 1 2.1,-2.55l22.6,-4.6a2.2,2.2 0 0 1 2.65,2.15V62.6a7.6,6.6 0 1 1 -4.2,-5.9V42.6L46.2,46.5V69a7.6,6.6 0 1 1 -4.2,-5.9Z';
const FLIP = 'translate(4.6 107) scale(1 -1)';

/* Runs fn every frame, only while el is on screen. */
function whileSeen(el, fn) {
  let on = false, last = 0;
  const loop = t => { if (!on) return; fn(t / 1000, Math.min(.05, (t - last) / 1000)); last = t; requestAnimationFrame(loop); };
  new IntersectionObserver(([e]) => { if (e.isIntersecting && !on) { on = true; last = performance.now(); requestAnimationFrame(loop); } else if (!e.isIntersecting) on = false; }).observe(el);
}
function fit(c, max = 1.5) {
  const d = Math.min(devicePixelRatio || 1, max), w = c.clientWidth, h = c.clientHeight;
  if (c.width !== Math.round(w * d) || c.height !== Math.round(h * d)) { c.width = Math.round(w * d); c.height = Math.round(h * d); }
  const g = c.getContext('2d'); g.setTransform(d, 0, 0, d, 0, 0); return [g, w, h];
}

/* ---------- Themes, one per app icon ---------- */
const ICONS = {
  oil: ['Oil Lens'], still: ['Still Oil'],
  inverted: ['Inverted', ['#fff', '#ededf2'], ['#fa5c7c', '#f8233b']], red: ['Red', ['#fb5c74', '#fa2d48', '#f0163a'], ['#fff', '#fff']],
  midnight: ['Midnight', ['#2a2a33', '#141418', '#050507'], ['#ff6a88', '#fa2d48']], gold: ['Gold', ['#1b1508', '#0c0a05', '#000'], ['#ffe9a8', '#c8922b']],
  prism: ['Prism', ['#101018', '#08080e', '#000'], ['#ff4d7a', '#ffd84d', '#3fd0e8', '#8b5cff']], ocean: ['Ocean', ['#5ac8fa', '#2a7bff', '#4b34d6'], ['#fff', '#ddf3ff']],
  lime: ['Lime', ['#d9ff5c', '#8ee53f', '#2fb344'], ['#0b2a12', '#0b2a12']], glass: ['Glass', ['#8fd3ff', '#b79cff', '#ff8fb8'], ['#fff', '#fff']],
  smoke: ['Smoked Glass', ['#3a2a5e', '#1b1d3a', '#0b0c16'], ['#fff', '#fff']], mono: ['Mono', ['#000', '#000'], ['#fff', '#fff']]
};
const stops = a => a.map((c, i) => `<stop offset="${i / (a.length - 1)}" stop-color="${c}"/>`).join('');
const tile = (id, bg, fg) => `<svg viewBox="27 27 54 54" aria-hidden="true"><defs><linearGradient id="b${id}" x2="0" y2="1">${stops(bg)}</linearGradient><linearGradient id="f${id}" x1="0" y1="1" x2=".5" y2="0">${stops(fg)}</linearGradient></defs><path fill="url(#b${id})" d="M27 27h54v54H27z"/><path transform="${FLIP}" fill="url(#f${id})" d="${NOTE}"/></svg>`;
let theme = 'oil', paintLens = () => {};
function apply(name) {
  theme = name; root.dataset.theme = name; store.set('appy-theme', name);
  $$('.icons button').forEach(b => b.setAttribute('aria-pressed', b.dataset.t === name));
  $('meta[name=theme-color]').content = css('--bg'); paintLens(); colours();
}
function setTheme(name, x, y) {
  if (name === theme) return;
  if (!document.startViewTransition || calm) return apply(name);
  const r = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
  document.startViewTransition(() => apply(name)).ready.then(() =>
    root.animate({ clipPath: [`circle(0 at ${x}px ${y}px)`, `circle(${r}px at ${x}px ${y}px)`] }, { duration: 750, easing: 'cubic-bezier(.7,0,.2,1)', pseudoElement: '::view-transition-new(root)' })).catch(() => {});
}
const C = {};
function colours() { C.bg = css('--bg'); C.ink = css('--ink'); C.accent = css('--accent'); }
const grid = $('.icons');
for (const [id, [name, bg, fg]] of Object.entries(ICONS)) {
  const b = document.createElement('button'); b.type = 'button'; b.dataset.t = id;
  b.innerHTML = `<span>${bg ? tile(id, bg, fg) : '<img src="icon-small.webp" alt="" width="256" height="256">'}</span>${name}`;
  b.onclick = e => { const q = b.getBoundingClientRect(); setTheme(id, e.clientX || q.x + q.width / 2, e.clientY || q.y + q.height / 2); };
  grid.append(b);
}

/* ---------- Hero logo: liquid that follows the pointer ---------- */
(() => {
  const box = $('.lens'), cv = $('canvas', box), gl = cv.getContext('webgl');
  if (!gl || calm) return;
  const sh = (t, s) => { const o = gl.createShader(t); gl.shaderSource(o, s); gl.compileShader(o); return o; };
  const pr = gl.createProgram();
  gl.attachShader(pr, sh(gl.VERTEX_SHADER, 'attribute vec2 a;varying vec2 u;void main(){u=vec2(a.x*.5+.5,.5-a.y*.5);gl_Position=vec4(a,0,1);}'));
  gl.attachShader(pr, sh(gl.FRAGMENT_SHADER, `precision highp float;varying vec2 u;uniform sampler2D t;uniform vec4 p[12];uniform float T;
    void main(){vec2 d=vec2(sin(u.y*9.+T*1.1),cos(u.x*8.+T*.9))*.0045;
    for(int i=0;i<12;i++){vec2 q=u-p[i].xy;d-=p[i].zw*exp(-dot(q,q)*34.);}
    float s=min(length(d)*3.,.5);vec4 m=texture2D(t,u+d),r=texture2D(t,u+d*(1.+s)),b=texture2D(t,u+d*(1.-s));
    float e=min(min(u.x,1.-u.x),min(u.y,1.-u.y));gl_FragColor=vec4(r.r,m.g,b.b,max(m.a,max(r.a,b.a)))*smoothstep(0.,.07,e);}`));
  gl.linkProgram(pr); if (!gl.getProgramParameter(pr, gl.LINK_STATUS)) return;
  gl.useProgram(pr); gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
  gl.enableVertexAttribArray(0); gl.bindAttribLocation(pr, 0, 'a'); gl.linkProgram(pr); gl.useProgram(pr); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
  const uP = gl.getUniformLocation(pr, 'p'), uT = gl.getUniformLocation(pr, 'T');
  gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
  for (const k of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, k, gl.CLAMP_TO_EDGE);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
  const img = $('img', box); let ready = false;
  paintLens = () => {
    const S = 640, c = document.createElement('canvas'); c.width = c.height = S; const g = c.getContext('2d'), ic = ICONS[theme];
    if (!ic[1]) { if (!img.complete || !img.naturalWidth) return; g.drawImage(img, 0, 0, S, S); }
    else {
      const lg = (a, y0, y1) => { const q = g.createLinearGradient(S * .3, y0, S * .7, y1); a.forEach((k, i) => q.addColorStop(i / (a.length - 1), k)); return q; };
      g.fillStyle = lg(ic[1], S * .1, S * .9); g.shadowColor = 'rgba(0,0,0,.35)'; g.shadowBlur = 34; g.shadowOffsetY = 12;
      g.beginPath(); g.roundRect(S * .12, S * .12, S * .76, S * .76, S * .18); g.fill(); g.shadowColor = 'transparent';
      const k = S * .76 / 54; g.fillStyle = lg(ic[2], S * .2, S * .8); g.translate(S * .12, S * .12); g.scale(k, k); g.translate(-27 + 4.6, -27 + 107); g.scale(1, -1);
      const q = g.createLinearGradient(44, 76, 66, 30); ic[2].forEach((m, i) => q.addColorStop(i / (ic[2].length - 1), m)); g.fillStyle = q; g.fill(new Path2D(NOTE));
    }
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, c); ready = true; box.classList.add('gl');
  };
  img.complete ? paintLens() : img.addEventListener('load', () => paintLens());
  const pts = new Float32Array(48); let n = 0, lx = null, ly = null;
  addEventListener('pointermove', e => {
    const r = box.getBoundingClientRect(); if (r.bottom < 0) return;
    const x = (e.clientX - r.x) / r.width, y = (e.clientY - r.y) / r.height;
    if (x < -.2 || x > 1.2 || y < -.2 || y > 1.2) { lx = null; return; }
    if (lx !== null && Math.hypot(x - lx, y - ly) > .015) { pts.set([x, y, clamp((x - lx) * 1.1, -.09, .09), clamp((y - ly) * 1.1, -.09, .09)], n * 4); n = (n + 1) % 12; lx = x; ly = y; }
    else if (lx === null) { lx = x; ly = y; }
  }, { passive: true });
  whileSeen(box, (t, dt) => {
    if (!ready) return;
    const w = Math.round(cv.clientWidth * Math.min(devicePixelRatio, 1.5)); if (cv.width !== w) { cv.width = cv.height = w; gl.viewport(0, 0, w, w); }
    const k = Math.exp(-dt * 2.6); for (let i = 0; i < 12; i++) { pts[i * 4 + 2] *= k; pts[i * 4 + 3] *= k; }
    gl.uniform4fv(uP, pts); gl.uniform1f(uT, t); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  });
})();

/* ---------- Dot field that swells, and a grid that lights up ---------- */
if (fine && !calm) {
  $$('.field').forEach(c => {
    const lit = c.dataset.field === 'grid', step = lit ? 46 : 34, cells = new Map(); let amp = 0;
    whileSeen(c, (t, dt) => {
      const [g, w, h] = fit(c, 1), r = c.getBoundingClientRect(), mx = mouse.x - r.x, my = mouse.y - r.y;
      g.clearRect(0, 0, w, h);
      if (lit) {
        if (mx > 0 && my > 0 && mx < w && my < h) cells.set(Math.floor(mx / step) + ',' + Math.floor(my / step), 1);
        g.fillStyle = C.accent;
        for (const [k, v] of cells) { const [x, y] = k.split(','); g.globalAlpha = v * .55; g.beginPath(); g.roundRect(x * step + 2, y * step + 2, step - 4, step - 4, 8); g.fill(); v < .03 ? cells.delete(k) : cells.set(k, v - dt * 1.1); }
      } else {
        amp += ((performance.now() - mouse.at < 900 ? 1 : .35) - amp) * dt * 4;
        const R = 210;
        for (let y = step / 2; y < h; y += step) for (let x = step / 2; x < w; x += step) {
          const d = Math.hypot(x - mx, y - my), k = d < R ? (1 - d / R) ** 2 * amp : 0;
          g.globalAlpha = .13 + k * .8; g.fillStyle = k > .04 ? C.accent : C.ink;
          g.beginPath(); g.arc(x, y, 1.3 + k * 11, 0, 7); g.fill();
        }
      }
      g.globalAlpha = 1;
    });
  });
}

/* ---------- Cursor effects ---------- */
const MODES = { ribbon: 'Ribbon', pixels: 'Pixels', bubbles: 'Bubbles', notes: 'Notes', word: 'Word tail', snake: 'Snake', band: 'Rubber band', off: 'Off' };
let mode = store.get('appy-cursor'); if (!MODES[mode]) mode = 'ribbon';
if (fine && !calm) {
  const cv = $('#trail'), blob = $('#blob'), dot = $('i', blob), lab = $('b', blob);
  let pts = [], parts = [], run = false, last = 0, bx = 0, by = 0, sx = 0, sy = 0, first = true, chain = [], ball = { x: 0, y: 0, vx: 0, vy: 0 };
  const note = new Path2D(NOTE), WORD = [...'appy music'];
  const chips = $('.chips');
  for (const [k, v] of Object.entries(MODES)) {
    const b = document.createElement('button'); b.type = 'button'; b.textContent = v; b.setAttribute('aria-pressed', k === mode);
    b.onclick = () => { mode = k; pts = []; parts = []; chain = []; store.set('appy-cursor', k); $$('button', chips).forEach(o => o.setAttribute('aria-pressed', o === b)); };
    chips.append(b);
  }
  const along = dist => { let left = dist; for (let i = pts.length - 1; i > 0; i--) { const a = pts[i], b = pts[i - 1], d = Math.hypot(a.x - b.x, a.y - b.y); if (d >= left && d) return { x: a.x + (b.x - a.x) * left / d, y: a.y + (b.y - a.y) * left / d }; left -= d; } return null; };
  const draw = {
    ribbon(g, now) {
      pts = pts.filter(p => now - p.t < 380); if (pts.length < 3) return;
      const L = [], R = [];
      for (let i = 1; i < pts.length; i++) { const a = pts[i - 1], b = pts[i], d = Math.hypot(b.x - a.x, b.y - a.y) || 1, k = (i / pts.length) ** 1.4 * 9, nx = -(b.y - a.y) / d * k, ny = (b.x - a.x) / d * k; L.push([b.x + nx, b.y + ny]); R.unshift([b.x - nx, b.y - ny]); }
      g.fillStyle = C.accent; g.beginPath(); [...L, ...R].forEach(([x, y], i) => i ? g.lineTo(x, y) : g.moveTo(x, y)); g.closePath(); g.fill();
    },
    word(g, now) {
      g.font = '800 20px Archivo'; g.textAlign = 'center'; g.textBaseline = 'middle';
      if (now - mouse.at > 700) pts.splice(0, 2);
      const tail = along(90), flip = tail && tail.x < mouse.x, N = WORD.length;
      WORD.forEach((c, i) => { const p = along(26 + (flip ? N - 1 - i : i) * 17); if (p) { g.fillStyle = i < 4 ? C.accent : C.ink; g.fillText(c, p.x, p.y); } });
      if (pts.length > 90) pts.splice(0, pts.length - 90);
    },
    snake(g, now) {
      if (!chain.length) chain = Array.from({ length: 13 }, () => ({ x: mouse.x, y: mouse.y }));
      let p = mouse; chain.forEach((c, i) => { const f = i ? .42 : .34; c.x += (p.x - c.x) * f; c.y += (p.y - c.y) * f; p = c; });
      const k = clamp(1 - (now - mouse.at - 500) / 400, 0, 1);
      chain.forEach((c, i) => { g.fillStyle = i % 2 ? C.ink : C.accent; g.beginPath(); g.arc(c.x, c.y, (10 - i * .65) * k, 0, 7); g.fill(); });
    },
    band(g, now, dt) {
      if (first) return; ball.vx += ((mouse.x - ball.x) * 130 - ball.vx * 9) * dt; ball.vy += ((mouse.y - ball.y) * 130 + 2600 - ball.vy * 9) * dt; ball.x += ball.vx * dt; ball.y += ball.vy * dt;
      const d = Math.hypot(ball.x - mouse.x, ball.y - mouse.y); g.strokeStyle = C.ink; g.lineCap = 'round'; g.lineWidth = clamp(9 - d / 40, 3, 8);
      g.beginPath(); g.moveTo(mouse.x, mouse.y); g.lineTo(ball.x, ball.y); g.stroke(); g.fillStyle = C.accent; g.beginPath(); g.arc(ball.x, ball.y, 12, 0, 7); g.fill();
    }
  };
  const spawn = (x, y) => {
    if (mode === 'pixels') { const s = 16, X = Math.floor(x / s) * s, Y = Math.floor(y / s) * s; if (!parts.some(p => p.k === 'px' && p.x === X && p.y === Y && p.l > .6)) parts.push({ k: 'px', x: X, y: Y, l: 1, s }); }
    if (mode === 'bubbles') parts.push({ k: 'bub', x, y, vx: (Math.random() - .5) * 60, vy: -40 - Math.random() * 70, l: 1, s: 3 + Math.random() * 11 });
    if (mode === 'notes') parts.push({ k: 'note', x, y, vx: (Math.random() - .5) * 120, vy: -120 - Math.random() * 80, l: 1, s: .3 + Math.random() * .35, r: (Math.random() - .5) * 1.2 });
  };
  const part = (g, p, dt) => {
    p.l -= dt * (p.k === 'burst' ? 2.2 : 1.35); if (p.l <= 0) return;
    if (p.vx !== undefined) { p.x += p.vx * dt; p.y += p.vy * dt; if (p.k === 'note') p.vy += 330 * dt; }
    g.fillStyle = p.c ? C.ink : C.accent; g.globalAlpha = Math.min(1, p.l * 1.6);
    if (p.k === 'px') g.fillRect(p.x + 1, p.y + 1, p.s - 2, p.s - 2);
    if (p.k === 'bub') { g.beginPath(); g.arc(p.x, p.y, p.s * Math.min(1, (1 - p.l) * 6), 0, 7); g.fill(); }
    if (p.k === 'note') { g.save(); g.translate(p.x, p.y); g.rotate(p.r * (1 - p.l)); g.scale(p.s, -p.s); g.translate(-54, -54); g.fill(note); g.restore(); }
    if (p.k === 'burst') { const e = 1 - (p.l) ** 3, a = p.a; g.save(); g.translate(p.x, p.y); g.rotate(a); g.fillRect(14 + e * 34, -2.5, 16 * p.l, 5); g.restore(); }
    g.globalAlpha = 1;
  };
  const frame = t => {
    const dt = Math.min(.04, (t - last) / 1000) || .016; last = t; const now = performance.now(), [g, w, h] = fit(cv, 1.5); g.clearRect(0, 0, w, h);
    draw[mode]?.(g, now, dt); parts = parts.filter(p => p.l > 0).slice(-160); parts.forEach(p => part(g, p, dt));
    const ox = bx, oy = by; bx += (mouse.x - bx) * .3; by += (mouse.y - by) * .3; sx = bx - ox; sy = by - oy;
    const v = Math.min(Math.hypot(sx, sy) / 26, .8), flat = blob.classList.contains('lab') || blob.classList.contains('inv');
    blob.style.transform = `translate(${bx}px,${by}px)`; dot.style.transform = flat ? '' : `rotate(${Math.atan2(sy, sx)}rad) scale(${1 + v},${1 - v * .55})`;
    if (now - mouse.at < 1600 || parts.length) requestAnimationFrame(frame); else { run = false; g.clearRect(0, 0, w, h); }
  };
  const wake = () => { if (!run) { run = true; last = performance.now(); requestAnimationFrame(frame); } };
  let acc = 0;
  const over = t => {
    const el = t?.closest?.('[data-label]'), inv = !el && t?.closest?.('[data-invert]'), tap = !el && t?.closest?.('a,button,summary,input');
    if (el) lab.textContent = el.dataset.label; blob.classList.toggle('lab', !!el); blob.classList.toggle('inv', !!inv); blob.classList.toggle('tap', !!tap);
  };
  let sc = 0; addEventListener('scroll', () => { cancelAnimationFrame(sc); sc = requestAnimationFrame(() => { if (!first) over(document.elementFromPoint(mouse.x, mouse.y)); }); }, { passive: true });
  addEventListener('pointermove', e => {
    if (e.pointerType !== 'mouse') return;
    const now = performance.now(); if (first || now - mouse.at > 1600) { if (first) { bx = ball.x = e.clientX; by = ball.y = e.clientY; first = false; } pts = []; }
    else { mouse.vx = e.clientX - mouse.x; mouse.vy = e.clientY - mouse.y; acc += Math.hypot(mouse.vx, mouse.vy); if (acc > (mode === 'pixels' ? 8 : 26)) { acc = 0; spawn(e.clientX, e.clientY); } }
    mouse.x = e.clientX; mouse.y = e.clientY; mouse.at = now; pts.push({ x: mouse.x, y: mouse.y, t: now }); if (pts.length > 120) pts.shift();
    over(e.target); blob.style.opacity = 1; wake();
  }, { passive: true });
  root.addEventListener('mouseleave', () => { blob.style.opacity = 0; pts = []; });
  addEventListener('pointerdown', e => { if (e.pointerType !== 'mouse') return; mouse.at = performance.now(); for (let i = 0; i < 12; i++) parts.push({ k: 'burst', x: e.clientX, y: e.clientY, a: i * Math.PI / 6, l: 1, c: i % 2 }); wake(); }, { passive: true });

  /* Flood fill from the entry point, magnetic buttons, tilting icons */
  $$('.btn,.file').forEach(b => b.addEventListener('pointerenter', e => { const r = b.getBoundingClientRect(); b.style.setProperty('--x', e.clientX - r.x + 'px'); b.style.setProperty('--y', e.clientY - r.y + 'px'); }));
  $$('.btn').forEach(b => {
    b.addEventListener('pointermove', e => { const r = b.getBoundingClientRect(); gsap.to(b, { x: (e.clientX - r.x - r.width / 2) * .22, y: (e.clientY - r.y - r.height / 2) * .32, duration: .35, ease: 'power3.out' }); });
    b.addEventListener('pointerleave', () => gsap.to(b, { x: 0, y: 0, duration: .9, ease: 'elastic.out(1,.4)' }));
  });
  $$('.icons button').forEach(b => {
    b.addEventListener('pointermove', e => { const r = b.getBoundingClientRect(); b.style.transform = `perspective(500px) rotateX(${((e.clientY - r.y) / r.height - .5) * -26}deg) rotateY(${((e.clientX - r.x) / r.width - .5) * 26}deg) scale(1.06)`; });
    b.addEventListener('pointerleave', () => b.style.transform = '');
  });
}
$$('[data-split]').forEach(h => {
  const lift = h.dataset.split === 'letters'; h.setAttribute('aria-label', h.textContent.replace(/\s+/g, ' ').trim());
  if (h.tagName === 'P') h.setAttribute('role', 'text');
  h.innerHTML = h.textContent.trim().split(/\s+/).map(w => `<span class="w" aria-hidden="true">${lift ? [...w].map(c => `<span class="l">${c}</span>`).join('') : w}</span>`).join(' ');
  if (!lift || !fine || calm) return;
  const ls = $$('.l', h); let pos = null;
  h.addEventListener('pointerenter', () => { gsap.killTweensOf(ls); gsap.set(ls, { y: 0 }); pos = ls.map(l => { const r = l.getBoundingClientRect(); return [r.x + r.width / 2, r.y + r.height / 2 + scrollY]; }); });
  h.addEventListener('pointermove', e => pos && ls.forEach((l, i) => { const k = Math.max(0, 1 - Math.hypot(e.clientX - pos[i][0], (e.clientY + scrollY - pos[i][1]) * 1.3) / 130); gsap.to(l, { y: -k * 20, color: k > .35 ? C.accent : C.ink, duration: .3, overwrite: true }); }));
  h.addEventListener('pointerleave', () => gsap.to(ls, { y: 0, clearProps: 'color', duration: .8, ease: 'elastic.out(1,.45)', overwrite: true }));
});

/* ---------- Automix demo: two songs, mixed in the browser ---------- */
(() => {
  const cv = $('#beats'), play = $('#play'), fader = $('#fader'), segs = $$('.mix .seg button'), say = $('#say');
  let A = 115, B = 124, OFF = .37, peaks = null, set = null; const songs = [null, null], names = $$('.fade span'), pickers = $$('.own input');
  let ctx, nodes, on = false, busy = false, t0 = 0, k = 0, want = 0, auto = null, d0 = 0, clock = 0;
  const wait = {}, stock = i => wait[i] ||= fetch(['site/song-one.mp3', 'site/song-two.mp3'][i]).then(r => { if (!r.ok) throw Error('net'); return r.arrayBuffer(); }).then(b => ctx.decodeAudioData(b)).catch(e => { delete wait[i]; throw e; });
  /* Loudness 90 times a second, for drawing. */
  const shape = b => { const d = b.getChannelData(0), n = Math.floor(b.duration * 90), s = d.length / n, o = new Float32Array(n); let top = .01; for (let i = 0; i < n; i++) { let m = 0; for (let j = Math.floor(i * s); j < (i + 1) * s; j += 6) m = Math.max(m, Math.abs(d[j] || 0)); o[i] = m; top = Math.max(top, m); } return o.map(v => (v / top) ** 1.6); };
  const peak = (p, t) => p[((Math.floor(t * 90) % p.length) + p.length) % p.length];
  async function ready() {
    ctx ||= new (window.AudioContext || window.webkitAudioContext)();
    if (set) return;
    const two = await Promise.all([songs[0] || stock(0), songs[1] || stock(1)]); await new Promise(r => setTimeout(r, 30));
    const p = AppyMix.pair(ctx, two[0], two[1]); p.found.forEach((v, i) => names[i].dataset.bpm = Math.round(v) + ' BPM');
    A = p.a; B = p.b; set = p.buf; peaks = set.map(shape);
  }
  pickers.forEach((inp, i) => inp.onchange = async () => {
    const f = inp.files[0]; inp.value = ''; if (!f || busy) return; if (on) { clock = 0; stop(); }
    busy = true; const old = [songs[i], names[i].textContent, names[i].dataset.bpm]; say.textContent = 'Finding the beat';
    try {
      if (f.size > 80e6) throw Error('big');
      ctx ||= new (window.AudioContext || window.webkitAudioContext)();
      songs[i] = await ctx.decodeAudioData(await f.arrayBuffer()); names[i].textContent = f.name.replace(/\.[^.]+$/, '').slice(0, 60); set = null; await ready();
      say.textContent = 'Ready. Press play. Your song stays on this device.';
    } catch (e) {
      [songs[i], names[i].textContent, names[i].dataset.bpm] = old; set = null;
      say.textContent = e.message === 'big' ? 'That file is too big. Try one under 80 MB.' : e.message === 'short' ? 'That song is too short to mix. Try a longer one.' : 'This browser cannot read that file. Try an MP3.';
    }
    busy = false;
  });
  const now = () => on && ctx ? ctx.currentTime - t0 : clock;
  function level() {
    if (!nodes) return; const f = fader.value / 100, a = Math.cos(f * Math.PI / 2), b = Math.sin(f * Math.PI / 2), t = ctx.currentTime;
    nodes.a.gain.setTargetAtTime(a * .8, t, .03); nodes.b.gain.setTargetAtTime(b * .8 * (1 - want), t, .05); nodes.c.gain.setTargetAtTime(b * .8 * want, t, .05);
  }
  function stop() { on = false; auto?.kill(); play.textContent = 'Play both songs'; if (nodes) { nodes.src.forEach(s => s.stop()); nodes = null; } }
  play.onclick = async () => {
    if (busy) return; if (on) { clock = now(); return stop(); }
    busy = true; play.textContent = 'Getting ready';
    try {
      ctx ||= new (window.AudioContext || window.webkitAudioContext)(); await ctx.resume(); await ready();
      const g = () => { const n = ctx.createGain(); n.gain.value = 0; n.connect(ctx.destination); return n; };
      nodes = { a: g(), b: g(), c: g(), src: [] }; t0 = ctx.currentTime + .08;
      set.forEach((b, i) => { const s = ctx.createBufferSource(); s.buffer = b; s.loop = true; s.connect([nodes.a, nodes.b, nodes.c][i]); s.start(t0, i === 1 ? OFF * 60 / B : 0); nodes.src.push(s); });
      on = true; play.textContent = 'Stop'; level(); const o = { v: +fader.value };
      auto = gsap.to(o, { v: 50, duration: 3, ease: 'power2.inOut', onUpdate: () => { fader.value = o.v; level(); } });
    } catch { play.textContent = 'Try again'; say.textContent = 'The songs could not be loaded. Check your connection.'; }
    busy = false;
  };
  fader.oninput = () => { auto?.kill(); level(); };
  document.addEventListener('visibilitychange', () => document.hidden && on && stop());
  segs.forEach((b, i) => b.onclick = () => {
    want = i; segs.forEach(o => o.setAttribute('aria-pressed', o === b)); const t = now(), raw = t * (B - A) / 60 + OFF;
    if (i) d0 = raw - Math.round(raw); else d0 = raw - Math.round(raw); mark = t; from = k; when = performance.now(); level();
    say.textContent = i ? 'Automix brings the second song to the same tempo and drops its beats on top of the first.' : 'Two songs at their own tempo. The beats drift apart and trip over each other.';
  });
  let mark = 0, from = 0, when = -9999;
  const rnd = n => { const s = Math.sin(n * 91.7) * 43758.5; return s - Math.floor(s); };
  whileSeen(cv, (T, dt) => {
    const [g, w, h] = fit(cv, 1.5), t = now(); if (!on && !calm) clock += dt * .45;
    const p = clamp((performance.now() - when) / 700, 0, 1), e = 1 - (1 - p) ** 3; k = from + (want - from) * e;
    g.clearRect(0, 0, w, h); const step = w < 500 ? 7 : 9, sec = 5.2, mid = w * .32, f = fader.value / 100, H = h / 2 - 12;
    for (let lane = 0; lane < 2; lane++) {
      const cy = lane ? h * .75 + 3 : h * .25 - 3, vol = lane ? Math.sin(f * Math.PI / 2) : Math.cos(f * Math.PI / 2);
      for (let i = -1; i * step < w + step; i++) {
        const slot = Math.floor(t * w / sec / step) + i, x = slot * step - t * w / sec, tau = t + (x - mid) / w * sec;
        const base = tau * A / 60, dn = (t * (B - A) / 60 + OFF), dw = dn - Math.round(dn) + (tau - t) * (B - A) / 60, beat = lane ? base + (1 - k) * dw : base;
        const fr = beat - Math.floor(beat), lit = fr < step / w * sec * (lane ? A + (1 - k) * (B - A) : A) / 60, hit = Math.exp(-fr * 5.5), half = Math.exp(-((fr + .5) % 1) * 8) * .35;
        const real = peaks && (lane ? peak(peaks[1], tau + OFF * 60 / B) * (1 - k) + peak(peaks[2], tau) * k : peak(peaks[0], tau));
        const a = clamp(peaks ? .07 + real * .93 : .1 + hit * .85 + half + rnd(slot + lane * 999) * .12, .07, 1) * (.35 + .65 * vol) * H;
        g.fillStyle = lit ? C.accent : C.ink; g.globalAlpha = (x < mid ? .4 : 1) * (.35 + .65 * vol) * (lit ? 1 : .55);
        g.beginPath(); g.roundRect(x, cy - a / 2, step - 3, a, 3); g.fill();
      }
    }
    g.globalAlpha = 1; g.fillStyle = C.ink; g.beginPath(); g.roundRect(mid - 2, 0, 5, h, 3); g.fill();
  });
})();

/* ---------- Footer logo watches the pointer ---------- */
(() => {
  const eyes = $$('.pupil'), svg = $('.end svg'); if (!fine || calm) return;
  let q = [0, 0, 0, 0];
  whileSeen(svg, () => { const r = svg.getBoundingClientRect(), s = 54 / r.width; eyes.forEach((e, i) => { const cx = +e.dataset.x, cy = +e.dataset.y, dx = 27 + (mouse.x - r.x) * s - cx, dy = 27 + (mouse.y - r.y) * s - cy, d = Math.hypot(dx, dy) || 1, m = Math.min(d, 3.1); q[i * 2] += (dx / d * m - q[i * 2]) * .2; q[i * 2 + 1] += (dy / d * m * .85 - q[i * 2 + 1]) * .2; e.setAttribute('transform', `translate(${q[i * 2]} ${q[i * 2 + 1]})`); }); });
})();

/* ---------- Phone screens: Smooothy slider ---------- */
(() => {
  const el = $('.slider'); if (calm || !window.Smooothy) return;
  const Core = window.Smooothy.default || window.Smooothy; el.classList.add('on');
  [...el.children].forEach(c => { const k = c.cloneNode(true); k.setAttribute('aria-hidden', 'true'); $('img', k).loading = 'eager'; el.append(k); });
  try { const s = new Core(el, { infinite: true, snap: true }); const figs = $$('figure', el); let old = 0;
    whileSeen(el, () => { s.update(); const v = clamp((s.current - old) * 60, -9, 9); old = s.current; figs.forEach(f => f.style.transform = `skewX(${v * .5}deg) rotate(${v * .3}deg)`); });
    el.tabIndex = 0; el.addEventListener('keydown', e => { if (e.key === 'ArrowRight') s.goToNext(); if (e.key === 'ArrowLeft') s.goToPrev(); });
  } catch { el.classList.remove('on'); }
})();
$$('.desk .seg button').forEach((b, i) => b.onclick = () => { $$('.desk .seg button').forEach(o => o.setAttribute('aria-pressed', o === b)); $$('.shot img').forEach((m, j) => m.hidden = i !== j); });

/* ---------- Downloads that always answer the click ---------- */
(() => {
  const d = $('dialog'), ua = navigator.userAgent, android = /Android/i.test(ua), ios = /iPhone|iPad|iPod/i.test(ua);
  const inApp = /Instagram|FBAN|FBAV|FB_IAB|Snapchat|TikTok|BytedanceWebview|musical_ly|MicroMessenger|; wv\)/i.test(ua);
  const page = 'https://velqoradevs.github.io/appy-music/?get=android';
  /* The iPhone file is looked up on GitHub, so the button turns into a download the moment it is released. */
  let ipa = null; const phone = $$('a[data-os=iphone]');
  fetch('https://api.github.com/repos/Velqoradevs/appy-music/releases/latest').then(r => r.ok ? r.json() : null).then(j => {
    ipa = j?.assets?.find(a => /iphone.*\.ipa$/i.test(a.name) && a.state === 'uploaded') || null; if (!ipa) return;
    phone.forEach(a => a.href = ipa.browser_download_url); const c = $('.file[data-os=iphone]'); c.dataset.label = 'Download'; $('em', c).textContent = Math.round(ipa.size / 1e6) + ' MB';
    $('#iosfaq').textContent = 'Yes, for iOS 18 or newer. Apple does not let an app be installed straight from a website, so you add it with a sideloading tool such as Sideloadly or AltStore on your computer.';
  }).catch(() => {});
  const open = (title, text, { qr, act, href } = {}) => {
    $('h2', d).textContent = title; $('p', d).textContent = text; $('img', d).hidden = !qr;
    const a = $('.main', d); a.hidden = !act; if (act) { a.textContent = act; a.href = href; }
    $('#copy').hidden = !inApp; $('#copy').textContent = 'Copy link'; if (!d.open) d.showModal();
  };
  $('#shut').onclick = () => d.close(); d.addEventListener('click', e => { if (e.target === d) d.close(); });
  $('#copy').onclick = async e => { try { await navigator.clipboard.writeText(page); e.target.textContent = 'Copied'; } catch { e.target.textContent = page; } };
  document.addEventListener('click', e => {
    const a = e.target.closest('a[data-os]'); if (!a) return; const os = a.dataset.os;
    /* The button in the pop-up must stay as it is until the browser has followed it. */
    if (a.id === 'go') return void setTimeout(() => a.href.startsWith('intent:') ? d.close() : answer(os), 250);
    if (os === 'iphone' && !ipa) { e.preventDefault(); return open('The iPhone app is coming soon', 'It is being built and tested now. Come back to this page: this button becomes the download as soon as it is released.'); }
    if (inApp) {
      e.preventDefault();
      return open('Open this page in your browser', android ? 'The browser inside this app blocks downloads. Open the page in Chrome or your usual browser and the download will work.' : 'The browser inside this app blocks downloads. Copy the link and paste it into your browser.',
        android ? { act: 'Open my browser', href: 'intent://velqoradevs.github.io/appy-music/?get=android#Intent;scheme=https;action=android.intent.action.VIEW;end' } : {});
    }
    if (ios && os === 'android') { e.preventDefault(); return open('This file is for Android phones', 'It cannot be installed on an iPhone or iPad.'); }
    answer(os);
  });
  function answer(os) {
    if (os === 'iphone') return open('Your download has started', 'On your computer, open the file in Sideloadly or AltStore, connect your iPhone and sign in with your own Apple ID. With a free Apple ID it has to be renewed every 7 days.');
    if (os !== 'android') return open('Your download has started', 'It is in your Downloads folder when it finishes. ' + ({ windows: 'If Windows warns about an unknown publisher, choose More info, then Run anyway.', mac: 'Unzip it and follow READ ME FIRST.txt.', linux: 'The install steps are on the GitHub page.' }[os] || ''));
    if (android) return open('Your download has started', 'It is 79 MB. When it finishes, open it from your notifications. If Android asks, allow your browser to install apps, then tap Install.');
    open('Get it on your phone', 'The Android file is downloading to this computer. To install it straight on your phone, scan this code instead.', { qr: true });
  }
  if (new URLSearchParams(location.search).get('get') === 'android') {
    $('.file[data-os=android]').classList.add('lit');
    addEventListener('load', () => open('Download Appy Music for Android', 'It is 79 MB and works on Android 10 or newer.', { act: 'Download', href: $('.file[data-os=android]').href }));
  }
  if (ios) { const g = $('.get'), p = $('[data-os=iphone]', g), a = $('[data-os=android]', g); a.classList.remove('main'); p.classList.add('main'); a.textContent = 'Android'; g.prepend(p); }
  if (/Windows/.test(ua)) { const g = $('.get'), w = $('[data-os=windows]', g), a = $('[data-os=android]', g); a.classList.remove('main'); w.classList.add('main'); w.textContent = 'Download for Windows'; a.textContent = 'Android'; g.prepend(w); }
})();

/* ---------- Start ---------- */
const saved = store.get('appy-theme'); colours(); apply(ICONS[saved] ? saved : 'oil');
gsap.registerPlugin(ScrollTrigger);
if (!calm) {
  gsap.from('.hero h1 .w', { yPercent: 60, opacity: 0, duration: 1.1, ease: 'expo.out', stagger: .06 });
  gsap.from('.hero .sub,.get .btn', { y: 26, opacity: 0, duration: .9, ease: 'expo.out', stagger: .06, delay: .35, clearProps: 'all' });
  gsap.from('.lens', { scale: .7, rotate: -14, opacity: 0, duration: 1.5, ease: 'expo.out' });
  gsap.to('.lyrics .w', { opacity: 1, stagger: .1, duration: .15, ease: 'none', scrollTrigger: { trigger: '.lyrics', start: 'top 62%', end: 'bottom 72%', scrub: .4 } });
  gsap.fromTo('.shot', { rotateX: 24, scale: .88 }, { rotateX: 0, scale: 1, ease: 'none', scrollTrigger: { trigger: '.stage', start: 'top 95%', end: 'top 25%', scrub: .5 } });
  gsap.from('.icons button', { scale: .6, opacity: 0, duration: .8, ease: 'back.out(1.7)', stagger: { each: .04, grid: 'auto', from: 'start' }, clearProps: 'all', scrollTrigger: { trigger: '.icons', start: 'top 82%' } });
  $$('.src div').forEach(r => gsap.from(r, { xPercent: -7, opacity: 0, duration: 1, ease: 'expo.out', scrollTrigger: { trigger: r, start: 'top 88%' } }));
  addEventListener('load', () => ScrollTrigger.refresh());
} else $$('.lyrics .w').forEach(w => w.style.opacity = 1);
})();
