#!/usr/bin/env node
// 接口系统测试（黑盒）：对运行中的后端逐条请求，核对 HTTP 状态码、业务码和关键字段。
// 用例编号与《软件测试说明》（docs/09-软件测试说明.md）一致。
//
// 用法（Node 18 以上，不需要安装依赖）：
//   INCHWAY_TEST_PASSWORD=<演示账号密码> node deploy/api-system-test.mjs [--base http://localhost:18080] [--json 结果.json]
//
// 前提：后端用测试库和演示账号启动（Claude 桌面版预览配置 backend-testdb，或 SPRING_PROFILES 等价配置），
// AI 为模拟模式，演示时钟开启。脚本会写入上报、事件、复核、工单、求助等测试数据，
// 只能对测试库或全新部署运行，不要对有真实数据的库运行。脚本不打印密码和令牌。

import { crc32, deflateSync } from 'node:zlib';
import { writeFileSync } from 'node:fs';
import { randomUUID } from 'node:crypto';

const args = process.argv.slice(2);
const argOf = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const BASE = (argOf('--base') || process.env.INCHWAY_BASE_URL || 'http://localhost:18080').replace(/\/$/, '');
const JSON_OUT = argOf('--json');
const PASSWORD = process.env.INCHWAY_TEST_PASSWORD;
if (!PASSWORD) {
  console.error('缺少环境变量 INCHWAY_TEST_PASSWORD（演示账号的密码）');
  process.exit(2);
}

// ---------- 基础工具 ----------

const results = [];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function api(method, path, { token, json, form, headers = {}, query } = {}) {
  const url = new URL(BASE + '/api/v1' + path);
  if (query) for (const [k, v] of Object.entries(query)) if (v !== undefined && v !== null) url.searchParams.set(k, String(v));
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  let body;
  if (json !== undefined) { h['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
  if (form) body = form;
  const res = await fetch(url, { method, headers: h, body });
  const text = await res.text();
  let parsed = null;
  try { parsed = JSON.parse(text); } catch { /* 不是 JSON */ }
  return {
    status: res.status, code: parsed?.code, message: parsed?.message, data: parsed?.data,
    traceId: parsed?.traceId, traceHeader: res.headers.get('x-trace-id'), text,
  };
}

const brief = (r) => `${r.status} ${r.code ?? ''}${r.message && r.code !== '00000' ? `（${r.message}）` : ''}`.trim();
const is = (r, status, code) => r.status === status && (code === undefined || r.code === code);

async function check(id, name, expect, fn) {
  try {
    const out = await fn();
    results.push({ id, name, expect, actual: out.actual, pass: !!out.pass, note: out.note || '' });
  } catch (e) {
    results.push({ id, name, expect, actual: `脚本异常：${e.message}`, pass: false, note: '' });
  }
}

// 合法的 PNG；给了 totalBytes 时用一个私有辅助块把文件补到正好这么大
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td) >>> 0);
  return Buffer.concat([len, td, crc]);
}
function png(totalBytes) {
  const w = 64, hgt = 64;
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(hgt, 4); ihdr[8] = 8; ihdr[9] = 2;
  const raw = Buffer.alloc((w * 3 + 1) * hgt);
  for (let y = 0; y < hgt; y++) for (let x = 0; x < w; x++) {
    const o = y * (w * 3 + 1) + 1 + x * 3; raw[o] = (x * 4) & 255; raw[o + 1] = (y * 4) & 255; raw[o + 2] = Math.floor(Math.random() * 256);
  }
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const parts = [sig, chunk('IHDR', ihdr), chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))];
  if (!totalBytes) return Buffer.concat(parts);
  const base = parts.reduce((n, b) => n + b.length, 0);
  const pad = totalBytes - base - 12;
  if (pad < 0) throw new Error('目标太小');
  return Buffer.concat([parts[0], parts[1], chunk('teSt', Buffer.alloc(pad, 0x20)), parts[2], parts[3]]);
}

function draftForm(bytes, type = 'image/png', name = 'photo.png') {
  const form = new FormData();
  form.append('photo', new Blob([bytes], { type }), name);
  return form;
}

async function createDraft(token, pt, { bytes = png(), key = randomUUID(), withKey = true } = {}) {
  return api('POST', '/reports/drafts', {
    token, form: draftForm(bytes), headers: withKey ? { 'Idempotency-Key': key } : {},
    query: { lng: pt.lng, lat: pt.lat, crs: 'GCJ02', accuracy: 5 },
  });
}

async function waitAi(token, id) {
  for (let i = 0; i < 50; i++) {
    const r = await api('GET', `/reports/${id}`, { token, query: { crs: 'GCJ02' } });
    if (r.status !== 200) return r;
    if (r.data.status !== 'AI_PENDING') return r;
    await sleep(300);
  }
  throw new Error(`上报 ${id} 15 秒内没有识别完`);
}

