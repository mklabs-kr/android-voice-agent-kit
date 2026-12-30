#!/usr/bin/env node
// pitch-eval: how well the end-of-turn pitch (js/pitch-end.js, the same steps as Pitch.kt) tells a question from a
// statement, measured on recordings whose sentences are known. Run by hand.
//   node js/pitch-eval.js <data folder> [--narrow] [--noise 0.02] [--max 400]
// <data folder>: a folder with accepted-all*.jsonl ({ id, norm: the sentence read }) and dataC-teacher*/wavs/<id>.wav
// (recordings of one synthetic voice reading known sentences). Reads only; prints counts.
// First run (1,170 recordings of one made voice): statements wrongly marked 2.0%, statement-shaped
// questions caught 38.2% with "end 3 semitones above the sentence and not falling"; 3.0% / 43.3% with "2 above".
'use strict';
const fs = require('fs'), path = require('path');
const P = require('./pitch-end.js');
if (require.main !== module) return;
const arg = (k, d) => { const i = process.argv.indexOf(k); return i > 0 ? process.argv[i + 1] : d; };
const dir = process.argv[2], nb = process.argv.includes('--narrow'), amp = Number(arg('--noise', 0)), MAX = Number(arg('--max', 400));
if (!dir || !fs.existsSync(dir)) { console.log('usage: node js/pitch-eval.js <data folder> [--narrow] [--noise 0.02] [--max 400]'); process.exit(1); }
function readAny(f) { // PCM16, PCM24 or float32 wav of any rate, mixed to mono and brought to 16 kHz
  const b = fs.readFileSync(f); let o = 12, fmt = null, data = null;
  while (o + 8 <= b.length) { const id = b.toString('ascii', o, o + 4), n = b.readUInt32LE(o + 4); if (id === 'fmt ') fmt = { tag: b.readUInt16LE(o + 8), ch: b.readUInt16LE(o + 10), sr: b.readUInt32LE(o + 12), bits: b.readUInt16LE(o + 22) }; if (id === 'data') { data = b.subarray(o + 8, Math.min(b.length, o + 8 + n)); break; } o += 8 + n + (n % 2); }
  if (!fmt || !data) throw new Error('not a wav');
  const bytes = fmt.bits / 8, n = Math.floor(data.length / (bytes * fmt.ch)), x = new Float32Array(n);
  for (let i = 0; i < n; i++) { let s = 0; for (let c = 0; c < fmt.ch; c++) { const p = (i * fmt.ch + c) * bytes; s += fmt.tag === 3 ? data.readFloatLE(p) : fmt.bits === 16 ? data.readInt16LE(p) / 32768 : data.readIntLE(p, 3) / 8388608; } x[i] = s / fmt.ch; }
  if (fmt.sr === P.SR) return x;
  const ratio = fmt.sr / P.SR, m = Math.floor(n / ratio), y = new Float32Array(m), w = Math.max(1, Math.round(ratio));
  for (let i = 0; i < m; i++) { const c = Math.floor(i * ratio); let s = 0, k = 0; for (let j = c - w + 1; j <= c + w - 1; j++) if (j >= 0 && j < n) { s += x[j]; k++; } y[i] = s / k; }
  return y;
}
const narrow = (x) => { const y = new Float32Array(x.length); let lp = 0, hp = 0, prev = 0; const aL = Math.exp(-2 * Math.PI * 3400 / P.SR), aH = Math.exp(-2 * Math.PI * 300 / P.SR); for (let i = 0; i < x.length; i++) { lp = (1 - aL) * x[i] + aL * lp; hp = aH * (hp + lp - prev); prev = lp; y[i] = hp; } return y; };
const noisy = (x, a) => { const y = new Float32Array(x.length); let s = 7; for (let i = 0; i < x.length; i++) { s = (s * 1103515245 + 12345) % 2147483648; y[i] = x[i] + a * (s / 1073741824 - 1); } return y; };
/* by the written sentence: a statement, a question whose ending already says so, a question with a question word, or a
   question written like a statement (the kind only the voice can tell) */
