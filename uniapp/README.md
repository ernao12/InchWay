# UniApp 移动端（uniapp）

公众随手拍、志愿者的移动端，目标平台是微信小程序，H5 用于开发联调。uni-app（Vue 3 + Vite + TypeScript，CLI 工程）+ wot-design-uni。

工程由 DCloud 官方模板 `dcloudio/uni-preset-vue#vite-ts` 生成，只保留了 H5 和微信小程序两个平台的依赖（其余小程序、App、快应用平台的包都去掉了）。

## 运行

```bash
# 先启动基础设施和后端（命令见仓库根目录 AGENTS.md）
cd uniapp
npm install
npm run dev:h5          # http://localhost:15174，/api 由 Vite 转发到 http://localhost:18080
npm run dev:mp-weixin   # 产物在 dist/dev/mp-weixin，用微信开发者工具导入
```

演示账号：`public1`、`public2`（公众），`volunteer1`（志愿者），密码是 `deploy/.env` 里的 `DEMO_PASSWORD`。微信一键登录要等小程序 AppSecret。

## 命令

| 命令 | 作用 |
|---|---|
| `npm run dev:h5` / `npm run dev:mp-weixin` | 开发（H5 / 微信小程序） |
| `npm run build:h5` / `npm run build:mp-weixin` | 构建到 `dist/build/` |
| `npm run type-check` | vue-tsc 类型检查 |
| `npm run api:types` | 从运行中的后端重新生成 `src/api/schema.d.ts`（铁律 6）。用 `npx openapi-typescript@7.13.0`：它要求 TypeScript 5，本工程沿用模板的 TypeScript 4.9 |

## 后端地址

- H5：同源 `/api/v1`，开发时由 Vite 代理。
- 小程序：默认 `http://localhost:18080/api/v1`，在微信开发者工具里勾选“不校验合法域名”后可用；真机预览要换成手机能访问的地址。
- 两端都可以用 `VITE_API_BASE` 覆盖，写在 `uniapp/.env.local`（不入库）。

## 随手拍流程（`pages/report/create`）

1. 打开页面就开始定位（统一取 WGS-84，请求声明 `crs=WGS84`，铁律 1）；定位最多等 8 秒。
2. 拍照或从相册选一张；照片和定位都就绪后**自动上传**建草稿（带 `Idempotency-Key`，重试不会重复建）。
3. 每秒轮询一次 AI 结论，最多等 45 秒；界面显示从开始上传到出结论的用时（M2 要求 8 秒内）。
4. 用户确认或修正类型、严重度，可选填预计结束日期（最远 90 天），提交后显示融合结果。
5. AI 识别失败时也能提交，由用户自己选类型；这类上报先进人工复核队列（“我的上报”里显示“待人工审核”），审核员确认后才融合进事件、显示在地图上（规划 v1.14）。其他上报提交后直接融合，命中复核条件的还会被审核员复核。

开发模式下（`npm run dev:*`）定位失败时会多出手动填坐标的输入框，方便在电脑浏览器、模拟器里测试；正式构建不显示。

## 成为志愿者（`pages/volunteer/apply`）

公众账号在首页能看到“成为志愿者”入口（FR-W10 的申请端）：选擅长的求助类型（引导过街、找出入口、搬抬、其他，可多选），写一句自我介绍（可选，最多 200 字），提交后由运营在管理端 `/volunteers` 审核。只收这两项，不收身份证号、手机号。

- 审核中可以修改；被驳回会显示原因，修改后可以重新申请；资格被停用时显示原因。
- 首页每次显示时调 `/auth/me` 刷新缓存的用户信息，审核通过后回到首页就出现“志愿者模式”入口，不用重新登录。

## 志愿者模式（`pages/volunteer/home`）

志愿者账号在首页能看到入口（FR-U08，规划 §7.4）：

- 上线后每 10 秒上报一次位置（后端 60 秒没收到算下线），附近 1 公里（无人接单时扩大到 3 公里）有人求助会通过 WebSocket 推送过来，振动提醒；推送断开时按退避重连，并在每次心跳时轮询附近求助兜底。
- 接单后每 5 秒共享位置，相距 15 米以内后端自动判定到达；可以手动点“已到达”，结束服务或在到达前取消。
- 推送地址：H5 走 Vite 代理的同源 `/ws`，小程序默认 `ws://localhost:18080/ws`，可用 `VITE_WS_BASE` 覆盖。小程序切到后台推送会断开，在线期间要保持本页在前台。
- 一键拨号暂缓：系统里还没有存手机号（要先做号码保护）。

