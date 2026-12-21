#!/usr/bin/env node
// 按 take.json 重新编码录屏（帧已经在磁盘上，不用重录）。用法：node docs/report/video/capture/reencode.mjs t2-h5 t2-web
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { encodeTake } from './lib.mjs';

const TAKES = 'build/demo-video/takes';
for (const name of process.argv.slice(2)) {
  const dir = join(TAKES, name);
  const take = JSON.parse(readFileSync(join(dir, 'take.json'), 'utf8'));
  const out = encodeTake({ ...take, name, dir });
  console.log(`${name}：${take.frames.length} 帧，${(take.t1 - take.t0).toFixed(1)} 秒 → ${out}`);
}
