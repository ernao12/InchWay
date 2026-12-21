#!/usr/bin/env node
// 报告第 8 章的界面截图：本机 Chrome 无头模式 + DevTools 协议，按真实操作登录、打开页面、截图。
//
// 前提：测试环境已启动——backend-testdb（18090）、web-admin-test（15183）、uniapp-h5-test（15184），
// 并已运行 seed_demo.mjs（点位和事件编号在 build/report-demo/state.json）。
// 登录用测试夹具里的演示密码，在页面的密码框里输入，不打印、不写文件。
//
// 用法（仓库根目录，Node 22+，不需要安装依赖）：
//   node docs/report/tools/screenshots.mjs [--only web|h5|名字,名字] [--out build/report-demo/shots]
//   TC-M02-21 的证据截图 h5-report-degraded 只在 --only 点名时截，后端要先换成 AI 不可用的配置。
// 截下来的原图放在不入库的 build/ 下，再由 compose_figures.py 拼成报告用的图（docs/report/images/ch8）。

import { spawn } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { client, fixturePassword, newKey, scenePhoto, sleep } from './common.mjs';

const args = process.argv.slice(2);
const argOf = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const OUT = resolve(argOf('--out') || 'build/report-demo/shots');
const ONLY = (argOf('--only') || '').split(',').filter(Boolean);
const WEB = 'http://localhost:15183';
const H5 = 'http://localhost:15184';
const CHROME = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const PORT = 9333;
const PASSWORD = fixturePassword();
const state = JSON.parse(readFileSync('build/report-demo/state.json', 'utf8'));
const api = client(state.base);

/** 受助者在车站附近发起一条求助（先结束自己进行中的那条）。 */
async function raiseHelp() {
  const tok = (await api('POST', '/auth/login', { json: { username: 'assisted1', password: PASSWORD } })).data.token;
  await api('PUT', '/me/consents/HELP', { token: tok, json: { policyVersion: 'v1' } }); // 发起求助要先单独同意（T-007）
  const cur = await api('GET', '/help-requests/current', { token: tok, query: { crs: 'GCJ02' } });
  if (cur.status === 200 && cur.data?.id) await api('POST', `/help-requests/${cur.data.id}/cancel`, { token: tok });
  const r = await api('POST', '/help-requests', {
    token: tok, headers: { 'Idempotency-Key': newKey() },
    json: { ...state.points.helper.gcj, crs: 'GCJ02', needType: 'FIND_ENTRANCE', note: '想找能坐轮椅进站的出入口' },
  });
  if (r.status !== 200) throw new Error(`发起求助失败：${r.status} ${r.code ?? ''}`);
}
const FAILED = resolve('build/report-demo');
mkdirSync(OUT, { recursive: true });
mkdirSync(FAILED, { recursive: true });

// ---------- DevTools 协议 ----------

class Cdp {
  constructor(ws) {
    this.ws = ws; this.seq = 0; this.pending = new Map(); this.listeners = new Set();
    ws.addEventListener('message', (m) => {
      const msg = JSON.parse(m.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { ok, fail, method } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) fail(new Error(`${method}：${msg.error.message}`)); else ok(msg.result);
      } else {
        for (const f of this.listeners) f(msg);
      }
    });
  }

  send(method, params = {}, sessionId) {
    const id = ++this.seq;
    this.ws.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }));
    return new Promise((ok, fail) => this.pending.set(id, { ok, fail, method }));
  }
}

async function launch() {
  const profile = mkdtempSync(join(tmpdir(), 'inchway-shots-'));
  const proc = spawn(CHROME, [
    '--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--no-default-browser-check', '--hide-scrollbars', '--lang=zh-CN',
    '--enable-unsafe-swiftshader', '--window-size=1440,900', 'about:blank',
  ], { stdio: 'ignore' });
  let info;
  for (let i = 0; i < 50 && !info; i++) {
    await sleep(200);
    info = await fetch(`http://127.0.0.1:${PORT}/json/version`).then((r) => r.json()).catch(() => null);
  }
  if (!info) throw new Error('Chrome 没有启动');
  const ws = new WebSocket(info.webSocketDebuggerUrl);
  await new Promise((ok, fail) => { ws.onopen = ok; ws.onerror = fail; });
  return { cdp: new Cdp(ws), close: async () => { ws.close(); proc.kill(); await sleep(500); rmSync(profile, { recursive: true, force: true }); } };
}

