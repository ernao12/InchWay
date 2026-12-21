#!/usr/bin/env node
// 演示视频的 Web 和 H5 录屏：每条录屏（take）是一段真实操作，录成 build/demo-video/takes/<名字>.mp4 + take.json。
//
// 只对测试库那套运行：后端 backend-video（18090，测试库 + 真实千问 + 演示时钟）、web-admin-test（15183）、uniapp-h5-test（15184）。
// 录制顺序按数据先后：t2 → t3-v2 → t3-p2 → t3-map → t3-detail → t3-review → t4-route → t7-* → t5-*。
// 每条录完会把测试库存一份快照（build/demo-video/db/<名字>.dump），某条要重录时先恢复它前一条的快照。
//
// 用法（仓库根目录）：node docs/report/video/capture/record.mjs <take...>
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { client, fixturePassword, gcjToWgs, sleep } from '../../tools/common.mjs';
import { encodeTake, launch, Page } from './lib.mjs';

const WEB = 'http://localhost:15183';
const H5 = 'http://localhost:15184';
const API = 'http://localhost:18090';
const PASSWORD = fixturePassword();
const api = client(API);
const STATE = 'build/demo-video/takes/state.json';
const PHOTO = (id) => resolve(`build/datasets/wotr/WOTR/JPEGImages/${id}.jpg`);
const WEB_VIEW = { width: 1440, height: 810, dpr: 1.5 };
const H5_VIEW = { width: 390, height: 844, dpr: 2.5, mobile: true };

mkdirSync('build/demo-video/takes', { recursive: true });
const state = existsSync(STATE) ? JSON.parse(readFileSync(STATE, 'utf8')) : {};
const save = () => writeFileSync(STATE, JSON.stringify(state, null, 2));
const seed = JSON.parse(readFileSync('build/demo-video/seed-state.json', 'utf8'));

// 事发点：花庄站 A 口外连人行道的那段（路网边 -2000002 的中点，彩排时定的），GCJ-02
const P = { lng: 116.695500, lat: 39.857732 };
// 路线起点：北边（视障路线绕开事发点改走 B 口）、西南（手动轮椅推荐 C 口）
const NORTH = { lng: 116.69659296290209, lat: 39.86003454312092 };
const SOUTHWEST = { lng: 116.69381662912316, lat: 39.854255722375854 };

const tokens = {};
const openPages = new Set();
async function openPage(browser, view) {
  const p = await Page.open(browser.cdp, view);
  openPages.add(p);
  return p;
}
async function token(user) {
  if (!tokens[user]) {
    const r = await api('POST', '/auth/login', { json: { username: user, password: PASSWORD } });
    if (r.status !== 200) throw new Error(`${user} 登录失败：${r.status}`);
    tokens[user] = r.data.token;
  }
  return tokens[user];
}
async function must(promise, what) {
  const r = await promise;
  if (r.status !== 200) throw new Error(`${what}失败：${r.status} ${r.code ?? ''} ${r.message ?? ''}`);
  return r.data;
}

// ---------- 登录（录制开始前做，不进画面） ----------
async function webLogin(p, user) {
  await p.goto(`${WEB}/login`);
  await p.eval('localStorage.clear(); sessionStorage.clear(); true');
  await p.goto(`${WEB}/login`);
  await p.waitFor('document.querySelector("input[type=password]")', '登录页');
  await p.click('input[autocomplete=username]', undefined, { after: 50 });
  await p.s('Input.insertText', { text: user });
  await p.click('input[type=password]', undefined, { after: 50 });
  await p.s('Input.insertText', { text: PASSWORD });
  await p.click('button[type=submit]', undefined, { after: 100 });
  await p.waitFor('!location.pathname.startsWith("/login")', `${user} 登录后跳转`);
  await p.idle();
}

async function h5Login(p, user) {
  await p.goto(`${H5}/#/pages/login/login`);
  await p.eval('localStorage.clear(); sessionStorage.clear(); true');
  await p.goto(`${H5}/#/pages/login/login`);
  await p.waitFor('document.querySelector("input[type=password]")', 'H5 登录页');
  await p.click('input:not([type=password])', undefined, { after: 50 });
  await p.s('Input.insertText', { text: user });
  await p.click('input[type=password]', undefined, { after: 50 });
  await p.s('Input.insertText', { text: PASSWORD });
  await p.click('uni-button, button, .wd-button', '登录', { after: 100 });
  await p.waitFor('!location.hash.includes("pages/login")', `${user} 登录后跳转`);
  await p.idle();
}

const BTN = 'uni-button, button, .wd-button';

/**
 * 录制前在首页点“定位，看看附近”：高德地图脚本是第一次用到地图时才下载，从这里要好几秒，
 * 不先加载的话随手拍确认位置的地图会一直是灰的。首页顺带显示附近障碍地图。
 */
async function h5WarmMap(p) {
  await p.click(`${BTN}, uni-view`, '定位，看看附近', { after: 300 });
  await p.waitFor('!!window.AMap', '高德地图加载', 40000);
  await p.idle(1500, 15000);
  await sleep(1500);
  await p.eval('window.scrollTo(0, 0); true');
}

