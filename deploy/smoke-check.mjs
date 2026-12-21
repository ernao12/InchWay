#!/usr/bin/env node
// 答辩前冒烟检查（只读）：逐项确认演示要用的服务都起来了、配置是演示需要的样子。
// 和 api-system-test.mjs 不同，本脚本只查不写（登录后会注销本次令牌），可以对开发库（演示库）运行。
// 什么时候跑、出问题怎么处理见 docs/12-部署运维手册.md 第 6.6 节和第 8 节。
//
// 用法（Node 18 以上，不需要安装依赖；在仓库根目录执行）：
//   node deploy/smoke-check.mjs                                        # 开发库那一套：后端 18080、Web 15173、H5 15174
//   INCHWAY_DEMO_PASSWORD=<演示账号密码> node deploy/smoke-check.mjs    # 再登录演示账号，查演示时钟和试点路网
//   node deploy/smoke-check.mjs --test                                 # 测试库那一套：后端 18090、Web 15183、H5 15184
//   单独改地址：--api / --web / --h5 / --ai / --s3 后面跟地址，如 --api http://localhost:18080
//
// 有失败项时退出码为 1；只有警告时为 0。脚本不打印密码和令牌。

const args = process.argv.slice(2);
const argOf = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const TEST = args.includes('--test');
const trim = (u) => u.replace(/\/$/, '');
const API = trim(argOf('--api') || (TEST ? 'http://localhost:18090' : 'http://localhost:18080'));
const WEB = trim(argOf('--web') || (TEST ? 'http://localhost:15183' : 'http://localhost:15173'));
const H5 = trim(argOf('--h5') || (TEST ? 'http://localhost:15184' : 'http://localhost:15174'));
const AI = trim(argOf('--ai') || 'http://localhost:18000');
const S3 = trim(argOf('--s3') || 'http://localhost:19000');
const PASSWORD = process.env.INCHWAY_DEMO_PASSWORD;

// 演示脚本要用到的账号（docs/12 第 6.3、6.5 节）：运营调演示时钟，审核员复核，两个公众上报，志愿者接单，求助用户用鸿蒙端
const DEMO_USERS = ['operator', 'reviewer', 'public1', 'public2', 'volunteer1', 'assisted1'];
const TIMEOUT_MS = 8000;

const counts = { pass: 0, warn: 0, fail: 0, skip: 0 };
const MARK = { pass: '✓', warn: '!', fail: '✗', skip: '·' };

function report(level, name, detail) {
  counts[level] += 1;
  console.log(`${MARK[level]} ${name}：${detail}`);
}

async function get(url, { token, method = 'GET', json } = {}) {
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  let body;
  if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
  const res = await fetch(url, { method, headers, body, signal: AbortSignal.timeout(TIMEOUT_MS) });
  const text = await res.text();
  let parsed = null;
  try { parsed = JSON.parse(text); } catch { /* 页面或纯文本 */ }
  return { status: res.status, text, json: parsed };
}

const api = (path, opts) => get(`${API}/api/v1${path}`, opts);
const ok = (r) => r.status === 200 && r.json?.code === '00000';
const why = (e) => (e.name === 'TimeoutError' ? `${TIMEOUT_MS / 1000} 秒没响应` : `连不上（${e.cause?.code || e.message}）`);

async function step(name, fn, hint) {
  try {
    const [level, detail] = await fn();
    report(level, name, level === 'fail' && hint ? `${detail}；${hint}` : detail);
  } catch (e) {
    report('fail', name, `${why(e)}；${hint}`);
  }
}

console.log('寸步无碍 答辩前冒烟检查（只读，不写业务数据）');
console.log(`后端 ${API} · Web ${WEB} · H5 ${H5} · AI 服务 ${AI} · 对象存储 ${S3}\n`);

// 1. 基础设施和 AI 服务（PostgreSQL、Redis 由后端的检查间接覆盖：分类字典要查库，登录会话存 Redis）
await step('对象存储', async () => {
  const r = await get(`${S3}/health`);
  return r.status === 200 ? ['pass', 'RustFS 正常'] : ['fail', `HTTP ${r.status}`];
}, '先 docker compose up -d，再看 docker compose ps 里 rustfs 的端口有没有映射到 127.0.0.1');

await step('AI 服务', async () => {
  const r = await get(`${AI}/health`);
  const h = r.json;
  if (r.status !== 200 || h?.status !== 'ok') return ['fail', `HTTP ${r.status}`];
  const facts = [`默认平台 ${h.provider}`, `提示词 ${h.prompt_version}`];
  if (h.mock) return ['warn', `模拟模式（不调用大模型），${facts.join('，')}；演示要真实识别时把 deploy/.env 的 AI_SERVICE_MOCK 改成 false 后重建 ai-service`];
  if (!h.llm_configured) return ['warn', `没配大模型的地址、密钥或模型名，${facts.join('，')}；检查 deploy/.env 的 QWEN_* 等配置`];
  if (!h.face_model) return ['warn', `人脸检测模型没加载，上报照片不会打码，${facts.join('，')}`];
  return ['pass', `大模型已配置，人脸打码模型已加载，${facts.join('，')}`];
}, '执行 docker compose up -d --build ai-service（不用 AI 服务时后端 AI_MODE=auto 会直连大模型，可以只记为警告）');

