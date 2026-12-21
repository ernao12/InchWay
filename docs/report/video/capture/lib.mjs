// 演示视频录屏库：无头 Chrome + DevTools 协议，Page.startScreencast 逐帧录制。
//
// - 鼠标、点按、输入、滚动都按真实事件发给页面（悬停效果是真的），同时记进 events.json；
//   无头浏览器没有光标，合成时按 events.json 画光标、点击涟漪，并据 focus/mark 事件推拉镜头、对口播。
// - 帧带浏览器给的时间戳，结束后用 ffmpeg 按真实间隔拼成恒定 60 帧的 MP4（静止时浏览器不出新帧）。
// - 只录测试库那套（后端 18090、Web 15183、H5 15184）。
import { spawn, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { sleep } from '../../tools/common.mjs';

export const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe';
export const TAKES = resolve('build/demo-video/takes');

class Cdp {
  constructor(ws) {
    this.ws = ws;
    this.seq = 0;
    this.pending = new Map();
    this.listeners = new Set();
    ws.addEventListener('message', (m) => {
      const msg = JSON.parse(m.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { ok, fail, method } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) fail(new Error(`${method}：${msg.error.message}`));
        else ok(msg.result);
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

/** 起一个无头 Chrome。整个浏览器按 dpr 倍像素渲染（录屏帧才是高清的），所以 Web 和手机各起一个。 */
export async function launch({ port, dpr, width, height }) {
  const profile = mkdtempSync(join(tmpdir(), 'inchway-video-'));
  const proc = spawn(CHROME, [
    '--headless=new', `--remote-debugging-port=${port}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--no-default-browser-check', '--hide-scrollbars', '--lang=zh-CN',
    '--enable-unsafe-swiftshader', `--force-device-scale-factor=${dpr}`, `--window-size=${width},${height}`,
    '--disable-features=Translate,MediaRouter,CalculateNativeWinOcclusion', '--font-render-hinting=none',
    // 不要把没有焦点的页面当成后台页面限流（否则页面不重绘，录屏就不出帧）
    '--disable-background-timer-throttling', '--disable-renderer-backgrounding', '--disable-backgrounding-occluded-windows',
    'about:blank',
  ], { stdio: 'ignore' });
  let info;
  for (let i = 0; i < 60 && !info; i++) {
    await sleep(200);
    info = await fetch(`http://127.0.0.1:${port}/json/version`).then((r) => r.json()).catch(() => null);
  }
  if (!info) throw new Error('Chrome 没有启动');
  const ws = new WebSocket(info.webSocketDebuggerUrl);
  await new Promise((ok, fail) => { ws.onopen = ok; ws.onerror = fail; });
  return {
    cdp: new Cdp(ws),
    close: async () => { ws.close(); proc.kill(); await sleep(600); rmSync(profile, { recursive: true, force: true }); },
  };
}

const ease = (u) => (u < 0.5 ? 4 * u * u * u : 1 - (-2 * u + 2) ** 3 / 2);

export class Page {
  /** isolated：单独的浏览器上下文（存储不共享），同一个前端可以同时登录两个账号。 */
  static async open(cdp, { width, height, dpr, mobile = false, name, isolated = false }) {
    const browserContextId = isolated ? (await cdp.send('Target.createBrowserContext', { disposeOnDetach: true })).browserContextId : undefined;
    const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank', ...(browserContextId ? { browserContextId } : {}) });
    const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true });
    const p = new Page(cdp, sessionId, targetId, { width, height, dpr, mobile, name });
    p.browserContextId = browserContextId;
    await p.s('Page.enable');
    await p.s('Runtime.enable');
    await p.s('Network.enable');
    await p.s('Page.setInterceptFileChooserDialog', { enabled: true });
    await p.s('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: dpr, mobile });
    // 当成前台、有焦点的页面：一直正常重绘
    await p.s('Emulation.setFocusEmulationEnabled', { enabled: true });
    await p.s('Page.bringToFront');
    if (mobile) {
      await p.s('Emulation.setUserAgentOverride', {
        userAgent: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36',
      });
    }
    return p;
  }

  constructor(cdp, sessionId, targetId, view) {
    this.cdp = cdp;
    this.sessionId = sessionId;
    this.targetId = targetId;
    this.view = view;
    this.inflight = new Set();
    this.fileChooser = null;
    this.cursor = { x: view.width * 0.62, y: view.height * 0.72 };
    this.rec = null;
    cdp.listeners.add((m) => {
      if (m.sessionId !== sessionId) return;
      if (m.method === 'Network.requestWillBeSent') this.inflight.add(m.params.requestId);
      if (m.method === 'Network.loadingFinished' || m.method === 'Network.loadingFailed') this.inflight.delete(m.params.requestId);
      if (m.method === 'Page.fileChooserOpened') this.fileChooser = m.params;
      if (m.method === 'Page.screencastFrame') this.onFrame(m.params);
      if (m.method === 'Runtime.exceptionThrown') {
        console.log(`  [${view.name}] 页面异常：${m.params.exceptionDetails?.exception?.description?.split('\n')[0] ?? m.params.exceptionDetails?.text}`);
      }
    });
  }

  s(method, params) { return this.cdp.send(method, params, this.sessionId); }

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

  /** 等网络安静 quietMs（地图瓦片会零星加载，最多等 maxMs）。 */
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
      await sleep(150);
    }
    throw new Error(`[${this.view.name}] 等不到：${what}`);
  }

  waitText(text, timeoutMs = 15000) {
    return this.waitFor(`document.body.innerText.includes(${JSON.stringify(text)})`, `文字“${text}”`, timeoutMs);
  }

  /** 找可见、文字（或属性）匹配的元素里面积最小的一个，返回它的方框（视口坐标）。不滚动页面。 */
  async box(selector, text) {
    return this.eval(`(() => {
      const want = ${JSON.stringify(text ?? null)};
      let best = null;
      for (const el of document.querySelectorAll(${JSON.stringify(selector)})) {
        const r = el.getBoundingClientRect();
        if (r.width === 0 || r.height === 0) continue;
        const st = getComputedStyle(el);
        if (st.visibility === 'hidden' || st.display === 'none') continue;
        const txt = (el instanceof SVGElement ? el.textContent : el.innerText) || el.value || el.getAttribute('placeholder') || el.getAttribute('aria-label') || '';
        // 文字以 = 开头表示整段相等（“同意”和“不同意”这种）
        if (want !== null && !(want.startsWith('=') ? txt.trim() === want.slice(1) : txt.includes(want))) continue;
        // 优先选在视口里的（地图上同类的标记可能有好几个），其次面积最小的
        const on = r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth ? 1 : 0;
        if (!best || on > best.on || (on === best.on && r.width * r.height < best.area)) best = { r, on, area: r.width * r.height };
      }
      return best && { x: best.r.left, y: best.r.top, w: best.r.width, h: best.r.height };
    })()`);
  }

  async findBox(selector, text, timeoutMs = 10000) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
      const b = await this.box(selector, text);
      if (b) return b;
      await sleep(150);
    }
    throw new Error(`[${this.view.name}] 找不到：${selector} ${text ?? ''}`);
  }

  /** 元素在视口外时，用滚轮平滑地滚过去（画面上看得到滚动），返回滚好后的方框。 */
  async reveal(selector, text, margin = 90) {
    let b = await this.findBox(selector, text);
    for (let i = 0; i < 8; i++) {
      const top = margin, bottom = this.view.height - margin;
      if (b.y >= top && b.y + b.h <= bottom) return b;
      // 完全在视口里、只是贴边时，不为了留边距硬滚
      if (b.y >= 0 && b.y + b.h <= this.view.height && i > 0) return b;
      const dy = b.y < top ? b.y - top - 40 : Math.min(b.y + b.h - bottom + 60, this.view.height * 0.7);
      await this.scrollBy(dy, { selector, text });
      const next = await this.findBox(selector, text);
      if (Math.abs(next.y - b.y) < 2) return next; // 滚不动了
      b = next;
    }
    return b;
  }

  log(kind, data = {}) {
    if (this.rec) this.rec.events.push({ t: Date.now() / 1000, kind, ...data });
  }

  /** 合成用的标记：口播里的某个词对准这一刻。 */
  mark(name, data = {}) { this.log('mark', { name, ...data }); }

  /** 合成用的镜头提示：把这个方框推近、加聚光框。 */
  async focus(selector, text, label) {
    const b = await this.findBox(selector, text);
    this.log('focus', { box: b, label: label ?? text ?? selector });
    return b;
  }

  /** 平滑移动鼠标：缓入缓出、略带弧度，每 16 毫秒发一次 mouseMoved，轨迹记进日志。 */
  async moveTo(x, y, ms) {
    const from = { ...this.cursor };
    const dist = Math.hypot(x - from.x, y - from.y);
    if (dist < 2) return;
    const total = ms ?? Math.min(900, 280 + dist * 0.55);
    const steps = Math.max(6, Math.round(total / 16));
    // 垂直方向的小弧度，看起来像手在移动
    const bend = Math.min(60, dist * 0.12) * (from.x < x ? 1 : -1);
    const nx = -(y - from.y) / dist, ny = (x - from.x) / dist;
    for (let i = 1; i <= steps; i++) {
      const u = ease(i / steps);
      const arc = Math.sin(Math.PI * u) * bend;
      const px = from.x + (x - from.x) * u + nx * arc;
      const py = from.y + (y - from.y) * u + ny * arc;
      await this.s('Input.dispatchMouseEvent', { type: 'mouseMoved', x: px, y: py });
      this.log('move', { x: px, y: py });
      await sleep(16);
    }
    this.cursor = { x, y };
  }

  /** 点一个元素：先平滑移过去，停一下再按下、抬起。 */
  async click(selector, text, { dwell = 180, after = 350, offset } = {}) {
    let b = await this.reveal(selector, text);
    let x = b.x + (offset?.x ?? b.w / 2), y = b.y + (offset?.y ?? b.h / 2);
    await this.moveTo(x, y);
    // 移动期间页面可能还在滚动或重排：再量一次，偏了就补一小段
    const again = await this.box(selector, text);
    if (again && Math.hypot(again.x - b.x, again.y - b.y) > 2) {
      b = again;
      x = b.x + (offset?.x ?? b.w / 2);
      y = b.y + (offset?.y ?? b.h / 2);
      await this.moveTo(x, y, 140);
    }
    await sleep(dwell);
    await this.s('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount: 1 });
    this.log('down', { x, y });
    await sleep(70);
    await this.s('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 });
    this.log('click', { x, y, box: b, label: text ?? selector });
    await sleep(after);
    return b;
  }

  async clickAt(x, y, { dwell = 150, after = 300 } = {}) {
    await this.moveTo(x, y);
    await sleep(dwell);
    await this.s('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount: 1 });
    this.log('down', { x, y });
    await sleep(70);
    await this.s('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 });
    this.log('click', { x, y });
    await sleep(after);
  }

  /** 像人一样逐字输入（先点输入框）。 */
  async type(selector, text, { cps = 9, label } = {}) {
    await this.click(selector, label);
    await this.eval('(() => { const el = document.activeElement; if (el && "value" in el) el.select?.(); return true; })()');
    for (const ch of text) {
      await this.s('Input.insertText', { text: ch });
      this.log('type', { ch });
      await sleep(1000 / cps + Math.random() * 60);
    }
    await sleep(200);
  }

  /** 平滑滚动：分成若干小步的滚轮事件。 */
  async wheel(dy, { at, ms = 600 } = {}) {
    const pos = at ?? this.cursor;
    if (at) await this.moveTo(at.x, at.y, 300);
    const steps = Math.max(6, Math.round(ms / 25));
    let done = 0;
    for (let i = 1; i <= steps; i++) {
      const target = Math.round(dy * ease(i / steps));
      const d = target - done;
      done = target;
      if (d) await this.s('Input.dispatchMouseEvent', { type: 'mouseWheel', x: pos.x, y: pos.y, deltaX: 0, deltaY: d });
      await sleep(25);
    }
    this.log('scroll', { dy });
    await this.settle();
  }

  /**
   * 页面平滑滚动（不用滚轮：滚轮落在地图上会变成缩放地图）。手机上记成一次上滑手势，合成时画手指轨迹。
   */
  async scrollBy(dy, target) {
    const from = { x: this.view.width / 2, y: this.view.height * (dy > 0 ? 0.68 : 0.32) };
    this.log(this.view.mobile ? 'swipe' : 'scroll', { dy, from, to: { x: from.x, y: from.y - Math.sign(dy) * Math.min(Math.abs(dy), this.view.height * 0.4) } });
    // 滚哪个容器：目标元素最近的可滚动祖先；没有目标时，页面本身能滚就滚页面，否则滚面积最大的内层容器（管理端是 .el-main）
    await this.eval(`(() => {
      const scrollable = (e) => e.scrollHeight > e.clientHeight + 4 && /auto|scroll/.test(getComputedStyle(e).overflowY);
      let el = null;
      const t = ${JSON.stringify(target ?? null)};
      if (t) {
        for (const c of document.querySelectorAll(t.selector)) {
          const txt = c instanceof SVGElement ? c.textContent : c.innerText;
          if (t.text && !(txt || '').includes(t.text)) continue;
          for (let a = c.parentElement; a && a !== document.body; a = a.parentElement) if (scrollable(a)) { el = a; break; }
          break;
        }
      }
      if (!el && !(document.scrollingElement.scrollHeight > innerHeight + 4)) {
        el = [...document.querySelectorAll('*')].filter(scrollable).sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight)[0] ?? null;
      }
      (el ?? window).scrollBy({ top: ${Math.round(dy)}, behavior: 'smooth' });
      return true;
    })()`);
    await sleep(120);
    await this.settle();
  }

  /** 等滚动停下来（平滑滚动在最后一个滚轮事件之后还会动一会儿）。 */
  async settle(maxMs = 1500) {
    const read = () => this.eval('(() => { let s = window.scrollY; for (const el of document.querySelectorAll("*")) if (el.scrollTop) s += el.scrollTop * 1.0001; return s; })()');
    let last = await read();
    const start = Date.now();
    let stableSince = Date.now();
    while (Date.now() - start < maxMs) {
      await sleep(60);
      const now = await read();
      if (Math.abs(now - last) > 0.5) stableSince = Date.now();
      else if (Date.now() - stableSince > 180) return;
      last = now;
    }
  }

  async key(type, key, code, vk) {
    await this.s('Input.dispatchKeyEvent', {
      type, key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk, ...(type === 'keyDown' && key.length === 1 ? { text: key } : {}),
    });
  }

  async press(key, code, vk) {
    await this.key('keyDown', key, code, vk);
    this.log('key', { key });
    await sleep(60);
    await this.key('keyUp', key, code, vk);
  }

  async geolocate(origin, pt) {
    await this.cdp.send('Browser.grantPermissions', { origin, permissions: ['geolocation'], ...(this.browserContextId ? { browserContextId: this.browserContextId } : {}) });
    await this.s('Emulation.setGeolocationOverride', { latitude: pt.lat, longitude: pt.lng, accuracy: 6 });
  }

  /** 拦截选图对话框，塞进一张照片。 */
  async chooseFile(trigger, file) {
    this.fileChooser = null;
    await trigger();
    for (let i = 0; i < 40 && !this.fileChooser; i++) await sleep(150);
    if (!this.fileChooser) throw new Error(`[${this.view.name}] 没有弹出选图`);
    await this.s('DOM.setFileInputFiles', { files: [file], backendNodeId: this.fileChooser.backendNodeId });
    this.log('file', { file });
  }

  /** 页面上的经纬度文字打模糊（视频里不出现精确坐标）。之后页面重渲染会失效，录制中按需再调。 */
  async redactCoords() {
    return this.eval(`(() => {
      const re = /\\d{2,3}\\.\\d{4,}\\s*[,，]\\s*\\d{2}\\.\\d{4,}/;
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
      const hits = [];
      while (walker.nextNode()) if (re.test(walker.currentNode.nodeValue)) hits.push(walker.currentNode.parentElement);
      for (const el of hits) el.style.filter = 'blur(6px)';
      return hits.length;
    })()`);
  }

  /** 持续打码：页面每次重渲染后都重新给坐标文字加模糊。 */
  async keepRedacting() {
    await this.eval(`(() => {
      if (window.__redactObserver) return true;
      const re = /\\d{2,3}\\.\\d{4,}\\s*[,，]\\s*\\d{2}\\.\\d{4,}/;
      const run = () => {
        const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
        while (walker.nextNode()) if (re.test(walker.currentNode.nodeValue)) walker.currentNode.parentElement.style.filter = 'blur(6px)';
      };
      window.__redactObserver = new MutationObserver(run);
      window.__redactObserver.observe(document.body, { subtree: true, childList: true, characterData: true });
      run();
      return true;
    })()`);
  }

  async close() {
    await this.cdp.send('Target.closeTarget', { targetId: this.targetId });
  }

  // ---------- 录制 ----------
  async startRec(name) {
    const dir = join(TAKES, name);
    rmSync(dir, { recursive: true, force: true });
    mkdirSync(join(dir, 'frames'), { recursive: true });
    this.rec = { name, dir, frames: [], events: [], writes: [], t0: Date.now() / 1000 };
    const { width, height, dpr } = this.view;
    this.castParams = { format: 'jpeg', quality: 90, everyNthFrame: 1, maxWidth: Math.round(width * dpr), maxHeight: Math.round(height * dpr) };
    await this.s('Page.startScreencast', this.castParams);
    // 看门狗：H5 点“提交”以后录屏流会停住不出帧（页面其实在变）。超过 0.5 秒没有新帧就截一张图补上，并重启录屏流
    this.lastFrameAt = Date.now();
    this.watch = setInterval(() => this.watchdog(), 250);
    // 静止画面不出新帧：轻轻动一下鼠标，确保开头就有一帧
    await this.s('Input.dispatchMouseEvent', { type: 'mouseMoved', x: this.cursor.x, y: this.cursor.y });
    this.log('move', { ...this.cursor });
    await sleep(300);
  }

  onFrame({ data, metadata, sessionId }) {
    this.s('Page.screencastFrameAck', { sessionId }).catch(() => {});
    if (!this.rec) return;
    this.lastFrameAt = Date.now();
    this.addFrame(data, metadata.timestamp);
  }

  addFrame(data, t, via) {
    const rec = this.rec;
    const i = rec.frames.length + 1;
    const file = `${String(i).padStart(6, '0')}.jpg`;
    rec.frames.push({ file, t, ...(via ? { via } : {}) });
    rec.writes.push(Promise.resolve().then(() => writeFileSync(join(rec.dir, 'frames', file), Buffer.from(data, 'base64'))));
  }

  async watchdog() {
    if (!this.rec || this.watching || Date.now() - this.lastFrameAt < 500) return;
    this.watching = true;
    try {
      const t = Date.now() / 1000;
      const shot = await this.s('Page.captureScreenshot', { format: 'jpeg', quality: 90 });
      if (!this.rec) return;
      this.addFrame(shot.data, t, 'shot');
      this.rec.kicks = (this.rec.kicks ?? 0) + 1;
      await this.s('Page.stopScreencast');
      await this.s('Page.startScreencast', this.castParams);
    } catch {
      // 页面正在关闭之类，下一轮再说
    } finally {
      this.lastFrameAt = Date.now();
      this.watching = false;
    }
  }

  async stopRec() {
    await sleep(400);
    clearInterval(this.watch);
    while (this.watching) await sleep(50);
    await this.s('Page.stopScreencast');
    const rec = this.rec;
    this.rec = null;
    rec.frames.sort((a, b) => a.t - b.t);
    rec.t1 = Date.now() / 1000;
    await Promise.all(rec.writes);
    const { width, height, dpr, mobile, name } = this.view;
    writeFileSync(join(rec.dir, 'take.json'), JSON.stringify({
      name: rec.name, page: name, viewport: { width, height, dpr, mobile }, t0: rec.t0, t1: rec.t1,
      kicks: rec.kicks ?? 0, frames: rec.frames, events: rec.events,
    }, null, 1));
    return rec;
  }
}

/**
 * 把一条录屏的帧按真实时间间隔拼成恒定 60 帧的 MP4（NVENC，高码率，留给合成时推近用）。
 * 时间轴从 take.json 的 t0 到 t1：第一帧之前用第一帧补齐，最后一帧保持到 t1，视频里的时间 = 事件时间 − t0。
 */
export function encodeTake(rec, { t0, t1 } = {}) {
  const frames = rec.frames;
  if (!frames.length) throw new Error(`${rec.name} 一帧都没录到`);
  const start = t0 ?? rec.t0;
  const lines = ['ffconcat version 1.0'];
  let total = 0;
  for (let i = 0; i < frames.length; i++) {
    const begin = i === 0 ? start : frames[i].t;
    // 最后一帧一直保持到录制结束（画面静止时不出新帧）
    const end = i + 1 < frames.length ? frames[i + 1].t : (t1 ?? rec.t1 ?? frames[i].t + 0.5);
    const d = Math.max(0.001, end - begin);
    total += d;
    lines.push(`file 'frames/${frames[i].file}'`, `duration ${d.toFixed(4)}`);
  }
  lines.push(`file 'frames/${frames.at(-1).file}'`);
  writeFileSync(join(rec.dir, 'frames.ffconcat'), lines.join('\n'));
  const out = join(rec.dir, '..', `${rec.name}.mp4`);
  const r = spawnSync('ffmpeg', [
    '-v', 'error', '-y', '-f', 'concat', '-safe', '0', '-i', join(rec.dir, 'frames.ffconcat'),
    // 末尾重复的那一行会让 ffmpeg 把最后一段的时长再算一遍，用 -t 截到准确的总长
    '-vf', 'fps=60,pad=ceil(iw/2)*2:ceil(ih/2)*2,format=yuv420p', '-t', total.toFixed(4),
    '-c:v', 'h264_nvenc', '-preset', 'p6', '-rc', 'vbr', '-cq', '16', '-b:v', '0', '-g', '60', '-movflags', '+faststart', out,
  ], { stdio: 'inherit' });
  if (r.status !== 0) throw new Error(`编码 ${rec.name} 失败`);
  return out;
}
