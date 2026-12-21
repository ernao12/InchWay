#!/usr/bin/env node
// 口播录音页：http://localhost:15196（预览配置 video-recorder）。
//
// - 页面逐段显示口播稿，按空格录音，存成 build/demo-video/voice/raw/<编号>-<第几遍>.wav。
// - 手机或别的软件录的文件放进 build/demo-video/voice/inbox/，这里每 10 秒看一次，交给检查程序按内容切段、对上编号。
// - 每个录音交给 check.py（常驻进程，模型只加载一次）做识别和读错检查，结果写在同名 .check.json 里，页面轮询显示。
// - 检查程序的 Python 环境和模型在 build/demo-video/（不入库），没装好时照样能录，装好后自动补查。
//
// 用法（仓库根目录）：node docs/report/video/recorder/server.mjs [--port 15196]
import { spawn } from 'node:child_process';
import { createReadStream, existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import { basename, dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const repo = resolve(here, '../../../..');
const portArg = process.argv.indexOf('--port');
const PORT = portArg > 0 ? Number(process.argv[portArg + 1]) : 15196;
const VOICE = join(repo, 'build/demo-video/voice');
const RAW = join(VOICE, 'raw');
const INBOX = join(VOICE, 'inbox');
const PYTHON = join(repo, 'build/demo-video/.venv/Scripts/python.exe');
const SEGMENTS = join(here, '..', 'segments.json');
for (const d of [RAW, INBOX]) mkdirSync(d, { recursive: true });

const segmentIds = () => JSON.parse(readFileSync(SEGMENTS, 'utf8')).segments.map((s) => s.id);
const TAKE = /^(S\d{2})-(\d+|inbox-.+)\.wav$/;

// ---------- 检查程序（常驻） ----------
let worker = null;
let workerState = 'missing';
const pending = new Map(); // 任务 → 回调
const queue = [];
let busy = false;

function startWorker() {
  if (worker || !existsSync(PYTHON)) return;
  worker = spawn(PYTHON, ['-I', join(here, 'check.py'), '--worker'], { cwd: repo, stdio: ['pipe', 'pipe', 'inherit'] });
  workerState = 'loading';
  createInterface({ input: worker.stdout }).on('line', (line) => {
    let msg;
    try {
      msg = JSON.parse(line);
    } catch {
      return console.log(`[check] ${line}`);
    }
    if (msg.ready) {
      workerState = 'ready';
      console.log('检查程序已就绪');
      return pump();
    }
    if (msg.error) console.log(`[check] ${msg.job ?? ''} 出错：${msg.error}`);
    busy = false;
    pending.get(msg.job)?.(msg);
    pending.delete(msg.job);
    pump();
  });
  worker.on('exit', (code) => {
    console.log(`检查程序退出（${code}），10 秒后重启`);
    worker = null;
    workerState = existsSync(PYTHON) ? 'restarting' : 'missing';
    busy = false;
    setTimeout(startWorker, 10_000);
  });
}

function enqueue(job, done = () => {}) {
  if (queue.includes(job) || pending.has(job)) return;
  queue.push(job);
  pending.set(job, done);
  pump();
}

function pump() {
  if (busy || workerState !== 'ready' || !queue.length) return;
  busy = true;
  worker.stdin.write(queue.shift() + '\n');
}

// 没查过的录音、没处理过的 inbox 文件：启动时和之后每 10 秒补一次
function scan() {
  startWorker();
  for (const f of readdirSync(RAW)) {
    if (TAKE.test(f) && !existsSync(join(RAW, f.replace(/\.wav$/, '.check.json')))) enqueue(`check ${join(RAW, f)}`);
  }
  const donePath = join(INBOX, '.done.json');
  const done = existsSync(donePath) ? JSON.parse(readFileSync(donePath, 'utf8')) : {};
  for (const f of readdirSync(INBOX)) {
    if (f.startsWith('.')) continue;
    const st = statSync(join(INBOX, f));
    // 还在写入的文件（最近 5 秒内改过）下次再看
    if (!st.isFile() || Date.now() - st.mtimeMs < 5000) continue;
    const sig = `${st.size}-${Math.round(st.mtimeMs)}`;
    if (done[f] === sig) continue;
    enqueue(`inbox ${join(INBOX, f)}`, (msg) => {
      const now = existsSync(donePath) ? JSON.parse(readFileSync(donePath, 'utf8')) : {};
      now[f] = sig;
      writeFileSync(donePath, JSON.stringify(now, null, 2));
      if (msg.takes) for (const t of msg.takes) enqueue(`check ${t}`);
    });
  }
}
setInterval(scan, 10_000);

// ---------- 状态 ----------
function status() {
  const takes = {};
  for (const id of segmentIds()) takes[id] = [];
  for (const f of readdirSync(RAW)) {
    const m = TAKE.exec(f);
    if (!m || !takes[m[1]]) continue;
    const checkPath = join(RAW, f.replace(/\.wav$/, '.check.json'));
    const check = existsSync(checkPath) ? JSON.parse(readFileSync(checkPath, 'utf8')) : null;
    takes[m[1]].push({ file: f, at: statSync(join(RAW, f)).mtimeMs, check });
  }
  for (const list of Object.values(takes)) list.sort((a, b) => a.at - b.at);
  return { checker: workerState, queued: queue.length + (busy ? 1 : 0), takes };
}

function nextTakeName(id) {
  let n = 1;
  for (const f of readdirSync(RAW)) {
    const m = TAKE.exec(f);
    if (m && m[1] === id && /^\d+$/.test(m[2])) n = Math.max(n, Number(m[2]) + 1);
  }
  return `${id}-${n}.wav`;
}

// ---------- HTTP ----------
const send = (res, code, body, type = 'application/json; charset=utf-8') => {
  res.writeHead(code, { 'Content-Type': type, 'Cache-Control': 'no-store' });
  res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body));
};

