#!/usr/bin/env node
// 演示视频第 6 章（鸿蒙端）的录屏。模拟器画面用 hm-lib.mjs（gfxcapture + uitest），志愿者接单那段同时用 lib.mjs 录 H5。
//
// 只对测试库那套运行：后端 backend-video（18090）、uniapp-h5-test（15184）。
// 准备：模拟器在 DevEco 的 Device Manager 里启动、装好最新 hap；`hdc rport tcp:8080 tcp:18090` 接测试库后端，
// 录完改回 `hdc rport tcp:8080 tcp:18080`（负责人演示用开发库）。应用里登录 assisted1（林阿姨，视障画像，轨迹回放）。
//
// 用法（仓库根目录）：
//   node docs/report/video/capture/record-hm.mjs seed        回放轨迹（向东 340 米）旁放三个障碍，存快照 t6-seed
//   node docs/report/video/capture/record-hm.mjs <take...>   t6-home | t6-travel | t6-help | t6-tactile | t6-light
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { client, fixturePassword, scenePhoto, sleep } from '../../tools/common.mjs';
import { APP, find, HmTake, layout, pick, shell, snapshot, startApp, stopApp, TAKES } from './hm-lib.mjs';
import { encodeTake, launch, Page } from './lib.mjs';

const API = 'http://localhost:18090';
const H5 = 'http://localhost:15184';
const PASSWORD = fixturePassword();
const api = client(API);
const STATE = 'build/demo-video/takes/hm-state.json';
const state = existsSync(STATE) ? JSON.parse(readFileSync(STATE, 'utf8')) : {};
const save = () => writeFileSync(STATE, JSON.stringify(state, null, 2));

// 应用内置的回放轨迹（rawfile/replay/demo-track.json）：从 START 向东，1.2 米每秒，WGS-84
const START = { lng: 116.3965, lat: 39.91405 };
const M_LNG = 1 / (111320 * Math.cos((START.lat * Math.PI) / 180));
const M_LAT = 1 / 110574;
const at = (east, north = 0) => ({ lng: START.lng + east * M_LNG, lat: START.lat + north * M_LAT });
/**
 * 轨迹旁的障碍（视障画像，第一次提醒 30 米）：
 * - 身后 8 米的人行道被占：不在前进方向上，不提醒；
 * - 前方 36 米、偏右 5 米的盲道被占：约 6 秒时“前方约 30 米，建议靠左”，约 23 秒时“注意……10 米”；
 * - 前方 60 米的施工围挡（严重度 5）：约 28 秒“危险……请停下”，约 42 秒再提醒一次。
 */
const HAZARDS = [
  { key: 'behind', typeCode: 'C01', severity: 3, east: -8, north: 0, photo: '30009522' },
  { key: 'ahead', typeCode: 'A01', severity: 3, east: 36, north: -5 },
  { key: 'danger', typeCode: 'C02', severity: 5, east: 60, north: 0 },
];

const tokens = {};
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
async function demoNow() {
  return (await must(api('GET', '/admin/demo-clock', { token: await token('operator') }), '查演示时钟')).now;
}
function snapshotDb(name) {
  const dump = `build/demo-video/db/${name}.dump`;
  const r = spawnSync('bash', ['-c', `docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T postgres pg_dump -U inchway -d inchway_test -Fc > ${dump}`]);
  if (r.status !== 0) throw new Error(`快照失败：${r.stderr}`);
  return dump;
}

/** 示意图千问不一定认（人行道被占的示意图被判成没有障碍），这类用 WOTR 公开数据集的实拍照片。 */
const PHOTO = (id) => `build/datasets/wotr/WOTR/JPEGImages/${id}.jpg`;

