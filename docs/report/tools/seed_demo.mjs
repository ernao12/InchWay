#!/usr/bin/env node
// 报告第 8 章截图用的演示数据：在测试库的花庄站片区，按真实接口走一遍上报、确认、复核、工单、志愿者和求助。
//
// 只对测试库后端运行（Claude 桌面版预览配置 backend-testdb：测试库、模拟 AI、演示时钟，端口 18090），
// 不要对开发库或有真实数据的库运行。脚本先把演示时钟拨到北京时间 12:30，再往后拨约 3 天，造出几天的趋势数据。
// 演示账号的密码从测试夹具 AbstractDbTest 读取，不打印。照片是 common.mjs 画的示意图（色块），不是实拍。
//
// 用法（仓库根目录，Node 18+）：
//   node docs/report/tools/seed_demo.mjs [--base http://localhost:18090]

import { mkdirSync, writeFileSync } from 'node:fs';
import { client, fixturePassword, gcjToWgs, newKey, scenePhoto, sleep } from './common.mjs';

const args = process.argv.slice(2);
const argOf = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const BASE = argOf('--base') || 'http://localhost:18090';
if (!/:18090\b/.test(BASE) && !args.includes('--not-18090-but-test-db')) {
  console.error('只对测试库后端（18090）运行；确认是测试库时加 --not-18090-but-test-db');
  process.exit(2);
}
const api = client(BASE);
const PASSWORD = fixturePassword();

const brief = (r) => `${r.status} ${r.code ?? ''}${r.message && r.code !== '00000' ? `（${r.message}）` : ''}`.trim();
function must(r, what) {
  if (r.status !== 200) throw new Error(`${what}失败：${brief(r)}`);
  return r.data;
}

// ---------- 登录 ----------

const accounts = ['admin', 'operator', 'reviewer', 'handler-city', 'handler-estate',
  'volunteer1', 'volunteer2', 'public1', 'public2', 'assisted1'];
const tk = {};
const me = {};
for (const u of accounts) {
  let r;
  for (let i = 0; i < 15; i++) { // 后端刚启动时演示账号可能还没建好
    r = await api('POST', '/auth/login', { json: { username: u, password: PASSWORD } });
    if (r.status === 200) break;
    await sleep(2000);
  }
  const d = must(r, `登录 ${u} `);
  tk[u] = d.token; me[u] = d.user;
}

// 求助、志愿者上线接单、按轮椅/视障/老年画像规划路线，都要先单独同意（SEC-05，T-007）；
// 演示里扮演公众、受助者和志愿者的账号在这里一并同意。版本号同后端 ConsentService.POLICY_VERSION。
for (const u of ['public1', 'public2', 'assisted1', 'volunteer1', 'volunteer2']) {
  for (const scope of ['HELP', 'PROFILE']) {
    must(await api('PUT', `/me/consents/${scope}`, { token: tk[u], json: { policyVersion: 'v1' } }), `${u} 同意 ${scope} `);
  }
}

const zones = must(await api('GET', '/routes/zones', { token: tk.public1, query: { crs: 'GCJ02' } }), '查片区');
const zone = zones.find((z) => z.code === 'HUAZHUANG');
if (!zone) throw new Error('没有花庄站片区');
const existing = must(await api('GET', '/admin/events', {
  token: tk.operator, query: { bbox: [zone.west, zone.south, zone.east, zone.north].join(','), crs: 'GCJ02' },
}), '查已有事件');
if (existing.length && !args.includes('--again')) {
  console.error(`花庄站片区已经有 ${existing.length} 个事件，像是跑过了；要再造一遍加 --again`);
  process.exit(2);
}

// ---------- 选点：都取路网上的点，地图上落在人行道、电梯上 ----------

const net = must(await api('GET', '/admin/network', { token: tk.operator, query: { zone: zone.code, crs: 'GCJ02' } }), '查路网');
const edges = net.edges.filter((e) => e.zone === zone.code && e.path.length >= 2).sort((a, b) => a.id - b.id);
const mid = (e) => {
  const p = e.path, i = Math.floor((p.length - 1) / 2);
  return p.length % 2 === 0 || p.length === 2
    ? { lng: (p[i][0] + p[i + 1][0]) / 2, lat: (p[i][1] + p[i + 1][1]) / 2 }
    : { lng: p[i][0], lat: p[i][1] };
};
const byType = (t) => edges.filter((e) => e.type === t);
const walk = [...byType('SIDEWALK'), ...byType('FOOTWAY')];
const tactile = walk.filter((e) => e.tactile);
const pick = (list, i) => list[Math.min(i, list.length - 1)];
const lift = byType('ELEVATOR')[0];
const S = {
  bikes: mid(pick(tactile.length ? tactile : walk, 0)), // 反复被占的盲道
  lift: mid(lift),
  kerb: { lng: pick(byType('SIDEWALK'), 1).path[0][0], lat: pick(byType('SIDEWALK'), 1).path[0][1] },
  car: mid(pick(walk, Math.floor(walk.length / 3))),
  works: mid(pick(walk, Math.floor((walk.length * 2) / 3))),
  bikes2: mid(pick(walk, walk.length - 2)),
  car2: mid(pick(walk, Math.floor(walk.length / 2))),
};
const M_PER_DEG_LAT = 111320;
const nudge = (pt, northM, eastM = 0) => ({
  lng: pt.lng + eastM / (M_PER_DEG_LAT * Math.cos((pt.lat * Math.PI) / 180)),
  lat: pt.lat + northM / M_PER_DEG_LAT,
});