const M_PER_DEG_LAT = 111320;
const offset = (pt, northM, eastM = 0) => ({
  lng: pt.lng + eastM / (M_PER_DEG_LAT * Math.cos((pt.lat * Math.PI) / 180)),
  lat: pt.lat + northM / M_PER_DEG_LAT,
});
const rnd = (lo, hi) => lo + Math.random() * (hi - lo);

// ---------- 准备 ----------

const accounts = ['admin', 'operator', 'reviewer', 'handler-city', 'handler-estate',
  'volunteer1', 'volunteer2', 'public1', 'public2', 'assisted1'];
const tk = {};
const me = {};
for (const u of accounts) {
  const r = await api('POST', '/auth/login', { json: { username: u, password: PASSWORD } });
  if (r.status !== 200) { console.error(`演示账号 ${u} 登录失败：${brief(r)}`); process.exit(2); }
  tk[u] = r.data.token; me[u] = r.data.user;
}

// 单独同意（SEC-05）：为涉及求助与画像路线的测试账号授予 HELP 和 PROFILE
for (const u of ['public1', 'assisted1', 'volunteer1', 'volunteer2']) {
  for (const scope of ['HELP', 'PROFILE']) {
    const r = await api('PUT', `/me/consents/${scope}`, { token: tk[u], json: { policyVersion: 'v1' } });
    if (r.status !== 200) { console.error(`演示账号 ${u} 授予 ${scope} 同意失败：${brief(r)}`); process.exit(2); }
  }
}

const zones = (await api('GET', '/routes/zones', { token: tk.public1, query: { crs: 'GCJ02' } })).data;
const campus = zones.find((z) => z.name.includes('校园')) || zones[0];
const huazhuang = zones.find((z) => z !== campus);
const randomPoint = () => ({
  lng: rnd(campus.west + (campus.east - campus.west) * 0.15, campus.east - (campus.east - campus.west) * 0.15),
  lat: rnd(campus.south + (campus.north - campus.south) * 0.15, campus.north - (campus.north - campus.south) * 0.15),
});
const clockView = (await api('GET', '/admin/demo-clock', { token: tk.operator })).data;
const serverNow = new Date(clockView?.now || Date.now());
const ymd = (d) => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai' }).format(d);
const dayOffset = (n) => ymd(new Date(serverNow.getTime() + n * 86400000));

// 清理上一次运行可能留下的进行中求助（受助者一次只能有一个）
for (const u of ['assisted1', 'volunteer1', 'volunteer2']) {
  const cur = await api('GET', '/help-requests/current', { token: tk[u], query: { crs: 'GCJ02' } });
  const h = cur.data;
  if (cur.status === 200 && h && h.id) {
    if (h.status === 'ARRIVED') await api('POST', `/help-requests/${h.id}/finish`, { token: tk[u] });
    else await api('POST', `/help-requests/${h.id}/cancel`, { token: tk[u] });
  }
}

// ---------- M01 账号、权限与系统配置 ----------

await check('TC-M01-04', '分类字典免登录；受保护接口不带令牌被拒', 'GET /obstacle-types 200 且 20 个类型；GET /auth/me 401 A0301', async () => {
  const a = await api('GET', '/obstacle-types');
  const b = await api('GET', '/auth/me');
  return { pass: is(a, 200, '00000') && a.data.length === 20 && is(b, 401, 'A0301'), actual: `${brief(a)}，${a.data?.length} 个类型；${brief(b)}` };
});

await check('TC-M01-01', '演示账号登录并查当前用户', '200，返回令牌；/auth/me 返回 public1', async () => {
  const r = await api('GET', '/auth/me', { token: tk.public1 });
  return { pass: is(r, 200, '00000') && r.data.username === 'public1' && r.data.role === 'PUBLIC', actual: `${brief(r)}，${r.data?.username}/${r.data?.role}` };
});

await check('TC-M01-02', '密码错误与用户不存在的提示相同', '都是 401 A0210，提示文字相同', async () => {
  const a = await api('POST', '/auth/login', { json: { username: 'public1', password: PASSWORD + 'x' } });
  const b = await api('POST', '/auth/login', { json: { username: 'no-such-user-' + Date.now(), password: PASSWORD } });
  return { pass: is(a, 401, 'A0210') && is(b, 401, 'A0210') && a.message === b.message, actual: `${brief(a)}；${brief(b)}` };
});

await check('TC-M01-03', '登录用户名长度边界', '32 个字符：401 A0210（格式合法、账号不存在）；33 个字符：400 A0400', async () => {
  const a = await api('POST', '/auth/login', { json: { username: 'u'.repeat(32), password: PASSWORD } });
  const b = await api('POST', '/auth/login', { json: { username: 'u'.repeat(33), password: PASSWORD } });
  return { pass: is(a, 401, 'A0210') && is(b, 400, 'A0400'), actual: `${brief(a)}；${brief(b)}` };
});

await check('TC-M01-05', '公众、受助者调用管理端接口被拒', '403 A0312', async () => {
  const a = await api('GET', '/admin/users', { token: tk.public1 });
  const b = await api('GET', '/admin/users', { token: tk.assisted1 });
  return { pass: is(a, 403, 'A0312') && is(b, 403, 'A0312'), actual: `${brief(a)}；${brief(b)}` };
});