const server = http.createServer((req, res) => {
  const url = new URL(req.url, `http://localhost:${PORT}`);
  try {
    if (req.method === 'GET' && url.pathname === '/') return send(res, 200, readFileSync(join(here, 'index.html')), 'text/html; charset=utf-8');
    if (req.method === 'GET' && url.pathname === '/worklet.js') return send(res, 200, readFileSync(join(here, 'worklet.js')), 'text/javascript');
    if (req.method === 'GET' && url.pathname === '/api/segments') return send(res, 200, readFileSync(SEGMENTS));
    if (req.method === 'GET' && url.pathname === '/api/status') return send(res, 200, status());
    if (req.method === 'GET' && url.pathname.startsWith('/audio/')) {
      const f = basename(decodeURIComponent(url.pathname.slice(7)));
      if (!TAKE.test(f) || !existsSync(join(RAW, f))) return send(res, 404, { error: '没有这个录音' });
      res.writeHead(200, { 'Content-Type': 'audio/wav', 'Cache-Control': 'no-store' });
      return createReadStream(join(RAW, f)).pipe(res);
    }
    if (req.method === 'POST' && url.pathname === '/api/take') {
      const id = url.searchParams.get('id') ?? '';
      if (!segmentIds().includes(id)) return send(res, 400, { error: `没有这一段：${id}` });
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        const body = Buffer.concat(chunks);
        if (body.length < 44 || body.toString('ascii', 0, 4) !== 'RIFF') return send(res, 400, { error: '不是 WAV' });
        const name = nextTakeName(id);
        writeFileSync(join(RAW, name), body);
        console.log(`收到 ${name}（${(body.length / 1024).toFixed(0)} KB）`);
        enqueue(`check ${join(RAW, name)}`);
        send(res, 200, { file: name });
      });
      return;
    }
    send(res, 404, { error: 'not found' });
  } catch (e) {
    send(res, 500, { error: String(e?.message ?? e) });
  }
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`录音页：http://localhost:${PORT}`);
  scan();
});
