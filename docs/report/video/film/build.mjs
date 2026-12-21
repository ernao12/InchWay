// 生成演示视频的时间轴和素材：读口播稿（segments.json）、录音时长与逐字时间（voice.json）、录屏（takes）和分镜（scenes.mjs），
// 输出 build/demo-video/film/ 下的 timeline.json、变速后的录屏片段（clips/）、静帧（stills/）、实拍片段（field/），
// 以及 build/demo-video/out/subtitles.srt。Remotion 工程（../studio）只读这些文件合成画面。
//
// 用法（仓库根目录）：node docs/report/video/film/build.mjs [--only 场景id,...] [--force]
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chapterCards, scenes as SCENES, timing } from './scenes.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const DV = join(ROOT, 'build/demo-video');
const FILM = join(DV, 'film');
const TAKES = join(DV, 'takes');
const FPS = 60;
const XFADE = 0.35;       // 场景之间的交叉淡化（秒）
const CUT_XFADE = 0.3;    // 同一条录屏里跳切时的交叉淡化（秒）
const args = process.argv.slice(2);
const FORCE = args.includes('--force');
const DRY = args.includes('--dry'); // 只算时间轴，不跑 ffmpeg
const ONLY = args.includes('--only') ? args[args.indexOf('--only') + 1].split(',') : null;

for (const d of ['clips', 'stills', 'field']) mkdirSync(join(FILM, d), { recursive: true });
mkdirSync(join(DV, 'out'), { recursive: true });

const readJson = (f) => JSON.parse(readFileSync(f, 'utf8'));
const round3 = (x) => Math.round(x * 1000) / 1000;

// ---------- 口播时间轴 ----------
const script = readJson(join(ROOT, 'docs/report/video/segments.json'));
const voice = Object.fromEntries(readJson(join(DV, 'voice/final/voice.json')).map((v) => [v.id, v]));
const segs = [];
const chapters = [];
{
  let t = timing.head;
  let chap = null;
  for (const [i, s] of script.segments.entries()) {
    const v = voice[s.id];
    if (!v) throw new Error(`缺录音：${s.id}`);
    if (i === 0) {
      chap = s.chapter;
      chapters.push({ no: s.chapter, start: 0 });
    } else if (s.chapter !== chap) {
      t += timing.chapterPause;
      chapters.at(-1).end = t;
      chapters.push({ no: s.chapter, start: t });
      chap = s.chapter;
      t += timing.chapterLead;
    } else {
      t += timing.gap + (timing.gaps[s.id] ?? 0);
    }
    // 逐字时间：去掉空白，记下每个字相对段首的时刻
    const chars = v.words.map(([c, at]) => [c.trim(), at]).filter(([c]) => c);
    segs.push({ id: s.id, chapter: s.chapter, start: round3(t), end: round3(t + v.duration), dur: v.duration,
      file: v.file, voice: s.voice, subtitle: s.subtitle, chars, asr: chars.map(([c]) => c).join('') });
    t += v.duration;
  }
  chapters.at(-1).end = t + timing.tail;
}
const segById = Object.fromEntries(segs.map((s) => [s.id, s]));
const TOTAL = round3(chapters.at(-1).end);
const meta = Object.fromEntries(script.chapters.map((c) => [c.no, c]));
for (const c of chapters) Object.assign(c, { title: meta[c.no].title, covers: meta[c.no].covers });