await check('TC-M01-08', '用户管理权限：运营能看不能改、审核员不能看、超管不能改自己', '运营查 200、改 403；审核员查 403；超管改自己 409', async () => {
  const a = await api('GET', '/admin/users', { token: tk.operator, query: { page: 1, size: 20 } });
  const b = await api('PUT', `/admin/users/${me.public2.id}/role`, { token: tk.operator, json: { role: 'PUBLIC' } });
  const c = await api('GET', '/admin/users', { token: tk.reviewer });
  const d = await api('PUT', `/admin/users/${me.admin.id}/role`, { token: tk.admin, json: { role: 'OPERATOR' } });
  return { pass: is(a, 200) && is(b, 403, 'A0312') && is(c, 403, 'A0312') && is(d, 409), actual: `${brief(a)}；${brief(b)}；${brief(c)}；${brief(d)}` };
});

await check('TC-M01-11', '演示时钟：只有运营和超管能调，倍速和跳转的取值边界', '审核员 403；倍速 0、86401 和跳转 2592001 秒都是 400 A0400', async () => {
  const a = await api('POST', '/admin/demo-clock', { token: tk.reviewer, json: { speed: 2 } });
  const b = await api('POST', '/admin/demo-clock', { token: tk.operator, json: { speed: 0 } });
  const c = await api('POST', '/admin/demo-clock', { token: tk.operator, json: { speed: 86401 } });
  const d = await api('POST', '/admin/demo-clock', { token: tk.operator, json: { advanceSeconds: 2592001 } });
  return { pass: is(a, 403, 'A0312') && is(b, 400, 'A0400') && is(c, 400, 'A0400') && is(d, 400, 'A0400'), actual: [a, b, c, d].map(brief).join('；') };
});

await check('TC-M01-14', '不存在的路径：404，带追踪号，不暴露内部信息', '404 A0404；响应体和响应头都有 traceId；不含异常堆栈', async () => {
  const r = await api('GET', '/no-such-path', { token: tk.public1 });
  const leak = /Exception|\tat |org\.springframework|com\.inchway/.test(r.text);
  return { pass: is(r, 404, 'A0404') && !!r.traceId && r.traceHeader === r.traceId && !leak, actual: `${brief(r)}，traceId ${r.traceId ? '有' : '无'}，响应头${r.traceHeader === r.traceId ? '一致' : '不一致'}，${leak ? '有' : '无'}内部信息` };
});

await check('TC-M01-15', '参数错误的提示不暴露内部实现', '400 A0400；提示里没有 Java 类名、包名和框架原文（JSON parse error、Failed to convert 等）', async () => {
  const a = await api('POST', '/routes/plan', { token: tk.public1, json: { from: { lng: 120, lat: 30 }, profile: 'FLY' } });
  const b = await api('GET', '/events/abc', { token: tk.public1 });
  const c = await api('POST', '/help-requests', { token: tk.assisted1, json: { needType: 'OTHER' } });
  const leaks = [a, b, c].filter((r) => /com.inchway|java.|JSON parse error|Failed to convert|Required request header|for method parameter/.test(r.message || ''));
  return { pass: [a, b, c].every((r) => is(r, 400, 'A0400')) && leaks.length === 0, actual: [a, b, c].map(brief).join('；') };
});

// ---------- M02 随手拍上报 ----------

const P = randomPoint();

await check('TC-M02-04', '幂等：不带 Idempotency-Key 被拒；同一个 Key 重试返回同一条草稿', '不带 Key 400 A0400；两次相同 Key 返回同一个 id', async () => {
  const a = await createDraft(tk.public1, P, { withKey: false });
  const key = randomUUID();
  const b = await createDraft(tk.public1, P, { key });
  const c = await createDraft(tk.public1, P, { key });
  globalThis.draftMain = b.data?.id;
  return { pass: is(a, 400, 'A0400') && is(b, 200) && is(c, 200) && b.data.id === c.data.id, actual: `${brief(a)}；${brief(b)} id=${b.data?.id}；${brief(c)} id=${c.data?.id}` };
});

await check('TC-M02-02', '不是图片的文件被拒（不信客户端声明的类型）', '400 A0400', async () => {
  const r = await api('POST', '/reports/drafts', {
    token: tk.public1, form: draftForm(Buffer.from('这不是图片'.repeat(50)), 'image/png', 'fake.png'),
    headers: { 'Idempotency-Key': randomUUID() }, query: { lng: P.lng, lat: P.lat, crs: 'GCJ02' },
  });
  return { pass: is(r, 400, 'A0400'), actual: brief(r) };
});

await check('TC-M02-03', '照片大小边界：正好 10 MB 收、多 1 字节拒', '10485760 字节 200；10485761 字节 400 A0400', async () => {
  const a = await createDraft(tk.public1, randomPoint(), { bytes: png(10 * 1024 * 1024) });
  const b = await createDraft(tk.public1, randomPoint(), { bytes: png(10 * 1024 * 1024 + 1) });
  return { pass: is(a, 200) && is(b, 400, 'A0400'), actual: `${brief(a)}；${brief(b)}` };
});