// ---------- 动作 ----------

const clock = async () => must(await api('GET', '/admin/demo-clock', { token: tk.operator }), '查演示时钟');
async function advance(hours) {
  must(await api('POST', '/admin/demo-clock', { token: tk.operator, json: { advanceSeconds: Math.round(hours * 3600) } }), '拨演示时钟');
  await sleep(5000); // 等融合调度（测试配置 2 秒一轮）把到期的衰减、结束处理掉
}

async function report(user, pt, typeCode, severity, extra = {}) {
  const form = new FormData();
  form.append('photo', new Blob([scenePhoto(typeCode)], { type: 'image/png' }), 'photo.png');
  const d = must(await api('POST', '/reports/drafts', {
    token: tk[user], form, headers: { 'Idempotency-Key': newKey() },
    query: { lng: pt.lng, lat: pt.lat, crs: 'GCJ02', accuracy: 6 },
  }), `${user} 上传照片`);
  for (let i = 0; i < 50; i++) {
    const r = must(await api('GET', `/reports/${d.id}`, { token: tk[user], query: { crs: 'GCJ02' } }), '查上报');
    if (r.status !== 'AI_PENDING') break;
    await sleep(300);
  }
  const s = must(await api('POST', `/reports/${d.id}/submit`, { token: tk[user], json: { typeCode, severity, ...extra } }), `${user} 提交 ${typeCode}`);
  return { reportId: d.id, eventId: s.fusion?.eventId, status: s.reportStatus };
}

async function taskOf(reportId) {
  for (let page = 1; page <= 10; page++) {
    const q = must(await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page, size: 100 } }), '查复核队列');
    const t = q.records.find((x) => x.reportId === reportId);
    if (t) return t;
    if (q.records.length < 100) return null;
  }
  return null;
}

async function review(reportId, decision = 'APPROVE', body = {}) {
  const t = await taskOf(reportId);
  if (!t) return null;
  return must(await api('POST', `/admin/review-tasks/${t.id}/decision`, { token: tk.reviewer, json: { decision, ...body } }), '复核');
}

async function orderOf(eventId) {
  for (let i = 0; i < 20; i++) {
    for (let page = 1; page <= 10; page++) {
      const q = must(await api('GET', '/admin/work-orders', { token: tk.operator, query: { page, size: 100 } }), '查工单');
      const o = q.records.find((x) => x.eventId === eventId);
      if (o) return o;
      if (q.records.length < 100) break;
    }
    await sleep(300);
  }
  throw new Error(`事件 ${eventId} 没有工单`);
}

async function dispatch(order, handler, comment) {
  if (order.status !== 'TO_DISPATCH') return order;
  return must(await api('POST', `/admin/work-orders/${order.id}/dispatch`, {
    token: tk.operator, json: { orgId: me[handler].orgId, comment },
  }), '派单');
}

async function handle(order, handler, { finish = true, comment = '已清理' } = {}) {
  must(await api('POST', `/admin/work-orders/${order.id}/accept`, { token: tk[handler] }), '接单');
  must(await api('POST', `/admin/work-orders/${order.id}/start`, { token: tk[handler] }), '开始处置');
  if (!finish) return;
  const form = new FormData();
  form.append('photo', new Blob([scenePhoto('FIXED')], { type: 'image/png' }), 'fixed.png');
  must(await api('POST', `/admin/work-orders/${order.id}/rectification`, { token: tk[handler], form, query: { comment } }), '提交整改');
}

const verify = async (order, passed = true, comment = '现场照片确认已整改') =>
  must(await api('POST', `/admin/work-orders/${order.id}/verify`, { token: tk.operator, json: { passed, comment } }), '验收');

async function stillThere(user, eventId, pt, yes = true) {
  const r = await api('POST', `/events/${eventId}/feedback`, { token: tk[user], json: { stillThere: yes, ...nudge(pt, 15), crs: 'GCJ02' } });
  if (r.status !== 200 && r.code !== 'A0506') throw new Error(`反馈失败：${brief(r)}`);
}