class Page {
  static async open(cdp, { width, height, dpr = 1, mobile = false }) {
    const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true });
    const p = new Page(cdp, sessionId, targetId);
    await p.s('Page.enable');
    await p.s('Runtime.enable');
    await p.s('Network.enable');
    await p.s('Page.setInterceptFileChooserDialog', { enabled: true });
    p.view = { width, height, dpr, mobile };
    await p.resize(height);
    if (mobile) {
      await p.s('Emulation.setUserAgentOverride', {
        userAgent: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36',
      });
    }
    return p;
  }

  constructor(cdp, sessionId, targetId) {
    this.cdp = cdp; this.sessionId = sessionId; this.targetId = targetId; this.inflight = new Set();
    this.fileChooser = null;
    cdp.listeners.add((m) => {
      if (m.sessionId !== sessionId) return;
      if (m.method === 'Network.requestWillBeSent') this.inflight.add(m.params.requestId);
      if (m.method === 'Network.loadingFinished' || m.method === 'Network.loadingFailed') this.inflight.delete(m.params.requestId);
      if (m.method === 'Page.fileChooserOpened') this.fileChooser = m.params;
      if (m.method === 'Runtime.exceptionThrown') console.log(`  页面异常：${m.params.exceptionDetails?.exception?.description?.split('\n')[0] ?? m.params.exceptionDetails?.text}`);
    });
  }

  s(method, params) { return this.cdp.send(method, params, this.sessionId); }

  async resize(height) {
    const { width, dpr, mobile } = this.view;
    await this.s('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: dpr, mobile });
  }

  async eval(expression) {
    const r = await this.s('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(`执行脚本出错：${r.exceptionDetails.exception?.description ?? r.exceptionDetails.text}`);
    return r.result.value;
  }

  async goto(url) {
    this.inflight.clear();
    await this.s('Page.navigate', { url });
    await this.idle();
  }

  /** 等网络安静 quietMs（地图瓦片会一直零星加载，最多等 maxMs）。 */
  async idle(quietMs = 800, maxMs = 12000) {
    const start = Date.now();
    let quietSince = Date.now();
    while (Date.now() - start < maxMs) {
      await sleep(100);
      if (this.inflight.size > 0) quietSince = Date.now();
      else if (Date.now() - quietSince >= quietMs) return;
    }
  }

  async waitFor(expr, what, timeoutMs = 15000) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
      if (await this.eval(`!!(${expr})`).catch(() => false)) return;
      await sleep(200);
    }
    throw new Error(`等不到：${what}`);
  }

  /** 找可见、文字（或属性）匹配的元素里面积最小的一个（最贴近文字的那层），返回它的中心点。 */
  async locate(selector, text) {
    return this.eval(`(() => {
      const want = ${JSON.stringify(text ?? null)};
      let best = null;
      for (const el of document.querySelectorAll(${JSON.stringify(selector)})) {
        const r = el.getBoundingClientRect();
        if (r.width === 0 || r.height === 0) continue;
        if (want !== null && !(el.innerText || el.value || el.getAttribute('placeholder') || '').includes(want)) continue;
        if (!best || r.width * r.height < best.area) best = { el, area: r.width * r.height };
      }
      if (!best) return null;
      best.el.scrollIntoView({ block: 'center' });
      const q = best.el.getBoundingClientRect();
      return { x: q.left + q.width / 2, y: q.top + q.height / 2 };
    })()`);
  }

  async click(selector, text) {
    let pt = null;
    for (let i = 0; i < 50 && !pt; i++) { pt = await this.locate(selector, text); if (!pt) await sleep(200); }
    if (!pt) throw new Error(`找不到可点的元素：${selector} ${text ?? ''}`);
    for (const type of ['mouseMoved', 'mousePressed', 'mouseReleased']) {
      await this.s('Input.dispatchMouseEvent', { type, x: pt.x, y: pt.y, button: 'left', clickCount: 1 });
    }
    await sleep(300);
  }

  async type(selector, text) {
    await this.click(selector);
    await this.eval(`(() => { const el = document.activeElement; if (el && 'value' in el) { el.select?.(); } })()`);
    await this.s('Input.insertText', { text });
    await sleep(200);
  }

  async geolocate(pt) {
    const origin = new URL(H5).origin;
    await this.cdp.send('Browser.grantPermissions', { origin, permissions: ['geolocation'] });
    await this.s('Emulation.setGeolocationOverride', { latitude: pt.lat, longitude: pt.lng, accuracy: 8 });
  }

  /** 页面上的经纬度文字打上模糊（报告里不放精确坐标）。 */
  async redactCoords() {
    await this.eval(`(() => {
      const re = /\\d{2,3}\\.\\d{4,}\\s*[,，]\\s*\\d{2}\\.\\d{4,}/;
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
      const hits = [];
      while (walker.nextNode()) if (re.test(walker.currentNode.nodeValue)) hits.push(walker.currentNode.parentElement);
      for (const el of hits) el.style.filter = 'blur(5px)';
      return hits.length;
    })()`);
  }

  async key(type, key, code, vk) {
    await this.s('Input.dispatchKeyEvent', { type, key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk, ...(type === 'keyDown' ? { text: key } : {}) });
  }

  async shot(name, { fullHeight = null, clipHeight = null, fit = false, dir = OUT } = {}) {
    if (fit) {
      // 手机页面：视口拉到内容的高度（最多 2400），整页一张图
      await this.eval('window.scrollTo(0, 0); true');
      const h = await this.eval('Math.max(document.documentElement.scrollHeight, document.body.scrollHeight)');
      fullHeight = Math.min(2400, Math.max(this.view.height, Math.ceil(h)));
    }
    if (fullHeight) await this.resize(fullHeight);
    await sleep(fullHeight ? 1200 : 300);
    const clip = clipHeight ? { x: 0, y: 0, width: this.view.width, height: clipHeight, scale: 1 } : undefined;
    const { data } = await this.s('Page.captureScreenshot', { format: 'png', ...(clip ? { clip } : {}) });
    writeFileSync(join(dir, `${name}.png`), Buffer.from(data, 'base64'));
    if (fullHeight) await this.resize(this.view.height);
    console.log(`  ✓ ${name}.png`);
  }

  async close() { await this.cdp.send('Target.closeTarget', { targetId: this.targetId }); }
}

