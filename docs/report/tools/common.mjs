// 报告截图工具共用的小函数：读测试夹具里的演示密码、调接口、画示意照片。
// 只给 seed_demo.mjs 和 screenshots.mjs 用；密码只在内存里，不打印、不写文件。

import { readFileSync } from 'node:fs';
import { crc32, deflateSync } from 'node:zlib';
import { randomUUID } from 'node:crypto';

const FIXTURE = 'backend/inchway-server/src/test/java/com/inchway/server/support/AbstractDbTest.java';

/** 测试库演示账号的密码（测试夹具里的常量）。在仓库根目录运行。 */
export function fixturePassword() {
  const m = readFileSync(FIXTURE, 'utf8').match(/DEMO_PASSWORD = "([^"]+)"/);
  if (!m) throw new Error(`${FIXTURE} 里没找到 DEMO_PASSWORD`);
  return m[1];
}

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export function client(base) {
  const root = base.replace(/\/$/, '') + '/api/v1';
  return async function api(method, path, { token, json, form, headers = {}, query } = {}) {
    const url = new URL(root + path);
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
    return { status: res.status, code: parsed?.code, message: parsed?.message, data: parsed?.data };
  };
}

export const newKey = () => randomUUID();

// ---------- 示意照片：纯色块画的场景，不是实拍 ----------

function canvas(w, h, rgb) {
  const px = Buffer.alloc(w * h * 3);
  for (let i = 0; i < w * h; i++) px.set(rgb, i * 3);
  return { w, h, px };
}

function put(c, x, y, rgb) {
  if (x < 0 || y < 0 || x >= c.w || y >= c.h) return;
  c.px.set(rgb, (y * c.w + x) * 3);
}

function rect(c, x0, y0, x1, y1, rgb) {
  for (let y = Math.max(0, y0); y < Math.min(c.h, y1); y++) for (let x = Math.max(0, x0); x < Math.min(c.w, x1); x++) put(c, x, y, rgb);
}

function disc(c, cx, cy, r, rgb) {
  for (let y = cy - r; y <= cy + r; y++) for (let x = cx - r; x <= cx + r; x++) if ((x - cx) ** 2 + (y - cy) ** 2 <= r * r) put(c, x, y, rgb);
}

function ring(c, cx, cy, r, th, rgb) {
  for (let y = cy - r; y <= cy + r; y++) {
    for (let x = cx - r; x <= cx + r; x++) {
      const d = Math.hypot(x - cx, y - cy);
      if (d <= r && d >= r - th) put(c, x, y, rgb);
    }
  }
}

function line(c, x0, y0, x1, y1, th, rgb) {
  const n = Math.ceil(Math.hypot(x1 - x0, y1 - y0));
  for (let i = 0; i <= n; i++) disc(c, Math.round(x0 + ((x1 - x0) * i) / n), Math.round(y0 + ((y1 - y0) * i) / n), th >> 1, rgb);
}

function noise(c, amp) {
  for (let i = 0; i < c.px.length; i++) c.px[i] = Math.max(0, Math.min(255, c.px[i] + Math.round((Math.random() - 0.5) * 2 * amp)));
}

