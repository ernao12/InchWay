// 渲染成片：先渲染无声画面（H.264），再和 ../film/mix.mjs 生成的 mix.wav 合成（AAC）
// 用法：
//   node render.mjs                         全片，60 帧 → build/demo-video/out/inchway-demo-1080p60.mp4
//   node render.mjs --from 296 --to 306     只渲染一段（测速度、看效果）→ out/test-296-306.mp4
//   可选：--fps 30  --concurrency 10  --crf 17
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, renameSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { bundle } from '@remotion/bundler';
import { renderMedia, selectComposition } from '@remotion/renderer';

const HERE = dirname(fileURLToPath(import.meta.url));
const PUBLIC = resolve(HERE, '../../../../build/demo-video/film');
const OUT = resolve(HERE, '../../../../build/demo-video/out');
const CHROME = { browserExecutable: 'C:/Program Files/Google/Chrome/Application/chrome.exe', chromeMode: 'chrome-for-testing' };

const argv = process.argv.slice(2);
const opt = (k, d) => { const i = argv.indexOf(`--${k}`); return i >= 0 ? argv[i + 1] : d; };
const fps = Number(opt('fps', 60));
const from = opt('from') != null ? Number(opt('from')) : null;
const to = opt('to') != null ? Number(opt('to')) : null;
const concurrency = Number(opt('concurrency', 10));
const crf = Number(opt('crf', 17));
const mix = join(OUT, 'mix.wav');
if (!existsSync(mix)) { console.error('先运行 ../film/mix.mjs 生成 mix.wav'); process.exit(1); }
mkdirSync(OUT, { recursive: true });

const serveUrl = await bundle({ entryPoint: join(HERE, 'src/index.jsx'), publicDir: PUBLIC });
const inputProps = { fps };
const composition = await selectComposition({ serveUrl, id: 'Film', inputProps, ...CHROME });
const last = composition.durationInFrames - 1;
const frameRange = from != null ? [Math.round(from * fps), Math.min(last, Math.round((to ?? from + 10) * fps) - 1)] : null;
const name = from != null ? `test-${from}-${to ?? from + 10}` : `inchway-demo-1080p${fps}`;
const video = join(OUT, `${name}.video.mp4`);

const t0 = Date.now();
let lastLog = 0;
await renderMedia({
  composition, serveUrl, inputProps, codec: 'h264', outputLocation: video, muted: true,
  // colorSpace bt709：按 BT.709 有限范围（TV）编码并打标记。默认会输出全范围 BT.601，有的播放器不认，浅色会被削成白
  imageFormat: 'jpeg', jpegQuality: 95, crf, x264Preset: 'medium', pixelFormat: 'yuv420p', colorSpace: 'bt709',
  concurrency, frameRange, ...CHROME,
  onProgress: ({ progress, renderedFrames, encodedFrames }) => {
    const now = Date.now();
    if (now - lastLog < 15000 && progress < 1) return;
    lastLog = now;
    const sec = (now - t0) / 1000;
    const eta = progress > 0.01 ? sec / progress - sec : NaN;
    console.log(`${(progress * 100).toFixed(1)}%  已渲染 ${renderedFrames} 帧、已编码 ${encodedFrames} 帧  用时 ${sec.toFixed(0)} 秒  预计还要 ${Number.isFinite(eta) ? (eta / 60).toFixed(1) + ' 分钟' : '—'}`);
  },
});
const secs = (Date.now() - t0) / 1000;
const frames = frameRange ? frameRange[1] - frameRange[0] + 1 : composition.durationInFrames;
console.log(`画面完成：${frames} 帧，${secs.toFixed(0)} 秒（每帧 ${(secs * 1000 / frames).toFixed(0)} 毫秒）`);

// 合成声音：截取同一段
const start = frameRange ? frameRange[0] / fps : 0;
const dur = frames / fps;
const final = join(OUT, `${name}.mp4`);
const tmp = join(OUT, `${name}.tmp.mp4`);
execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', video, '-ss', start.toFixed(4), '-t', dur.toFixed(4), '-i', mix,
  '-map', '0:v', '-map', '1:a', '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-ar', '48000', '-movflags', '+faststart', '-shortest', tmp]);
renameSync(tmp, final);
console.log(`成片：${final}`);
