#!/usr/bin/env node
// 演示视频彩排：按真实接口走一遍第 2–5 章的流程（随手拍、刷单、高信誉、复核、衰减前、路线），
// 把每一步的可信度、AI 识别结果、路线和出入口推荐打印出来，口播稿里的数字以这里的实测为准。
//
// 只对测试库那套后端（预览配置 backend-video：测试库 + 真实 AI + 演示时钟，端口 18090）运行。
// 前提：测试库已用 seed_demo.mjs 造过历史数据、执行过 video-reputation.sql。会写入数据，跑完要重建测试库再正式录。
//
// 用法（仓库根目录）：node docs/report/video/capture/rehearse.mjs [--routes-only] [--alt]
//   --alt：事发点换到离现有事件都远的另一段人行道，不重建测试库也能再核一遍可信度数字（路线结果不看）

import { readFileSync } from 'node:fs';
import { client, fixturePassword, newKey, sleep } from '../../tools/common.mjs';

const BASE = 'http://localhost:18090';
const api = client(BASE);
const PASSWORD = fixturePassword();
const ROUTES_ONLY = process.argv.includes('--routes-only');
const ALT = process.argv.includes('--alt');
const PHOTO = (id) => readFileSync(`build/datasets/wotr/WOTR/JPEGImages/${id}.jpg`);

const brief = (r) => `${r.status} ${r.code ?? ''}${r.message && r.code !== '00000' ? `（${r.message}）` : ''}`.trim();
const must = (r, what) => { if (r.status !== 200) throw new Error(`${what}失败：${brief(r)}`); return r.data; };

const tk = {};
for (const u of ['operator', 'reviewer', 'public1', 'public2', 'volunteer1', 'volunteer2', 'assisted1']) {
  tk[u] = must(await api('POST', '/auth/login', { json: { username: u, password: PASSWORD } }), `登录 ${u}`).token;
}

const zones = must(await api('GET', '/routes/zones', { token: tk.public1, query: { crs: 'GCJ02' } }), '查片区');
const zone = zones.find((z) => z.code === 'HUAZHUANG');
const bbox = [zone.west, zone.south, zone.east, zone.north].join(',');
const net = must(await api('GET', '/admin/network', { token: tk.operator, query: { zone: zone.code, crs: 'GCJ02' } }), '查路网');
const edges = net.edges.filter((e) => e.zone === zone.code && e.path.length >= 2);
const events = must(await api('GET', '/admin/events', { token: tk.operator, query: { bbox, crs: 'GCJ02' } }), '查事件');
console.log(`片区 ${zone.code}：边 ${edges.length} 条（盲道 ${edges.filter((e) => e.tactile).length}），活事件 ${events.length} 个`);
for (const e of events) console.log(`  事件 #${e.id} ${e.typeCode} ${e.status} ${e.credibility?.toFixed?.(3)} @${e.lng.toFixed(6)},${e.lat.toFixed(6)}`);

const M = 111320;
const dist = (a, b) => Math.hypot((a.lng - b.lng) * M * Math.cos((a.lat * Math.PI) / 180), (a.lat - b.lat) * M);
const mid = (e) => { const p = e.path[Math.floor((e.path.length - 1) / 2)]; const q = e.path[Math.floor((e.path.length - 1) / 2) + 1] ?? p; return { lng: (p[0] + q[0]) / 2, lat: (p[1] + q[1]) / 2 }; };

const stations = must(await api('GET', '/routes/stations', { token: tk.public1, query: { crs: 'GCJ02' } }), '查车站');
console.log('车站：', JSON.stringify(stations));

async function plan(user, from, profile) {
  const r = await api('POST', '/routes/plan', { token: tk[user], json: { from, stationName: '花庄站', profile, crs: 'GCJ02' } });
  if (r.status !== 200) return `${profile}：${brief(r)}`;
  const p = r.data;
  const s = p.station;
  return `${profile}：画像 ${p.route ? Math.round(p.route.lengthM) + ' 米' : '走不通（' + p.unreachableReason + '）'}，最短 ${p.shortest ? Math.round(p.shortest.lengthM) : '-'} 米，` +
    `避开 [${p.avoidedEvents.map((e) => `#${e.eventId}${e.typeCode}`).join(' ')}]，沿途 [${(p.route?.events ?? []).map((e) => `#${e.eventId}${e.typeCode}${e.status}`).join(' ')}]；` +
    `出入口 ${s?.chosenCode ?? '-'}：${s?.reason ?? ''} | ${(s?.entrances ?? []).map((x) => `${x.code}${x.reachable ? '' : '×'}${x.notes?.length ? '(' + x.notes.join('；') + ')' : ''}`).join(' ')}`;
}

// 候选起点：片区里离车站 300–600 米的人行道
const hall = stations[0] ? { lng: stations[0].lng, lat: stations[0].lat } : { lng: zone.west, lat: zone.south };
const walk = edges.filter((e) => ['SIDEWALK', 'FOOTWAY'].includes(e.type));
const starts = ROUTES_ONLY ? walk.map((e) => ({ e, p: mid(e), d: dist(mid(e), hall) })).filter((x) => x.d > 300 && x.d < 650)
  .sort((a, b) => a.d - b.d).filter((_, i) => i % 9 === 0).slice(0, 6) : [];