/** H5 随手拍：选图 → 上传并识别 → 等 AI → 返回识别结果。录制中调用，动作都在画面里。 */
async function h5Report(p, photoId, { scrollToSubmit = true } = {}) {
  await p.waitText('拍下障碍');
  await p.waitText('已定位', 20000);
  await sleep(700);
  await p.chooseFile(() => p.click(BTN, '拍照', { after: 200 }), PHOTO(photoId));
  await p.mark('photo');
  // 定位好了会自动上传；没有自动开始时才点“上传并识别”
  for (let i = 0; i < 16; i++) {
    if (await p.box(BTN, '上传并识别')) {
      await sleep(600);
      await p.click(BTN, '上传并识别', { after: 200 });
      break;
    }
    if (await p.eval('/正在上传|正在识别|确认识别结果/.test(document.body.innerText)')) break;
    await sleep(150);
  }
  p.mark('upload');
  await p.waitFor('document.body.innerText.includes("确认识别结果")', 'AI 识别结果', 60000);
  p.mark('ai-done');
  // 等确认位置的地图把瓦片加载完
  await p.idle(800, 6000);
  await p.focus('.ai-box', undefined, 'AI 识别结果');
  await sleep(1800);
  if (scrollToSubmit) {
    // 慢慢往下滚，带过障碍类型、严重度，停在“提交”上
    await p.scrollBy(240);
    await sleep(1000);
    await p.reveal(BTN, '提交', 60);
    await sleep(700);
  }
}

async function h5Submit(p) {
  await p.click(BTN, '提交', { after: 200 });
  p.mark('submit');
  await p.waitText('提交成功', 30000);
  p.mark('submitted');
  await sleep(500);
  await p.eval('window.scrollTo({ top: 0, behavior: "smooth" }); true');
  await sleep(700);
  const text = await p.eval('document.querySelector(".done")?.innerText ?? ""');
  await p.focus('.done', undefined, '提交结果');
  return text;
}

async function finish(p) {
  const rec = await p.stopRec();
  const out = encodeTake(rec);
  console.log(`  ✓ ${rec.name}：${rec.frames.length} 帧，${(rec.frames.at(-1).t - rec.t0).toFixed(1)} 秒 → ${out}`);
  return rec;
}

function snapshot(name) {
  const dump = `build/demo-video/db/${name}.dump`;
  const r = spawnSync('bash', ['-c', `docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T postgres pg_dump -U inchway -d inchway_test -Fc > ${dump}`]);
  if (r.status !== 0) throw new Error(`快照失败：${r.stderr}`);
  return dump;
}

/** 不进画面的上报：直接调接口（上传 → 等 AI → 按 AI 结论提交），返回提交结果。 */
async function apiReport(user, photoId, at = P, { typeCode: chosenType } = {}) {
  const form = new FormData();
  form.append('photo', new Blob([readFileSync(PHOTO(photoId))], { type: 'image/jpeg' }), `${photoId}.jpg`);
  const d = await must(api('POST', '/reports/drafts', {
    token: await token(user), form, headers: { 'Idempotency-Key': randomUUID() },
    query: { lng: at.lng, lat: at.lat, crs: 'GCJ02', accuracy: 6 },
  }), `${user} 上传`);
  let r;
  for (let i = 0; i < 120; i++) {
    r = await must(api('GET', `/reports/${d.id}`, { token: await token(user), query: { crs: 'GCJ02' } }), '查上报');
    if (r.status !== 'AI_PENDING') break;
    await sleep(500);
  }
  const typeCode = chosenType ?? r.ai?.typeCode ?? r.aiTypeCode ?? 'A01';
  const severity = r.ai?.severity ?? r.aiSeverity ?? 3;
  const sub = await must(api('POST', `/reports/${d.id}/submit`, { token: await token(user), json: { typeCode, severity } }), `${user} 提交`);
  console.log(`  接口上报 ${user} #${d.id} → 事件 #${sub.fusion?.eventId} ${sub.fusion?.eventStatus} 可信度 ${sub.fusion?.credibility?.toFixed(3)} 复核 ${JSON.stringify(sub.reviewReasons)}`);
  return { reportId: d.id, ...sub };
}

/** 手机上从首页开始的一次随手拍（登录、预加载地图在录制前做）。 */
async function h5Prepare(phone, user) {
  await phone.geolocate(H5, gcjToWgs(P));
  await h5Login(phone, user);
  await phone.goto(`${H5}/#/pages/index/index`);
  await phone.idle(1200, 10000);
  await h5WarmMap(phone);
}

async function h5ReportTake(phone, photoId) {
  phone.mark('home');
  await phone.click('uni-view, uni-text', '随手拍', { after: 300 });
  phone.mark('create');
  await h5Report(phone, photoId);
  const text = await h5Submit(phone);
  console.log(`  提交结果：${text.replace(/\s+/g, ' ')}`);
  return text;
}

/** el-table 里一列的方框（表头 + 单元格的并集）；rowTexts 给了就只框文字含其中之一的行（不含表头）。 */
async function columnBox(p, header, rowTexts = null) {
  return p.eval(`(() => {
    const header = ${JSON.stringify(header)}, rowTexts = ${JSON.stringify(rowTexts)};
    const th = [...document.querySelectorAll('.el-table__header th')].find((t) => t.innerText.trim() === header);
    if (!th) return null;
    const rows = [...document.querySelectorAll('.el-table__body tr.el-table__row')].filter((r) => !rowTexts || rowTexts.some((x) => r.innerText.includes(x)));
    const rects = [...(rowTexts ? [] : [th.getBoundingClientRect()]), ...rows.map((r) => r.cells[th.cellIndex].getBoundingClientRect())];
    const x0 = Math.min(...rects.map((r) => r.left)), y0 = Math.min(...rects.map((r) => r.top));
    const x1 = Math.max(...rects.map((r) => r.right)), y1 = Math.max(...rects.map((r) => r.bottom));
    return { x: x0, y: y0, w: x1 - x0, h: y1 - y0 };
  })()`);
}