const aiDone = await waitAi(tk.public1, globalThis.draftMain);

await check('TC-M02-06', '别人看不到、也不能提交我的上报', '另一名公众查看和提交都是 404 A0404', async () => {
  const a = await api('GET', `/reports/${globalThis.draftMain}`, { token: tk.public2 });
  const b = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public2, json: { typeCode: 'A01' } });
  return { pass: is(a, 404, 'A0404') && is(b, 404, 'A0404'), actual: `${brief(a)}；${brief(b)}` };
});

await check('TC-M02-08', '严重度取值边界', '严重度 0、6 都是 400 A0400', async () => {
  const a = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public1, json: { typeCode: 'A01', severity: 0 } });
  const b = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public1, json: { typeCode: 'A01', severity: 6 } });
  return { pass: is(a, 400, 'A0400') && is(b, 400, 'A0400'), actual: `${brief(a)}；${brief(b)}` };
});

await check('TC-M02-12', '位置校正超过 200 米被拒', '校正到 300 米外：400 A0400', async () => {
  const far = offset(P, 300);
  const r = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public1, json: { typeCode: 'A01', severity: 4, lng: far.lng, lat: far.lat, crs: 'GCJ02' } });
  return { pass: is(r, 400, 'A0400'), actual: brief(r) };
});

async function submitWithEnd(endDate) {
  const d = await createDraft(tk.public2, randomPoint());
  await waitAi(tk.public2, d.data.id);
  return api('POST', `/reports/${d.data.id}/submit`, { token: tk.public2, json: { typeCode: 'C02', severity: 2, expectedEndDate: endDate } });
}

await check('TC-M02-09', '预计结束日期边界：今天到 90 天以内（SRS FR-U02）', '今天、第 90 天 200；昨天、第 91 天 400 A0400', async () => {
  const a = await submitWithEnd(dayOffset(0));
  const b = await submitWithEnd(dayOffset(90));
  const c = await submitWithEnd(dayOffset(-1));
  const d = await submitWithEnd(dayOffset(91));
  return { pass: is(a, 200) && is(b, 200) && is(c, 400, 'A0400') && is(d, 400, 'A0400'), actual: `今天 ${brief(a)}；第 90 天 ${brief(b)}；昨天 ${brief(c)}；第 91 天 ${brief(d)}` };
});

let eventId;
await check('TC-M02-05', '提交上报：融合建事件，状态与可信度阈值一致', `识别完成（模拟 AI）；提交 200；事件疑似或生效，与阈值 0.75 一致`, async () => {
  const r = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public1, json: { typeCode: 'A01', severity: 4 } });
  eventId = r.data?.fusion?.eventId;
  const e = await api('GET', `/events/${eventId}`, { token: tk.public1, query: { crs: 'GCJ02' } });
  const p = e.data?.credibility;
  const consistent = (e.data?.status === 'ACTIVE' && p >= 0.75) || (e.data?.status === 'PENDING' && p < 0.75 && p >= 0.4);
  return { pass: aiDone.data?.status === 'AI_DONE' && is(r, 200) && !!eventId && consistent, actual: `识别 ${aiDone.data?.status}；${brief(r)} ${r.data?.reportStatus}；事件 ${eventId} ${e.data?.status} P=${p?.toFixed(3)}` };
});

await check('TC-M02-07', '重复提交被拒（SRS 3.5.2：重复提交返回 409 A0506）', '409 A0506', async () => {
  const r = await api('POST', `/reports/${globalThis.draftMain}/submit`, { token: tk.public1, json: { typeCode: 'A01', severity: 4 } });
  return { pass: is(r, 409, 'A0506'), actual: brief(r) };
});

// ---------- M05 人工复核 ----------

let taskId;
await check('TC-M05-04', '复核队列权限：公众被拒，审核员能看到高严重度上报的任务', '公众 403 A0312；审核员 200，队列里有这条上报（原因含 HIGH_SEVERITY）', async () => {
  const a = await api('GET', '/admin/review-tasks', { token: tk.public1 });
  let found;
  for (let page = 1; page <= 10 && !found; page++) {
    const q = await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page, size: 100 } });
    if (q.status !== 200) return { pass: false, actual: brief(q) };
    found = q.data.records.find((t) => t.reportId === globalThis.draftMain);
    if (q.data.records.length < 100) break;
  }
  taskId = found?.id;
  return { pass: is(a, 403, 'A0312') && !!found && found.reasons.includes('HIGH_SEVERITY'), actual: `${brief(a)}；任务 ${found ? `${found.id}，原因 ${found.reasons.join('、')}` : '没找到'}` };
});

await check('TC-M05-09', '分页参数边界', 'size=100 200；size=101、page=0 400 A0400', async () => {
  const a = await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 1, size: 100 } });
  const b = await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 1, size: 101 } });
  const c = await api('GET', '/admin/review-tasks', { token: tk.reviewer, query: { page: 0, size: 20 } });
  return { pass: is(a, 200) && is(b, 400, 'A0400') && is(c, 400, 'A0400'), actual: [a, b, c].map(brief).join('；') };
});