const QEND = /(까|까요|니|나|나요|죠|지|래|래요|는지|은지|던가|인가|인가요|는가|가요)$/;
const kind = (t) => { const s = String(t || '').trim(); if (/\?$/.test(s)) { const w = s.replace(/[?!.~…\s]+$/, ''); return /(뭐|왜|언제|어디|누구|누가|몇|어떻게|무슨|어느|어떤|얼마)/.test(w) ? 'q-wh' : QEND.test(w) ? 'q-form' : 'q-plain'; } return /[.]$/.test(s) ? 's' : ''; };
const where = new Map(); for (const d of fs.readdirSync(dir).filter((d) => /^dataC-teacher/.test(d))) { const w = path.join(dir, d, 'wavs'); if (fs.existsSync(w)) for (const f of fs.readdirSync(w)) if (f.endsWith('.wav')) where.set(f.slice(0, -4), path.join(w, f)); }
const rows = []; for (const f of fs.readdirSync(dir).filter((x) => /^accepted-all.*\.jsonl$/.test(x))) for (const l of fs.readFileSync(path.join(dir, f), 'utf8').split('\n')) { if (!l.trim()) continue; try { const j = JSON.parse(l); if (j.id && j.norm && where.has(j.id)) rows.push(j); } catch { /* a broken line */ } }
const seen = { s: 0, 'q-plain': 0, 'q-form': 0, 'q-wh': 0 }, feats = [];
for (const j of rows) { const k = kind(j.norm); if (!k || seen[k] >= MAX) continue; seen[k]++; try { let x = readAny(where.get(j.id)); if (nb) x = narrow(x); if (amp) x = noisy(x, amp); feats.push({ k, r: P.endShape(x) }); } catch { /* unreadable */ } }
const by = (k) => feats.filter((f) => f.k === k), got = (k) => by(k).filter((f) => f.r);
const pct = (a, p) => { const s = a.slice().sort((x, y) => x - y); return s.length ? s[Math.min(s.length - 1, Math.floor(p * s.length))] : NaN; };
const KINDS = ['s', 'q-plain', 'q-form', 'q-wh'];
console.log('recordings with a known sentence: ' + rows.length + (nb ? ' · a call microphone\'s band' : '') + (amp ? ' · noise ' + amp : ''));
console.log('measured / taken: ' + KINDS.map((k) => k + ' ' + got(k).length + '/' + by(k).length).join(' · '));
for (const key of ['rise', 'high', 'slope']) console.log(key.padEnd(6) + ' p10/p50/p90 ' + KINDS.map((k) => '  ' + k + ' ' + [0.1, 0.5, 0.9].map((p) => pct(got(k).map((f) => f.r[key]), p).toFixed(1)).join('/')).join(' '));
const rate = (k, A, B, C) => { const a = by(k); return a.length ? a.filter((f) => f.r && f.r.high >= A && f.r.rise >= B && f.r.slope >= C).length / a.length : 0; };
const rules = []; for (const A of [0, 1, 2, 3, 4, 5]) for (const B of [-99, 0, 1, 2, 3, 4]) for (const C of [-99, 0, 0.5, 1]) rules.push({ A, B, C, fp: rate('s', A, B, C), plain: rate('q-plain', A, B, C), form: rate('q-form', A, B, C), wh: rate('q-wh', A, B, C) });
console.log('marking a question when the end is A semitones above the sentence, B above what came just before, and its last slope is C or more:');
console.log('  statements wrongly marked / statement-shaped questions caught / question endings caught / question words caught');
for (const cap of [0.01, 0.02, 0.03, 0.05]) { const best = rules.filter((o) => o.fp <= cap).sort((a, b) => b.plain - a.plain)[0]; if (best) console.log('  statements ≤ ' + (cap * 100) + '%: A=' + best.A + ' B=' + (best.B < -90 ? 'any' : best.B) + ' C=' + (best.C < -90 ? 'any' : best.C) + ' → ' + [best.fp, best.plain, best.form, best.wh].map((v) => (100 * v).toFixed(1) + '%').join(' / ')); }
