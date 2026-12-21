// 混音：口播按时间轴摆放；背景音乐循环一次（在 200 秒的停顿处交叉淡化），说话时压低、空档时抬起；
// 最后整体响度调到 −16 LUFS，峰值限制在 −2 dBFS（AAC 编码后真峰值 ≤ −1 dBTP）
// 用法：node mix.mjs        输出 build/demo-video/out/mix.wav
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../..');
const B = path.join(ROOT, 'build/demo-video');
const OUT = path.join(B, 'out');
const SR = 48000;
const TARGET = -16; // LUFS
const tl = JSON.parse(fs.readFileSync(path.join(B, 'film/timeline.json'), 'utf8'));
const DUR = tl.duration;
const N = Math.ceil(DUR * SR);

function decode(file, ch) {
  const r = spawnSync('ffmpeg', ['-v', 'error', '-i', file, '-ac', String(ch), '-ar', String(SR), '-f', 'f32le', '-'], { maxBuffer: 1 << 30 });
  if (r.status !== 0) throw new Error(`解码失败 ${file}：${r.stderr}`);
  const f = new Float32Array(r.stdout.length / 4);
  Buffer.from(f.buffer).set(r.stdout);
  return f;
}

// ---------- 背景音乐：Tech Talk（Kevin MacLeod，FreePD 公有领域） ----------
// 原曲 0–202.8 秒，在 199.8–202.8 秒的停顿处交叉淡化到 11.35 秒（前奏结束、主段开始），一直放到原曲结尾 236 秒
const music = decode(path.join(B, 'music/dl/Tech Talk.mp3'), 2);
const A_END = 202.8, XF = 3.0, B_END = 236.0;
const B_START = B_END - (DUR - (A_END - XF));
const mAt = (sec, c) => {
  const i = Math.round(sec * SR);
  return i >= 0 && i * 2 + c < music.length ? music[i * 2 + c] : 0;
};

// ---------- 压低包络：说话时 DUCK，空档 ≥ 1.5 秒时抬到 OPEN ----------
const DUCK = -27, OPEN = -16; // 相对原曲的增益（dB）。口播单声道约 −26 LUFS，铺到双声道后约 −23；原曲约 −15。说话时音乐比人声低约 19 LU，空档低约 8 LU
const PRE = 0.35, POST = 0.25, UP = 0.6, MIN_OPEN = 0.9;
const segs = tl.segments.map((s) => ({ s: s.start, e: s.end, file: s.file }));
const regions = [];
for (const g of segs) {
  const last = regions.at(-1);
  if (last && (g.s - PRE) - (last.e + POST) < MIN_OPEN) last.e = g.e;
  else regions.push({ s: g.s, e: g.e });
}
regions[0].s = 0; // 片头一开始就是压低的音量（第一句 1 秒就开始）
const smooth = (u) => (1 - Math.cos(Math.PI * Math.min(1, Math.max(0, u)))) / 2;
function gainDb(t) {
  let g = OPEN;
  for (const r of regions) {
    if (t < r.s - PRE - 1 || t > r.e + POST + UP + 1) continue;
    let v = OPEN;
    if (t >= r.s && t <= r.e + POST) v = DUCK;
    else if (t >= r.s - PRE && t < r.s) v = OPEN + (DUCK - OPEN) * smooth((t - (r.s - PRE)) / PRE);
    else if (t > r.e + POST && t <= r.e + POST + UP) v = DUCK + (OPEN - DUCK) * smooth((t - (r.e + POST)) / UP);
    g = Math.min(g, v);
  }
  return g;
}

// ---------- 混合 ----------
const mix = new Float32Array(N * 2);
const FADE_IN = 0.8, FADE_OUT = 2.0;
for (let i = 0; i < N; i++) {
  const t = i / SR;
  let l, r;
  if (t < A_END - XF) { l = mAt(t, 0); r = mAt(t, 1); }
  else {
    const q = B_START + (t - (A_END - XF));
    l = mAt(q, 0); r = mAt(q, 1);
    if (t < A_END) {
      const u = (t - (A_END - XF)) / XF, a = Math.cos(u * Math.PI / 2), b = Math.sin(u * Math.PI / 2);
      l = mAt(t, 0) * a + l * b; r = mAt(t, 1) * a + r * b;
    }
  }
  let g = 10 ** (gainDb(t) / 20);
  g *= Math.min(1, t / FADE_IN, (DUR - t) / FADE_OUT);
  mix[i * 2] = l * g; mix[i * 2 + 1] = r * g;
}
let placed = 0;
for (const s of segs) {
  const v = decode(path.join(B, 'voice/final', s.file), 1);
  const at = Math.round(s.s * SR), edge = Math.round(0.01 * SR);
  for (let j = 0; j < v.length && at + j < N; j++) {
    const k = Math.min(1, j / edge, (v.length - 1 - j) / edge);
    mix[(at + j) * 2] += v[j] * k;
    mix[(at + j) * 2 + 1] += v[j] * k;
  }
  placed++;
}

// ---------- 响度：先测，再按差值调整 + 限幅 ----------
fs.mkdirSync(OUT, { recursive: true });
const raw = path.join(OUT, 'mix-raw.f32');
fs.writeFileSync(raw, Buffer.from(mix.buffer));
const ebur = (args) => {
  const r = spawnSync('ffmpeg', ['-hide_banner', '-nostats', ...args, '-af', 'ebur128=peak=true', '-f', 'null', '-'], { encoding: 'utf8', maxBuffer: 1 << 26 });
  const s = r.stderr.slice(r.stderr.lastIndexOf('Summary:'));
  const num = (re) => Number((re.exec(s) ?? [])[1]);
  return { I: num(/I:\s+(-?[\d.]+) LUFS/), LRA: num(/LRA:\s+(-?[\d.]+) LU/), TP: num(/Peak:\s+(-?[\d.]+) dBFS/) };
};
const RAWIN = ['-f', 'f32le', '-ar', String(SR), '-ac', '2', '-i', raw];
const m0 = ebur(RAWIN);
const gain = TARGET - m0.I;
const wav = path.join(OUT, 'mix.wav');
const r = spawnSync('ffmpeg', ['-v', 'error', '-y', ...RAWIN, '-af', `volume=${gain.toFixed(2)}dB,alimiter=limit=0.794:attack=5:release=80:level=false:latency=1`, '-c:a', 'pcm_s24le', wav], { encoding: 'utf8' });
if (r.status !== 0) throw new Error(r.stderr);
fs.unlinkSync(raw);
const m1 = ebur(['-i', wav]);
console.log(`口播 ${placed} 段；音乐压低区间 ${regions.length} 个；B 段从原曲 ${B_START.toFixed(2)} 秒开始`);
console.log(`混音前 I ${m0.I} LUFS → 增益 ${gain.toFixed(2)} dB`);
console.log(`成品 ${path.relative(ROOT, wav)}：I ${m1.I} LUFS，LRA ${m1.LRA} LU，真峰值 ${m1.TP} dBTP，时长 ${DUR} 秒`);