async function focusBox(p, box, label) {
  if (!box) throw new Error(`[${p.view.name}] 没有方框：${label}`);
  p.log('focus', { box, label });
}

/** 管理端：登录、打开页面、坐标打码，等页面稳定。 */
async function webOpen(web, user, path, waitText) {
  const admin = await openPage(web, { ...WEB_VIEW, name: 'web', isolated: true });
  await webLogin(admin, user);
  await admin.goto(`${WEB}${path}`);
  if (waitText) await admin.waitText(waitText, 15000);
  await admin.idle(1500, 15000);
  await admin.keepRedacting();
  await sleep(2000);
  return admin;
}

async function orderForEvent(eventId) {
  const page = await must(api('GET', '/admin/work-orders', { token: await token('operator'), query: { page: 1, size: 50 } }), '查工单');
  const o = page.records.find((r) => r.eventId === eventId);
  if (!o) throw new Error(`事件 #${eventId} 没有工单`);
  return o;
}

/**
 * “帮助绕行”的次数只算别人的规划（上报人自己规划不算）。派单前事件还在生效，请三位用户（求助用户林阿姨、志愿者小周、王女士）
 * 各从北边起点规划一次视障路线（走接口），这几次都绕开了小李报的障碍。
 */
async function prepDetours() {
  for (const user of ['assisted1', 'volunteer1', 'public2']) {
    await must(api('PUT', '/me/consents/PROFILE', { token: await token(user), json: { policyVersion: 'v1' } }), `${user} 同意出行画像`);
    const plan = await must(api('POST', '/routes/plan', { token: await token(user), json: { from: NORTH, stationName: '花庄站', profile: 'VI', crs: 'GCJ02' } }), `${user} 规划`);
    console.log(`  ${user} 视障路线 ${Math.round(plan.route?.lengthM ?? 0)} 米，避开 [${plan.avoidedEvents.map((e) => '#' + e.eventId).join(' ')}]`);
  }
}