for (const s of starts) {
  console.log(`\n起点 边#${s.e.id} 离车站 ${Math.round(s.d)} 米 @${s.p.lng.toFixed(6)},${s.p.lat.toFixed(6)}`);
  for (const prof of ['WC_M', 'VI', 'STR']) console.log('  ' + await plan('public1', s.p, prof));
}
if (ROUTES_ONLY) process.exit(0);

// ---------- 融合流程 ----------
// 事发点：A 口外连接人行道的那段（边 -2000002）。这一段被占压后，视障路线会改从 B 口进站（地图上能看出绕行）。
const ON_EDGE = -2000002;
const onEdge = edges.find((e) => e.id === ON_EDGE);
if (!onEdge) throw new Error(`路网里没有边 ${ON_EDGE}`);
const P0 = { lng: (onEdge.path[0][0] + onEdge.path.at(-1)[0]) / 2, lat: (onEdge.path[0][1] + onEdge.path.at(-1)[1]) / 2 };
const P = ALT ? walk.map(mid).filter((p) => Math.min(...events.map((e) => dist(p, e))) > 150 && dist(p, P0) > 150)
  .sort((a, b) => dist(a, hall) - dist(b, hall))[0] : P0;
if (!P) throw new Error('找不到离现有事件都远的人行道');
console.log(`\n事发点：边 ${ON_EDGE}（${onEdge.type} ${onEdge.lengthM} 米）中点 @${P.lng.toFixed(6)},${P.lat.toFixed(6)}，离车站 ${Math.round(dist(P, hall))} 米；最近事件 ${Math.round(Math.min(...events.map((e) => dist(P, e))))} 米`);

async function report(user, photoId, at = P) {
  const form = new FormData();
  form.append('photo', new Blob([PHOTO(photoId)], { type: 'image/jpeg' }), `${photoId}.jpg`);
  const t0 = Date.now();
  const d = must(await api('POST', '/reports/drafts', {
    token: tk[user], form, headers: { 'Idempotency-Key': newKey() },
    query: { lng: at.lng, lat: at.lat, crs: 'GCJ02', accuracy: 6 },
  }), `${user} 上传`);
  let r;
  for (let i = 0; i < 120; i++) {
    r = must(await api('GET', `/reports/${d.id}`, { token: tk[user], query: { crs: 'GCJ02' } }), '查上报');
    if (r.status !== 'AI_PENDING') break;
    await sleep(500);
  }
  const ai = r.ai ?? r.aiResult ?? r;
  console.log(`  ${user} 照片 ${photoId}：识别用时 ${((Date.now() - t0) / 1000).toFixed(1)} 秒，状态 ${r.status}`);
  console.log(`    AI：${JSON.stringify(ai).slice(0, 600)}`);
  const typeCode = r.ai?.typeCode ?? r.aiTypeCode ?? 'A01';
  const severity = r.ai?.severity ?? r.aiSeverity ?? 3;
  const s = must(await api('POST', `/reports/${d.id}/submit`, { token: tk[user], json: { typeCode, severity } }), `${user} 提交`);
  console.log(`    提交 ${typeCode}/${severity} → ${s.reportStatus}，事件 #${s.fusion?.eventId} ${s.fusion?.eventStatus} 可信度 ${s.fusion?.credibility?.toFixed(3)}，复核原因 ${JSON.stringify(s.reviewReasons)}`);
  return { reportId: d.id, ...s };
}

console.log('\n① 新用户 public1（信誉 0.6）');
const r1 = await report('public1', '20009860');
const ev = r1.fusion?.eventId;
console.log('\n② 低信誉 volunteer2（0.2）连报三次，同一张照片');
for (let i = 0; i < 3; i++) await report('volunteer2', '20009860');
console.log('\n③A 高信誉 public2（0.9）');
await report('public2', '30009522');

const tl = must(await api('GET', `/admin/events/${ev}/timeline`, { token: tk.operator, query: { crs: 'GCJ02' } }), '查时间线');
console.log(`\n事件 #${ev} 时间线：${JSON.stringify(tl).slice(0, 1500)}`);
const q = must(await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 1, size: 100 } }), '查复核队列');
console.log(`复核队列 ${q.total ?? q.records.length} 条：${q.records.map((t) => `#${t.id}(上报${t.reportId},${t.reasons ?? t.reason ?? ''})`).join(' ')}`);
if (ALT) process.exit(0);

console.log('\n路线（事件生效后）：');
const north = { lng: 116.69659296290209, lat: 39.86003454312092 }, southWest = { lng: 116.69381662912316, lat: 39.854255722375854 };
for (const [name, from] of [['北边起点', north], ['西南起点', southWest]]) for (const prof of ['VI', 'WC_M']) console.log(`  ${name} ` + await plan('public1', from, prof));
