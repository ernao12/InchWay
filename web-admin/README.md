# Web 管理端（web-admin）

市政和公益运营人员用的监管端。Vue 3 + Vite + TypeScript + Element Plus + Pinia + Vue Router；地图暂用 Leaflet + OpenStreetMap 瓦片（见下文“地图”）。

## 运行

```bash
# 先启动基础设施和后端（命令见仓库根目录 AGENTS.md）
cd web-admin
npm install
npm run dev        # http://localhost:15173，/api 由 Vite 转发到 http://localhost:8080
```

用演示账号登录：`admin`（超级管理员）、`operator`（运营）、`reviewer`（审核员）、`handler-city`（处置单位），密码是 `deploy/.env` 里的 `DEMO_PASSWORD`。公众、志愿者、求助用户的账号会被拒绝，后端 `/api/v1/admin/**` 只放行管理端角色。

## 命令

| 命令 | 作用 |
|---|---|
| `npm run dev` | 开发服务器 |
| `npm run build` | 类型检查 + 打包到 `dist/` |
| `npm run typecheck` | 只做类型检查 |
| `npm run api:types` | 从运行中的后端（`/v3/api-docs`）重新生成 `src/api/schema.d.ts` |

## 接口类型（铁律 6）

`src/api/schema.d.ts` 是生成文件，不要手改；`src/api/types.ts` 只给生成的类型起别名。后端改了接口以后：启动后端 → `npm run api:types` → `npm run typecheck`。

生成时带 `--properties-required-by-default`：后端 record 的字段默认都有值，可能为 null 的字段要在 `@Schema` 里标 `nullable = true`，生成的类型才会带 `| null`。

## 地图

- 高德 Key（`AMAP_WEB_KEY`、`AMAP_SECURITY_JS_CODE`）申请下来之前，先用 Leaflet + OSM 官方瓦片，请求声明 `crs=WGS84`。OSM 官方瓦片只适合开发和小规模演示，要遵守它的瓦片使用政策并保留署名；国内访问可能较慢。
- 换高德底图后改用 `crs=GCJ02`。坐标转换只在后端 API 边界完成（铁律 1），前端不做换算。
- 点位样式按规划 §7.3：颜色表示严重度（3/4/5 级为警告、严重、危急，1–2 级灰色），形状表示大类（A 圆、B 方、C 三角、D 菱形、E 六边形），半透明加虚线表示待确认，右上角数字是复发次数。右侧列表与地图内容相同，是地图的表格视图，键盘和读屏用户也能用。
- 第一次打开时定位到现有活事件的外包框（`GET /api/v1/admin/events/extent`），之后记住上次的视野；“查看全部事件”可以随时回到外包框。

## 复核工作台（`/review`）

审核员、运营、超级管理员可见（处置单位账号看不到这个菜单，后端也会拒绝）。左栏是按优先级排序的待复核队列，中栏是照片和小地图，右栏是 AI 结论、上报者信誉、附近候选事件、相似图片和复核操作。

| 按键 | 作用 |
|---|---|
| A / R / M | 通过 / 驳回 / 合并进右侧选中的候选事件（合并只用于 AI 识别失败、还没融合的上报） |
| T | 跳到类型框，输入编码或名称筛选，回车选中第一个匹配项 |
| 1–5 | 改严重度 |
| ← / → | 上一条 / 下一条 |
| 按住 V | 看原图（第一次查看时后端记一条审计），松开回到打码版 |

处理完会提示结果和本条用时（规划的目标是每条 15 秒以内）。输入框里打字时快捷键不生效。

## 事件详情（`/events/:id`）

从地图弹窗的“查看可信度时间线”或复核工作台的事件编号进入。上面是事件概况，中间是可信度时间线（规划 §7.3 的答辩主图），下面是证据表（时间线的表格视图）。

- 曲线由后端按融合引擎的衰减公式采样，证据处的竖直跳变就是这条证据带来的变化；三条虚线是迟滞阈值 0.75 / 0.60 / 0.40。
- 证据标记按形状区分：▲ 上报、● 确认、▼ 否认、◆ 复核或验收。鼠标悬停或用 Tab 聚焦标记，显示 Δℓ、上报人信誉、AI 概率；悬停曲线显示那一刻的可信度。
- 活事件每 15 秒刷新一次，曲线随时间向右延伸；“在地图上查看”回到地图并定位到这个事件。
- 时间线图是 SVG 自绘的（`src/components/CredibilityTimeline.vue`），没有引入 ECharts。

## 演示时钟

后端设置 `DEMO_CLOCK_ENABLED=true`（并建议 `FUSION_TICK_INTERVAL=2s`）后，页头会一直显示“演示时钟 ×N · 演示时间”角标，让观众知道时间被加速了（规划 §7.1）。点角标打开控制面板：倍速 ×1 / ×60 / ×3600、向前跳 1 小时 / 1 天、复位到真实时间；只有运营和超级管理员能调整。加速时地图 3 秒、事件详情 2 秒刷新一次。

答辩演示：打开一个“共享单车压盲道”（A01，半衰期 2 小时）事件的详情页，切到 ×3600，几秒内就能看到曲线衰减、跌破阈值、事件失效。演示前先复位，再重新准备演示数据（复位后加速期间产生的数据会落在“将来”）。

## 目录

```text
src/
├─ api/            # http.ts 统一响应拆包与令牌；types.ts 生成类型的别名；admin.ts 管理端接口
├─ stores/         # auth 登录状态、demoClock 演示时钟
├─ router/         # 路由与登录守卫
├─ layouts/        # AdminLayout：侧栏 + 顶栏
├─ components/     # CredibilityTimeline 可信度时间线
├─ views/          # LoginView 登录、EventMapView 障碍事件地图、ReviewWorkbench 复核工作台、EventDetailView 事件详情
├─ map/markers.ts  # 事件点 SVG（地图、图例、列表共用）
└─ utils/          # 文字标签、时间格式（北京时间）
```