## 无障碍路线（`pages/route/plan`）

首页“无障碍路线”进入（FR-U07，规划 §7.4）。文字说明是主体、地图是辅助，读屏用户不看地图也能知道路线怎么走、避开了什么。

- **出行方式**：手动轮椅、电动轮椅、婴儿车、拉杆箱、视障、老年六选一，记住上次的选择；换了以后自动重新规划。
- **起点**：“我的位置”（取 GCJ-02 定位）或在地图上点选。**终点**：搜地点（后端调高德输入提示，Key 不在前端）、去地铁站（按出行方式推荐出入口）或在地图上点选。
- **坐标**：两端的地图都是 GCJ-02，请求一律声明 `crs=GCJ02`，换算由后端在接口边界完成（铁律 1）。
- **结果**：路线长度、比普通最短路多走多少、沿途（过街和信号灯、台阶、坡道、电梯、扶梯、最大坡度）、已避开的障碍、路线上还有的障碍；终点是地铁站时显示推荐的出入口、理由和各口的情况；走不通时说明原因。
- **范围**：只在试点片区内规划，页面列出片区，点一下地图移过去；起终点跨片区、离路网太远时显示后端给的原因。
- **地图**（`components/RouteMap.vue`）：H5 用高德 JS API 2.0，Key 和安全密钥由 `vite.config.ts` 在编译时从 `deploy/.env` 的 `AMAP_WEB_KEY`、`AMAP_SECURITY_JS_CODE` 注入，只进 H5 包；小程序用微信自带的 `<map>`（腾讯地图，不用 Key），标记图标在 `src/static/route/`。视野只在出了新路线、点了片区、新选的点不在视野里时移动，在地图上点选时不跳；起终点到路线两端画灰色虚线接驳段。
- 小程序版本目前只验证了编译，开发者工具和真机要等 AppID。

## 已知问题

- **H5 的无障碍**：uni-app 在 H5 上把 `<button>` 渲染成 `<uni-button>`，没有 role 和 tabindex，输入框也没有关联标签，读屏和键盘用不了；路线页的搜索结果和片区链接是可点的 `<view>`，同样用不了键盘。小程序端是原生组件，不受影响。H5 正式给用户用之前要补无障碍属性。
- **wot-design-uni 的类型**：它发布的是 `.ts`/`.vue` 源码而不是声明文件，直接类型检查会报它内部与本工程编译选项不兼容的错误。所以 `tsconfig.json` 的 `paths` 把它指到 `src/types/wot-design-uni.d.ts`，只声明用到的 API；模板里的 `wd-*` 组件因此不做属性类型检查。
- **sass 锁在 1.77.8**：模板用的 Vite 5.2 只支持 sass 的旧版 JS API，1.79 起每次编译都会刷屏弃用警告。
- 不禁止页面缩放（去掉了模板里的 `user-scalable=no`），方便低视力用户放大。
- 首页的“附近障碍地图”还没做（地图 Key 已有，可以复用 `RouteMap`）；“我的上报”里的状态时间线、“帮助了 N 次绕行”要等对应的后端接口。

## 目录

```text
src/
├─ api/             # config.ts 后端地址；http.ts 请求与上传、统一响应拆包、登录过期处理；index.ts、help.ts、volunteer.ts、route.ts 接口；types.ts 生成类型的别名
├─ components/      # RouteMap 路线地图（H5 高德、小程序原生 map）
├─ pages/           # index 首页、login 登录、report/create 随手拍、report/mine 我的上报、volunteer/apply 成为志愿者、volunteer/home 志愿者模式、route/plan 无障碍路线
├─ static/route/    # 小程序地图标记图标
├─ types/           # wot-design-uni 的最小声明
└─ utils/           # session 登录状态；labels 文字标签；format 时间（北京时间）、幂等键；location 定位；amap H5 加载高德地图；helpSocket 求助推送
```