await check('TC-M05-08', '审核员通过复核：事件生效', '200；事件生效，复核通过时可信度提到 0.95（读回时已过了不到 1 秒的衰减，允许到 0.949）', async () => {
  const r = await api('POST', `/admin/review-tasks/${taskId}/decision`, { token: tk.reviewer, json: { decision: 'APPROVE' } });
  const e = await api('GET', `/events/${eventId}`, { token: tk.public1, query: { crs: 'GCJ02' } });
  return { pass: is(r, 200) && e.data?.status === 'ACTIVE' && e.data.credibility >= 0.949, actual: `${brief(r)}；事件 ${e.data?.status} P=${e.data?.credibility?.toFixed(5)}` };
});

await check('TC-M02-10', '第二名用户在 2 米内上报同类：合并进同一事件', '提交 200，状态 MERGED，事件编号相同，上报人数 2', async () => {
  const d = await createDraft(tk.public2, offset(P, 2));
  await waitAi(tk.public2, d.data.id);
  const r = await api('POST', `/reports/${d.data.id}/submit`, { token: tk.public2, json: { typeCode: 'A01', severity: 3 } });
  const e = await api('GET', `/events/${eventId}`, { token: tk.public1, query: { crs: 'GCJ02' } });
  return { pass: is(r, 200) && r.data.reportStatus === 'MERGED' && r.data.fusion?.eventId === eventId && e.data.reporterCount === 2, actual: `${brief(r)} ${r.data?.reportStatus} 事件 ${r.data?.fusion?.eventId}；上报人数 ${e.data?.reporterCount}` };
});

// ---------- M04 可信度融合（“还在吗？”） ----------

await check('TC-M04-13', '“还在吗？”反馈的距离和冷却', '300 米外 400 A0400；200 米内 200；10 分钟内再反馈 409 A0506', async () => {
  const far = offset(P, 300);
  const a = await api('POST', `/events/${eventId}/feedback`, { token: tk.volunteer1, json: { stillThere: true, lng: far.lng, lat: far.lat, crs: 'GCJ02' } });
  const near = offset(P, 20);
  const b = await api('POST', `/events/${eventId}/feedback`, { token: tk.volunteer1, json: { stillThere: true, lng: near.lng, lat: near.lat, crs: 'GCJ02' } });
  const c = await api('POST', `/events/${eventId}/feedback`, { token: tk.volunteer1, json: { stillThere: false, lng: near.lng, lat: near.lat, crs: 'GCJ02' } });
  globalThis.feedback = b.data;
  return { pass: is(a, 400, 'A0400') && is(b, 200) && is(c, 409, 'A0506'), actual: [a, b, c].map(brief).join('；') };
});

await check('TC-M04-12', '确认“还在”不降低可信度，状态与阈值一致', 'Δℓ ≥ 0；反馈后 P ≥ 反馈前 P；状态生效', async () => {
  const f = globalThis.feedback;
  return { pass: !!f && f.deltaLogOdds >= 0 && f.credibility >= f.credibilityBefore - 1e-9 && f.status === 'ACTIVE', actual: f ? `Δℓ=${f.deltaLogOdds.toFixed(3)}，P ${f.credibilityBefore.toFixed(3)} → ${f.credibility.toFixed(3)}，${f.status}，距离 ${Math.round(f.distanceM)} 米` : '没有反馈结果' };
});

// ---------- M06 障碍地图与详情 ----------

await check('TC-M06-04', '附近障碍半径边界', 'radius=2000 200 且含刚生效的事件；2001、0 都是 400 A0400', async () => {
  const a = await api('GET', '/events/nearby', { token: tk.public1, query: { lng: P.lng, lat: P.lat, radius: 2000, crs: 'GCJ02' } });
  const b = await api('GET', '/events/nearby', { token: tk.public1, query: { lng: P.lng, lat: P.lat, radius: 2001, crs: 'GCJ02' } });
  const c = await api('GET', '/events/nearby', { token: tk.public1, query: { lng: P.lng, lat: P.lat, radius: 0, crs: 'GCJ02' } });
  const has = a.data?.some((e) => e.id === eventId);
  return { pass: is(a, 200) && has && is(b, 400, 'A0400') && is(c, 400, 'A0400'), actual: `${brief(a)}，${a.data?.length} 条，${has ? '含' : '不含'}该事件；${brief(b)}；${brief(c)}` };
});

await check('TC-M06-05', '附近查询的经纬度越界被拒', 'lat=91：400 A0400', async () => {
  const r = await api('GET', '/events/nearby', { token: tk.public1, query: { lng: P.lng, lat: 91, crs: 'WGS84' } });
  return { pass: is(r, 400, 'A0400'), actual: brief(r) };
});

