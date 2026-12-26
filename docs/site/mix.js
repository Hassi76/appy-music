/* Finds the beat of a song and changes its speed without changing its pitch. All of it runs in the visitor's browser. */
window.AppyMix = (() => {
  'use strict';
  const HOP = 256;
  /* How hard each moment of the song hits, about 86 times a second. */
  function hits(d, sr) {
    const step = Math.max(1, Math.round(sr / 22050)), r = sr / step, n = Math.floor(d.length / step / HOP), low = new Float32Array(n), all = new Float32Array(n), k = 1 - Math.exp(-2 * Math.PI * 160 / r);
    let lp = 0;
    for (let i = 0; i < n; i++) { let a = 0, b = 0; for (let j = 0; j < HOP; j++) { const x = d[(i * HOP + j) * step]; lp += k * (x - lp); a += lp * lp; b += x * x; } low[i] = Math.log(1e-5 + a); all[i] = Math.log(1e-4 + b); }
    const o = new Float32Array(n); let mean = 0;
    for (let i = 2; i < n; i++) { o[i] = Math.max(0, low[i] - low[i - 2]) + .6 * Math.max(0, all[i] - all[i - 2]); mean += o[i]; }
    mean /= n; for (let i = 0; i < n; i++) o[i] = Math.min(o[i], mean * 8) - mean;
    return { o, rate: r / HOP };
  }
  const at = (o, x) => { const i = Math.floor(x), f = x - i; return i < 0 || i + 1 >= o.length ? 0 : o[i] * (1 - f) + o[i + 1] * f; };
  const comb = (o, per, ph) => { let s = 0, c = 0; for (let x = ph; x < o.length - 1; x += per) { s += at(o, x); c++; } return s / Math.max(1, c); };
  function beat(d, sr) {
    const { o, rate } = hits(d, sr); let best = [-1e9, 0];
    const ac = lag => { let s = 0; const n = o.length - Math.ceil(lag) - 1; for (let i = 0; i < n; i++) s += o[i] * at(o, i + lag); return s / n; };
    for (let bpm = 76; bpm < 172; bpm += .5) { const lag = 60 / bpm * rate, v = (ac(lag) + .5 * ac(lag * 2) + .5 * ac(lag * 4)) * Math.exp(-.5 * (Math.log2(bpm / 120) / .75) ** 2); if (v > best[0]) best = [v, bpm]; }
    let top = [-1e9, 0, 0];
    for (let bpm = best[1] - 1.2; bpm <= best[1] + 1.2; bpm += .04) { const per = 60 / bpm * rate; for (let ph = 0; ph < per; ph += 1) { const v = comb(o, per, ph); if (v > top[0]) top = [v, bpm, ph]; } }
    return { bpm: top[1], first: top[2] / rate };
  }
  /* Overlapping short slices, each moved a little so the waves line up. */
  function stretch(chs, outLen, sr) {
    const inLen = chs[0].length, N = Math.round(sr * .046) & ~1, H = N >> 1, seek = Math.round(sr * .012), sp = inLen / outLen, w = new Float32Array(N), m = chs[0];
    for (let i = 0; i < N; i++) w[i] = .5 - .5 * Math.cos(2 * Math.PI * i / N);
    const get = (c, i) => c[((i % inLen) + inLen) % inLen], out = chs.map(() => new Float32Array(outLen)); let prev = 0;
    for (let k = 0; k * H < outLen; k++) {
      const want = Math.round(k * H * sp); let pos = want;
      if (k) { const ref = prev + H; let bs = -1e9; for (let o = -seek; o <= seek; o += 4) { let s = 0, e = 1e-6; for (let j = 0; j < H; j += 8) { const x = get(m, want + o + j); s += x * get(m, ref + j); e += x * x; } s /= Math.sqrt(e); if (s > bs) { bs = s; pos = want + o; } } }
      chs.forEach((c, q) => { for (let j = 0; j < N; j++) out[q][(k * H + j) % outLen] += get(c, pos + j) * w[j] * (k * H + j < outLen + H ? 1 : 0); }); prev = pos;
    }
    return out;
  }
  const chans = b => Array.from({ length: Math.min(2, b.numberOfChannels) }, (_, i) => b.getChannelData(i));
  function even(chs) { let s = 0; for (let i = 0; i < chs[0].length; i += 7) s += chs[0][i] ** 2; const g = Math.min(4, .17 / (Math.sqrt(s / (chs[0].length / 7)) + 1e-6)); return chs.map(c => c.map(x => Math.tanh(x * g))); }
  /* A piece of the song that starts on a beat and lasts a whole number of beats. */
  function cut(buf, beats, info) {
    const sr = buf.sampleRate, per = 60 / info.bpm, len = Math.round(beats * per * sr), start = Math.round(info.start * sr);
    return chans(buf).map(c => { const o = c.slice(start, start + len), f = Math.round(sr * .008); if (o.length < len) { const z = new Float32Array(len); z.set(o); return z; } for (let i = 0; i < f; i++) { o[i] *= i / f; o[len - 1 - i] *= i / f; } return o; });
  }
  function find(buf) {
    const sr = buf.sampleRate, D = buf.duration, from = D > 75 ? D * .3 : 0, dur = Math.min(40, D - from), d = buf.getChannelData(0).subarray(Math.floor(from * sr), Math.floor((from + dur) * sr)), b = beat(d, sr);
    return { bpm: b.bpm, start: from + b.first, room: dur - b.first };
  }
  /* Two songs in, three loops out: one, two as it is, two at the first song's tempo. */
  function pair(ctx, one, two) {
    const a = find(one), b = find(two); let fold = 1; while (b.bpm * fold / a.bpm > 1.42) fold /= 2; while (b.bpm * fold / a.bpm < .71) fold *= 2;
    let beats = 32; while (beats > 8 && (beats * 60 / a.bpm > a.room || beats / fold * 60 / b.bpm > b.room)) beats /= 2;
    if (beats * 60 / a.bpm > a.room || beats / fold * 60 / b.bpm > b.room) throw Error('short');
    const mk = chs => { const o = ctx.createBuffer(chs.length, chs[0].length, one.sampleRate); chs.forEach((c, i) => o.copyToChannel(c, i)); return o; };
    const A = even(cut(one, beats, a)), B = even(cut(two, beats / fold, b));
    return { buf: [mk(A), mk(B), mk(stretch(B, A[0].length, one.sampleRate))], a: a.bpm, b: b.bpm * fold, found: [a.bpm, b.bpm] };
  }
  return { pair, find, stretch };
})();