async function plan(user, from, to, profile) {
  return api('POST', '/routes/plan', { token: tk[user], json: { from, to, profile, crs: 'GCJ02' } });
}

async function step(text) {
  console.log(`[演示时间 ${(await clock()).now}] ${text}`);
}

/** 审核员把队列里剩下的任务都按原类型通过（前几天的任务，截图时不该还挂在队列里）。 */
async function clearQueue() {
  for (let round = 0; round < 5; round++) {
    const q = must(await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 1, size: 100 } }), '查复核队列');
    if (!q.records.length) return;
    for (const t of q.records) {
      const r = await api('POST', `/admin/review-tasks/${t.id}/decision`, { token: tk.reviewer, json: { decision: 'APPROVE' } });
      if (r.status !== 200) console.log(`  任务 ${t.id}：${brief(r)}`);
    }
  }
}

// 第 1 天从北京时间 12:30 开始，截图里的时间都落在白天
{
  const now = Date.parse((await clock()).now);
  const bj = new Date(now + 8 * 3600000);
  let target = Date.UTC(bj.getUTCFullYear(), bj.getUTCMonth(), bj.getUTCDate(), 12, 30) - 8 * 3600000;
  if (target <= now) target += 86400000;
  must(await api('POST', '/admin/demo-clock', { token: tk.operator, json: { advanceSeconds: Math.round((target - now) / 1000) } }), '对齐演示时钟');
}

// ---------- 第 1 天 ----------

await step('第 1 天：盲道被单车占压，两人上报，复核后生效、建单、整改办结');
const a1 = await report('public1', S.bikes, 'A01', 3);
await advance(0.2);
await report('public2', nudge(S.bikes, 2), 'A01', 3);
await review(a1.reportId);
let o = await orderOf(a1.eventId);
o = await dispatch(o, 'handler-city', '车站出口盲道，请清理共享单车');
await advance(1.5);
await handle(o, 'handler-city', { comment: '已联系单车企业清走 4 辆车' });
await advance(0.5);
await verify(o);

await step('第 1 天：站内无障碍电梯停用，志愿者上报，复核通过后派给物业');
await advance(2);
const d1 = await report('volunteer1', S.lift, 'D01', 4);
await review(d1.reportId);
const od = await dispatch(await orderOf(d1.eventId), 'handler-estate', '站内无障碍电梯停用，请尽快恢复');
await advance(1);
await stillThere('volunteer2', d1.eventId, S.lift, true);
await clearQueue();

// ---------- 第 2 天 ----------

await advance(20);
await step('第 2 天：同一处盲道又被占；人行道违停；电梯检修完成');
const a2 = await report('public1', S.bikes, 'A01', 3);
await advance(0.3);
await report('assisted1', nudge(S.bikes, -2), 'A01', 3);
await review(a2.reportId);
const o2 = await dispatch(await orderOf(a2.eventId), 'handler-city', '同一位置第二次出现');
await handle(o2, 'handler-city', { comment: '已清理，并在出口加装隔离桩的申请已提交' });
await advance(1);
await verify(o2);

const c1 = await report('assisted1', S.car, 'C01', 3);
await review(c1.reportId);
await advance(2);
await handle(od, 'handler-estate', { comment: '电梯已检修完毕恢复运行' });
await advance(3);
await verify(od);
await clearQueue();

// ---------- 第 3 天 ----------

await advance(16);
await step('第 3 天：盲道第三次被占（进入反复点位榜）；路口缺坡道；施工围挡');
const a3 = await report('public2', S.bikes, 'A01', 3);
await advance(0.2);
await report('volunteer2', nudge(S.bikes, 1.5, 1), 'A01', 3);
await review(a3.reportId);
const o3 = await dispatch(await orderOf(a3.eventId), 'handler-city', '第三次出现，建议设置固定停车区');
await handle(o3, 'handler-city', { finish: false });

const b1 = await report('public2', S.kerb, 'B01', 4);
await review(b1.reportId);
await dispatch(await orderOf(b1.eventId), 'handler-city', '路口缺缘石坡道，轮椅无法通过');

const endDay = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai' })
  .format(new Date(Date.parse((await clock()).now) + 5 * 86400000));
const w1 = await report('volunteer1', S.works, 'C02', 4, { expectedEndDate: endDay });
await review(w1.reportId);
await clearQueue();

// ---------- 第 4 天（截图时的“现在”，北京时间下午） ----------

await advance(25);
await step('第 4 天：盲道第四次被占；新上报待复核；有人申请志愿者；受助者发起求助');
const a4 = await report('public1', S.bikes, 'A01', 3);
await advance(0.25);
await report('volunteer2', nudge(S.bikes, -1.5), 'A01', 3);
await advance(0.25);
await stillThere('volunteer1', a4.eventId, S.bikes, true);
await stillThere('public2', b1.eventId, S.kerb, true);
await report('public1', nudge(S.works, 3), 'C02', 4, { expectedEndDate: endDay });
await advance(0.3);
await report('public1', S.bikes2, 'A01', 2);
await advance(0.2);
await report('assisted1', S.car2, 'C01', 4);

