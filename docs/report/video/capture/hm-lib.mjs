// 鸿蒙模拟器录屏库：ffmpeg gfxcapture 只录模拟器窗口（被别的窗口挡住也能录，不能最小化），hdc + uitest 按控件文字操作。
//
// - 模拟器窗口固定 469×800，手机屏幕在窗口里的 SCREEN 区域，原生分辨率 1320×2856；控件方框、点按位置都按原生坐标记。
// - gfxcapture 只在画面变化时出帧，时间戳是真实时间：先无损录成 raw.ts，结束后按 60 帧补齐、2 倍 lanczos 放大，
//   再把 take.json 里 redact 区间的精确坐标文字打上模糊（成片里不出现精确经纬度）。
// - 视频的 0 秒 = 第一帧的真实时间（t0，按 ffmpeg 进度回报里“墙上时间 − 输出时间”的最小值估计）。
// - 动作和标记的格式同 lib.mjs：{ t: 秒, kind, ... }，合成时按它画点按涟漪、推近镜头、对口播。
import { execFile, spawn, spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { promisify } from 'node:util';
import { sleep } from '../../tools/common.mjs';

export const HDC = process.env.HDC || 'D:/DevEco Studio/sdk/default/openharmony/toolchains/hdc.exe';
export const TAKES = resolve('build/demo-video/takes');
const TMP = resolve('build/demo-video/hm');
mkdirSync(TMP, { recursive: true });
const run = promisify(execFile);
const ENV = { ...process.env, MSYS_NO_PATHCONV: '1' };

/** 模拟器窗口（469×800）里手机屏幕的位置（高度取偶数）；屏幕原生分辨率。 */
export const SCREEN = { x: 7, y: 15, w: 358, h: 772 };
export const NATIVE = { w: 1320, h: 2856 };
/** 输出视频相对窗口截取的放大倍数。 */
export const OUT_SCALE = 2;
const CAP_SCALE = SCREEN.w / NATIVE.w;

export async function hdc(...args) {
  const { stdout } = await run(HDC, args, { env: ENV, encoding: 'utf8', maxBuffer: 64 << 20 });
  return stdout;
}

// uitest 同一时间只跑一个（点按和取布局交错会互相干扰）
let chain = Promise.resolve();
function exclusive(task) {
  const next = chain.then(task, task);
  chain = next.catch(() => undefined);
  return next;
}
export const shell = (cmd) => exclusive(() => hdc('shell', cmd));

function parseNodes(root) {
  const nodes = [];
  // bundleName 只在窗口的根节点上，往下传（锁屏通知、桌面卡片要和应用自己的控件分开）
  const walk = (n, bundle) => {
    const a = n.attributes || {};
    const own = a.bundleName || bundle || '';
    const m = /\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]/.exec(a.bounds || '');
    if (m && a.visible !== 'false') {
      const [x0, y0, x1, y1] = m.slice(1).map(Number);
      nodes.push({
        type: a.type, text: a.text || '', desc: a.description || '', hint: a.hint || '', clickable: a.clickable === 'true',
        bundle: own, box: { x: x0, y: y0, w: x1 - x0, h: y1 - y0 },
        area: (x1 - x0) * (y1 - y0), cx: Math.round((x0 + x1) / 2), cy: Math.round((y0 + y1) / 2),
      });
    }
    for (const c of n.children || []) walk(c, own);
  };
  walk(root, '');
  return nodes.filter((n) => n.area > 0);
}

/** 当前画面的控件树（原生坐标）。 */
export function layout() {
  return exclusive(async () => {
    await hdc('shell', 'uitest dumpLayout -p /data/local/tmp/vlayout.json');
    await hdc('file', 'recv', '/data/local/tmp/vlayout.json', join(TMP, 'vlayout.json'));
    return parseNodes(JSON.parse(readFileSync(join(TMP, 'vlayout.json'), 'utf8')));
  });
}

