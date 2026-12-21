// 口播整理：每段取最后一遍录音（检查通过的那遍），按识别出的说话范围裁掉首尾空白，
// 去低频、轻压缩、各段电平对齐，输出 build/demo-video/voice/final/<编号>.wav 和 voice.json（时长、每个字的时间）。
// 用法（仓库根目录）：node docs/report/video/prepare-voice.mjs
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const RAW = 'build/demo-video/voice/raw';
const OUT = 'build/demo-video/voice/final';
const { segments } = JSON.parse(readFileSync('docs/report/video/segments.json', 'utf8'));
mkdirSync(OUT, { recursive: true });

// 说话部分的平均电平对齐到这个值（之后整片再统一响度）
const TARGET_DB = -22;
const HEAD_PAD = 0.12, TAIL_PAD = 0.3;
const TARGET_LUFS = -26;

function loudness(file) {
  const r = spawnSync('ffmpeg', ['-nostats', '-v', 'info', '-i', file, '-af', 'ebur128=framelog=quiet', '-f', 'null', '-'], { encoding: 'utf8' });
  const m = [...r.stderr.matchAll(/^\s+I:\s+(-?[\d.]+) LUFS/gm)].at(-1);
  if (!m) throw new Error(`测不出响度：${file}`);
  return Number(m[1]);
}

const takes = {};
for (const f of readdirSync(RAW)) {
  const m = /^(S\d{2})-.*\.wav$/.exec(f);
  if (m) (takes[m[1]] ??= []).push({ f, at: statSync(join(RAW, f)).mtimeMs });
}

const result = [];
for (const s of segments) {
  const list = (takes[s.id] ?? []).sort((a, b) => a.at - b.at);
  if (!list.length) throw new Error(`${s.id} 没有录音`);
  const take = list.at(-1).f;
  const checkPath = join(RAW, take.replace(/\.wav$/, '.check.json'));
  if (!existsSync(checkPath)) throw new Error(`${take} 还没检查`);
  const c = JSON.parse(readFileSync(checkPath, 'utf8'));
  if (!c.ok) console.warn(`注意：${take} 检查没通过：${c.issues.map((i) => i.msg).join('；')}`);
  const start = Math.max(c.use.start, c.speech[0][0] - HEAD_PAD, 0);
  const end = Math.min(c.duration, Math.max(c.use.end, c.speech.at(-1)[1] + TAIL_PAD));
  const len = end - start;
  const out = join(OUT, `${s.id}.wav`);
  const render = (gain) => {
  const filters = [
    `atrim=start=${start.toFixed(3)}:end=${end.toFixed(3)}`, 'asetpts=PTS-STARTPTS',
    'highpass=f=75', `volume=${gain.toFixed(2)}dB`,
    'acompressor=threshold=-26dB:ratio=2.2:attack=10:release=150:makeup=1.5',
    'afade=t=in:st=0:d=0.03', `afade=t=out:st=${(len - 0.08).toFixed(3)}:d=0.08`,
  ];
  const r = spawnSync('ffmpeg', ['-v', 'error', '-y', '-i', join(RAW, take), '-af', filters.join(','), '-ar', '48000', '-ac', '1', '-c:a', 'pcm_s24le', out]);
  if (r.status !== 0) throw new Error(`${s.id} 处理失败：${r.stderr}`);
  };
  // 先按电平对齐，再按实测响度微调一次，各段响度差在 1 dB 以内
  let gain = Math.max(-6, Math.min(12, TARGET_DB - c.levelDb));
  render(gain);
  const diff = TARGET_LUFS - loudness(out);
  if (Math.abs(diff) > 0.4) {
    gain = Math.max(-8, Math.min(14, gain + diff));
    render(gain);
  }
  result.push({
    id: s.id, chapter: s.chapter, take, file: `${s.id}.wav`, duration: Math.round(len * 1000) / 1000,
    words: c.words.filter(([, t]) => t >= start && t <= end).map(([w, t]) => [w, Math.round((t - start) * 1000) / 1000]),
  });
}
writeFileSync(join(OUT, 'voice.json'), JSON.stringify(result, null, 1));
const total = result.reduce((a, b) => a + b.duration, 0);
console.log(`${result.length} 段，口播合计 ${total.toFixed(1)} 秒`);
