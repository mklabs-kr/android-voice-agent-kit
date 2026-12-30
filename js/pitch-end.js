// pitch-end: how the pitch of a turn's last words moves (up: a question said with a statement's words, "비가 와요?").
// The same steps as Pitch.kt, which the Android app runs at every pause of a call's turn. Used by js/test.js (the
// same made-up voices as PitchTest) and by js/pitch-eval.js, which measures it on recordings with known sentences. Plain arithmetic; reads samples handed to it and nothing else.
'use strict';
const SR = 16000, WIN = 640, HOP = 160; // 40 ms windows every 10 ms
const F_MIN = 70, F_MAX = 400, LAG_MIN = Math.floor(SR / F_MAX), LAG_MAX = Math.ceil(SR / F_MIN);
const TAIL_SAMPLES = SR * 5 / 2; // only the last 2.5 s are read, as on the phone
/* the pitch of one window: the first strong peak of its normalized autocorrelation (not the highest: a later peak at
   twice the lag is the same pitch an octave down); [hz, strength, energy], hz 0 when nothing repeats.
   Strong: 0.95 of the top (0.85 at first). A real recording showed why: a call microphone drops
   the lowest tone of a low voice, the peak at half the lag then comes within 0.85 of the top, and the low end of a
   plain statement was read an octave up (6 to 10 in 100 windows; two of five statements looked like questions).
   At 0.95 that fell to under 2 in 100 with no more read an octave down, and the 1,170 teacher recordings read the same. */
function pitchOf(x, at) {
  let e0 = 0; for (let i = 0; i < WIN; i++) e0 += x[at + i] * x[at + i];
  if (e0 < 1e-5 * WIN) return [0, 0, e0];
  const r = new Float32Array(LAG_MAX + 2);
  for (let lag = LAG_MIN - 1; lag <= LAG_MAX + 1; lag++) { let s = 0, e1 = 0, e2 = 0; for (let i = 0; i + lag < WIN; i++) { const a = x[at + i], b = x[at + i + lag]; s += a * b; e1 += b * b; e2 += a * a; } r[lag] = s / (Math.sqrt(e1 * e2) + 1e-9); }
  let top = 0; for (let lag = LAG_MIN; lag <= LAG_MAX; lag++) if (r[lag] > top) top = r[lag];
  let bestLag = 0;
  for (let lag = LAG_MIN; lag <= LAG_MAX; lag++) if (r[lag] >= 0.95 * top && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) { bestLag = lag; break; }
  if (!bestLag) return [0, 0, e0];
  const a = r[bestLag - 1], b = r[bestLag], c = r[bestLag + 1], d = a - 2 * b + c, off = d ? 0.5 * (a - c) / d : 0;
  return [SR / (bestLag + off), b, e0];
}
const med = (a) => { const s = Array.from(a).sort((p, q) => p - q); return s.length ? s[Math.floor(s.length / 2)] : 0; };
const st = (hz, ref) => 12 * Math.log2(hz / ref);
/* x: samples as numbers in -1..1 (16 kHz mono). Returns { rise, high, slope (semitones; slope per 100 ms), voicedMs,
   baseHz, endHz, quietMs (how much sound came after the last window that was read) } or null when too little voiced sound is there. whole: read all of x, not only its last 2.5 s. */
function endShape(x, { sure = 0.6, loud = 0.05, whole = false } = {}) {
  if (!whole && x.length > TAIL_SAMPLES) x = x.subarray ? x.subarray(x.length - TAIL_SAMPLES) : x.slice(x.length - TAIL_SAMPLES);
  if (x.length < WIN * 4) return null;
  const fr = []; let eMax = 0;
  for (let at = 0; at + WIN <= x.length; at += HOP) { const [hz, s, e] = pitchOf(x, at); fr.push({ hz, s, e }); if (e > eMax) eMax = e; }
  const ok = fr.map((f) => (f.hz > 0 && f.s >= sure && f.e >= eMax * loud ? f.hz : 0));
  const all = ok.filter((v) => v > 0); if (all.length < 15) return null;
  const base = med(all);
  /* a slip: more than 7 semitones from the middle value of the neighbours (three on each side) */
  const clean = ok.map((v, i) => { if (!v) return 0; const nb = []; for (let k = i - 3; k <= i + 3; k++) if (k !== i && ok[k] > 0) nb.push(ok[k]); return nb.length >= 2 && Math.abs(st(v, med(nb))) > 7 ? 0 : v; });
  let last = clean.length - 1; while (last >= 0 && !clean[last]) last--;
  if (last < 0) return null;
  const tail = []; for (let i = last; i >= 0 && last - i < 50; i--) if (clean[i] > 0) tail.unshift(clean[i]);
  if (tail.length < 10) return null;
  const nEnd = Math.max(3, Math.min(8, Math.round(tail.length * 0.25)));
  const end = med(tail.slice(-nEnd)), before = med(tail.slice(0, -nEnd).slice(-20));
  const seg = tail.slice(-15).map((v) => st(v, base)); let sx = 0, sy = 0, sxx = 0, sxy = 0; seg.forEach((y, i) => { sx += i; sy += y; sxx += i * i; sxy += i * y; });
  const n = seg.length, den = n * sxx - sx * sx, slope = n > 2 && den ? 10 * (n * sxy - sx * sy) / den : 0;
  return { rise: st(end, before), high: st(end, base), slope, voicedMs: all.length * 10, baseHz: Math.round(base), endHz: Math.round(end), quietMs: Math.max(0, Math.round((x.length - (last * HOP + WIN)) * 1000 / SR)) };
}
/* a made-up voice (the app's PitchTest has the same recipe): a tone with eight overtones that stays at `from` Hz and
   glides to `to` over its last 0.3 s, then 0.2 s of quiet; noise: added hiss; narrow: a call microphone's band;
   thin: a low voice as a call microphone leaves it (its lowest tone gone, the even overtones the strongest) */
function voice(from, to, { seconds = 1.2, noise = 0, narrow = false, thin = false } = {}) {
  const n = Math.floor(seconds * SR), glide = Math.floor(0.3 * SR), quiet = Math.floor(0.2 * SR), x = new Float64Array(n + quiet);
  let phase = 0, seed = 7;
  for (let i = 0; i < n; i++) { const t = i < n - glide ? 0 : (i - (n - glide)) / glide, f = Math.exp(Math.log(from) + (Math.log(to) - Math.log(from)) * t); phase += 2 * Math.PI * f / SR; let s = 0; if (thin) s = Math.sin(2 * phase) + 0.3 * Math.sin(3 * phase) + 0.8 * Math.sin(4 * phase); else for (let k = 1; k <= 8; k++) s += Math.sin(k * phase) / k; const env = i > n - 800 ? (n - i) / 800 * 0.4 + 0.6 : 1; x[i] = 0.3 * env * s / 2; }
  if (noise > 0) for (let i = 0; i < x.length; i++) { seed = (seed * 1103515245 + 12345) % 2147483648; x[i] += noise * (seed / 1073741824 - 1); }
  if (narrow) { const aL = Math.exp(-2 * Math.PI * 3400 / SR), aH = Math.exp(-2 * Math.PI * 300 / SR); let lp = 0, hp = 0, prev = 0; for (let i = 0; i < x.length; i++) { lp = (1 - aL) * x[i] + aL * lp; hp = aH * (hp + lp - prev); prev = lp; x[i] = hp; } }
  return Float32Array.from(x, (v) => Math.round(Math.max(-1, Math.min(1, v)) * 32767) / 32768); // as the phone hears it: 16-bit steps
}
module.exports = { endShape, voice, SR, TAIL_SAMPLES };