// ---------- 时间引用 ----------
function segRef(ref) {
  const m = /^(S\d\d)(\$)?(?:@([^#+-]+)(?:#(\d+))?)?([+-]\d+(?:\.\d+)?)?$/.exec(ref);
  if (!m) return null;
  const seg = segById[m[1]];
  if (!seg) throw new Error(`没有这一段：${ref}`);
  let t = m[2] ? seg.end : seg.start;
  if (m[3]) {
    const word = m[3].replace(/\s+/g, '');
    let idx = -1;
    for (let k = 0, from = 0; k < Number(m[4] ?? 1); k++) {
      idx = seg.asr.indexOf(word, from);
      if (idx < 0) throw new Error(`${m[1]} 的识别文字里没有“${word}”：${seg.asr}`);
      from = idx + 1;
    }
    // asr 是逐字拼起来的，英文一个词可能占多个字符：按字符位置找到对应的“字”
    let pos = 0;
    for (const [c, at] of seg.chars) {
      if (pos + c.length > idx) { t = seg.start + at; break; }
      pos += c.length;
    }
  }
  return t + Number(m[5] ?? 0);
}

function makeResolver(scene, takeMap) {
  return function res(ref) {
    if (typeof ref === 'number') return ref;
    const m = /^(\^|\$|T(-?\d+(?:\.\d+)?))([+-]\d+(?:\.\d+)?)?$/.exec(ref);
    if (m) {
      const off = Number(m[3] ?? 0);
      if (m[1] === '^') return scene.start + off;
      if (m[1] === '$') return scene.end + off;
      if (!takeMap) throw new Error(`${scene.id}：没有录屏，不能用 ${ref}`);
      const o = takeMap(Number(m[2]));
      if (o == null) throw new Error(`${scene.id}：录屏第 ${m[2]} 秒不在画面里（${ref}）`);
      return o + off;
    }
    const t = segRef(ref);
    if (t == null) throw new Error(`${scene.id}：看不懂的时间引用 ${ref}`);
    return t;
  };
}

// ---------- 场景起止 ----------
const scenes = [];
for (const c of chapters) {
  if (c.no === 0) continue;
  const first = segs.find((s) => s.chapter === c.no);
  const through = chapterCards[c.no]?.through;
  const end = through ? segById[through].end + 0.2 : first.start - 0.15;
  scenes.push({ id: `chapter-${c.no}`, kind: 'chapter', no: c.no, start: c.start, through: !!through });
  scenes.at(-1).endHint = end;
}
for (const s of SCENES) {
  const start = s.start ?? segRef(s.from) - 0.2;
  scenes.push({ ...s, start });
}
scenes.sort((a, b) => a.start - b.start);
// 章节卡后面紧接的场景从章节卡结束开始
for (let i = 0; i < scenes.length; i++) {
  const sc = scenes[i];
  if (sc.kind === 'chapter' && scenes[i + 1]) scenes[i + 1].start = Math.max(scenes[i + 1].start, sc.endHint);
}
for (let i = 0; i < scenes.length; i++) {
  scenes[i].start = round3(scenes[i].start);
  scenes[i].end = round3(i + 1 < scenes.length ? scenes[i + 1].start : TOTAL);
  if (scenes[i].end - scenes[i].start < 0.5) throw new Error(`场景 ${scenes[i].id} 太短：${scenes[i].start}–${scenes[i].end}`);
}

// ---------- 录屏的时间映射 ----------
const takeInfo = {};
function take(name) {
  if (takeInfo[name]) return takeInfo[name];
  const t = readJson(join(TAKES, name, 'take.json'));
  const dur = Number(execFileSync('ffprobe', ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', join(TAKES, `${name}.mp4`)]).toString());
  const vw = t.video?.width ?? null;
  const probe = execFileSync('ffprobe', ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=width,height', '-of', 'csv=p=0', join(TAKES, `${name}.mp4`)]).toString().trim().split(',').map(Number);
  const info = {
    name, page: t.page, dur, t0: t.t0,
    viewport: t.viewport, video: { width: probe[0], height: probe[1] },
    // 页面坐标 → 视频像素
    px: probe[0] / (t.page === 'harmony' ? t.viewport.width : t.viewport.width),
    events: t.events.map((e) => ({ ...e, t: e.t - t.t0 })),
  };
  void vw;
  takeInfo[name] = info;
  return info;
}

/** 锚点 → 分段线性映射。返回 pieces（成片绝对时间 o0..o1 对应录屏 t0..t1）和 cuts。 */
function buildPieces(scene, map, info, offset = 0) {
  const res = makeResolver(scene, null);
  const anchors = map.map((a) => {
    const o = res(a[0]);
    if (a[2] === 'cut') return { o, tin: a[1] + offset, tout: a[3] + offset, cut: true };
    return { o, tin: a[1] + offset, tout: a[1] + offset, fast: a[2] === 'fast' };
  });
  for (let i = 1; i < anchors.length; i++) {
    if (anchors[i].o <= anchors[i - 1].o + 1e-6) throw new Error(`${scene.id}：锚点时间没有递增（第 ${i} 个，${map[i][0]}）`);
  }
  const cs = scene.start, ce = scene.end + XFADE;
  const pieces = [];
  const push = (o0, o1, t0, t1, run, fast = false) => { if (o1 - o0 > 1e-6) pieces.push({ o0, o1, t0, t1, run, fast }); };
  let run = 0;
  const first = anchors[0];
  if (first.o > cs) push(cs, first.o, first.tin - (first.o - cs), first.tin, run);
  for (let i = 0; i + 1 < anchors.length; i++) {
    const a = anchors[i], b = anchors[i + 1];
    if (a.cut) run++;
    push(a.o, b.o, a.tout, b.tin, run, !!b.fast);
  }
  const last = anchors.at(-1);
  if (last.cut) run++;
  if (last.o < ce) push(last.o, ce, last.tout, last.tout + (ce - last.o), run);
  // 裁到场景范围、录屏范围（超出的部分定格）
  const out = [];
  for (const p of pieces) {
    let { o0, o1, t0, t1 } = p;
    if (o1 <= cs || o0 >= ce) continue;
    const sp = (t1 - t0) / (o1 - o0);
    if (o0 < cs) { t0 += sp * (cs - o0); o0 = cs; }
    if (o1 > ce) { t1 -= sp * (o1 - ce); o1 = ce; }
    const lo = 0, hi = info.dur - 1 / FPS;
    if (sp === 0 || (t0 >= lo && t1 <= hi && t0 <= hi && t1 >= lo)) { out.push({ ...p, o0, o1, t0: Math.min(Math.max(t0, lo), hi), t1: Math.min(Math.max(t1, lo), hi) }); continue; }
    // 跨出录屏两端：拆成“动的”和“定格”
    const clampT = (x) => Math.min(Math.max(x, lo), hi);
    const oAt = (tt) => o0 + (tt - t0) / sp;
    const pts = [o0, o1];
    for (const edge of [lo, hi]) { const oe = oAt(edge); if (oe > o0 && oe < o1) pts.push(oe); }
    pts.sort((a, b) => a - b);
    for (let k = 0; k + 1 < pts.length; k++) {
      const a = pts[k], b = pts[k + 1];
      const ta = t0 + sp * (a - o0), tb = t0 + sp * (b - o0);
      const inside = (ta + tb) / 2 >= lo && (ta + tb) / 2 <= hi;
      out.push({ ...p, o0: a, o1: b, t0: inside ? ta : clampT(ta), t1: inside ? tb : clampT(ta) });
    }
  }
  return out;
}

function takeMapper(pieces) {
  // 录屏时刻 → 成片时刻（取第一次出现）；定格段只认它的那一帧
  return (t) => {
    for (const p of pieces) {
      if (p.t1 === p.t0) { if (Math.abs(t - p.t0) < 1 / FPS) return p.o0; continue; }
      const lo = Math.min(p.t0, p.t1), hi = Math.max(p.t0, p.t1);
      if (t >= lo - 1e-6 && t <= hi + 1e-6) return p.o0 + ((t - p.t0) / (p.t1 - p.t0)) * (p.o1 - p.o0);
    }
    return null;
  };
}

function speedBadges(pieces) {
  const out = [];
  for (const p of pieces) {
    const sp = (p.t1 - p.t0) / (p.o1 - p.o0);
    if (p.fast && sp >= 1.5 && p.o1 - p.o0 >= 0.3) {
      const prev = out.at(-1);
      if (prev && Math.abs(prev.end - p.o0) < 0.05) { prev.end = p.o1; prev.speed = Math.max(prev.speed, sp); } else out.push({ start: p.o0, end: p.o1, speed: sp });
    }
  }
  return out.map((b) => ({ start: round3(b.start), end: round3(b.end), speed: Math.round(b.speed) }));
}

// ---------- ffmpeg：切出变速片段 ----------
function hashOf(obj) { return createHash('sha1').update(JSON.stringify(obj)).digest('hex').slice(0, 12); }

function buildClip(outName, info, pieces, sceneStart, patch) {
  const file = join(FILM, 'clips', `${outName}.mp4`);
  const key = hashOf({ v: 3, take: info.name, pieces: pieces.map((p) => [p.o0, p.o1, p.t0, p.t1, p.run]), sceneStart, patch });
  const stamp = `${file}.json`;
  if (DRY) return { file: `clips/${outName}.mp4`, cached: true };
  if (!FORCE && existsSync(file) && existsSync(stamp) && readJson(stamp).key === key) return { file: `clips/${outName}.mp4`, cached: true };
  const fr = (o) => Math.round((o - sceneStart) * FPS);
  const half = Math.round((CUT_XFADE * FPS) / 2);
  // 按 run 分组；跳切处前一组多放 half 帧、后一组提前 half 帧，用 xfade 交叉淡化
  const runs = [];
  for (const p of pieces) { if (!runs.length || runs.at(-1).id !== p.run) runs.push({ id: p.run, pieces: [] }); runs.at(-1).pieces.push({ ...p }); }
  const filters = [];
  let src = '[0:v]';
  if (patch) {
    const s = info.px; // 原始像素 → 视频像素
    const bx = Math.round(patch.box.x * s), by = Math.round(patch.box.y * s), bw = Math.round(patch.box.w * s), bh = Math.round(patch.box.h * s), dy = Math.round(patch.dy * s);
    filters.push(`[0:v]split=2[pb][pp];[pp]crop=${bw}:${bh}:${bx}:${by + dy},boxblur=6:2[pq];[pb][pq]overlay=${bx}:${by}:enable='lt(t,${patch.until})'[srcp]`);
    src = '[srcp]';
  }
  const total = pieces.length;
  filters.push(`${src}split=${total}${pieces.map((_, i) => `[s${i}]`).join('')}`);
  let idx = 0;
  const runLabels = [];
  let acc = 0; // 已输出帧数
  runs.forEach((r, ri) => {
    const labels = [];
    r.pieces.forEach((p, pi) => {
      let f0 = fr(p.o0), f1 = fr(p.o1);
      const sp = (p.t1 - p.t0) / (p.o1 - p.o0);
      let t0 = p.t0, t1 = p.t1;
      if (ri > 0 && pi === 0) { f0 -= half; t0 = Math.max(0, t0 - sp * (half / FPS)); }
      if (ri < runs.length - 1 && pi === r.pieces.length - 1) { f1 += half; t1 = Math.min(info.dur - 1 / FPS, t1 + sp * (half / FPS)); }
      const n = f1 - f0;
      const i = idx++;
      if (n <= 0) { filters.push(`[s${i}]nullsink`); return; }
      const speed = (t1 - t0) / (n / FPS);
      if (Math.abs(speed) < 0.02 || t1 - t0 < 1 / FPS) {
        filters.push(`[s${i}]trim=start=${t0.toFixed(4)}:duration=0.05,setpts=PTS-STARTPTS,fps=${FPS},tpad=stop_mode=clone:stop_duration=${(n / FPS + 1).toFixed(3)},trim=end_frame=${n},setpts=PTS-STARTPTS[q${i}]`);
      } else {
        filters.push(`[s${i}]trim=start=${t0.toFixed(4)}:end=${(t1 + 2 / FPS).toFixed(4)},setpts=(PTS-STARTPTS)/${speed.toFixed(6)},fps=${FPS},tpad=stop_mode=clone:stop_duration=1,trim=end_frame=${n},setpts=PTS-STARTPTS[q${i}]`);
      }
      labels.push(`[q${i}]`);
    });
    const lab = `[r${ri}]`;
    filters.push(labels.length > 1 ? `${labels.join('')}concat=n=${labels.length}:v=1:a=0${lab}` : `${labels[0]}null${lab}`);
    runLabels.push(lab);
  });
  let cur = runLabels[0];
  // 每组的帧数，用来算 xfade 的 offset
  const runFrames = runs.map((r, ri) => {
    let f0 = fr(r.pieces[0].o0), f1 = fr(r.pieces.at(-1).o1);
    if (ri > 0) f0 -= half;
    if (ri < runs.length - 1) f1 += half;
    return f1 - f0;
  });
  acc = runFrames[0];
  for (let ri = 1; ri < runLabels.length; ri++) {
    const out = `[x${ri}]`;
    filters.push(`${cur}${runLabels[ri]}xfade=transition=fade:duration=${(2 * half / FPS).toFixed(4)}:offset=${((acc - 2 * half) / FPS).toFixed(4)}${out}`);
    acc = acc + runFrames[ri] - 2 * half;
    cur = out;
  }
  filters.push(`${cur}format=yuv420p[vout]`);
  const ffArgs = ['-v', 'error', '-y', '-i', join(TAKES, `${info.name}.mp4`), '-filter_complex', filters.join(';'), '-map', '[vout]',
    '-r', String(FPS), '-c:v', 'h264_nvenc', '-preset', 'p5', '-rc', 'vbr', '-cq', '17', '-b:v', '0', '-g', '30', '-bf', '0', '-an', file];
  execFileSync('ffmpeg', ffArgs, { stdio: ['ignore', 'inherit', 'inherit'] });
  writeFileSync(stamp, JSON.stringify({ key }));
  return { file: `clips/${outName}.mp4`, cached: false };
}

// ---------- 静帧、实拍片段 ----------
function extractStill(key, spec) {
  const out = join(FILM, 'stills', `${key}.png`);
  if (spec.file) {
    const src = join(DV, spec.file);
    if (spec.patch) {
      const { box, dy } = spec.patch;
      execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', src, '-filter_complex',
        `[0:v]split=2[b][p];[p]crop=${box.w}:${box.h}:${box.x}:${box.y + dy},boxblur=10:2[q];[b][q]overlay=${box.x}:${box.y}`, out]);
    } else {
      execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', src, out]);
    }
    return `stills/${key}.png`;
  }
  const info = take(spec.take);
  const vf = spec.crop
    ? [`crop=${Math.round(spec.crop.w * info.px)}:${Math.round(spec.crop.h * info.px)}:${Math.round(spec.crop.x * info.px)}:${Math.round(spec.crop.y * info.px)}`]
    : [];
  execFileSync('ffmpeg', ['-v', 'error', '-y', '-ss', String(spec.t), '-i', join(TAKES, `${spec.take}.mp4`), '-frames:v', '1', ...(vf.length ? ['-vf', vf.join(',')] : []), out]);
  return `stills/${key}.png`;
}

function extractField(f) {
  const out = join(FILM, 'field', `${f.key}.mp4`);
  const key = hashOf({ v: 1, ...f });
  if (DRY) return `field/${f.key}.mp4`;
  if (!FORCE && existsSync(out) && existsSync(`${out}.json`) && readJson(`${out}.json`).key === key) return `field/${f.key}.mp4`;
  // 竖拍视频（显示矩阵旋转 −90°，ffmpeg 默认自动转正），放大到 1920 宽后按 y 比例裁一条横幅
  execFileSync('ffmpeg', ['-v', 'error', '-y', '-ss', String(f.from), '-t', String(f.to - f.from), '-i', join(ROOT, 'data/videos', f.src),
    '-vf', `scale=1920:-2:flags=lanczos,crop=1920:1080:0:(ih-1080)*${f.y},fps=30,format=yuv420p`,
    '-c:v', 'h264_nvenc', '-preset', 'p5', '-rc', 'vbr', '-cq', '18', '-b:v', '0', '-g', '15', '-bf', '0', '-an', out], { stdio: ['ignore', 'inherit', 'inherit'] });
  writeFileSync(`${out}.json`, JSON.stringify({ key }));
  return `field/${f.key}.mp4`;
}

// ---------- 逐个场景解析 ----------
const REF_KEYS = ['at', 'until', 'cross', 'stamp', 'down', 'up', 'enter'];
function resolveDeep(obj, res) {
  if (Array.isArray(obj)) return obj.map((x) => resolveDeep(x, res));
  if (!obj || typeof obj !== 'object') return obj;
  const out = {};
  for (const [k, v] of Object.entries(obj)) {
    if (REF_KEYS.includes(k) && typeof v === 'string') out[k] = round3(res(v));
    else if (k === 'marks' && v && typeof v === 'object') out[k] = Object.fromEntries(Object.entries(v).map(([mk, mv]) => [mk, round3(res(mv))]));
    else if (k === 'ticks' && Array.isArray(v)) out[k] = v.map((x) => round3(res(x)));
    else if (k === 't0' && typeof v === 'string') out[k] = round3(res(v));
    else out[k] = resolveDeep(v, res);
  }
  return out;
}

function mapEvents(info, pieces, mapper, offset = 0) {
  const out = [];
  for (const e of info.events) {
    if (!['move', 'click', 'tap', 'swipe', 'scroll', 'keydown', 'keyup', 'type'].includes(e.kind)) continue;
    const o = mapper(e.t + offset);
    if (o == null) continue;
    const { t, ...rest } = e;
    void t;
    out.push({ ...rest, t: round3(o) });
  }
  return out.sort((a, b) => a.t - b.t);
}

const globalStills = {
  'photo-bike': () => { copyFileSync(join(DV, '../datasets/wotr/WOTR/JPEGImages/20009860.jpg'), join(FILM, 'stills/photo-bike.jpg')); return 'stills/photo-bike.jpg'; },
  'qr-gitee': () => { copyFileSync(join(ROOT, 'docs/report/images/qr-gitee.png'), join(FILM, 'stills/qr-gitee.png')); return 'stills/qr-gitee.png'; },
};
const stillFiles = {};
for (const [k, fn] of Object.entries(globalStills)) stillFiles[k] = fn();

const out = [];
for (const sc of scenes) {
  const base = { id: sc.id, kind: sc.kind, start: sc.start, end: sc.end };
  if (sc.kind === 'chapter') {
    out.push({ ...base, no: sc.no, title: meta[sc.no].title, covers: meta[sc.no].covers, through: sc.through });
    continue;
  }
  const skip = ONLY && !ONLY.includes(sc.id);
  for (const st of sc.stills ?? []) if (!skip || !existsSync(join(FILM, 'stills', `${st.key}.png`))) stillFiles[st.key] = extractStill(st.key, st);
    else stillFiles[st.key] = `stills/${st.key}.png`;
  const res0 = makeResolver(sc, null);
  if (['intro', 'overview', 'stats', 'exp2', 'aiflow', 'limits', 'end'].includes(sc.kind)) {
    const r = { ...base, marks: resolveDeep({ marks: sc.marks ?? {} }, res0).marks };
    if (sc.field) r.field = sc.field.map((f) => ({ key: f.key, src: extractField(f), dur: f.to - f.from }));
    if (sc.stills) r.stills = Object.fromEntries(sc.stills.map((s) => [s.key, stillFiles[s.key]]));
    out.push(r);
    continue;
  }
  // 录屏场景
  const parts = sc.kind === 'split' ? { left: sc.left, right: sc.right }
    : sc.kind === 'hmsplit' ? { left: { ...sc.left, map: sc.map }, right: { ...sc.right, map: sc.map } }
      : { main: { take: sc.take, map: sc.map, cam: sc.cam } };
  const r = { ...base, layout: {} };
  let primaryMapper = null;
  const allPieces = [];
  for (const [side, p] of Object.entries(parts)) {
    const info = take(p.take);
    const offset = p.offset ?? 0;
    const pieces = buildPieces(sc, p.map, info, offset);
    const mapper = takeMapper(pieces);
    if (side === 'main' || side === 'left' || (sc.kind === 'split' && side === 'right' && !primaryMapper)) primaryMapper ??= (t) => mapper(t + offset);
    if (sc.kind === 'hmsplit' && side === 'left') primaryMapper = mapper;
    const clip = skip && existsSync(join(FILM, 'clips', `${sc.id}-${side}.mp4`)) ? { file: `clips/${sc.id}-${side}.mp4`, cached: true }
      : buildClip(`${sc.id}-${side}`, info, pieces, sc.start, p.patch);
    if (!clip.cached) console.log(`  片段 ${clip.file}`);
    const res = makeResolver(sc, mapper);
    r.layout[side] = {
      take: p.take, page: info.page, clip: clip.file, clipStart: sc.start,
      video: info.video, viewport: { width: info.viewport.width, height: info.viewport.height },
      pieces: pieces.map((q) => ({ o0: round3(q.o0), o1: round3(q.o1), t0: round3(q.t0 - offset), t1: round3(q.t1 - offset) })),
      events: mapEvents(info, pieces, mapper),
      cam: p.cam ? resolveDeep(p.cam, res) : null,
      enter: p.enter ? round3(res(p.enter)) : null,
    };
    if (side !== 'right' || sc.kind !== 'hmsplit') allPieces.push(...pieces);
  }
  const res = makeResolver(sc, primaryMapper);
  r.speed = speedBadges(allPieces.sort((a, b) => a.o0 - b.o0));
  if (sc.role) r.role = sc.role;
  if (sc.roles) r.roles = sc.roles;
  r.overlays = (sc.overlays ?? []).map((o) => {
    const ov = resolveDeep(o, res);
    if (ov.until == null) ov.until = sc.end;
    if (o.still) ov.stillFile = stillFiles[o.still];
    if (o.walk?.t0) ov.walk = { ...o.walk, t0: round3(res(o.walk.t0)) };
    return ov;
  });
  out.push(r);
}

// ---------- 字幕 ----------
const PUNCT = /[，。；：！？、]/;
function clauses(text) {
  const parts = [];
  let cur = '';
  for (const ch of text) {
    cur += ch;
    if (PUNCT.test(ch)) { parts.push(cur); cur = ''; }
  }
  if (cur.trim()) parts.push(cur);
  return parts;
}
const width = (s) => [...s].reduce((w, c) => w + (/[\x20-\x7e]/.test(c) ? 0.55 : 1), 0);
const strip = (s) => s.replace(/[\s，。；：！？、“”"]/g, '');
const cues = [];
for (const s of segs) {
  const sub = clauses(s.subtitle), voc = clauses(s.voice);
  const n = s.chars.length;
  const vLen = strip(s.voice).length;
  // 每个分句在口播文字里的起止位置（按字数比例换算到识别出的字）
  let vpos = 0;
  const spans = voc.map((c) => { const a = vpos; vpos += strip(c).length; return [a, vpos]; });
  const timeAt = (vi, end) => {
    const k = Math.min(n - 1, Math.max(0, Math.round((vi / Math.max(1, vLen)) * n) - (end ? 1 : 0)));
    return s.start + s.chars[k][1] + (end ? 0.28 : -0.06);
  };
  const same = sub.length === voc.length;
  // 合并分句，一条字幕不超过 21 个字宽
  const groups = [];
  sub.forEach((c, i) => {
    const g = groups.at(-1);
    if (g && width(g.text + c) <= 21) { g.text += c; g.last = i; } else groups.push({ text: c, first: i, last: i });
  });
  groups.forEach((g, gi) => {
    let a, b;
    if (same) { a = timeAt(spans[g.first][0], false); b = timeAt(spans[g.last][1], true); } else {
      const tot = sub.reduce((x, c) => x + strip(c).length, 0);
      const before = sub.slice(0, g.first).reduce((x, c) => x + strip(c).length, 0);
      const upto = sub.slice(0, g.last + 1).reduce((x, c) => x + strip(c).length, 0);
      a = s.start + (before / tot) * s.dur; b = s.start + (upto / tot) * s.dur;
    }
    if (gi === 0) a = s.start - 0.05;
    if (gi === groups.length - 1) b = s.end + 0.2;
    const text = g.text.replace(/[，。；：、]$/, '');
    cues.push({ start: round3(a), end: round3(b), text, seg: s.id });
  });
}
for (let i = 0; i + 1 < cues.length; i++) if (cues[i].end > cues[i + 1].start - 0.02) cues[i].end = round3(cues[i + 1].start - 0.02);
for (let i = 0; i + 1 < cues.length; i++) if (cues[i].end - cues[i].start < 0.7 && cues[i + 1].seg === cues[i].seg) console.warn(`  字幕太短：${cues[i].text}`);

const srtTime = (t) => {
  const ms = Math.round(t * 1000);
  const h = Math.floor(ms / 3600000), m = Math.floor((ms % 3600000) / 60000), sec = Math.floor((ms % 60000) / 1000);
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')},${String(ms % 1000).padStart(3, '0')}`;
};
writeFileSync(join(DV, 'out', 'subtitles.srt'), cues.map((c, i) => `${i + 1}\n${srtTime(c.start)} --> ${srtTime(c.end)}\n${c.text}\n`).join('\n'), 'utf8');

const timeline = {
  fps: FPS, width: 1920, height: 1080, duration: TOTAL, xfade: XFADE,
  chapters: chapters.map((c) => ({ ...c, start: round3(c.start), end: round3(c.end) })),
  segments: segs.map(({ chars, asr, ...rest }) => { void chars; void asr; return rest; }),
  cues, scenes: out, stills: stillFiles,
};
writeFileSync(join(FILM, 'timeline.json'), JSON.stringify(timeline));
console.log(`时间轴：${TOTAL.toFixed(1)} 秒（${Math.floor(TOTAL / 60)} 分 ${Math.round(TOTAL % 60)} 秒），${out.length} 个场景，${cues.length} 条字幕`);
for (const s of out) console.log(`  ${s.id.padEnd(14)} ${s.start.toFixed(2).padStart(7)} – ${s.end.toFixed(2).padStart(7)}  ${(s.end - s.start).toFixed(1).padStart(5)}s ${s.speed?.length ? 'speed ' + s.speed.map((b) => `×${b.speed}@${b.start.toFixed(1)}`).join(' ') : ''}`);
