#!/usr/bin/env node
// TC-M11-18 抓包用的转发代理：模拟器里的应用 → hdc rport → 本代理 → 测试库后端。
// 检查应用发往服务器的全部请求（HTTP 和求助推送的 WebSocket）里有没有出现给定的字符串，比如测试用的紧急联系人号码和称呼。
// 只打印方法、路径（不带查询参数）、状态码、字节数和是否出现给定字符串；不打印请求头和正文（里面有令牌、登录密码）。
//
// 用法（仓库根目录）：
//   node docs/report/tools/capture-proxy.mjs --listen 18091 --target 18090 --needle 12345678900 --needle 测试联系人
//   hdc rport tcp:8080 tcp:18091      # 应用的请求先到代理；测完改回 tcp:18080（负责人演示用开发库）
// 每条记录后面带累计数；出现给定字符串的行以“<<<”结尾。

import http from 'node:http';
import net from 'node:net';

const args = process.argv.slice(2);
const all = (name) => args.flatMap((a, i) => (a === name ? [args[i + 1]] : []));
const LISTEN = Number(all('--listen')[0] || 18091);
const TARGET = Number(all('--target')[0] || 18090);
const NEEDLES = all('--needle');
if (!NEEDLES.length) {
  console.error('至少给一个 --needle');
  process.exit(2);
}

// 字节按 latin1 解码后查找，每个字符串找三种写法：UTF-8 原文、URL 编码、JSON 的 \uXXXX 转义（不分大小写）
const FORMS = NEEDLES.flatMap((n) => [
  Buffer.from(n, 'utf8').toString('latin1'),
  encodeURIComponent(n),
  n.replace(/[^\x00-\x7f]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`),
]).map((f) => f.toLowerCase());
const has = (buf) => {
  const s = buf.toString('latin1').toLowerCase();
  return FORMS.some((f) => s.includes(f));
};

const stats = { http: 0, wsUp: 0, wsDown: 0, hits: 0 };
const log = (line, hit) => {
  if (hit) stats.hits++;
  const total = `[HTTP ${stats.http}，WS 上行 ${stats.wsUp}，下行 ${stats.wsDown}，出现 ${stats.hits}]`;
  console.log(`${new Date().toISOString().slice(11, 19)} ${line} ${total}${hit ? ' <<<' : ''}`);
};
const pathOf = (url) => url.split('?')[0];

const server = http.createServer((req, res) => {
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    const body = Buffer.concat(chunks);
    const reqHit = has(Buffer.from(req.url + '\n' + req.rawHeaders.join('\n'), 'utf8')) || has(body);
    const headers = { ...req.headers };
    delete headers['accept-encoding']; // 让响应不压缩，才能在响应正文里查找
    const up = http.request({ host: '127.0.0.1', port: TARGET, method: req.method, path: req.url, headers }, (ur) => {
      const rc = [];
      ur.on('data', (c) => rc.push(c));
      ur.on('end', () => {
        const rb = Buffer.concat(rc);
        res.writeHead(ur.statusCode, ur.headers);
        res.end(rb);
        stats.http++;
        log(`${req.method} ${pathOf(req.url)} → ${ur.statusCode}，请求 ${body.length} B，响应 ${rb.length} B`, reqHit || has(rb));
      });
    });
    up.on('error', (e) => {
      res.writeHead(502);
      res.end();
      stats.http++;
      log(`${req.method} ${pathOf(req.url)} → 502（${e.code}）`, reqHit);
    });
    up.end(body);
  });
});

// WebSocket：原样转发字节；客户端发的帧带掩码，按帧解析、去掉掩码后查找
server.on('upgrade', (req, sock, head) => {
  const up = net.connect(TARGET, '127.0.0.1');
  let pending = Buffer.alloc(0);
  const feed = (chunk) => {
    pending = Buffer.concat([pending, chunk]);
    for (;;) {
      if (pending.length < 2) return;
      let len = pending[1] & 0x7f;
      let off = 2;
      if (len === 126) {
        if (pending.length < 4) return;
        len = pending.readUInt16BE(2);
        off = 4;
      } else if (len === 127) {
        if (pending.length < 10) return;
        len = Number(pending.readBigUInt64BE(2));
        off = 10;
      }
      const masked = (pending[1] & 0x80) !== 0;
      const key = masked ? pending.subarray(off, off + 4) : null;
      if (masked) off += 4;
      if (pending.length < off + len) return;
      const payload = Buffer.from(pending.subarray(off, off + len));
      if (key) for (let i = 0; i < payload.length; i++) payload[i] ^= key[i % 4];
      const opcode = pending[0] & 0x0f;
      let type = `opcode ${opcode}`;
      if (opcode === 1) {
        try {
          type = JSON.parse(payload.toString('utf8')).type ?? type;
        } catch {
          // 不是 JSON，按 opcode 记
        }
      }
      stats.wsUp++;
      const hit = has(payload);
      if (hit || type !== 'PING') log(`WS ↑ ${type}，${payload.length} B`, hit);
      pending = pending.subarray(off + len);
    }
  };
  // 服务器发的帧不带掩码，直接查找；留 256 字节的尾巴，跨块的字符串也能找到
  let tail = Buffer.alloc(0);
  up.on('data', (c) => {
    const win = Buffer.concat([tail, c]);
    stats.wsDown++;
    if (has(win)) log('WS ↓', true);
    tail = win.subarray(Math.max(0, win.length - 256));
    sock.write(c);
  });
  up.on('connect', () => {
    const lines = [`${req.method} ${req.url} HTTP/${req.httpVersion}`];
    for (let i = 0; i < req.rawHeaders.length; i += 2) lines.push(`${req.rawHeaders[i]}: ${req.rawHeaders[i + 1]}`);
    up.write(lines.join('\r\n') + '\r\n\r\n');
    if (head.length) {
      feed(head);
      up.write(head);
    }
    log(`WS ${pathOf(req.url)} 建立连接`, has(Buffer.from(req.url, 'utf8')));
  });
  sock.on('data', (c) => {
    feed(c);
    up.write(c);
  });
  sock.on('error', () => up.destroy());
  up.on('error', () => sock.destroy());
  sock.on('close', () => up.end());
  up.on('close', () => sock.end());
});

server.listen(LISTEN, '127.0.0.1', () => console.log(`抓包代理 127.0.0.1:${LISTEN} → 127.0.0.1:${TARGET}，查找 ${NEEDLES.length} 个字符串`));