function encode(c) {
  const chunk = (type, data) => {
    const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
    const td = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td) >>> 0);
    return Buffer.concat([len, td, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(c.w, 0); ihdr.writeUInt32BE(c.h, 4); ihdr[8] = 8; ihdr[9] = 2;
  const raw = Buffer.alloc((c.w * 3 + 1) * c.h);
  for (let y = 0; y < c.h; y++) c.px.copy(raw, y * (c.w * 3 + 1) + 1, y * c.w * 3, (y + 1) * c.w * 3);
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr),
    chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

const GRAY = [198, 198, 193];
const SEAM = [178, 178, 172];
const YELLOW = [228, 186, 40];
const YELLOW_DARK = [200, 152, 22];

function pavement(c) {
  for (let y = 0; y < c.h; y += 60) rect(c, 0, y, c.w, y + 2, SEAM);
  for (let x = 0; x < c.w; x += 60) rect(c, x, 0, x + 2, c.h, SEAM);
}

function guideStrip(c, x0, x1) {
  rect(c, x0, 0, x1, c.h, YELLOW);
  for (let y = 6; y < c.h; y += 46) for (let x = x0 + 8; x < x1 - 8; x += 22) rect(c, x, y, x + 9, y + 36, YELLOW_DARK);
}

/** 按障碍类型画一张 480×360 的示意照片（PNG）；kind 为 FIXED 时画整改后的样子。 */
export function scenePhoto(kind) {
  const W = 480, H = 360;
  let c;
  switch (kind) {
    case 'A01': { // 盲道上停着一辆自行车
      c = canvas(W, H, GRAY); pavement(c); guideStrip(c, 200, 290);
      const R = [165, 255], F = [315, 255], C = [232, 258], S = [205, 178], Hd = [292, 170];
      ring(c, R[0], R[1], 52, 8, [38, 38, 38]); ring(c, F[0], F[1], 52, 8, [38, 38, 38]);
      const teal = [0, 140, 128];
      line(c, ...R, ...S, 8, teal); line(c, ...S, ...C, 8, teal); line(c, ...C, ...R, 8, teal);
      line(c, ...S, ...Hd, 8, teal); line(c, ...C, ...Hd, 8, teal); line(c, ...Hd, ...F, 8, teal);
      rect(c, 188, 166, 226, 176, [30, 30, 30]); line(c, 280, 160, 306, 156, 6, [30, 30, 30]);
      break;
    }
    case 'D01': { // 电梯门前拦着停用的隔离带
      c = canvas(W, H, [222, 222, 218]);
      rect(c, 140, 50, 340, 345, [120, 124, 130]); rect(c, 150, 60, 330, 345, [176, 181, 186]);
      rect(c, 238, 60, 242, 345, [140, 145, 150]);
      rect(c, 196, 84, 284, 136, [30, 30, 30]); rect(c, 200, 88, 280, 132, [245, 200, 40]);
      for (let x = 100; x < 380; x += 2) {
        const red = Math.floor((x - 100) / 28) % 2 === 0;
        rect(c, x, 205, x + 2, 238, red ? [210, 40, 40] : [245, 245, 245]);
      }
      rect(c, 96, 190, 106, 345, [60, 60, 60]); rect(c, 374, 190, 384, 345, [60, 60, 60]);
      break;
    }
    case 'B01': { // 人行道边是一道路缘石台阶，没有坡道
      c = canvas(W, H, GRAY); pavement(c);
      rect(c, 0, 150, W, 196, YELLOW);
      for (let y = 160; y < 192; y += 16) for (let x = 10; x < W; x += 16) disc(c, x, y, 5, YELLOW_DARK);
      rect(c, 0, 210, W, 240, [218, 218, 212]); rect(c, 0, 236, W, 244, [150, 150, 146]);
      rect(c, 0, 244, W, H, [84, 86, 90]);
      for (let x = 20; x < W; x += 70) rect(c, x, 262, x + 40, H, [236, 236, 236]);
      break;
    }
    case 'C01': { // 汽车停在人行道上
      c = canvas(W, H, GRAY); pavement(c);
      rect(c, 110, 150, 380, 288, [40, 88, 168]); rect(c, 168, 104, 322, 156, [56, 106, 186]);
      rect(c, 180, 114, 240, 150, [170, 200, 228]); rect(c, 250, 114, 310, 150, [170, 200, 228]);
      disc(c, 165, 290, 32, [30, 30, 30]); disc(c, 325, 290, 32, [30, 30, 30]);
      disc(c, 165, 290, 12, [150, 150, 150]); disc(c, 325, 290, 12, [150, 150, 150]);
      break;
    }
    case 'C02': { // 施工围挡占了整条人行道
      c = canvas(W, H, GRAY); pavement(c);
      for (let y = 130; y < 270; y++) {
        for (let x = 40; x < 440; x++) put(c, x, y, Math.floor((x + y) / 26) % 2 === 0 ? [236, 116, 28] : [246, 246, 246]);
      }
      for (const x of [40, 170, 300, 430]) rect(c, x, 110, x + 10, 330, [70, 70, 70]);
      break;
    }
    default: { // 整改后：盲道上没有东西
      c = canvas(W, H, GRAY); pavement(c); guideStrip(c, 200, 290);
    }
  }
  noise(c, 5);
  return encode(c);
}

// ---------- 坐标：GCJ-02 → WGS-84（迭代反算，误差在厘米级），给浏览器的定位模拟用 ----------

function gcjOffset(lng, lat) {
  const a = 6378245.0, ee = 0.00669342162296594323;
  const x = lng - 105.0, y = lat - 35.0;
  let dLat = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
  dLat += ((20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0) / 3.0;
  dLat += ((20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin((y / 3.0) * Math.PI)) * 2.0) / 3.0;
  dLat += ((160.0 * Math.sin((y / 12.0) * Math.PI) + 320 * Math.sin((y * Math.PI) / 30.0)) * 2.0) / 3.0;
  let dLng = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
  dLng += ((20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0) / 3.0;
  dLng += ((20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin((x / 3.0) * Math.PI)) * 2.0) / 3.0;
  dLng += ((150.0 * Math.sin((x / 12.0) * Math.PI) + 300.0 * Math.sin((x / 30.0) * Math.PI)) * 2.0) / 3.0;
  const radLat = (lat / 180.0) * Math.PI;
  let magic = Math.sin(radLat);
  magic = 1 - ee * magic * magic;
  const sqrtMagic = Math.sqrt(magic);
  return {
    dLat: (dLat * 180.0) / (((a * (1 - ee)) / (magic * sqrtMagic)) * Math.PI),
    dLng: (dLng * 180.0) / ((a / sqrtMagic) * Math.cos(radLat) * Math.PI),
  };
}

export function gcjToWgs({ lng, lat }) {
  let w = { lng, lat };
  for (let i = 0; i < 5; i++) {
    const d = gcjOffset(w.lng, w.lat);
    w = { lng: lng - d.dLng, lat: lat - d.dLat };
  }
  return w;
}