await check('TC-M06-01', '管理端按视野查事件：权限和范围', '运营 200；公众 403 A0312；视野跨度 1.5 度 400 A0400', async () => {
  const bbox = [campus.west, campus.south, campus.east, campus.north].join(',');
  const a = await api('GET', '/admin/events', { token: tk.operator, query: { bbox, crs: 'GCJ02' } });
  const b = await api('GET', '/admin/events', { token: tk.public1, query: { bbox, crs: 'GCJ02' } });
  const big = [campus.west, campus.south, campus.west + 1.5, campus.south + 1.5].join(',');
  const c = await api('GET', '/admin/events', { token: tk.operator, query: { bbox: big, crs: 'GCJ02' } });
  return { pass: is(a, 200) && is(b, 403, 'A0312') && is(c, 400, 'A0400'), actual: [a, b, c].map(brief).join('；') };
});

await check('TC-M06-03', '可信度时间线只给管理端角色', '公众 403 A0312；运营 200 且有曲线点', async () => {
  const a = await api('GET', `/admin/events/${eventId}/timeline`, { token: tk.public1 });
  const b = await api('GET', `/admin/events/${eventId}/timeline`, { token: tk.operator, query: { crs: 'GCJ02' } });
  const n = b.data?.curve?.length;
  return { pass: is(a, 403, 'A0312') && is(b, 200) && n > 0, actual: `${brief(a)}；${brief(b)}，${n ?? 0} 个曲线点` };
});

// ---------- M08 整改工单 ----------

let order;
await check('TC-M08-06', '事件生效且严重度 ≥ 3 时自动建单', '运营能查到这个事件的工单', async () => {
  for (let page = 1; page <= 10 && !order; page++) {
    const q = await api('GET', '/admin/work-orders', { token: tk.operator, query: { page, size: 100 } });
    if (q.status !== 200) return { pass: false, actual: brief(q) };
    order = q.data.records.find((o) => o.eventId === eventId);
    if (q.data.records.length < 100) break;
  }
  return { pass: !!order, actual: order ? `工单 ${order.id}，${order.status}，严重度 ${order.severity}，单位 ${order.orgName ?? '未派'}` : '没找到' };
});

await check('TC-M08-05', '处置单位只能看本单位的工单', '本单位处置员 200；另一单位处置员 403 或 404', async () => {
  let ownOrgId = order.orgId;
  if (!ownOrgId) {
    ownOrgId = me['handler-city'].orgId;
    const d = await api('POST', `/admin/work-orders/${order.id}/dispatch`, { token: tk.operator, json: { orgId: ownOrgId, comment: '接口系统测试' } });
    if (d.status !== 200) return { pass: false, actual: `派单失败：${brief(d)}` };
  }
  const own = ownOrgId === me['handler-city'].orgId ? 'handler-city' : 'handler-estate';
  const other = own === 'handler-city' ? 'handler-estate' : 'handler-city';
  const a = await api('GET', `/admin/work-orders/${order.id}`, { token: tk[own], query: { crs: 'GCJ02' } });
  const b = await api('GET', `/admin/work-orders/${order.id}`, { token: tk[other], query: { crs: 'GCJ02' } });
  return { pass: is(a, 200) && a.data?.order?.orgId === ownOrgId && (is(b, 403) || is(b, 404)), actual: `本单位（${own}）${brief(a)}；另一单位（${other}）${brief(b)}` };
});

// ---------- M07 画像路线 ----------

const net = (await api('GET', '/admin/network', { token: tk.operator, query: { zone: campus.code, crs: 'GCJ02' } })).data;
const edges = net.edges.filter((e) => e.zone === campus.code && e.path.length >= 2);
const A = { lng: edges[0].path[0][0], lat: edges[0].path[0][1] };
const farEdge = edges.reduce((best, e) => {
  const q = e.path[e.path.length - 1];
  const d = Math.hypot(q[0] - A.lng, q[1] - A.lat);
  return d > best.d && d < 0.01 ? { e, d } : best;
}, { e: edges[1], d: 0 }).e;
const B = { lng: farEdge.path.at(-1)[0], lat: farEdge.path.at(-1)[1] };

await check('TC-M07-07', '6 种画像都能规划（校园片区内两点）', '6 次都是 200，返回路线或说明走不通的原因', async () => {
  const out = [];
  let ok = true;
  for (const profile of ['WC_M', 'WC_E', 'STR', 'LUG', 'VI', 'ELD']) {
    const r = await api('POST', '/routes/plan', { token: tk.public1, json: { from: A, to: B, profile, crs: 'GCJ02' } });
    const good = is(r, 200) && (r.data.route?.lengthM > 0 || !!r.data.unreachableReason);
    ok &&= good;
    out.push(`${profile} ${r.status} ${r.data?.route ? Math.round(r.data.route.lengthM) + ' 米' : r.data?.unreachableReason ?? ''}`);
  }
  return { pass: ok, actual: out.join('；') };
});

await check('TC-M07-05', '起点离路网太远被拒', '起点在片区外 5 公里：400 A0400', async () => {
  const far = offset({ lng: campus.west, lat: campus.south }, -5000, -5000);
  const r = await api('POST', '/routes/plan', { token: tk.public1, json: { from: far, to: B, profile: 'WC_M', crs: 'GCJ02' } });
  return { pass: is(r, 400, 'A0400'), actual: brief(r) };
});