// ---------- Web 管理端 ----------

async function webLogin(p, username) {
  await p.goto(`${WEB}/login`);
  await p.eval('localStorage.clear(); sessionStorage.clear(); true');
  await p.goto(`${WEB}/login`);
  await p.waitFor('document.querySelector("input[type=password]")', '登录页');
  await p.type('input[autocomplete=username]', username);
  await p.type('input[type=password]', PASSWORD);
  await p.click('button[type=submit]');
  await p.waitFor('!location.pathname.startsWith("/login")', `${username} 登录后跳转`);
  await p.idle();
}

const mapReady = 'document.querySelector(".amap-layer, .amap-maps canvas, canvas.amap-layer")';

const webShots = {
  async 'web-login'(p) {
    await p.goto(`${WEB}/login`);
    await p.eval('localStorage.clear(); true');
    await p.goto(`${WEB}/login`);
    await p.waitFor('document.querySelector("input[type=password]")', '登录页');
    await p.shot('web-login');
  },
  async 'web-map'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/map`);
    await p.waitFor(mapReady, '高德地图');
    await p.idle(1500, 15000);
    await sleep(2500);
    await p.shot('web-map');
  },
  async 'web-event'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/events/${state.events.bikes}`);
    await p.waitFor('document.body.innerText.includes("可信度时间线")', '事件详情');
    await p.idle(1500, 15000);
    await sleep(1500);
    await p.redactCoords();
    await p.shot('web-event', { fullHeight: 1060 });
  },
  async 'web-orders'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/work-orders`);
    await p.waitFor('document.querySelector(".el-table__row")', '工单列表');
    await p.idle();
    await p.shot('web-orders', { clipHeight: 520 });
  },
  async 'web-order'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/work-orders/${state.orders.bikesClosed}`);
    await p.waitFor('document.body.innerText.includes("验收")', '工单详情');
    await p.idle(1500, 15000);
    await sleep(1500);
    await p.redactCoords();
    await p.shot('web-order', { fullHeight: 1300 });
  },
  async 'web-dashboard'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/dashboard`);
    await p.waitFor('document.body.innerText.includes("每天上报量")', '统计看板');
    await p.idle(1500, 15000);
    await p.click('label, button, .el-radio-button__inner', '近 7 天');
    await p.idle(1500, 15000);
    await sleep(2500);
    await p.shot('web-dashboard', { fullHeight: 1500 });
  },
  async 'web-volunteers'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/volunteers`);
    await p.idle();
    await sleep(800);
    await p.shot('web-volunteers', { clipHeight: 290 });
  },
  async 'web-network'(p) {
    await webLogin(p, 'operator');
    await p.goto(`${WEB}/network`);
    await p.waitFor(mapReady, '高德地图');
    await p.idle(1500, 15000);
    if (await p.eval('!!document.querySelector(".el-switch.is-checked")')) {
      await p.click('.el-switch__label, span', '标准地图');
      await p.idle(1500, 15000);
    }
    await sleep(2500);
    await p.shot('web-network');
  },
  async 'web-review'(p) {
    await webLogin(p, 'reviewer');
    await p.goto(`${WEB}/review`);
    await p.waitFor('document.body.innerText.includes("待复核队列") || document.querySelector("[aria-label=待复核队列]")', '复核工作台');
    await p.idle(1500, 15000);
    await sleep(2000);
    // 模拟 AI 不产生打码图：按住 V 看原图（示意照片；这一步会按设计记一条审计）
    await p.key('keyDown', 'v', 'KeyV', 86);
    await p.idle(1500, 10000);
    await sleep(1500);
    await p.shot('web-review');
    await p.key('keyUp', 'v', 'KeyV', 86);
  },
};

