// 由 script-source.mjs 生成《口播稿.md》（给负责人读）和 segments.json（录音检查、合成用）。
// 用法：node docs/report/video/build-script.mjs
import { writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chapters, readingHints, segments } from './script-source.mjs';

const here = dirname(fileURLToPath(import.meta.url));
// 正常讲解语速约每秒 4.2 个字；英文单词按 1.5 个字算
const CHARS_PER_SECOND = 4.2;

function spokenLength(text) {
  const han = (text.match(/[一-鿿]/g) ?? []).length;
  const words = (text.match(/[A-Za-z]+/g) ?? []).length;
  return han + words * 1.5;
}

function estimateSeconds(text) {
  // 逗号、句号处的停顿另加
  const pauses = (text.match(/[，。；：？！、]/g) ?? []).length * 0.15;
  return spokenLength(text) / CHARS_PER_SECOND + pauses;
}

const ids = new Set();
const data = segments.map(([id, chapter, voice, subtitle, scene]) => {
  if (ids.has(id)) throw new Error(`编号重复：${id}`);
  ids.add(id);
  if (!chapters.some((c) => c.no === chapter)) throw new Error(`${id} 的章号不存在：${chapter}`);
  if (/\d/.test(voice)) throw new Error(`${id} 的口播里有阿拉伯数字，请写成汉字：${voice}`);
  return {
    id,
    chapter,
    voice,
    subtitle: subtitle ?? voice,
    scene,
    hints: readingHints.filter(([word]) => voice.includes(word)).map(([word, pinyin]) => ({ word, pinyin })),
    estimateSec: Math.round(estimateSeconds(voice) * 10) / 10,
  };
});

const total = data.reduce((sum, s) => sum + s.estimateSec, 0);
writeFileSync(
  join(here, 'segments.json'),
  JSON.stringify({ chapters, segments: data, estimateTotalSec: Math.round(total) }, null, 2) + '\n',
);

const minutes = (sec) => `${Math.floor(sec / 60)} 分 ${String(Math.round(sec % 60)).padStart(2, '0')} 秒`;
const lines = [
  '# 演示视频口播稿',
  '',
  `> 共 ${data.length} 段，正常语速读完约 ${minutes(total)}。画面、字幕、剪辑都由 Claude Code 做，这份稿子只管读。`,
  '> 本文件由 `build-script.mjs` 从 `script-source.mjs` 生成，改稿改源文件。',
  '',
  '## 怎么录',
  '',
  '- **用什么录都行**：手机录音、电脑上的录音软件都可以；一段一个文件，或者一口气录成一个长文件，都行。',
  '- 录好后把文件放进 `build/demo-video/voice/inbox/`（或者直接告诉我文件在哪），不用改名，我按内容自动对上编号。',
  '- 想省事也可以用录音网页 <http://localhost:15196>：大字显示当前这段，按空格开始、再按空格结束，自动保存并检查。',
  '',
  '几点小要求：',
  '',
  '- 不用念编号，每段之间停一两秒。',
  '- **读错了不用停**，停一下，从这一段的开头重新读就行，我会自动取最后一遍。',
  '- 语速像给老师讲解，比平时说话稍慢一点；数字照着汉字读。',
  '- 找个安静的房间，嘴离麦克风一拳左右。',
  '- 录完我会逐段检查，读错或听不清的段会列出来，只重读那几段。',
  '',
];

for (const chapter of chapters) {
  const inChapter = data.filter((s) => s.chapter === chapter.no);
  const sec = inChapter.reduce((sum, s) => sum + s.estimateSec, 0);
  lines.push(`## 第 ${chapter.no} 章　${chapter.title}（${inChapter.length} 段，约 ${Math.round(sec)} 秒）`, '');
  for (const s of inChapter) {
    lines.push(`**${s.id}**　${s.voice}`, '');
    if (s.hints.length) {
      lines.push(`> 读音：${s.hints.map((h) => `${h.word}（${h.pinyin}）`).join('　')}`, '');
    }
  }
}

writeFileSync(join(here, '口播稿.md'), lines.join('\n'));

for (const chapter of chapters) {
  const inChapter = data.filter((s) => s.chapter === chapter.no);
  const sec = inChapter.reduce((sum, s) => sum + s.estimateSec, 0);
  console.log(`第 ${chapter.no} 章 ${chapter.title}：${inChapter.length} 段，约 ${sec.toFixed(0)} 秒`);
}
console.log(`合计 ${data.length} 段，约 ${minutes(total)}`);