/** 按文字找控件：先找完全相同的，没有再找包含的；多个时取面积最小的（最贴近文字的那个）。 */
export function pick(nodes, text, { type } = {}) {
  const pool = type ? nodes.filter((n) => n.type === type) : nodes;
  const test = typeof text === 'function' ? text : null;
  const exact = test ? pool.filter(test) : pool.filter((n) => n.text === text || n.desc === text);
  const hits = exact.length || test ? exact : pool.filter((n) => n.text.includes(text) || n.desc.includes(text));
  if (!hits.length) return null;
  return hits.reduce((a, b) => (a.area <= b.area ? a : b));
}

export async function find(text, { timeoutMs = 10000, type } = {}) {
  const start = Date.now();
  for (;;) {
    const n = pick(await layout(), text, { type });
    if (n) return n;
    if (Date.now() - start > timeoutMs) throw new Error(`画面上没有“${typeof text === 'function' ? '（条件）' : text}”`);
    await sleep(300);
  }
}

/** 高清截屏（原生分辨率），存到 out。 */
export async function snapshot(out) {
  await exclusive(async () => {
    await hdc('shell', 'snapshot_display -f /data/local/tmp/vshot.jpeg');
    await hdc('file', 'recv', '/data/local/tmp/vshot.jpeg', out);
  });
  return out;
}

export const APP = 'com.inchway.assist';
export const startApp = () => shell(`aa start -a EntryAbility -b ${APP}`);
export const stopApp = () => shell(`aa force-stop ${APP}`);

// 脚本出错退出时别把 ffmpeg 留在后台
const captures = new Set();
process.on('exit', () => { for (const ff of captures) ff.kill(); });

/** 一条鸿蒙录屏。 */
export class HmTake {
  constructor(name) {
    this.name = name;
    this.dir = join(TAKES, name);
    this.events = [];
    this.redactions = [];
  }

  log(kind, data = {}) { this.events.push({ t: Date.now() / 1000, kind, ...data }); }

  /** 合成用的标记：口播里的某个词对准这一刻。 */
  mark(name, data = {}) {
    this.log('mark', { name, ...data });
    console.log(`  · ${name} ${(Date.now() / 1000 - (this.t0 ?? Date.now() / 1000)).toFixed(1)}s`);
  }

  /** 合成用的镜头提示：推近这个控件（原生坐标）。 */
  focus(node, label) { this.log('focus', { box: node.box, label: label ?? node.text }); }