// ---------- UniApp H5 ----------

async function h5Login(p, username) {
  await p.goto(`${H5}/#/pages/login/login`);
  await p.eval('localStorage.clear(); sessionStorage.clear(); true');
  await p.goto(`${H5}/#/pages/login/login`);
  await p.waitFor('document.querySelector("input[type=password]")', 'H5 登录页');
  await p.type('input:not([type=password])', username);
  await p.type('input[type=password]', PASSWORD);
  await p.click('uni-button, button, .wd-button', '登录');
  await p.waitFor('!location.hash.includes("pages/login")', `${username} 登录后跳转`);
  await p.idle();
}

/** 在随手拍页面选一张合成的场景图并上传识别（拦截选图对话框）。 */
async function uploadPhoto(p, kind) {
  const photo = join(tmpdir(), 'inchway-demo-photo.png');
  writeFileSync(photo, scenePhoto(kind));
  p.fileChooser = null;
  await p.click('uni-button, button, .wd-button', '拍照');
  for (let i = 0; i < 30 && !p.fileChooser; i++) await sleep(200);
  if (!p.fileChooser) throw new Error('没有弹出选图');
  await p.s('DOM.setFileInputFiles', { files: [photo], backendNodeId: p.fileChooser.backendNodeId });
  await sleep(1000);
  const up = await p.locate('uni-button, button, .wd-button', '上传并识别');
  if (up) await p.click('uni-button, button, .wd-button', '上传并识别');
}

async function routeShot(p, profile, name, expect) {
  await p.geolocate(state.points.bikes.wgs);
  await h5Login(p, 'public1');
  await p.goto(`${H5}/#/pages/route/plan`);
  await p.waitFor('document.body.innerText.includes("出行方式")', '路线页');
  await p.idle();
  await p.click('uni-label, .wd-radio, uni-view, uni-text, span', profile);
  await p.click('uni-button, button, .wd-button', '我的位置');
  await p.waitFor('document.body.innerText.split("还没选").length < 3', '起点定位', 20000);
  await p.click('uni-button, button, .wd-button', '去花庄站');
  await p.click('uni-button, button, .wd-button', '规划路线');
  await p.waitFor(`document.body.innerText.includes(${JSON.stringify(expect)})`, '路线结果', 20000);
  await p.idle(1500, 15000);
  await sleep(2500);
  await p.shot(name, { fit: true });
}