await check('TC-M07-06', '起终点不在同一个试点片区时直接提示', '400，提示含“不在同一个试点片区”', async () => {
  const to = { lng: huazhuang.lng, lat: huazhuang.lat };
  const r = await api('POST', '/routes/plan', { token: tk.public1, json: { from: A, to, profile: 'VI', crs: 'GCJ02' } });
  return { pass: r.status === 400 && (r.message || '').includes('不在同一个试点片区'), actual: brief(r) };
});

await check('TC-M07-14', '画像取值不认识被拒', 'profile=FLY：400 A0400', async () => {
  const r = await api('POST', '/routes/plan', { token: tk.public1, json: { from: A, to: B, profile: 'FLY', crs: 'GCJ02' } });
  return { pass: is(r, 400, 'A0400'), actual: brief(r) };
});

// 用 public2 走一遍“未同意 → 同意 → 撤回”。测试库里可能留着以前的同意（后端数据库测试也用这个账号）
// 或进行中的求助，先取消求助、撤回两项同意，回到未同意的状态
await check('TC-NF-18', '敏感个人信息的单独同意（SEC-05）：未同意被拒，同意后可用，撤回后再被拒',
  '两项都是未同意；视障画像规划 403 A0314，婴儿车 200；发起求助 403 A0313；版本号不对 400 A0400；同意后视障 200；撤回后视障 403 A0314', async () => {
    const t = tk.public2;
    const cur = await api('GET', '/help-requests/current', { token: t, query: { crs: 'GCJ02' } });
    if (cur.status === 200 && cur.data?.id) await api('POST', `/help-requests/${cur.data.id}/cancel`, { token: t });
    for (const scope of ['HELP', 'PROFILE']) await api('DELETE', `/me/consents/${scope}`, { token: t });
    const plan = (profile) => api('POST', '/routes/plan', { token: t, json: { from: A, to: B, profile, crs: 'GCJ02' } });
    const list = await api('GET', '/me/consents', { token: t });
    const none = is(list, 200) && list.data.length === 2 && list.data.every((c) => !c.granted);
    const vi1 = await plan('VI');
    const str = await plan('STR');
    const help = await api('POST', '/help-requests', {
      token: t, headers: { 'Idempotency-Key': randomUUID() }, json: { ...A, crs: 'GCJ02', needType: 'GUIDE_CROSSING' },
    });
    const bad = await api('PUT', '/me/consents/PROFILE', { token: t, json: { policyVersion: 'v0' } });
    const grant = await api('PUT', '/me/consents/PROFILE', { token: t, json: { policyVersion: 'v1' } });
    const vi2 = await plan('VI');
    const revoke = await api('DELETE', '/me/consents/PROFILE', { token: t });
    const vi3 = await plan('VI');
    const pass = none && is(vi1, 403, 'A0314') && is(str, 200) && is(help, 403, 'A0313') && is(bad, 400, 'A0400')
      && is(grant, 200) && grant.data.granted === true && is(vi2, 200)
      && is(revoke, 200) && revoke.data.granted === false && is(vi3, 403, 'A0314');
    return {
      pass,
      actual: `查询 ${brief(list)}，${list.data?.filter((c) => c.granted).length ?? '?'} 项已同意；视障 ${brief(vi1)}；婴儿车 ${brief(str)}；`
        + `求助 ${brief(help)}；版本 v0 ${brief(bad)}；同意 ${brief(grant)}；视障 ${brief(vi2)}；撤回 ${brief(revoke)}；视障 ${brief(vi3)}`,
    };
  });

// ---------- M09 志愿者与求助 ----------

const H = randomPoint();

await check('TC-M09-08', '非志愿者不能上线', '公众上线 403 A0312', async () => {
  const r = await api('POST', '/volunteers/me/online', { token: tk.public1, json: { lng: H.lng, lat: H.lat, crs: 'GCJ02' } });
  return { pass: is(r, 403, 'A0312'), actual: brief(r) };
});

await check('TC-M09-07', '求助参数校验', '不带 Idempotency-Key、求助类型不认识、备注 201 字都是 400 A0400', async () => {
  const a = await api('POST', '/help-requests', { token: tk.assisted1, json: { lng: H.lng, lat: H.lat, crs: 'GCJ02', needType: 'GUIDE_CROSSING' } });
  const b = await api('POST', '/help-requests', { token: tk.assisted1, headers: { 'Idempotency-Key': randomUUID() }, json: { lng: H.lng, lat: H.lat, crs: 'GCJ02', needType: 'FLY' } });
  const c = await api('POST', '/help-requests', { token: tk.assisted1, headers: { 'Idempotency-Key': randomUUID() }, json: { lng: H.lng, lat: H.lat, crs: 'GCJ02', needType: 'OTHER', note: '字'.repeat(201) } });
  return { pass: is(a, 400, 'A0400') && is(b, 400, 'A0400') && is(c, 400, 'A0400'), actual: [a, b, c].map(brief).join('；') };
});