  async start() {
    rmSync(this.dir, { recursive: true, force: true });
    mkdirSync(this.dir, { recursive: true });
    this.raw = join(this.dir, 'raw.ts');
    this.t0 = undefined;
    const spawnedAt = Date.now() / 1000;
    this.ff = spawn('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-stats_period', '0.05', '-progress', 'pipe:1', '-y',
      '-f', 'lavfi', '-i', 'gfxcapture=window_exe=(?i)emulator\\.exe:capture_cursor=0:max_framerate=60',
      '-vf', `hwdownload,format=bgra,crop=${SCREEN.w}:${SCREEN.h}:${SCREEN.x}:${SCREEN.y},format=yuv444p`,
      '-fps_mode', 'passthrough', '-c:v', 'libx264', '-preset', 'ultrafast', '-tune', 'zerolatency', '-qp', '0',
      '-flush_packets', '1', '-f', 'mpegts', this.raw,
    ], { stdio: ['pipe', 'pipe', 'inherit'] });
    captures.add(this.ff);
    this.ff.on('close', () => captures.delete(this.ff));
    let buf = '';
    this.ff.stdout.on('data', (d) => {
      buf += d;
      for (;;) {
        const i = buf.indexOf('progress=');
        const end = i >= 0 ? buf.indexOf('\n', i) : -1;
        if (end < 0) break;
        const block = buf.slice(0, end + 1);
        buf = buf.slice(end + 1);
        const frames = Number(/frame=(\d+)/.exec(block)?.[1] ?? 0);
        const out = Number(/out_time_us=(\d+)/.exec(block)?.[1] ?? NaN) / 1e6;
        if (frames >= 1 && Number.isFinite(out)) {
          // out_time 是最后一帧的结束时间（起点 + 1/60 秒）
          const t0 = Date.now() / 1000 - (out - 1 / 60);
          this.t0 = this.t0 === undefined ? t0 : Math.min(this.t0, t0);
        }
      }
    });
    for (let i = 0; i < 100 && this.t0 === undefined; i++) await sleep(50);
    if (this.t0 === undefined) throw new Error('模拟器窗口录不到画面（窗口最小化了？）');
    console.log(`  录制开始（启动后 ${(this.t0 - spawnedAt).toFixed(2)} 秒出第一帧）`);
    await sleep(300);
  }

  /** 点控件（文字或 find 的结果）；记点按位置（原生坐标）。 */
  async tap(target, { label, kind = 'click' } = {}) {
    const n = typeof target === 'string' || typeof target === 'function' ? await find(target) : target;
    const t = await exclusive(async () => {
      const before = Date.now() / 1000;
      await hdc('shell', `uitest uiInput ${kind} ${n.cx} ${n.cy}`);
      // uitest 起进程要一会儿，点按落在命令结束前不久（用录屏校准过）
      return Math.max(before, Date.now() / 1000 - TAP_LAG);
    });
    this.events.push({ t, kind: 'tap', x: n.cx, y: n.cy, box: n.box, label: label ?? n.text });
    return n;
  }

  async key(name) {
    await shell(`uitest uiInput keyEvent ${name}`);
    this.log('key', { key: name });
  }

  async swipe(x0, y0, x1, y1, speed = 2000) {
    await shell(`uitest uiInput swipe ${x0} ${y0} ${x1} ${y1} ${speed}`);
    this.log('swipe', { from: [x0, y0], to: [x1, y1] });
  }

  /** 从 from（秒，默认现在）起把这个方框（原生坐标）打模糊，直到 unredact。方框变了就另起一段（前后重叠一点）。 */
  redact(box, key = 'coords', from = Date.now() / 1000) {
    const open = this.redactions.find((r) => r.key === key && r.t1 === undefined);
    if (open) {
      if (sameBox(open.box, pad(box, 12))) return;
      open.t1 = Date.now() / 1000 + 0.3;
    }
    this.redactions.push({ key, box: pad(box, 12), t0: from });
  }

  unredact(key = 'coords', until = Date.now() / 1000) {
    for (const r of this.redactions) if (r.key === key && r.t1 === undefined) r.t1 = until;
  }

  /**
   * 后台反复取布局，盯住几段文字：变了就记一条 text 事件（合成时据此出语音气泡，再按画面精确对时），
   * 同时让坐标文字一直打着模糊。返回停止函数。
   */
  watch(rules) {
    let stopped = false;
    const last = new Map();
    const loop = (async () => {
      while (!stopped) {
        const t = Date.now() / 1000;
        let nodes;
        try {
          nodes = await layout();
        } catch {
          continue;
        }
        const tDone = Date.now() / 1000;
        for (const rule of rules) {
          const n = rule.find(nodes);
          // 变化发生在上一次取布局开始之后、这一次取完之前
          const since = rule.prevT ?? t;
          rule.prevT = t;
          if (rule.redact) {
            // 宁可多糊一会儿：从上一次取布局开始就糊上，消失后再多糊 0.3 秒
            if (n) this.redact(n.box, rule.key, since - 0.2);
            else this.unredact(rule.key, tDone + 0.3);
            continue;
          }
          const text = n ? n.text : '';
          if (last.get(rule.key) !== text) {
            last.set(rule.key, text);
            this.events.push({ t: tDone, kind: 'text', key: rule.key, text, box: n?.box, since });
            rule.onChange?.(text, n);
          }
        }
      }
    })();
    return async () => {
      stopped = true;
      await loop;
    };
  }

  async stop() {
    await sleep(500);
    this.t1 = Date.now() / 1000;
    this.ff.stdin.write('q');
    // 画面不动时 ffmpeg 收不到下一帧，读不到 q：等一会儿还不退出就直接结束（raw.ts 按包写入，不怕截断）
    const exited = await Promise.race([new Promise((r) => this.ff.on('close', () => r(true))), sleep(1500).then(() => false)]);
    if (!exited) {
      this.ff.kill();
      await new Promise((r) => this.ff.on('close', r));
    }
    for (const r of this.redactions) if (r.t1 === undefined) r.t1 = this.t1;
    const out = join(TAKES, `${this.name}.mp4`);
    const duration = this.t1 - this.t0;
    // 模糊放在放大之前做（截取分辨率下的坐标），每个区间一层
    const chainParts = ['[0:v]fps=60,tpad=stop_mode=clone:stop_duration=60[v0]'];
    let label = 'v0';
    this.redactions.forEach((r, i) => {
      const b = toCapture(r.box);
      const a = (r.t0 - this.t0).toFixed(3), z = (r.t1 - this.t0).toFixed(3);
      chainParts.push(`[${label}]split[m${i}][s${i}]`,
        `[s${i}]crop=${b.w}:${b.h}:${b.x}:${b.y},boxblur=8:2[b${i}]`,
        `[m${i}][b${i}]overlay=${b.x}:${b.y}:enable='between(t,${a},${z})'[r${i}]`);
      label = `r${i}`;
    });
    chainParts.push(`[${label}]scale=${SCREEN.w * OUT_SCALE}:${SCREEN.h * OUT_SCALE}:flags=lanczos,format=yuv420p[out]`);
    const r = spawnSync('ffmpeg', [
      '-v', 'error', '-y', '-i', this.raw, '-filter_complex', chainParts.join(';'), '-map', '[out]',
      '-t', duration.toFixed(3), '-c:v', 'h264_nvenc', '-preset', 'p6', '-rc', 'vbr', '-cq', '15', '-b:v', '0',
      '-g', '60', '-movflags', '+faststart', out,
    ], { stdio: 'inherit' });
    if (r.status !== 0) throw new Error(`编码 ${this.name} 失败`);
    writeFileSync(join(this.dir, 'take.json'), JSON.stringify({
      name: this.name, page: 'harmony', t0: this.t0, t1: this.t1,
      viewport: { width: NATIVE.w, height: NATIVE.h, device: 'harmony' },
      video: { width: SCREEN.w * OUT_SCALE, height: SCREEN.h * OUT_SCALE, scale: CAP_SCALE * OUT_SCALE },
      redactions: this.redactions, events: this.events,
    }, null, 1));
    console.log(`  ✓ ${this.name}：${duration.toFixed(1)} 秒 → ${out}`);
    return out;
  }
}

/** 点按落在 uitest 命令结束前多少秒（录屏校准）。 */
export let TAP_LAG = 0.15;
export function setTapLag(s) { TAP_LAG = s; }

function pad(b, m) { return { x: b.x - m, y: b.y - m, w: b.w + 2 * m, h: b.h + 2 * m }; }
function sameBox(a, b) { return Math.abs(a.x - b.x) < 30 && Math.abs(a.y - b.y) < 30 && Math.abs(a.w - b.w) < 30 && Math.abs(a.h - b.h) < 30; }

/** 原生坐标的方框 → 截取分辨率（模糊用），夹在画面内、取偶数。 */
function toCapture(b) {
  const x = Math.max(0, Math.floor(b.x * CAP_SCALE / 2) * 2);
  const y = Math.max(0, Math.floor(b.y * CAP_SCALE / 2) * 2);
  const w = Math.min(SCREEN.w - x, Math.ceil(b.w * CAP_SCALE / 2) * 2 + 2);
  const h = Math.min(SCREEN.h - y, Math.ceil(b.h * CAP_SCALE / 2) * 2 + 2);
  return { x, y, w, h };
}