// 2. 后端：接口文档能打开，分类字典免登录（同时说明数据库连得上、Flyway 迁移已执行）
await step('后端', async () => {
  const docs = await get(`${API}/v3/api-docs`);
  const types = await api('/obstacle-types');
  if (docs.status !== 200 || !ok(types)) return ['fail', `接口文档 HTTP ${docs.status}，分类字典 HTTP ${types.status} ${types.json?.code ?? ''}`.trim()];
  return ['pass', `接口文档正常，分类字典 ${types.json.data.length} 个类型（数据库和迁移正常）`];
}, '启动后端：cd backend && java -jar inchway-server/target/inchway-server-0.1.0-SNAPSHOT.jar，启动日志里找报错');

// 3. 两个前端的开发服务器
for (const [name, url, cmd] of [['Web 管理端', WEB, TEST ? 'cd web-admin && npm run dev:test' : 'cd web-admin && npm run dev'],
  ['UniApp H5', H5, TEST ? 'cd uniapp && npm run dev:h5:test' : 'cd uniapp && npm run dev:h5']]) {
  await step(name, async () => {
    const r = await get(`${url}/`);
    return r.status === 200 && /<html/i.test(r.text) ? ['pass', '页面能打开'] : ['fail', `HTTP ${r.status}`];
  }, `启动：${cmd}`);
}

// 4. 登录演示账号（可选）：会话存 Redis，能登录就说明 Redis 正常
if (!PASSWORD) {
  report('skip', '演示账号', '跳过：没设环境变量 INCHWAY_DEMO_PASSWORD（值是 deploy/.env 的 DEMO_PASSWORD）');
} else {
  const tokens = {};
  await step('演示账号', async () => {
    const failed = [];
    for (const u of DEMO_USERS) {
      const r = await api('/auth/login', { method: 'POST', json: { username: u, password: PASSWORD } });
      if (ok(r)) tokens[u] = r.json.data.token; else failed.push(`${u}（${r.status} ${r.json?.code ?? ''}）`);
      if (failed.length && !Object.keys(tokens).length) break;   // 第一个就登录不上多半是密码不对，不再逐个试
    }
    if (failed.length) return ['fail', `登录失败：${failed.join('、')}`];
    return ['pass', `${DEMO_USERS.join('、')} 都能登录（Redis 正常）`];
  }, '确认 deploy/.env 的 DEMO_PASSWORD 和这里用的一致；清过库要重启后端才会重建演示账号');

  if (tokens.operator) {
    await step('演示时钟', async () => {
      const r = await api('/admin/demo-clock', { token: tokens.operator });
      if (!ok(r)) return ['fail', `HTTP ${r.status} ${r.json?.code ?? ''}`.trim()];
      const c = r.json.data;
      if (!c.enabled) return ['warn', '没开启；要演示衰减就在 deploy/.env 加 DEMO_CLOCK_ENABLED=true 和 FUSION_TICK_INTERVAL=2s，再重启后端'];
      const driftMin = Math.round((new Date(c.now).getTime() - Date.now()) / 60000);
      if (c.speed !== 1 || Math.abs(driftMin) > 2) {
        return ['warn', `×${c.speed}，比真实时间${driftMin >= 0 ? '快' : '慢'} ${Math.abs(driftMin)} 分钟；演示前在管理端页头的角标里点“复位”`];
      }
      return ['pass', '已开启，×1，和真实时间一致'];
    });
  }

  if (tokens.public1) {
    await step('试点路网', async () => {
      const r = await api('/routes/zones?crs=GCJ02', { token: tokens.public1 });
      if (!ok(r)) return ['fail', `HTTP ${r.status} ${r.json?.code ?? ''}`.trim()];
      const zones = r.json.data;
      return zones.length >= 2 ? ['pass', `${zones.length} 个片区`] : ['warn', `只有 ${zones.length} 个片区；试点路网由 Flyway 的 R__pilot_network.sql 导入，看后端启动日志`];
    });
  }

  // 注销本次登录的令牌，不在 Redis 里留会话
  await Promise.allSettled(Object.values(tokens).map((t) => api('/auth/logout', { method: 'POST', token: t })));
}

console.log(`\n结果：${counts.pass} 项通过，${counts.warn} 项警告，${counts.fail} 项失败${counts.skip ? `，${counts.skip} 项跳过` : ''}`);
process.exitCode = counts.fail > 0 ? 1 : 0;
