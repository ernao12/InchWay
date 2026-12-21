// 抽帧检查：只打包一次、只开一次浏览器，按成片时刻渲染若干帧，再每 4 帧拼成一张 2×2 的检查图。
// 用法：node check-frames.mjs <输出目录> <秒> <秒> ...
//   例：node check-frames.mjs ../../../../build/demo-video/check/a 3.5 7.9 12.5
import { execFileSync } from 'node:child_process';
import { mkdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { bundle } from '@remotion/bundler';
import { openBrowser, renderStill, selectComposition } from '@remotion/renderer';

const HERE = dirname(fileURLToPath(import.meta.url));
const PUBLIC = resolve(HERE, '../../../../build/demo-video/film');
const CHROME = { browserExecutable: 'C:/Program Files/Google/Chrome/Application/chrome.exe', chromeMode: 'chrome-for-testing' };

const [outArg, ...times] = process.argv.slice(2);
if (!outArg || !times.length) { console.error('用法：node check-frames.mjs <输出目录> <秒> ...'); process.exit(1); }
const out = resolve(outArg);
mkdirSync(out, { recursive: true });

const serveUrl = await bundle({ entryPoint: join(HERE, 'src/index.jsx'), publicDir: PUBLIC });
const browser = await openBrowser('chrome', CHROME);
const composition = await selectComposition({ serveUrl, id: 'Film', puppeteerInstance: browser, ...CHROME });
const files = [];
for (const s of times) {
  const frame = Math.min(composition.durationInFrames - 1, Math.round(Number(s) * composition.fps));
  const file = join(out, `f${String(Number(s).toFixed(2)).padStart(7, '0')}.jpeg`);
  const t0 = Date.now();
  await renderStill({ composition, serveUrl, frame, output: file, imageFormat: 'jpeg', jpegQuality: 88, puppeteerInstance: browser, ...CHROME });
  console.log(`${s}s → ${file}（${Date.now() - t0} ms）`);
  files.push(file);
}
await browser.close({ silent: true });

// 每 4 帧拼一张
for (let i = 0; i < files.length; i += 4) {
  const group = files.slice(i, i + 4);
  while (group.length < 4) group.push(group[group.length - 1]);
  const sheet = join(out, `sheet-${String(i / 4 + 1).padStart(2, '0')}.jpeg`);
  execFileSync('ffmpeg', ['-v', 'error', '-y', ...group.flatMap((f) => ['-i', f]), '-filter_complex',
    '[0]scale=960:540[a];[1]scale=960:540[b];[2]scale=960:540[c];[3]scale=960:540[d];[a][b]hstack[t];[c][d]hstack[u];[t][u]vstack', '-q:v', '3', sheet]);
  console.log(`拼图 ${sheet}：${times.slice(i, i + 4).join(' / ')}`);
}