let helpId;
await check('TC-M09-09', '求助广播与先到先得接单', '两名志愿者上线；发起求助 200、至少推送 2 人；志愿者 1 在附近求助里看到并接单 200（MATCHED）；志愿者 2 再接单 409 A0506', async () => {
  const v1 = await api('POST', '/volunteers/me/online', { token: tk.volunteer1, json: { ...H, crs: 'GCJ02' } });
  const v2 = await api('POST', '/volunteers/me/online', { token: tk.volunteer2, json: { ...offset(H, 50), crs: 'GCJ02' } });
  const at = offset(H, 100);
  const c = await api('POST', '/help-requests', { token: tk.assisted1, headers: { 'Idempotency-Key': randomUUID() }, json: { ...at, crs: 'GCJ02', needType: 'GUIDE_CROSSING', note: '接口系统测试' } });
  helpId = c.data?.help?.id;
  const n = await api('GET', '/help-requests/nearby', { token: tk.volunteer1, query: { ...H, crs: 'GCJ02' } });
  const seen = n.data?.some((h) => h.id === helpId);
  const a1 = await api('POST', `/help-requests/${helpId}/accept`, { token: tk.volunteer1, query: { crs: 'GCJ02' } });
  const a2 = await api('POST', `/help-requests/${helpId}/accept`, { token: tk.volunteer2, query: { crs: 'GCJ02' } });
  return {
    pass: is(v1, 200) && is(v2, 200) && is(c, 200) && c.data.notified >= 2 && seen && is(a1, 200) && a1.data.status === 'MATCHED' && is(a2, 409, 'A0506'),
    actual: `上线 ${v1.status}/${v2.status}；发起 ${brief(c)}，推送 ${c.data?.notified} 人；附近${seen ? '看得到' : '看不到'}；接单 ${brief(a1)} ${a1.data?.status ?? ''}；再接单 ${brief(a2)}`,
  };
});

await check('TC-M09-10', '接单后、到达前受助者可以取消', '取消 200（CANCELLED）；志愿者查看也是 CANCELLED', async () => {
  const c = await api('POST', `/help-requests/${helpId}/cancel`, { token: tk.assisted1, query: { crs: 'GCJ02' } });
  const v = await api('GET', `/help-requests/${helpId}`, { token: tk.volunteer1, query: { crs: 'GCJ02' } });
  return { pass: is(c, 200) && c.data.status === 'CANCELLED' && v.data?.status === 'CANCELLED', actual: `${brief(c)} ${c.data?.status ?? ''}；志愿者看到 ${v.data?.status ?? brief(v)}` };
});
await api('POST', '/volunteers/me/offline', { token: tk.volunteer1 });
await api('POST', '/volunteers/me/offline', { token: tk.volunteer2 });

// ---------- M10 统计看板 ----------

await check('TC-M10-07', '统计接口的权限和参数边界', '公众查 KPI 403 A0312；反复点位 limit=0 400 A0400、limit=10 200', async () => {
  const a = await api('GET', '/admin/stats/kpi', { token: tk.public1 });
  const b = await api('GET', '/admin/stats/recurrent', { token: tk.operator, query: { limit: 0 } });
  const c = await api('GET', '/admin/stats/recurrent', { token: tk.operator, query: { limit: 10, crs: 'GCJ02' } });
  return { pass: is(a, 403, 'A0312') && is(b, 400, 'A0400') && is(c, 200), actual: [a, b, c].map(brief).join('；') };
});

// ---------- 最后：注销（Sa-Token 同一账号共用令牌，放在最后，免得影响前面的用例） ----------

await check('TC-M01-06', '注销后令牌失效', '注销 200；再用原令牌 401 A0301', async () => {
  const a = await api('POST', '/auth/logout', { token: tk.public2 });
  const b = await api('GET', '/auth/me', { token: tk.public2 });
  return { pass: is(a, 200) && is(b, 401, 'A0301'), actual: `${brief(a)}；${brief(b)}` };
});

// ---------- 输出 ----------

const passed = results.filter((r) => r.pass).length;
const esc = (s) => String(s).replace(/\|/g, '\\|').replace(/\n/g, ' ');
console.log(`# 接口系统测试结果\n\n- 后端：${BASE}\n- 时间：${new Date().toISOString()}（服务端演示时钟 ${clockView?.now ?? '未知'}）\n- 结果：${results.length} 条，通过 ${passed}，不通过 ${results.length - passed}\n`);
console.log('| 编号 | 用例 | 预期 | 实际 | 结果 |\n|---|---|---|---|---|');
for (const r of results) console.log(`| ${r.id} | ${esc(r.name)} | ${esc(r.expect)} | ${esc(r.actual)} | ${r.pass ? '通过' : '**不通过**'} |`);
if (JSON_OUT) writeFileSync(JSON_OUT, JSON.stringify({ base: BASE, at: new Date().toISOString(), demoNow: clockView?.now, results }, null, 1));
process.exit(passed === results.length ? 0 : 1);