/** 表格里某一行（文字含 rowText）中某个按钮的中心点。 */
async function rowButtonCenter(p, rowText, buttonText) {
  const c = await p.eval(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find((r) => r.innerText.includes(${JSON.stringify(rowText)}));
    const b = row && [...row.querySelectorAll('button')].find((x) => x.innerText.trim() === ${JSON.stringify(buttonText)});
    if (!b) return null;
    const r = b.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
  })()`);
  if (!c) throw new Error(`找不到 ${rowText} 那一行的 ${buttonText}`);
  return c;
}

async function demoNow() {
  return (await must(api('GET', '/admin/demo-clock', { token: await token('operator') }), '查演示时钟')).now;
}

// ---------- 各条录屏 ----------
const takes = {
  // 第 2 章：小李随手拍（H5），同时管理端地图冒出待确认标记（Web）
  async t2({ web, h5 }) {
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    const admin = await openPage(web, { ...WEB_VIEW, name: 'web', isolated: true });
    await phone.geolocate(H5, gcjToWgs(P));
    await h5Login(phone, 'public1');
    await phone.goto(`${H5}/#/pages/index/index`);
    await phone.idle(1200, 10000);
    await h5WarmMap(phone);
    await webLogin(admin, 'operator');
    await admin.goto(`${WEB}/map?lng=${P.lng}&lat=${P.lat}`);
    await admin.idle(1500, 15000);
    await sleep(2500);

    await phone.startRec('t2-h5');
    await admin.startRec('t2-web');
    await sleep(1500);
    phone.mark('home');
    await phone.click('uni-view, uni-text', '随手拍', { after: 300 });
    phone.mark('create');
    await h5Report(phone, '20009860');
    const text = await h5Submit(phone);
    console.log(`  提交结果：${text.replace(/\s+/g, ' ')}`);
    await sleep(2200);
    // 管理端点“刷新”，地图上冒出待确认的标记
    await admin.click('button', '刷新', { after: 300 });
    admin.mark('refresh');
    await admin.idle(800, 8000);
    await sleep(1200);
    admin.mark('marker');
    await sleep(2500);
    await phone.stopRec().then((rec) => encodeTake(rec));
    await admin.stopRec().then((rec) => encodeTake(rec));

    const mine = await must(api('GET', '/reports/mine', { token: await token('public1'), query: { page: 1, size: 5 } }), '查我的上报');
    const latest = mine.records.reduce((a, b) => (Date.parse(a.createdAt) >= Date.parse(b.createdAt) ? a : b));
    state.reportP1 = latest.id;
    state.event = latest.eventId ?? latest.fusion?.eventId ?? null;
    if (!state.event) {
      const detail = await must(api('GET', `/reports/${latest.id}`, { token: await token('public1') }), '查上报');
      state.event = detail.eventId ?? detail.fusion?.eventId;
    }
    state.t2At = await demoNow();
    save();
    console.log(`  上报 #${state.reportP1} → 事件 #${state.event}`);
  },

  // 第 3 章 ①：低信誉的志愿者小赵（volunteer2，信誉 0.2）用同一张照片连报三次：前两次走接口，第三次在手机上录
  // 三次上报要紧挨着（临时障碍按半衰期 2 小时衰减，隔久了第三次后只有 54%，和口播的 55% 对不上）：
  // 先把手机准备好，再连发两次接口上报，马上开录第三次。录之前把演示时钟拨到小李上报后 1 秒（after-restart.sh --to）。
  async 't3-v2'({ h5 }) {
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    await h5Prepare(phone, 'volunteer2');
    state.v2 = [];
    for (let i = 0; i < 2; i++) state.v2.push(await apiReport('volunteer2', '20009860'));
    await phone.startRec('t3-v2');
    await sleep(1200);
    const text = await h5ReportTake(phone, '20009860');
    await sleep(2500);
    await finish(phone);
    const mine = await must(api('GET', '/reports/mine', { token: await token('volunteer2'), query: { page: 1, size: 5 } }), '查我的上报');
    state.v2.push({ reportId: mine.records.reduce((a, b) => (Date.parse(a.createdAt) >= Date.parse(b.createdAt) ? a : b)).id, text });
    state.t3v2At = await demoNow();
    save();
  },

  // 第 3 章 ②：高信誉的王女士（public2，信誉 0.9）拍下同一处 → 生效；管理端地图上的标记从虚线变实心
  async 't3-p2'({ web, h5 }) {
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    const admin = await openPage(web, { ...WEB_VIEW, name: 'web', isolated: true });
    await h5Prepare(phone, 'public2');
    await webLogin(admin, 'operator');
    await admin.goto(`${WEB}/map?lng=${P.lng}&lat=${P.lat}`);
    await admin.idle(1500, 15000);
    await sleep(2500);

    await phone.startRec('t3-p2-h5');
    await admin.startRec('t3-p2-web');
    await sleep(1200);
    const text = await h5ReportTake(phone, '30009900');
    await sleep(2200);
    await admin.click('button', '刷新', { after: 300 });
    admin.mark('refresh');
    await admin.idle(800, 8000);
    await sleep(1200);
    admin.mark('marker');
    await admin.focus('.el-table__row', '盲道被车辆占压', '列表里的这条事件');
    await sleep(2500);
    await finish(phone);
    await finish(admin);
    state.p2 = { text };
    state.t3p2At = await demoNow();
    save();
  },

  // 第 3 章 ③：从地图打开事件详情 → 可信度时间线的三条门槛线 → 证据表的 Δℓ 列、小赵后两次的权重
  async 't3-detail'({ web }) {
    const admin = await webOpen(web, 'operator', `/map?lng=${P.lng}&lat=${P.lat}`);
    await admin.startRec('t3-detail');
    await sleep(1200);
    admin.mark('map');
    await admin.click('.iw-marker', `A01 盲道被车辆占压，生效`, { after: 500 });
    await admin.waitText('查看可信度时间线');
    await sleep(300);
    await admin.focus('.iw-popup', undefined, '事件信息');
    await sleep(1600);
    await admin.click('a[data-event-id]', '查看可信度时间线', { after: 300 });
    admin.mark('detail');
    await admin.waitText('证据表');
    await admin.idle(800, 6000);
    await sleep(1000);
    await admin.focus('.thresholds', undefined, '三条门槛线');
    await sleep(3500);
    // 往下滚到证据表
    await admin.reveal('.el-table__row', '#20', 60);
    admin.mark('evidence');
    await sleep(800);
    await focusBox(admin, await columnBox(admin, 'Δℓ'), 'Δℓ：每条证据的贡献');
    await sleep(3500);
    await focusBox(admin, await columnBox(admin, '权重', ['#18', '#19']), '同一人第 2、3 次：权重 0.2、0.04');
    await sleep(3500);
    await finish(admin);
  },

  // 第 3 章 ④：复核工作台：选小赵那条 → AI 结论、上报者信誉和历史 → 按住 V 看原图 → 通过，信誉上调
  async 't3-review'({ web }) {
    const admin = await webOpen(web, 'reviewer', '/review', '待复核');
    await admin.startRec('t3-review');
    await sleep(1200);
    admin.mark('queue');
    await admin.focus('.queue-item', '上报者信誉低', '低信誉、拿不准的上报');
    await sleep(1200);
    await admin.click('.queue-item', '上报者信誉低', { after: 300 });
    await admin.waitText('志愿者小赵');
    await admin.idle(800, 6000);
    await sleep(800);
    admin.mark('task');
    await admin.focus('aside.side section.card', 'AI 结论', 'AI 结论');
    await sleep(2600);
    await admin.focus('aside.side section.card', '上报者', '上报者的信誉和历史');
    await sleep(2600);
    await admin.focus('.photo-badge', '打码版', '默认显示打码版');
    await sleep(1500);
    // 按住 V 看原图（第一次会向后端要临时链接并记审计），松开切回打码版
    admin.log('keydown', { key: 'V' });
    await admin.key('keyDown', 'v', 'KeyV', 86);
    await admin.waitText('原图（已记审计）', 8000);
    await admin.focus('.photo-badge', '原图', '原图（已记审计）');
    await sleep(2600);
    await admin.key('keyUp', 'v', 'KeyV', 86);
    admin.log('keyup', { key: 'V' });
    await sleep(1200);
    await admin.reveal('aside.side button', '通过（A）', 40);
    await sleep(500);
    await admin.click('aside.side button', '通过（A）', { after: 200 });
    admin.mark('approve');
    await admin.waitText('已通过', 10000);
    await sleep(300);
    await admin.focus('.el-message', '已通过', '通过：上报者信誉上调');
    console.log(`  复核结果：${await admin.eval('document.querySelector(".el-message")?.innerText ?? ""')}`);
    await sleep(2800);
    await finish(admin);
  },

  // 第 4 章：画像路线。小李先撤回“出行画像”授权（录制前走接口），这样规划时会弹单独同意。
  // 北边起点 + 视障：最短路走 A 口（经过被占的盲道），视障路线改走 B 口；西南起点 + 手动轮椅：推荐有直梯的 C 口
  //
  // 同一段人行道上只有一个 A01 时，视障路线和走 B 口几乎打平（A01 对视障的倍率是 3，这段只有 24 米，绕 B 口要多 45 米），不会绕。
  // 彩排时那里还有一个 C01（人行道被占）才绕到 B 口。所以录之前小李在原地再报一次，类型选“人行道被占、净宽不足”（走接口，不进画面）。
  async 't4-route'({ h5 }) {
    state.c01 = await apiReport('public1', '30009522', P, { typeCode: 'C01' });
    save();
    const revoke = await api('DELETE', '/me/consents/PROFILE', { token: await token('public1') });
    if (![200, 204, 404, 409].includes(revoke.status)) throw new Error(`撤回授权失败：${revoke.status}`);
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    await phone.geolocate(H5, gcjToWgs(NORTH));
    await h5Login(phone, 'public1');
    await phone.goto(`${H5}/#/pages/route/plan`);
    await phone.waitText('去花庄站', 15000);
    await phone.waitFor('!!window.AMap', '高德地图加载', 40000);
    await phone.idle(1500, 15000);
    await sleep(1500);

    await phone.startRec('t4-route');
    await sleep(1200);
    phone.mark('route');
    await phone.click('.wd-radio', '=视障', { after: 500 });
    await phone.click(BTN, '我的位置', { after: 300 });
    await phone.waitFor('[...document.querySelectorAll(".value")].some((e) => e.innerText.includes("我的位置"))', '起点用我的位置', 15000);
    await sleep(400);
    await phone.click(BTN, '去花庄站', { after: 500 });
    await phone.reveal(BTN, '规划路线', 60);
    await phone.click(BTN, '规划路线', { after: 300 });
    phone.mark('consent');
    await phone.waitText('撤回方式与后果', 10000);
    await sleep(500);
    await phone.focus('.wd-popup', '撤回方式与后果', '单独同意：出行画像');
    await sleep(3800);
    await phone.click('uni-button.btn, button.btn', '=同意', { after: 300 });
    await phone.waitFor('!!document.querySelector(".card.result")', '视障路线结果', 20000);
    phone.mark('vi-result');
    await phone.idle(800, 6000);
    await sleep(800);
    // 地图：灰色最短路走 A 口，蓝色视障路线绕到 B 口
    await phone.reveal('.route-map', undefined, 40);
    await phone.focus('.route-map', undefined, '最短路走 A 口 / 视障路线走 B 口');
    await sleep(3500);
    await phone.reveal('.card.result', undefined, 60);
    await phone.focus('.card.result', undefined, '多走 45 米，已避开');
    await sleep(3000);
    await phone.reveal('.card', '能走', 60);
    await phone.focus('.card', '能走', '推荐出入口');
    await sleep(2500);
    console.log(`  视障：${(await phone.eval('document.querySelector(".card.result")?.innerText ?? ""')).replace(/\s+/g, ' ')}`);

    // 换成手动轮椅、西南起点
    await phone.scrollBy(-3000);
    await sleep(500);
    phone.mark('wheelchair');
    await phone.click('.wd-radio', '=手动轮椅', { after: 500 });
    await phone.geolocate(H5, gcjToWgs(SOUTHWEST));
    await phone.click(BTN, '我的位置', { after: 300 });
    await phone.idle(800, 6000);
    await sleep(800);
    await phone.reveal(BTN, '规划路线', 60);
    await phone.click(BTN, '规划路线', { after: 300 });
    await phone.waitFor('document.querySelector(".card.result")?.innerText.includes("手动轮椅")', '手动轮椅路线结果', 20000);
    phone.mark('wc-result');
    await phone.idle(800, 6000);
    await sleep(1200);
    await phone.reveal('.card', '能走', 60);
    await phone.focus('.card', '能走', '推荐 C 口和理由');
    await sleep(4500);
    console.log(`  手动轮椅：${(await phone.eval('[...document.querySelectorAll(".card")].find((c) => c.innerText.includes("能走"))?.innerText ?? ""')).replace(/\s+/g, ' ')}`);
    await finish(phone);
  },

  // 第 5 章 ③：路过的王女士在首页附近障碍里点开 C01 #12（待确认 46%），点“还在” → 可信度过线，生效。
  // 从 t4-route 的快照开始，要在 t5-decay 加速之前录。
  async 't5-still'({ h5 }) {
    const ev = state.c01?.fusion?.eventId ?? 12;
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    await h5Prepare(phone, 'public2');
    const item = '人行道被占';
    await phone.reveal('.event-item', item, 160);
    await sleep(1200);
    await phone.startRec('t5-still');
    await sleep(1000);
    phone.mark('nearby');
    await phone.focus('.event-item', item, '附近的障碍：待确认');
    await sleep(1600);
    await phone.click('.event-item', item, { after: 400 });
    await phone.waitText('它还在吗', 10000);
    await phone.idle(800, 6000);
    await sleep(700);
    phone.mark('detail', { event: ev });
    await phone.focus('.card', '人上报', '待确认 · 可信度');
    await sleep(1600);
    await phone.reveal('.card.ask', undefined, 60);
    phone.mark('ask');
    await phone.focus('.card.ask', undefined, '它还在吗？');
    await sleep(1500);
    await phone.click('uni-button.answer.yes, button.answer.yes', undefined, { after: 300 });
    await phone.waitText('谢谢反馈', 15000);
    phone.mark('thanks');
    await sleep(400);
    await phone.reveal('.card.done', undefined, 60);
    await phone.focus('.card.done', undefined, '可信度上升、生效');
    await sleep(2600);
    state.still = { event: ev, text: await phone.eval('document.querySelector(".card.done")?.innerText ?? ""') };
    console.log(`  还在吗：${state.still.text.replace(/\s+/g, ' ')}`);
    await finish(phone);
  },

  // 第 5 章 ①②：运营打开 A01 #8（半衰期 2 小时）→ 演示时钟切到 ×3600 → 曲线下滑：生效 → 待确认 → 已失效；
  // 再看缘石坡道缺失 B01 #6（永久，不衰减，曲线是一条平线）。录完把倍速改回 ×1。
  async 't5-decay'({ web }) {
    const ev = 8, kerb = 6;
    const chip = `document.querySelector('.head .iw-chip')?.innerText.trim()`;
    const admin = await webOpen(web, 'operator', `/events/${ev}`, '半衰期');
    if ((await admin.eval(chip)) !== '生效') throw new Error(`事件 #${ev} 不是生效状态`);
    // 鼠标停在曲线上会弹提示框：先挪到顶栏右边的空白处
    await admin.moveTo(1380, 88, 200);
    await sleep(500);
    try {
      await admin.startRec('t5-decay');
      await sleep(1200);
      admin.mark('detail');
      await admin.focus('.facts > div', '半衰期', '半衰期 2 小时');
      await sleep(2600);
      await admin.click('.demo-badge', undefined, { after: 500 });
      await admin.waitFor('!!document.querySelector(".demo-panel")?.offsetParent', '演示时钟面板');
      admin.mark('clock');
      await admin.focus('.demo-panel', undefined, '演示时钟');
      await sleep(1400);
      await admin.click('.demo-panel button', '=×3600', { after: 300 });
      admin.mark('x3600');
      // 加速后页面自己每 2 秒刷新一次（= 演示时间 2 小时），曲线一跳一跳的；录屏时由脚本每 0.25 秒替它点一次“刷新”。
      // 数据都是服务端算的。状态由后端定时任务（每 0.25 秒）跃迁，会比可信度晚一点，所以：
      // ① 页面显示“生效 ≤63%”后先停刷新，等后端转成待确认再接着刷，免得出现“生效 59%”这种画面；
      // ② 显示“待确认 ≤42%”后停刷新，把演示时钟往前拨 45 分钟（×3600 下不到一秒），等后端判失效再刷新一次：
      //    失效时冻结的可信度明显低于 40%，不会四舍五入成“已失效 40%”，和口播“跌破 40% 就自动失效”对得上。
      const REFRESH = `[...document.querySelectorAll('.topbar button')].find((x) => x.innerText.trim() === '刷新' && !x.disabled)?.click()`;
      const startRefresh = () => admin.eval(`delete document.hidden; clearInterval(window.__fastRefresh); window.__fastRefresh = setInterval(() => ${REFRESH}, 250); true`);
      const pauseRefresh = () => admin.eval(`clearInterval(window.__fastRefresh); Object.defineProperty(document, 'hidden', { configurable: true, get: () => true }); true`);
      const shown = async () => (await admin.eval('window.__tagLog.at(-1) ?? ""')).match(/^(\S+) (\d+)%$/) ?? [];
      const backendStatus = async () => (await must(api('GET', `/admin/events/${ev}/timeline`, { token: await token('operator'), query: { crs: 'GCJ02' } }), '查事件')).event.status;
      // 记下页面显示过的每一组“状态 + 可信度”，录完检查
      await admin.eval(`(() => {
        window.__tagLog = [];
        const take = () => {
          const s = document.querySelector('.head .tags')?.innerText.replace(/\\s+/g, ' ').match(/^(\\S+) 当前可信度 (\\d+)%/);
          const v = s && \`\${s[1]} \${s[2]}%\`;
          if (v && window.__tagLog.at(-1) !== v) window.__tagLog.push(v);
        };
        window.__tagObserver = new MutationObserver(take);
        window.__tagObserver.observe(document.querySelector('.detail'), { subtree: true, childList: true, characterData: true });
        take();
        return true;
      })()`);
      await startRefresh();
      const guard = (async () => {
        let s;
        while ((s = await shown())[1] === '生效' && +s[2] > 63) await sleep(20);
        if (s[1] === '生效') {
          await pauseRefresh();
          while ((await backendStatus()) !== 'PENDING') await sleep(30);
          await startRefresh();
        }
        while (!((s = await shown())[1] === '待确认' && +s[2] <= 42)) await sleep(20);
        await pauseRefresh();
        await must(api('POST', '/admin/demo-clock', { token: await token('operator'), json: { advanceSeconds: 2700 } }), '演示时钟往前拨');
        while ((await backendStatus()) !== 'EXPIRED') await sleep(30);
        await admin.eval(`delete document.hidden; ${REFRESH}; true`);
      })();
      guard.catch(() => undefined); // 出错留到下面 await guard 时再抛，免得进程因未处理的拒绝直接退出
      await admin.focus('.demo-badge', undefined, '×3600：1 秒 = 1 小时');
      await sleep(1000);
      await admin.click('.demo-badge', undefined, { after: 400 });
      admin.mark('decay');
      await admin.focus('section[aria-labelledby="timeline-title"]', undefined, '可信度时间线');
      await admin.waitFor(`${chip} === '待确认'`, '转回待确认', 20000);
      admin.mark('pending');
      admin.log('callout', { box: await admin.findBox('.head .iw-chip'), label: '待确认' });
      await admin.waitFor(`${chip} === '已失效'`, '失效', 20000);
      admin.mark('expired');
      admin.log('callout', { box: await admin.findBox('.head .iw-chip'), label: '已失效' });
      await guard;
      await sleep(1200);
      state.decay = { final: await admin.eval(`document.querySelector('.head .tags')?.innerText.replace(/\\s+/g, ' ')`) };
      state.decay.shown = await admin.eval('window.__tagObserver.disconnect(), window.__tagLog');
      console.log(`  失效时：${state.decay.final}`);
      console.log(`  显示过：${state.decay.shown.join(' → ')}`);
      const bad = state.decay.shown.filter((x) => {
        const [, st, pct] = x.match(/^(\S+) (\d+)%$/) ?? [];
        return (st === '生效' && +pct < 60) || (st === '待确认' && +pct < 40) || (st === '已失效' && +pct >= 40);
      });
      if (bad.length) console.log(`  ⚠ 和口播对不上：${bad.join('、')}，要重录`);
      await sleep(1000);
      admin.mark('kerb-nav');
      await admin.eval(`document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('/events/${kerb}'); true`);
      await admin.waitFor(`document.querySelector('#event-title')?.innerText.includes('#${kerb}')`, '缘石坡道详情', 10000);
      await admin.idle(600, 5000);
      await sleep(300);
      admin.mark('kerb');
      await admin.focus('.facts > div', '半衰期', '永久：不随时间衰减');
      await sleep(2200);
      await admin.focus('section[aria-labelledby="timeline-title"]', undefined, '一条平线');
      await sleep(3500);
      await finish(admin);
    } finally {
      await must(api('POST', '/admin/demo-clock', { token: await token('operator'), json: { speed: 1 } }), '倍速改回 ×1');
    }
  },

  // 第 7 章 ①：运营把自动生成的整改工单派给演示市政处置中心
  async 't7-dispatch'({ web }) {
    await prepDetours();
    const order = await orderForEvent(state.event);
    state.order = order.id;
    save();
    const admin = await webOpen(web, 'operator', '/work-orders', '共');
    await admin.startRec('t7-dispatch');
    await sleep(1200);
    admin.mark('list');
    await admin.focus('.el-table__row', `#${order.id}`, '自动生成的整改工单');
    await sleep(1800);
    await admin.click('.el-table__row a', `=#${order.id}`, { after: 400 });
    await admin.waitText('流转记录');
    await admin.idle(800, 6000);
    await sleep(800);
    admin.mark('detail');
    await admin.focus('section[aria-labelledby="order-title"]', undefined, '待派单');
    await sleep(1500);
    await admin.click('.org-select', undefined, { after: 400 });
    await admin.click('.el-select-dropdown__item', '演示市政处置中心', { after: 400 });
    await admin.click('button', '=派单', { after: 300 });
    await admin.waitText('已派单', 8000);
    admin.mark('dispatched');
    await admin.focus('.el-message', '已派单', '已派单');
    await sleep(2500);
    await finish(admin);
  },

  // 第 7 章 ②：处置单位接单、开始处置、上传整改后的照片
  async 't7-handle'({ web }) {
    const h = await webOpen(web, 'handler-city', `/work-orders/${state.order}`, '接单');
    await h.startRec('t7-handle');
    await sleep(1200);
    h.mark('detail');
    await h.focus('section[aria-labelledby="order-title"]', undefined, '派给本单位的工单');
    await sleep(1500);
    await h.click('button', '=接单', { after: 300 });
    await h.waitText('已接单', 8000);
    h.mark('accepted');
    await sleep(1200);
    await h.click('button', '=开始处置', { after: 300 });
    await h.waitText('已开始处置', 8000);
    h.mark('started');
    await sleep(1200);
    await h.chooseFile(() => h.click('label.file-label', '整改后的照片', { after: 200 }), PHOTO('20009764'));
    h.mark('photo');
    await sleep(600);
    await h.type('textarea', '盲道上的电动车和自行车已清走');
    await sleep(500);
    await h.click('button', '=上传整改照片', { after: 300 });
    await h.waitText('等待验收', 15000);
    h.mark('rectified');
    await h.idle(800, 6000);
    await sleep(500);
    await h.reveal('img.photo', undefined, 60);
    await h.focus('img.photo', undefined, '整改后的照片');
    await sleep(2500);
    await finish(h);
  },

  // 第 7 章 ③：运营核对整改照片、验收通过 → 工单办结、事件已处置；流转记录
  async 't7-verify'({ web }) {
    const admin = await webOpen(web, 'operator', `/work-orders/${state.order}`, '验收通过');
    await admin.startRec('t7-verify');
    await sleep(1200);
    admin.mark('detail');
    await admin.reveal('img.photo', undefined, 60);
    await admin.focus('img.photo', undefined, '核对整改照片');
    await sleep(2200);
    await admin.click('button', '=验收通过', { after: 300 });
    await admin.waitText('工单已办结', 8000);
    admin.mark('closed');
    await admin.idle(800, 6000);
    await sleep(600);
    await admin.scrollBy(-2000);
    await admin.focus('section[aria-labelledby="order-title"]', undefined, '已办结 · 事件已处置');
    await sleep(2600);
    await admin.reveal('section.card', '流转记录', 40);
    await admin.focus('section.card', '流转记录', '每一步都有记录');
    await sleep(3000);
    await finish(admin);
  },

  // 第 7 章 ④：统计看板：关键指标 → 切到近 7 天 → 上报趋势、障碍类型、高发区域 → 反复点位榜
  async 't7-dashboard'({ web }) {
    const admin = await webOpen(web, 'operator', '/dashboard', '反复点位榜');
    await sleep(2500);
    await admin.startRec('t7-dashboard');
    await sleep(1200);
    admin.mark('kpi');
    await admin.focus('.kpis', undefined, '关键指标');
    await sleep(2200);
    await admin.click('.el-radio-button', '近 7 天', { after: 600 });
    await admin.idle(800, 6000);
    await sleep(1000);
    admin.mark('trend');
    await admin.focus('section[aria-labelledby="trend-title"]', undefined, '上报趋势');
    await sleep(2400);
    await admin.reveal('section[aria-labelledby="types-title"]', undefined, 40);
    await admin.focus('section[aria-labelledby="types-title"]', undefined, '障碍类型');
    await sleep(2200);
    await admin.reveal('section[aria-labelledby="hex-title"]', undefined, 40);
    await admin.idle(800, 6000);
    await sleep(600);
    admin.mark('hex');
    await admin.focus('section[aria-labelledby="hex-title"]', undefined, '高发区域');
    await sleep(2600);
    await admin.reveal('section[aria-labelledby="recurrent-title"]', undefined, 40);
    admin.mark('recurrent');
    await admin.focus('section[aria-labelledby="recurrent-title"]', undefined, '反复点位');
    await sleep(3000);
    await finish(admin);
  },

  // 第 7 章 ⑤：运营通过王女士的志愿者申请
  async 't7-volunteer'({ web }) {
    const admin = await webOpen(web, 'operator', '/volunteers', '待审核');
    await admin.startRec('t7-volunteer');
    await sleep(1200);
    admin.mark('apply');
    await admin.focus('.el-table__row', '王女士', '志愿者申请');
    await sleep(2400);
    const c = await rowButtonCenter(admin, '王女士', '通过');
    await admin.clickAt(c.x, c.y);
    await admin.waitText('现在是志愿者', 8000);
    admin.mark('approved');
    await admin.focus('.el-message', '现在是志愿者', '通过：角色改为志愿者');
    await sleep(2500);
    await finish(admin);
  },

  // 第 7 章 ⑥：超级管理员管理账号和角色（打开“改角色”看一眼，不保存）
  async 't7-users'({ web }) {
    const admin = await webOpen(web, 'admin', '/system/users', '共');
    await admin.startRec('t7-users');
    await sleep(1200);
    admin.mark('users');
    await focusBox(admin, await columnBox(admin, '角色'), '账号和角色');
    await sleep(2400);
    const c = await rowButtonCenter(admin, '王女士', '改角色');
    await admin.clickAt(c.x, c.y);
    await admin.waitText('改角色：王女士', 8000);
    await sleep(500);
    admin.mark('dialog');
    await admin.focus('.el-dialog', '改角色', '改角色');
    await sleep(2600);
    await admin.click('.el-dialog button', '=取消', { after: 300 });
    await sleep(1200);
    await finish(admin);
  },

  // 第 7 章 ⑦：小李在“我的上报”里看进度（已处置）和帮助绕行的次数
  async 't7-mine'({ h5 }) {
    const phone = await openPage(h5, { ...H5_VIEW, name: 'h5', isolated: true });
    await phone.geolocate(H5, gcjToWgs(P));
    await h5Login(phone, 'public1');
    await phone.goto(`${H5}/#/pages/index/index`);
    await phone.idle(1200, 10000);
    await sleep(1000);
    await phone.startRec('t7-mine');
    await sleep(1200);
    phone.mark('home');
    await phone.click('uni-view, uni-text', '=我的上报', { after: 400 });
    await phone.waitText('帮助', 10000);
    await phone.idle(800, 6000);
    await sleep(800);
    phone.mark('mine');
    await phone.focus('.banner', undefined, '已帮助的绕行次数');
    await sleep(2000);
    await phone.focus('.item', '事件 #' + state.event, '这条上报：已处置、帮助绕行');
    await sleep(2400);
    await phone.click('.item', '事件 #' + state.event, { after: 400 });
    await phone.waitText('进度', 10000);
    await phone.idle(800, 6000);
    await sleep(800);
    phone.mark('detail');
    await phone.reveal('.steps', undefined, 60);
    await phone.focus('.steps', undefined, '处理进度');
    await sleep(2200);
    // 慢慢滚到最后几步：派单、接单、整改、验收、已处置
    await phone.reveal('.steps .step:last-child', undefined, 80);
    await sleep(400);
    phone.mark('resolved');
    await phone.focus('.steps .step:last-child', undefined, '事件已处置');
    await sleep(3000);
    console.log(`  我的上报：${(await phone.eval('document.body.innerText')).replace(/\s+/g, ' ').slice(0, 400)}`);
    await finish(phone);
  },
};

