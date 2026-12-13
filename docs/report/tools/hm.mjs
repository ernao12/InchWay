#!/usr/bin/env node
// 鸿蒙模拟器截图的小工具：hdc + uitest 按文字点控件、输入、截屏，报告第 8 章的鸿蒙端截图用它一步步操作。
// 模拟器先在 DevEco 的 Device Manager 里启动；应用连模拟器里的 127.0.0.1:8080，
// 截图前用 `hdc rport tcp:8080 tcp:18090` 转到测试库后端，截完改回 18080（负责人演示用开发库）。
//
// 用法（仓库根目录）：
//   node docs/report/tools/hm.mjs dump                  列出当前页面上带文字的控件
//   node docs/report/tools/hm.mjs tap <文字>             点文字匹配的控件（面积最小的那个）
//   node docs/report/tools/hm.mjs dtap <文字>            双击（求助按钮要双击）
//   node docs/report/tools/hm.mjs swipe up|down
//   node docs/report/tools/hm.mjs back
//   node docs/report/tools/hm.mjs input <控件文字或提示> <内容>
//   node docs/report/tools/hm.mjs login <用户名>         在设置页填用户名和测试夹具里的演示密码（不打印）并登录
//   node docs/report/tools/hm.mjs snap <名字>            截屏存到 build/report-demo/shots/<名字>.jpeg（再由 compose_figures.py 拼图）

import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync } from 'node:fs';
import { fixturePassword, sleep } from './common.mjs';

const HDC = process.env.HDC || 'D:/DevEco Studio/sdk/default/openharmony/toolchains/hdc.exe';
const OUT = 'build/report-demo/shots';
const TMP = 'build/report-demo/hm';
mkdirSync(TMP, { recursive: true });
mkdirSync(OUT, { recursive: true });

const hdc = (...args) => execFileSync(HDC, args, { encoding: 'utf8', env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
const shell = (cmd) => hdc('shell', cmd);

function layout() {
  shell('uitest dumpLayout -p /data/local/tmp/layout.json');
  hdc('file', 'recv', '/data/local/tmp/layout.json', `${TMP}/layout.json`);
  const nodes = [];
  const walk = (n) => {
    const a = n.attributes || {};
    const m = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(a.bounds || '');
    if (m) {
      const [x0, y0, x1, y1] = m.slice(1).map(Number);
      nodes.push({ type: a.type, text: a.text || '', desc: a.description || '', hint: a.hint || '', x0, y0, x1, y1,
        area: (x1 - x0) * (y1 - y0), cx: Math.round((x0 + x1) / 2), cy: Math.round((y0 + y1) / 2) });
    }
    for (const c of n.children || []) walk(c);
  };
  walk(JSON.parse(readFileSync(`${TMP}/layout.json`, 'utf8')));
  return nodes;
}

function find(text) {
  const nodes = layout().filter((n) => n.area > 0);
  // 先找文字完全相同的（否则“登录”会点到“登录失败：……”的提示），没有再找包含这段文字的
  const exact = nodes.filter((n) => n.text === text || n.desc === text);
  const hits = exact.length ? exact : nodes.filter((n) => n.text.includes(text) || n.desc.includes(text) || n.hint.includes(text));
  if (!hits.length) throw new Error(`页面上没有“${text}”`);
  return hits.reduce((a, b) => (a.area <= b.area ? a : b));
}

async function tap(text, kind = 'click') {
  const n = find(text);
  shell(`uitest uiInput ${kind} ${n.cx} ${n.cy}`);
  await sleep(800);
}

async function input(label, value, { secret = false } = {}) {
  const nodes = layout();
  const field = nodes.filter((n) => n.type === 'TextInput' && n.area > 0)
    .find((n) => n.hint.includes(label) || n.desc.includes(label) || n.text.includes(label));
  if (!field) throw new Error(`没有找到输入框“${label}”`);
  // 先清空（uitest 没有清空命令，用键盘删）：点进去后光标可能停在文字中间，所以向前删、向后删各按一遍
  shell(`uitest uiInput click ${field.cx} ${field.cy}`);
  await sleep(300);
  const n = Math.max(field.text.length, 1) + 2;
  for (let i = 0; i < n; i++) shell('uitest uiInput keyEvent 2055'); // 2055 = 退格
  for (let i = 0; i < n; i++) shell('uitest uiInput keyEvent 2071'); // 2071 = 向后删除
  // 往已经获得焦点的输入框里输入，不按坐标输入：输入框靠下时弹出的键盘会盖住它，
  // 按坐标输入会先点到键盘上的键（数字键盘点到“5”，号码前面多了一位）
  shell(`uitest uiInput text ${value}`);
  await sleep(500);
  if (!secret) console.log(`  已填 ${label}`);
}

async function snap(name) {
  shell(`snapshot_display -f /data/local/tmp/${name}.jpeg`);
  hdc('file', 'recv', `/data/local/tmp/${name}.jpeg`, `${OUT}/${name}.jpeg`);
  console.log(`  ✓ ${OUT}/${name}.jpeg`);
}

const [cmd, ...rest] = process.argv.slice(2);
switch (cmd) {
  case 'dump':
    for (const n of layout()) if (n.text || n.desc || n.hint) console.log(`${n.type} “${(n.text || n.desc || n.hint).slice(0, 40)}” @${n.cx},${n.cy}`);
    break;
  case 'tap': await tap(rest[0]); break;
  case 'dtap': await tap(rest[0], 'doubleClick'); break;
  case 'swipe': shell(rest[0] === 'up' ? 'uitest uiInput swipe 660 2200 660 900 3000' : 'uitest uiInput swipe 660 900 660 2200 3000'); await sleep(800); break;
  case 'back': shell('uitest uiInput keyEvent Back'); await sleep(800); break;
  case 'input': await input(rest[0], rest[1]); break;
  case 'login':
    await input('用户名', rest[0]);
    await input('密码', fixturePassword(), { secret: true });
    // 密码框弹出的安全键盘会盖住登录按钮，点别处收不起来，按一次返回键收起
    if (layout().some((n) => n.text.includes('安全键盘'))) { shell('uitest uiInput keyEvent Back'); await sleep(800); }
    await tap('登录');
    await sleep(1500);
    console.log('  已提交登录');
    break;
  case 'snap': await snap(rest[0]); break;
  default:
    console.error('用法见文件开头');
    process.exit(2);
}