const h5Shots = {
  async 'h5-login'(p) {
    await p.goto(`${H5}/#/pages/login/login`);
    await p.eval('localStorage.clear(); true');
    await p.goto(`${H5}/#/pages/login/login`);
    await p.waitFor('document.querySelector("input[type=password]")', 'H5 登录页');
    await sleep(500);
    await p.shot('h5-login');
  },
  async 'h5-index'(p) {
    await p.geolocate(state.points.helper.wgs);
    await h5Login(p, 'public1');
    await p.goto(`${H5}/#/pages/index/index`);
    await p.idle(1500, 15000);
    await p.click('uni-button, button, .wd-button', '定位，看看附近');
    await p.waitFor('document.querySelector(".amap-layer, .amap-maps canvas") && /生效|待确认/.test(document.body.innerText)', '附近障碍', 20000);
    await p.idle(1500, 15000);
    await sleep(3000);
    await p.shot('h5-index', { fit: true });
  },
  async 'h5-event'(p) {
    await p.geolocate(state.points.bikes.wgs);
    await h5Login(p, 'public2');
    await p.goto(`${H5}/#/pages/event/detail?id=${state.events.kerb}`);
    await p.waitFor('document.body.innerText.includes("它还在吗")', '事件详情');
    await p.idle(1500, 15000);
    await sleep(2500);
    await p.shot('h5-event', { fit: true });
  },
  async 'h5-report'(p) {
    await p.geolocate(state.points.bikes2.wgs);
    await h5Login(p, 'public2');
    await p.goto(`${H5}/#/pages/report/create`);
    await p.waitFor('document.body.innerText.includes("拍下障碍")', '随手拍');
    await p.idle(1500, 15000);
    await uploadPhoto(p, 'A01');
    await p.waitFor('document.body.innerText.includes("确认识别结果") && !document.body.innerText.includes("识别中")', 'AI 识别结果', 30000);
    await p.idle(1500, 15000);
    await sleep(2500);
    await p.shot('h5-report', { fit: true });
  },
  // TC-M02-21 的证据，只在 --only 点名时截：后端先换成降级测试的预览配置——backend-testdb-nopython
  // （Python 服务不通，走 Java 直连）或 backend-testdb-noai（都不通：识别失败后自己选类型，转人工复核）
  async 'h5-report-degraded'(p) {
    await p.geolocate(state.points.bikes2.wgs);
    await h5Login(p, 'public2');
    await p.goto(`${H5}/#/pages/report/create`);
    await p.waitFor('document.body.innerText.includes("拍下障碍")', '随手拍');
    await p.idle(1500, 15000);
    await uploadPhoto(p, 'A01');
    await p.waitFor('document.body.innerText.includes("确认识别结果") && !document.querySelector(".status")', 'AI 识别结果', 60000);
    await p.idle(1000, 10000);
    await p.shot('h5-report-degraded', { fit: true });
    if (await p.eval('document.body.innerText.includes("AI 暂时没有识别出来")')) {
      await p.click('uni-view, uni-text, span', '障碍类型');
      await sleep(800);
      await p.click('.wd-picker__action', '完成');
      await sleep(500);
    }
    await p.click('uni-button, button, .wd-button', '提交');
    await p.waitFor('document.body.innerText.includes("提交成功")', '提交结果', 20000);
    await p.idle(1000, 10000);
    await p.shot('h5-report-degraded-done', { fit: true });
  },
  async 'h5-mine'(p) {
    await h5Login(p, 'public1');
    await p.goto(`${H5}/#/pages/report/mine`);
    await p.idle(1500, 15000);
    await sleep(1500);
    await p.shot('h5-mine', { fit: true });
  },
  async 'h5-progress'(p) {
    // 第 1 天那条上报：走完了识别、融合、复核、工单、验收的全过程
    const tok = (await api('POST', '/auth/login', { json: { username: 'public1', password: PASSWORD } })).data.token;
    const mine = (await api('GET', '/reports/mine', { token: tok, query: { page: 1, size: 50 } })).data.records;
    const first = mine.reduce((a, b) => (Date.parse(a.createdAt) <= Date.parse(b.createdAt) ? a : b));
    await h5Login(p, 'public1');
    await p.goto(`${H5}/#/pages/report/detail?id=${first.id}`);
    await p.waitFor('document.body.innerText.includes("进度")', '上报进度');
    await p.idle(1500, 15000);
    await sleep(1500);
    await p.shot('h5-progress', { fit: true });
  },
  async 'h5-route'(p) {
    await routeShot(p, '视障', 'h5-route', '逐段说明');
  },
  async 'h5-route-wc'(p) {
    await routeShot(p, '手动轮椅', 'h5-route-wc', '走不通');
  },
  async 'h5-volunteer'(p) {
    await p.geolocate(state.points.volunteer.wgs);
    await h5Login(p, 'volunteer1');
    await p.goto(`${H5}/#/pages/volunteer/home`);
    await p.idle();
    await sleep(1500);
    const online = await p.locate('uni-button, button, .wd-button', '上线');
    if (online) await p.click('uni-button, button, .wd-button', '上线');
    await p.waitFor('document.body.innerText.includes("在线中")', '志愿者上线', 15000);
    await raiseHelp();
    await p.waitFor('document.body.innerText.includes("找出入口") && document.body.innerText.includes("接单")', '收到求助', 20000);
    await p.idle(1500, 15000);
    await sleep(1500);
    await p.shot('h5-volunteer', { fit: true });
  },
  // 单独同意（SEC-05，T-007）：没同意“残障状况与出行画像”时按视障画像规划，先弹同意框，点“同意”后才出路线
  async 'h5-consent'(p) {
    const tok = (await api('POST', '/auth/login', { json: { username: 'public2', password: PASSWORD } })).data.token;
    await api('DELETE', '/me/consents/PROFILE', { token: tok }); // 先撤回，保证会弹框
    await p.geolocate(state.points.bikes.wgs);
    await h5Login(p, 'public2');
    await p.goto(`${H5}/#/pages/route/plan`);
    await p.waitFor('document.body.innerText.includes("出行方式")', '路线页');
    await p.idle();
    await p.click('uni-label, .wd-radio, uni-view, uni-text, span', '视障');
    await p.click('uni-button, button, .wd-button', '我的位置');
    await p.waitFor('document.body.innerText.split("还没选").length < 3', '起点定位', 20000);
    await p.click('uni-button, button, .wd-button', '去花庄站');
    await p.click('uni-button, button, .wd-button', '规划路线');
    await p.waitFor('document.body.innerText.includes("撤回方式与后果")', '单独同意框', 15000);
    await sleep(800);
    await p.shot('h5-consent');
    await p.click('.dialog .actions > uni-button:last-child, .dialog .actions > button:last-child', '同意');
    await p.waitFor('document.body.innerText.includes("逐段说明")', '同意以后出路线', 20000);
    await p.idle(1000, 10000);
    await p.shot('h5-consent-granted', { fit: true });
  },
  // 首页“隐私与授权”：两项的状态、用途、涉及的信息和撤回后果；撤回要再确认一次
  async 'h5-privacy'(p) {
    await h5Login(p, 'public2');
    await p.goto(`${H5}/#/pages/privacy/consents`);
    await p.waitFor('document.body.innerText.includes("残障状况与出行画像")', '隐私与授权页');
    await p.idle(1000, 10000);
    await sleep(800);
    await p.shot('h5-privacy', { fit: true });
    if (await p.locate('uni-button, button, .wd-button', '撤回')) {
      await p.click('uni-button, button, .wd-button', '撤回');
      await p.waitFor('document.body.innerText.includes("确认撤回")', '撤回确认框');
      await sleep(500);
      await p.shot('h5-privacy-revoke');
      await p.click('uni-button, button, .wd-button, .uni-modal__btn', '确认撤回');
      await p.waitFor('document.body.innerText.includes("已撤回") && !document.body.innerText.includes("确认撤回")', '撤回以后');
    }
  },
};

// ---------- 主流程 ----------

// 这些只在 --only 点名时才截（要先换后端配置）
const OPT_IN = new Set(['h5-report-degraded']);
const want = (name) => (OPT_IN.has(name)
  ? ONLY.includes(name)
  : !ONLY.length || ONLY.includes(name) || ONLY.some((o) => name.startsWith(`${o}-`)));
const { cdp, close } = await launch();
let failed = 0;
try {
  for (const [group, shots, view] of [
    ['web', webShots, { width: 1440, height: 900, dpr: 1 }],
    ['h5', h5Shots, { width: 390, height: 844, dpr: 2, mobile: true }],
  ]) {
    for (const [name, fn] of Object.entries(shots)) {
      if (!want(name)) continue;
      console.log(`${group} ${name}`);
      const p = await Page.open(cdp, view);
      try { await fn(p); } catch (e) { failed++; console.log(`  ✗ ${e.message}`); await p.shot(`failed-${name}`, { dir: FAILED }).catch(() => {}); }
      await p.close();
    }
  }
} finally {
  await close();
}
process.exit(failed ? 1 : 0);
