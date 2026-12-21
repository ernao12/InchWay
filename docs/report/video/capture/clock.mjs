#!/usr/bin/env node
// 演示时钟只在后端内存里：后端重启后会回到真实时间。恢复测试库快照、重启 backend-video 之后，
// 用这个脚本把演示时钟拨回快照时的演示时间，造好的历史数据才接得上。
//
// 用法（仓库根目录）：
//   node docs/report/video/capture/clock.mjs                    # 拨到 base.dump 时的演示时间
//   node docs/report/video/capture/clock.mjs --to 2026-12-22T06:30:00Z
//   node docs/report/video/capture/clock.mjs --snapshot build/demo-video/db/t2.dump   # 用快照旁边 .json 里记的时间
//   node docs/report/video/capture/clock.mjs --show
import { existsSync, readFileSync } from 'node:fs';
import { client, fixturePassword } from '../../tools/common.mjs';

const args = process.argv.slice(2);
const argOf = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const api = client('http://localhost:18090');
const token = (await api('POST', '/auth/login', { json: { username: 'operator', password: fixturePassword() } })).data?.token;
if (!token) throw new Error('operator 登录失败（后端起来了吗？）');
const show = async () => (await api('GET', '/admin/demo-clock', { token })).data;

let target;
if (args.includes('--show')) {
  console.log(JSON.stringify(await show()));
  process.exit(0);
} else if (argOf('--to')) {
  target = Date.parse(argOf('--to'));
} else if (argOf('--snapshot')) {
  const meta = argOf('--snapshot').replace(/\.dump$/, '.json');
  if (!existsSync(meta)) throw new Error(`没有 ${meta}`);
  target = Date.parse(JSON.parse(readFileSync(meta, 'utf8')).demoNow);
} else {
  // base.dump：造数据结束时记下了偏移和停后端的真实时间
  const clock = JSON.parse(readFileSync('build/demo-video/clock-at-stop.json', 'utf8'));
  const stoppedAt = Date.parse(readFileSync('build/demo-video/backend-stopped-at.txt', 'utf8').trim());
  target = stoppedAt + clock.offsetSeconds * 1000;
}
const now = await show();
const advance = Math.round((target - Date.parse(now.now)) / 1000);
if (advance < 0) throw new Error(`演示时钟已经过了目标时间 ${new Date(target).toISOString()}，要先重启后端（复位到真实时间）`);
const r = await api('POST', '/admin/demo-clock', { token, json: { advanceSeconds: advance, ...(argOf('--speed') ? { speed: Number(argOf('--speed')) } : {}) } });
if (r.status !== 200) throw new Error(`拨钟失败：${r.status} ${r.code ?? ''}`);
console.log(`演示时钟已拨到 ${r.data.now}（偏移 ${(r.data.offsetSeconds / 3600).toFixed(1)} 小时，×${r.data.speed}）`);