// ---------- 主流程 ----------
const want = process.argv.slice(2);
if (!want.length || want.some((t) => !takes[t])) {
  console.error(`用法：node docs/report/video/capture/record.mjs <${Object.keys(takes).join('|')}>...`);
  process.exit(2);
}
const web = await launch({ port: 19351, ...WEB_VIEW });
const h5 = await launch({ port: 19352, ...H5_VIEW });
try {
  for (const name of want) {
    console.log(`录 ${name}`);
    try {
      await takes[name]({ web, h5 });
    } catch (e) {
      // 出错时把每个页面截一张图，方便看卡在哪
      for (const p of openPages) {
        const shot = await p.s('Page.captureScreenshot', { format: 'jpeg', quality: 70 }).catch(() => null);
        if (shot) writeFileSync(`build/demo-video/takes/failed-${name}-${p.view.name}.jpg`, Buffer.from(shot.data, 'base64'));
        if (p.rec) await p.stopRec().catch(() => {});
      }
      throw e;
    } finally {
      for (const p of openPages) await p.close?.().catch(() => {});
      openPages.clear();
    }
    const dump = snapshot(name);
    writeFileSync(dump.replace(/\.dump$/, '.json'), JSON.stringify({ demoNow: await demoNow(), state }, null, 2));
    console.log(`  快照 ${dump}`);
  }
} finally {
  await web.close();
  await h5.close();
}