// 别人规划路线时绕开了上报的障碍，“我的上报”里记为帮了几个人
const bikeEdge = (tactile.length ? tactile : walk)[0];
const [from, to] = [bikeEdge.path[0], bikeEdge.path.at(-1)].map(([lng, lat]) => ({ lng, lat }));
for (const [user, profile] of [['public2', 'VI'], ['assisted1', 'VI'], ['volunteer1', 'WC_M'], ['handler-city', 'STR']]) {
  const r = await plan(user, nudge(from, -40, -40), nudge(to, 40, 40), profile);
  const avoided = r.data?.avoidedEvents?.length ?? '?';
  console.log(`  路线 ${profile}（${user}）：${r.status === 200 ? `${Math.round(r.data.route?.lengthM ?? 0)} 米，绕开 ${avoided}` : brief(r)}`);
}

const app = await api('POST', '/volunteers/me/application', {
  token: tk.public2, json: { skills: ['GUIDE_CROSSING', 'FIND_ENTRANCE'], intro: '住在车站附近，下班后有空，可以帮忙引导过街、找无障碍出入口。' },
});
if (app.status !== 200 && app.code !== 'A0506') console.log(`  志愿者申请：${brief(app)}`);

for (const u of ['assisted1', 'volunteer1', 'volunteer2']) {
  const cur = await api('GET', '/help-requests/current', { token: tk[u], query: { crs: 'GCJ02' } });
  const h = cur.data;
  if (cur.status === 200 && h?.id) {
    if (h.status === 'ARRIVED') await api('POST', `/help-requests/${h.id}/finish`, { token: tk[u] });
    else await api('POST', `/help-requests/${h.id}/cancel`, { token: tk[u] });
  }
}
must(await api('POST', '/volunteers/me/online', { token: tk.volunteer1, json: { ...nudge(S.lift, 60, 40), crs: 'GCJ02' } }), '志愿者上线');
const help = must(await api('POST', '/help-requests', {
  token: tk.assisted1, headers: { 'Idempotency-Key': newKey() },
  json: { ...nudge(S.lift, -30), crs: 'GCJ02', needType: 'FIND_ENTRANCE', note: '想找能坐轮椅进站的出入口' },
}), '发起求助');
await api('POST', '/volunteers/me/offline', { token: tk.volunteer1 }); // 截图时由页面重新上线

// ---------- 汇总 ----------

const now = await clock();
const events = must(await api('GET', '/admin/events', {
  token: tk.operator, query: { bbox: [zone.west, zone.south, zone.east, zone.north].join(','), crs: 'GCJ02' },
}), '查事件');
const count = (xs, f) => xs.reduce((m, x) => ({ ...m, [f(x)]: (m[f(x)] || 0) + 1 }), {});
const queue = must(await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 1, size: 100 } }), '查复核队列');
const orders = must(await api('GET', '/admin/work-orders', { token: tk.operator, query: { page: 1, size: 100 } }), '查工单');
console.log(`完成。演示时钟 ${now.now}（偏移 ${Math.round(now.offsetSeconds / 3600)} 小时）`);
console.log(`  花庄站片区事件（视野内）：${JSON.stringify(count(events, (e) => e.status))}`);
console.log(`  待复核任务：${queue.total ?? queue.records.length}；工单：${JSON.stringify(count(orders.records, (x) => x.status))}`);
console.log(`  求助 ${help.help?.id ?? '?'}，推送 ${help.notified ?? 0} 人`);

// 截图脚本要用的点位（车站片区的公开位置，GCJ-02 和浏览器定位用的 WGS-84），写到不入库的 build/ 下
const points = Object.fromEntries(Object.entries(S).map(([k, p]) => [k, { gcj: p, wgs: gcjToWgs(p) }]));
points.volunteer = { gcj: nudge(S.lift, 60, 40), wgs: gcjToWgs(nudge(S.lift, 60, 40)) };
points.helper = { gcj: nudge(S.lift, -30), wgs: gcjToWgs(nudge(S.lift, -30)) };
mkdirSync('build/report-demo', { recursive: true });
writeFileSync('build/report-demo/state.json', JSON.stringify({
  base: BASE, demoNow: now.now, zone: zone.code, points,
  events: { bikes: a4.eventId, lift: d1.eventId, kerb: b1.eventId, works: w1.eventId },
  orders: { bikesClosed: o.id, bikesProcessing: o3.id }, helpId: help.help?.id,
}, null, 1));
console.log('  点位已写入 build/report-demo/state.json');