async function report(user, pt, typeCode, severity, photo) {
  const form = new FormData();
  if (photo) form.append('photo', new Blob([readFileSync(PHOTO(photo))], { type: 'image/jpeg' }), `${photo}.jpg`);
  else form.append('photo', new Blob([scenePhoto(typeCode)], { type: 'image/png' }), 'photo.png');
  const d = await must(api('POST', '/reports/drafts', {
    token: await token(user), form, headers: { 'Idempotency-Key': randomUUID() },
    query: { lng: pt.lng, lat: pt.lat, crs: 'WGS84', accuracy: 6 },
  }), `${user} 上传`);
  for (let i = 0; i < 120; i++) {
    const r = await must(api('GET', `/reports/${d.id}`, { token: await token(user), query: { crs: 'WGS84' } }), '查上报');
    if (r.status !== 'AI_PENDING') break;
    await sleep(500);
  }
  const s = await must(api('POST', `/reports/${d.id}/submit`, { token: await token(user), json: { typeCode, severity } }), `${user} 提交 ${typeCode}`);
  return { reportId: d.id, eventId: s.fusion?.eventId, status: s.fusion?.eventStatus, credibility: s.fusion?.credibility };
}

async function seed() {
  state.hazards ??= {};
  for (const h of HAZARDS) {
    const done = state.hazards[h.key];
    if (done) {
      const ev = await must(api('GET', `/events/${done.id}`, { token: await token('public1'), query: { crs: 'WGS84' } }), '查事件');
      if (ev.status === 'ACTIVE') {
        console.log(`  ${h.key}：已有事件 #${done.id} ACTIVE，跳过`);
        continue;
      }
    }
    const r1 = await report('public1', at(h.east, h.north), h.typeCode, h.severity, h.photo);
    const r2 = await report('public2', at(h.east + 1.2, h.north), h.typeCode, h.severity, h.photo);
    const ev = await must(api('GET', `/events/${r2.eventId}`, { token: await token('public1'), query: { crs: 'WGS84' } }), '查事件');
    console.log(`  ${h.key}：${h.typeCode} 事件 #${r2.eventId}（${r1.eventId === r2.eventId ? '已合并' : '没合并！'}）${ev.status} 可信度 ${ev.credibility?.toFixed?.(3)} 严重度 ${ev.severity}`);
    state.hazards[h.key] = { ...h, id: r2.eventId, typeName: ev.typeName, lng: ev.lng, lat: ev.lat };
  }
  const near = await must(api('GET', '/events/nearby', {
    token: await token('assisted1'), query: { lng: START.lng.toFixed(7), lat: START.lat.toFixed(7), radius: 500, crs: 'WGS84' },
  }), '查附近事件');
  console.log(`  起点 500 米内：${near.map((e) => `#${e.id} ${e.typeCode} ${e.status} 严重度${e.severity}`).join('，')}`);
  save();
  const dump = snapshotDb('t6-seed');
  writeFileSync(dump.replace(/\.dump$/, '.json'), JSON.stringify({ demoNow: await demoNow(), state }, null, 2));
  console.log(`  快照 ${dump}`);
}

// ---------- 鸿蒙应用 ----------
/** 首页的大按钮（BigAction）：可点、标题完全一致的那个。 */
const inside = (b, x, y) => x >= b.x && x <= b.x + b.w && y >= b.y && y <= b.y + b.h;
/** 首页的大按钮（BigAction）：标题是按钮里的一段 Text，按钮本身的 description 是说明（读屏提示）。返回按钮，text 换成标题。 */
function bigAction(nodes, title) {
  const label = nodes.find((n) => n.text === title);
  if (!label) return null;
  const hits = nodes.filter((n) => n.clickable && inside(n.box, label.cx, label.cy));
  if (!hits.length) return null;
  const b = hits.reduce((a, c) => (a.area <= c.area ? a : c));
  return { ...b, text: title };
}
async function findBigAction(title, timeoutMs = 10000) {
  const start = Date.now();
  for (;;) {
    const n = bigAction(await layout(), title);
    if (n) return n;
    if (Date.now() - start > timeoutMs) throw new Error(`首页没有“${title}”`);
    await sleep(300);
  }
}

async function openApp() {
  await stopApp();
  await sleep(800);
  await startApp();
  await find('开始出行');
  await sleep(1200);
}

/** 等某条 text 事件出现（take.watch 记的）。 */
async function waitText(take, key, re, timeoutMs = 60000) {
  const start = Date.now();
  for (;;) {
    const e = take.events.find((x) => x.kind === 'text' && x.key === key && re.test(x.text) && x.t * 1000 >= start - 60000 && !x.used);
    if (e) {
      e.used = true;
      return e;
    }
    if (Date.now() - start > timeoutMs) throw new Error(`等不到 ${key} ${re}`);
    await sleep(100);
  }
}

// ---------- H5（志愿者） ----------
const H5_VIEW = { width: 390, height: 844, dpr: 2.5, mobile: true };
const BTN = 'uni-button, button, .wd-button';

async function h5Login(p, user) {
  await p.goto(`${H5}/#/pages/login/login`);
  await p.eval('localStorage.clear(); sessionStorage.clear(); true');
  await p.goto(`${H5}/#/pages/login/login`);
  await p.waitFor('document.querySelector("input[type=password]")', 'H5 登录页');
  await p.click('input:not([type=password])', undefined, { after: 50 });
  await p.s('Input.insertText', { text: user });
  await p.click('input[type=password]', undefined, { after: 50 });
  await p.s('Input.insertText', { text: PASSWORD });
  await p.click(BTN, '登录', { after: 100 });
  await p.waitFor('!location.hash.includes("pages/login")', `${user} 登录后跳转`);
  await p.idle();
}

/** 志愿者在求助人（回放轨迹起点）西北方向 d 米处，沿直线走近。 */
const towards = (d) => at(-0.6 * d, 0.8 * d);

/** 桌面上本应用的“呼叫志愿者”卡片（在屏幕上的那一个）；不在当前页就往右翻。 */
async function cardButton() {
  await shell('uitest uiInput keyEvent Home');
  await sleep(1200);
  for (let i = 0; i < 4; i++) {
    const n = pick(await layout(), (x) => x.type === 'Button' && x.text === '呼叫志愿者' && x.bundle !== APP && x.box.x >= 0 && x.box.x + x.box.w <= 1320);
    if (n) return n;
    await shell('uitest uiInput swipe 1100 1500 200 1500 2000');
    await sleep(1000);
  }
  throw new Error('桌面上找不到“呼叫志愿者”卡片');
}

const takes = {
  /** S48–S49：应用首页；读屏朗读文本（大按钮的标题和说明）。 */
  async 't6-home'() {
    await openApp();
    const take = new HmTake('t6-home');
    await take.start();
    take.mark('index');
    const nodes = await layout();
    for (const title of ['开始出行', '盲道引导', '红绿灯辅助', '呼叫志愿者', '重复播报']) {
      const n = bigAction(nodes, title);
      if (!n) throw new Error(`首页没有“${title}”`);
      take.log('a11y', { box: n.box, text: title, desc: n.desc });
    }
    console.log(`  读屏文本：${take.events.filter((e) => e.kind === 'a11y').map((e) => `${e.text}｜${e.desc}`).join('；')}`);
    await sleep(7000);
    await take.stop();
  },

  /** S50–S54：开始出行（轨迹回放）→ 30 米、10 米两级提醒 → 危险提醒 → 锁屏常驻通知。 */
  async 't6-travel'() {
    await openApp();
    const take = new HmTake('t6-travel');
    await take.start();
    take.mark('index');
    await sleep(1000);
    await take.tap(await findBigAction('开始出行'), { label: '开始出行' });
    await find('最近一次提醒');
    take.mark('travel-page');
    const stopWatch = take.watch([
      { key: 'coords', redact: true, find: (ns) => ns.find((n) => /^位置 \d/.test(n.text)) },
      { key: 'alert', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && (n.text === '暂无' || /^(注意，|危险：)|前方约/.test(n.text))) },
      { key: 'hazards', find: (ns) => ns.find((n) => n.text.startsWith('附近 500 米内')) },
      { key: 'lock', find: (ns) => ns.find((n) => n.text.startsWith('锁屏提示')) },
      { key: 'haptic', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && n.text.includes('波形条')) },
      { key: 'notice', find: (ns) => ns.find((n) => n.bundle !== APP && /请停下|前方约|注意，|暂无障碍/.test(n.text)) },
      { key: 'locktitle', find: (ns) => ns.find((n) => n.bundle !== APP && n.text.includes('出行中')) },
    ]);
    try {
      await sleep(1500);
      const startAt = await take.tap(await find((n) => n.type === 'Button' && n.text === '开始出行'), { label: '开始出行' });
      take.mark('start', { x: startAt.cx, y: startAt.cy });
      // 附近事件要先拉到（应用里的登录过期时这里会失败：先在设置页重新登录 assisted1）
      await waitText(take, 'hazards', /附近 500 米内有 3 个障碍事件/, 8000);
      take.mark('hazards');
      await waitText(take, 'alert', /前方约/, 20000);
      take.mark('far');
      // 波形条（Waveform）的位置：提醒文字和“不支持振动”说明之间
      const ns = await layout();
      const wave = ns.filter((n) => n.bundle === APP && (n.desc.startsWith('振动：') || n.text.startsWith('振动：')));
      if (wave.length) take.log('box', { key: 'wave', box: wave[0].box, text: wave[0].desc || wave[0].text });
      else console.log('  没找到波形条控件');
      await waitText(take, 'alert', /^注意，/, 30000);
      take.mark('near');
      await waitText(take, 'alert', /^危险：/, 15000);
      take.mark('danger');
      await sleep(3500);
      await take.key('Power');
      take.mark('screen-off');
      await sleep(2000);
      await take.key('Power');
      take.mark('lock-screen');
      await waitText(take, 'notice', /10 米，请停下|9 米，请停下|11 米，请停下/, 40000).catch((e) => console.log(`  ${e.message}`));
      take.mark('lock-update');
      // 锁屏通知很小，录屏分辨率看不清：另截一张原生分辨率的，合成时推近用
      await snapshot(join(take.dir, 'lock-hd.jpeg'));
      take.log('still', { file: 'lock-hd.jpeg' });
      const capsule = pick(await layout(), (n) => n.bundle !== APP && n.text.includes('出行中'));
      if (capsule) take.log('box', { key: 'notice', box: capsule.box });
      await sleep(2500);
    } finally {
      await stopWatch();
    }
    await take.stop();
    const texts = take.events.filter((e) => e.kind === 'text').map((e) => `${(e.t - take.t0).toFixed(1)}s ${e.key}: ${e.text}`);
    console.log(texts.join('\n'));
    // 收尾（不录）：解锁、结束出行
    await shell('uitest uiInput swipe 660 2500 660 900 3000');
    await sleep(1500);
    const stopBtn = pick(await layout(), (n) => n.type === 'Button' && n.text === '结束出行');
    if (stopBtn) await shell(`uitest uiInput click ${stopBtn.cx} ${stopBtn.cy}`);
  },
  /**
   * S55–S57：桌面卡片一键呼叫 → 3 秒倒计时 → 发出求助；志愿者小周（H5，同时录）收到推送、接单；
   * 之后每次共享位置就往前走一段（250 → 160 → 75 → 35 → 12 米），鸿蒙端越过 200 / 100 / 50 / 20 米各报一次距离，15 米内到达。
   */
  async 't6-help'() {
    const browser = await launch({ port: 19353, ...H5_VIEW });
    const phone = await Page.open(browser.cdp, { ...H5_VIEW, name: 'h5' });
    const shares = [];
    browser.cdp.listeners.add((m) => {
      if (m.sessionId === phone.sessionId && m.method === 'Network.responseReceived' && /help-requests\/\d+\/location/.test(m.params.response.url)) shares.push(Date.now());
    });
    let take;
    let stopWatch = async () => {};
    try {
      // 志愿者先上线（不录）
      await phone.geolocate(H5, towards(250));
      await h5Login(phone, 'volunteer1');
      await phone.goto(`${H5}/#/pages/volunteer/home`);
      await phone.waitText('上线接单');
      await phone.click(BTN, '上线接单', { after: 300 });
      await phone.waitText('在线中');
      await phone.waitText('推送已连接', 15000);
      await phone.idle();
      // 鸿蒙：应用先关掉，从桌面卡片冷启动
      await stopApp();
      const card = await cardButton();
      take = new HmTake('t6-help');
      await take.start();
      await snapshot(join(take.dir, 'desktop-hd.jpeg'));
      take.log('still', { file: 'desktop-hd.jpeg' });
      take.log('box', { key: 'card', box: card.box });
      await phone.startRec('t6-help-h5');
      take.mark('desktop');
      await sleep(1500);
      await take.tap(card, { label: '呼叫志愿者' });
      take.mark('card-tap');
      stopWatch = take.watch([
        { key: 'state', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /秒后发出求助|正在发出|已通知附近|已接单|已到达|求助没有发出|服务已结束/.test(n.text)) },
        { key: 'distance', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /· 距离约 \d+ 米/.test(n.text)) },
      ]);
      await waitText(take, 'state', /秒后发出求助/, 15000);
      take.mark('countdown');
      await waitText(take, 'state', /已通知附近/, 20000);
      take.mark('broadcast');
      await phone.waitFor('!!document.querySelector(".card.incoming")', '志愿者收到求助', 20000);
      phone.mark('h5-new');
      take.mark('h5-new');
      await phone.focus('.card.incoming', undefined, '附近的求助');
      await sleep(1800);
      await phone.click('.card.incoming uni-button, .card.incoming button', '接单', { after: 300 });
      phone.mark('accept');
      take.mark('accept');
      await waitText(take, 'state', /已接单/, 15000);
      take.mark('accepted');
      await phone.focus('.card.active', undefined, '正在帮助');
      for (const d of [160, 75, 35, 12]) {
        const seen = shares.length;
        const t = Date.now();
        while (shares.length === seen && Date.now() - t < 12000) await sleep(50);
        if (shares.length === seen) throw new Error('志愿者没有共享位置');
        await phone.geolocate(H5, towards(d));
        take.mark('move', { d });
      }
      await waitText(take, 'state', /已到达/, 20000);
      take.mark('arrived');
      phone.mark('arrived');
      await sleep(3000);
      await stopWatch();
      await take.stop();
      const rec = await phone.stopRec();
      const out = encodeTake(rec);
      console.log(`  ✓ ${rec.name}：${rec.frames.length} 帧 → ${out}`);
      console.log(take.events.filter((e) => e.kind === 'text').map((e) => `${(e.t - take.t0).toFixed(1)}s ${e.key}: ${e.text}`).join('\n'));
      // 收尾（不录）：结束服务、下线
      await phone.click(BTN, '结束服务', { after: 800 }).catch(() => undefined);
      await phone.click(BTN, '下线', { after: 800 }).catch(() => undefined);
    } catch (e) {
      await stopWatch();
      if (phone.rec) await phone.stopRec().catch(() => undefined);
      const shot = await phone.s('Page.captureScreenshot', { format: 'jpeg', quality: 70 }).catch(() => null);
      if (shot) writeFileSync('build/demo-video/takes/failed-t6-help-h5.jpg', Buffer.from(shot.data, 'base64'));
      throw e;
    } finally {
      await phone.close().catch(() => undefined);
      await browser.close();
    }
  },
  /** S58–S59：盲道引导，回放队员实拍的夜间视频（向右走偏），本机分割模型识别，走偏时提醒。 */
  async 't6-tactile'() {
    await openApp();
    const take = new HmTake('t6-tactile');
    await take.start();
    take.mark('index');
    await sleep(800);
    await take.tap(await findBigAction('盲道引导'), { label: '盲道引导' });
    await find('开始引导');
    take.mark('page');
    await sleep(800);
    // 选中的选项前面有“✓ ”：没选中才点
    for (const [label, test] of [['回放：夜间', (t) => t.startsWith('回放：夜间')], ['分割模型', (t) => t === '分割模型']]) {
      const n = await find((x) => x.bundle === APP && x.type === 'Button' && test(x.text.replace(/^✓ /, '')));
      if (!n.text.startsWith('✓')) await take.tap(n, { label });
    }
    await sleep(600);
    const stopWatch = take.watch([
      { key: 'state', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /^(在盲道上|偏左|偏右|没看到盲道|还没开始|对准)/.test(n.text)) },
      { key: 'prompt', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && n.text.startsWith('最近一次提示')) },
      { key: 'frame', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /^第 [\d.]+ 秒/.test(n.text)) },
    ]);
    try {
      await take.tap(await find((n) => n.bundle === APP && n.type === 'Button' && n.text === '开始引导'), { label: '开始引导' });
      take.mark('start');
      await waitText(take, 'prompt', /偏左|偏右/, 70000);
      take.mark('drift');
      await sleep(5000);
    } finally {
      await stopWatch();
    }
    const preview = pick(await layout(), (n) => n.bundle === APP && n.type === 'Image');
    if (preview) take.log('box', { key: 'preview', box: preview.box });
    await take.stop();
    console.log(take.events.filter((e) => e.kind === 'text' && e.key !== 'frame').map((e) => `${(e.t - take.t0).toFixed(1)}s ${e.key}: ${e.text}`).join('\n'));
    const stopBtn = pick(await layout(), (n) => n.type === 'Button' && n.text === '结束引导');
    if (stopBtn) await shell(`uitest uiInput click ${stopBtn.cx} ${stopBtn.cy}`);
  },

  /** S60：红绿灯辅助，回放公开数据集照片拼接（红 → 绿 → 无灯）；只在灯色变化时提醒，都带“仅供参考”。 */
  async 't6-light'() {
    await openApp();
    const take = new HmTake('t6-light');
    await take.start();
    take.mark('index');
    await sleep(800);
    await take.tap(await findBigAction('红绿灯辅助'), { label: '红绿灯辅助' });
    await find('红绿灯辅助');
    await sleep(1500);
    take.mark('page');
    const ack = pick(await layout(), (n) => n.bundle === APP && n.type === 'Button' && n.text === '我知道了');
    if (ack) {
      const disclaimer = pick(await layout(), (n) => n.bundle === APP && n.text.startsWith('红绿灯辅助只是参考'));
      if (disclaimer) take.log('box', { key: 'disclaimer', box: disclaimer.box, text: disclaimer.text });
      await sleep(2500);
      await take.tap(ack, { label: '我知道了' });
      take.mark('ack');
      await sleep(1000);
    } else {
      console.log('  免责声明以前已经确认过，这次不显示');
    }
    const clip = pick(await layout(), (n) => n.bundle === APP && n.type === 'Button' && n.text.replace(/^✓ /, '').startsWith('回放：PTL'));
    if (clip && !clip.text.startsWith('✓')) await take.tap(clip, { label: '回放：PTL' });
    const stopWatch = take.watch([
      { key: 'state', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /^(红灯|绿灯|看不清|没有信号灯|还没开始|识别中|没看到)/.test(n.text)) },
      { key: 'alert', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && n.text.startsWith('最近一次提醒')) },
      { key: 'frame', find: (ns) => ns.find((n) => n.bundle === APP && n.type === 'Text' && /^(第 [\d.]+ 秒|回放结束)/.test(n.text)) },
    ]);
    try {
      await take.tap(await find((n) => n.bundle === APP && n.type === 'Button' && n.text === '开始红绿灯辅助'), { label: '开始红绿灯辅助' });
      take.mark('start');
      await waitText(take, 'alert', /红灯/, 20000);
      take.mark('red');
      await waitText(take, 'alert', /绿灯/, 25000);
      take.mark('green');
      await waitText(take, 'frame', /回放结束/, 25000).catch(() => undefined);
      take.mark('end');
      await sleep(2500);
    } finally {
      await stopWatch();
    }
    const note = pick(await layout(), (n) => n.bundle === APP && n.text.startsWith('只在灯色变化时提醒'));
    if (note) take.log('box', { key: 'note', box: note.box, text: note.text });
    await take.stop();
    console.log(take.events.filter((e) => e.kind === 'text' && e.key !== 'frame').map((e) => `${(e.t - take.t0).toFixed(1)}s ${e.key}: ${e.text}`).join('\n'));
  },
};

const want = process.argv.slice(2);
if (want[0] === 'seed') {
  await seed();
} else {
  if (!want.length || want.some((t) => !takes[t])) {
    console.error(`用法：node docs/report/video/capture/record-hm.mjs seed | <${Object.keys(takes).join('|')}>...`);
    process.exit(2);
  }
  for (const name of want) {
    console.log(`录 ${name}`);
    await takes[name]();
  }
  process.exit(0);
}
