#!/usr/bin/env node
// 成片自动检查：规格、响度、黑场和定格，再出两种检查图（不入库，放在 build/demo-video/check/<目录>/）：
//   sheet-NN.jpeg  每 2 秒一帧的联系表（6×6）
//   strip-NN.jpeg  转场帧条：每个场景交界取 −0.3、−0.15、0、+0.15、+0.3 秒五帧，6 个交界一张
// 用法（仓库根目录）：node docs/report/video/film/qa.mjs [成片] [--out 目录名]
import { execFile, execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { promisify } from 'node:util';

const run = promisify(execFile);
const args = process.argv.slice(2);
const outName = args.includes('--out') ? args[args.indexOf('--out') + 1] : 'final';
const V = args.find((a, i) => !a.startsWith('--') && args[i - 1] !== '--out') ?? 'build/demo-video/out/inchway-demo-1080p60.mp4';
const OUT = join('build/demo-video/check', outName);
const tl = JSON.parse(readFileSync('build/demo-video/film/timeline.json', 'utf8'));
const FONT = "fontfile='C\\:/Windows/Fonts/msyhbd.ttc'";
mkdirSync(OUT, { recursive: true });

const results = [];
const check = (name, ok, detail) => { results.push({ name, ok, detail }); };
// ffmpeg 的检测结果写在 stderr 里
const ffmpegLog = (inputArgs, filterArgs) =>
  spawnSync('ffmpeg', ['-hide_banner', '-nostats', ...inputArgs, ...filterArgs, '-f', 'null', '-'], { encoding: 'utf8', maxBuffer: 256 << 20 }).stderr ?? '';

// 1 规格
const probe = JSON.parse(execFileSync('ffprobe', ['-v', 'error', '-show_streams', '-show_format', '-of', 'json', V], { encoding: 'utf8' }));
const v = probe.streams.find((s) => s.codec_type === 'video');
const a = probe.streams.find((s) => s.codec_type === 'audio');
const dur = Number(probe.format.duration);
const fps = v.avg_frame_rate.split('/').reduce((x, y) => x / y);
console.log(`视频 ${v.codec_name} ${v.profile} ${v.width}×${v.height} ${fps} 帧 ${v.pix_fmt}，色彩 ${v.color_space}/${v.color_primaries}/${v.color_transfer}，范围 ${v.color_range}`);
console.log(`音频 ${a.codec_name} ${a.sample_rate} Hz ${a.channels} 声道 ${Math.round(a.bit_rate / 1000)} kbps；时长 ${dur.toFixed(3)} 秒；${(probe.format.size / 1e6).toFixed(1)} MB`);
check('分辨率 1920×1080', v.width === 1920 && v.height === 1080, `${v.width}×${v.height}`);
check('时长和时间轴一致', Math.abs(dur - tl.duration) < 0.1, `${dur.toFixed(3)} / ${tl.duration}`);
check('BT.709 有限范围', v.pix_fmt === 'yuv420p' && v.color_space === 'bt709' && v.color_range === 'tv', `${v.pix_fmt} ${v.color_space} ${v.color_range}`);

// 2 响度
const loud = ffmpegLog(['-i', V], ['-vn', '-af', 'ebur128=peak=true']);
const summary = loud.slice(loud.lastIndexOf('Summary:'));
const I = Number(summary.match(/I:\s+(-?[\d.]+) LUFS/)?.[1]);
const LRA = Number(summary.match(/LRA:\s+([\d.]+) LU/)?.[1]);
const TP = Number(summary.match(/True peak:\s+Peak:\s+(-?[\d.]+) dBFS/)?.[1]);
console.log(`响度 ${I} LUFS，LRA ${LRA} LU，真峰值 ${TP} dBTP`);
check('响度 −16 ±0.5 LUFS', Math.abs(I + 16) <= 0.5, `${I}`);
check('真峰值 ≤ −1 dBTP', TP <= -1, `${TP}`);

// 3 黑场和定格（定格多是卡片和停顿，列出来逐个对照时间轴）
const vf = ffmpegLog(['-i', V], ['-an', '-vf', 'blackdetect=d=0.3:pix_th=0.10,freezedetect=n=0.001:d=2.5']);
const blacks = [...vf.matchAll(/black_start:([\d.]+) black_end:([\d.]+)/g)].map((m) => [+m[1], +m[2]]);
const freezes = [...vf.matchAll(/freeze_start: ([\d.]+)[\s\S]*?freeze_end: ([\d.]+)/g)].map((m) => [+m[1], +m[2]]);
const sceneAt = (t) => tl.scenes.find((s) => t >= s.start && t < s.end)?.id ?? '?';
check('没有黑场', blacks.length === 0, blacks.map(([s, e]) => `${s}–${e}`).join('，') || '无');
console.log(`定格 ≥ 2.5 秒：${freezes.length ? freezes.map(([s, e]) => `${s.toFixed(1)}–${e.toFixed(1)}（${sceneAt(s)}）`).join('，') : '无'}`);

// 4 联系表
execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', '-i', V, '-an', '-vf',
  `fps=1/2,scale=320:180,drawtext=${FONT}:text='%{pts\\:hms}':x=6:y=4:fontsize=18:fontcolor=white:box=1:boxcolor=black@0.6,tile=6x6`,
  '-fps_mode', 'vfr', join(OUT, 'sheet-%02d.jpeg')]);

// 5 转场帧条（逐帧精确定位取图，8 路并行）
const TMP = join(OUT, 'tmp');
rmSync(TMP, { recursive: true, force: true });
mkdirSync(TMP, { recursive: true });
const times = tl.scenes.slice(1).flatMap((s) => [-0.3, -0.15, 0, 0.15, 0.3].map((d) => +(s.start + d).toFixed(3)));
let k = 0;
await Promise.all(Array.from({ length: 8 }, async () => {
  while (k < times.length) {
    const i = k++;
    await run('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', '-ss', String(times[i]), '-i', V, '-frames:v', '1', '-an', '-vf',
      `scale=384:-1,drawtext=${FONT}:text='${times[i].toFixed(2)}':x=6:y=4:fontsize=18:fontcolor=white:box=1:boxcolor=black@0.6`,
      '-q:v', '3', join(TMP, `s${String(i).padStart(3, '0')}.jpeg`)]);
  }
}));
execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', '-framerate', '1', '-i', join(TMP, 's%03d.jpeg'), '-vf', 'tile=5x6', '-q:v', '3', join(OUT, 'strip-%02d.jpeg')]);
rmSync(TMP, { recursive: true, force: true });
console.log(`检查图：${OUT}（联系表每 2 秒一帧；转场帧条 ${tl.scenes.length - 1} 个交界）`);

console.log('\n' + results.map((r) => `${r.ok ? '通过' : '不通过'}  ${r.name}：${r.detail}`).join('\n'));
process.exitCode = results.every((r) => r.ok) ? 0 : 1;
