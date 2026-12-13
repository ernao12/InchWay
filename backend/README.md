# backend：寸步无碍后端

Maven 多模块，模块划分见规划 §4.4。Java 17，Spring Boot 3.5.16。

| 模块 | 内容 | 状态 |
|---|---|---|
| `inchway-common` | 统一响应 `ApiResponse`、错误码 `ErrorCode`、业务异常、分页；坐标转换 `CoordTransformer`（WGS-84 ↔ GCJ-02，铁律 1）；本地平面坐标系 `LocalProjection`（按经度自动选 CGCS2000 3 度带）。纯 Java | 15 个测试 |
| `fusion-core` | ★ 可信度融合引擎（规划 §6.2）：对数几率融合、类型半衰期衰减、迟滞状态机、有期限事件、上报者信誉。纯 Java，不依赖 Spring（铁律 3），生产与仿真共用 | 34 个测试（含 4 个 jqwik 属性测试，每个 300 组随机输入） |
| `inchway-server` | Spring Boot 应用：全局时钟、追踪号、统一异常处理、OpenAPI；Flyway 迁移 V1 建表、V2 可信度函数、V3 分类种子、V4 用户与组织；分类接口；登录鉴权（Sa-Token）与演示账号；对象存储（S3 协议）；AI 网关（mock / python / direct / auto）；随手拍上报链路（提交时可在地图上校正位置）与附近查询；公众端事件详情与“还在吗？”反馈（复核证实障碍还在时，给说“没了”的人回写信誉）；管理端事件地图（按可视范围查询、活事件外包框）；人工复核（队列、结论融合、信誉回写（读写时按周遗忘）、打码图与 pHash 入库、看原图审计，V5 迁移）；事件可信度时间线；演示时钟（DEMO_CLOCK_ENABLED）；工单闭环（V6 迁移）；统计看板接口（V7 索引）；画像路由（V8 代价函数、路网吸附、地铁站出入口推荐）；登录会话存 Redis；求助（V9，Redis GEO 匹配、WebSocket 推送）；志愿者申请与审核、用户与角色管理（V10，审核和改角色记审计日志）；试点片区（V11）、边的来源（V12）与试点路网（`R__pilot_network.sql`，由 network-import 生成），管理端路网图层接口 | 122 个测试（其中 82 个要连数据库和 Redis，其中 29 个还要连 RustFS；试点路网验收见 `PilotNetworkDbTest`） |
| `network-import` | 试点路网导入命令行（规划 §5.6）：OSM 数据 + 公开的地铁站设施信息 → 步行路网 → Flyway 可重复迁移脚本 `R__pilot_network.sql`；用法见 `data/pilot/README.md` | 19 个单元测试 |
| `fusion-sim` | 仿真回放命令行（规划 §6.2.9） | 待建 |

## 构建与测试

```bash
cd backend
./mvnw verify                      # 编译、运行全部测试、打包
./mvnw -pl fusion-core test        # 只测一个模块
```

- 不用装 Maven：`mvnw` 优先用 `~/.m2/wrapper/dists` 里的缓存，没有时从 Maven 中央仓库下载 Maven 3.9.16。
- 国内网络慢时设置镜像：`MVNW_REPOURL=https://maven.aliyun.com/repository/public ./mvnw verify`（只影响 Maven 本身的下载）；依赖的镜像在 `~/.m2/settings.xml` 里配（规划 §4.11）。

### 数据库测试

标了 `@RequiresDatabase` 的测试要连本地 PostgreSQL：

1. 先启动基础设施：`docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d`（仓库根目录执行）。
2. 测试从环境变量或 `deploy/.env` 读取连接参数，**每次运行都删掉并重建独立的测试库 `inchway_test`**，迁移只在测试库里执行，不碰开发库 `inchway`。
3. 连不上数据库时这些测试自动跳过（例如 GitHub CI），不会报错。

`CredibilityFunctionDbTest` 交叉验证数据库函数 `fn_log_odds_at` 和 Java 的 `FusionEngine.logOddsAt`：改任何一边的衰减公式，另一边必须同步。

## 启动服务端

```bash
cd backend
./mvnw -DskipTests package
java -jar inchway-server/target/inchway-server-0.1.0-SNAPSHOT.jar
```

- 连接参数取自 `deploy/.env`（从仓库根目录、`backend/` 或模块目录启动都能找到），环境变量优先。
- 首次启动会在开发库 `inchway` 上执行 Flyway 迁移。**迁移一旦在开发库执行过就不能再改，只能新增**（铁律 4）。
- 接口文档：<http://localhost:18080/swagger-ui.html>，OpenAPI JSON：<http://localhost:18080/v3/api-docs>。端口默认 18080（8080 常被 Windows 保留），可用环境变量 `SERVER_PORT` 改。
- 只想看看效果、不想动开发库时，连测试库启动：`java -jar … --spring.datasource.url=jdbc:postgresql://localhost:15432/inchway_test`（先跑一次测试，让测试库建好）。

## 登录与演示账号

- `deploy/.env` 里配置了 `DEMO_PASSWORD` 时，启动会自动创建演示账号（已存在的不改），所有账号共用这个密码；生产环境不配置就不会创建。
- 账号：`admin`（超级管理员）、`operator`（运营）、`reviewer`（审核员）、`handler-city` / `handler-estate`（处置单位，分属两个演示组织）、`volunteer1` / `volunteer2`（志愿者）、`public1` / `public2`（公众）、`assisted1`（求助用户）。
- 登录：`POST /api/v1/auth/login`，之后请求带 `Authorization: Bearer <token>`。会话存在 Redis（sa-token-redis-jackson），令牌 30 天有效，服务端重启后不用重新登录。
- 鉴权规则在 `SaTokenConfig`：`/api/v1/**` 默认要登录（登录、分类接口除外），`/api/v1/admin/**` 只允许管理端角色。

## 对象存储

- 只走 S3 协议（铁律 7）：业务代码依赖 `ObjectStorage` 接口，实现是 `S3ObjectStorage`（AWS SDK v2）。本地连 RustFS（`http://localhost:19000`），上云换 OSS/COS 只改 `S3_*` 环境变量。
- 启动时桶不存在就自动创建（`inchway-raw` 私有原图、`inchway-public` 打码图）；连不上存储只记警告，不影响启动。
- `MediaService.storeReportPhoto`：按文件内容判断格式（只收 JPEG、PNG，最大 10 MB），读出尺寸，键为 `reports/年/月/日/随机ID.扩展名`。
- 标了 `@RequiresObjectStorage` 的测试要连本地 RustFS，连不上时跳过。

## 随手拍上报链路（W2 主链路）

| 接口 | 说明 |
|---|---|
| `POST /api/v1/reports/drafts` | multipart：`photo` + `lng`、`lat`、`crs`（默认 GCJ02）、`accuracy`、`heading`；请求头必带 `Idempotency-Key`。存照片、建草稿（AI_PENDING），后台开始识别。后端启动时会把停在 AI_PENDING 的草稿（上次停机时正在识别的）重新交给识别 |
| `GET /api/v1/reports/{id}` | 轮询识别结果（AI_DONE / AI_FAILED）；只能看自己的，审核员、运营、超级管理员可看全部。照片给 15 分钟临时链接：本人拿到原图；非本人只拿到打码图（没有打码图时为空），原图要在复核工作台申请，每次记审计 |
| `POST /api/v1/reports/{id}/submit` | 确认或修正类型、等级（施工可填 `expectedEndDate`）后提交：半径 max(15 m, 2σ) 内找同大类的活事件合并，没有就新建，90 天内同位置出现过记一次复发。可带在地图上校正的位置 `lng`、`lat`、`crs`（FR-U03）：离定位点 200 米以内才收，位置来源记为 MANUAL、精度记为 5 米（关联半径因此是 15 米），关联和融合都按校正后的位置算 |
| `GET /api/v1/reports/mine` | 我的上报，每条带 `detourCount`：帮助路线绕开障碍的次数（FR-U04） |
| `GET /api/v1/reports/mine/summary` | 上报条数和合计帮助绕行次数（“我的上报”页顶部） |
| `GET /api/v1/reports/{id}/timeline` | 上报的状态时间线（FR-U04）：上传 → AI 初筛 → 提交 → 人工复核 → 事件状态变化 → 工单流转，按时间排；合并进已有事件的只列提交之后的事。只能看自己的，审核员可看全部；不含审核员、处置人员的身份和处理说明，复核原因里不显示“信誉偏低” |
| `GET /api/v1/events/nearby` | 附近的活事件，可信度用数据库函数按当前时刻现算 |
| `GET /api/v1/events/{id}` | 事件详情（公众端）：类型、严重度、状态、可信度，上报、确认、否认次数，我上次的反馈和下次可以反馈的时间；坐标按 `crs` 返回 |
| `POST /api/v1/events/{id}/feedback` | “还在吗？”：`stillThere`（true 还在 / false 没了）+ 当前位置 `lng`、`lat`、`crs`，作为确认或否认证据融合。只收疑似和生效事件；离事件 200 米以内才收（位置只用来核对距离，不保存）；同一用户对同一事件 10 分钟内只收一次，更早的重复反馈按多样性折扣。返回融合前后的可信度、Δℓ 和状态 |

AI 网关（`inchway.ai.mode` / `AI_MODE`）：

- `mock`：不调用大模型，固定返回 E99、有障碍概率 0.8，来源标为 mock。**没有 API Key 时本地演示用这个**。
- `direct`：Java 直连 OpenAI 兼容接口，平台由 `AI_DEFAULT_PROVIDER`（qwen / glm / doubao）选，地址、密钥、模型在 `deploy/.env` 的 `QWEN_*`、`GLM_*`、`DOUBAO_*`。
- `python`：只走 Python AI 服务（`AI_SERVICE_URL`，接口契约见 `PythonAiAdapter` 的注释）。
- `auto`：Python 优先，失败或熔断（5 次里失败过半，打开 30 秒）时切直连；两条都失败草稿标为 AI_FAILED，用户仍可自己选类型提交。

融合用的 AI 证据是“照片里有障碍的概率”，用户改了类型也照样有效；识别失败时记 0.5（不加分也不减分）。空间查询用 `JdbcClient` 手写 SQL，简单的增删改查用 MyBatis-Plus。

状态时间线的数据（V13）：上报记下 AI 识别完成和提交的时刻（`ai_done_at`、`submitted_at`）；事件每次状态变化记一行 `obstacle_event_status_log`，融合、复核、工单验收和定时衰减都发布 `EventUpdated`，由 `EventStatusLog` 统一记（排在建单、取消工单的监听方前面）。V13 从复核任务和证据表回填了旧数据，回填不出来的时刻为空，时间线上显示“时间未记录”。

## 路线与地点搜索

| 接口 | 说明 |
|---|---|
| `POST /api/v1/routes/plan` | 按出行画像规划路线，终点给一个点或地铁站名；默认同时给出普通最短路做对比；终点是地铁站时按画像推荐出入口并说明理由。只在试点片区内规划：起终点不在同一片区、离路网太远时返回 400 和原因 |
| `GET /api/v1/routes/stations` | 试点里的地铁站和出入口编号 |
| `GET /api/v1/routes/zones` | 试点片区（中心点和外包框），路线页用来提示范围、跳转地图 |
| `GET /api/v1/places/suggest` | 按名称搜地点（`keyword`，可带 `lng`、`lat` 让附近的排前面）：后端调高德 Web服务的输入提示，坐标按 `crs` 返回。Web服务 Key（`AMAP_SERVICE_KEY`）只在后端，城市由 `AMAP_CITY` 限定；没配 Key、高德超时（`inchway.amap.timeout`，默认 5 秒）或出错时返回 502 / C0001 |
| `GET /api/v1/admin/network` | 管理端“试点路网”页用的边、节点和片区（只给管理端角色） |

规划成功后记“帮助绕行”（FR-U04，`RouteDetourRecorder`）：同一画像下不考虑障碍（人工封闭照算）的路线经过、实际路线避开了的活事件，各记一条 `route_detour`，只存事件、画像和时刻，不存规划人和起终点。同一人对同一事件在同一个整点小时内只记一次（Redis `iw:detour:*`，2 小时过期）；规划人自己上报过的事件不记；终点是地铁站时，对比路线用实际路线选中的那个站厅出入口。记录失败只打日志，不影响规划。上报的绕行次数 = 它融合进的事件在它提交之后被记的次数，被驳回的上报不算。

本机经代理访问高德 Web服务时可能很慢（2026-12-06 实测 TLS 握手 7–13 秒，时常失败），地点搜索会超时；国内部署不受影响。本机要稳定联调，可以把 `restapi.amap.com` 设为直连，或用环境变量 `INCHWAY_AMAP_TIMEOUT=15s` 临时放宽超时。

## 约定

- 业务代码取时间只用注入的 `Clock`（`ClockConfig`），禁止直接调用 `now()`（铁律 2）。数据库函数也不调用 `now()`，时刻由应用传入。
- 接口统一返回 `{code, message, data, traceId}`；错误码见 `ErrorCode`（`A` 用户端、`B` 系统、`C` 第三方）。系统错误不向客户端暴露内部信息。
- 新接口先写 OpenAPI 注解（`@Tag`、`@Operation`、`@Schema`），再生成前端类型（铁律 6）。
- 坐标入库前用 `CoordTransformer.toWgs84(p, crs)`，返回前用 `fromWgs84(p, crs)`；接口参数 `crs` 默认 `GCJ02`。

## fusion-core 怎么用

```java
VirtualClock clock = new VirtualClock(Instant.parse("2026-12-01T00:00:00Z"));   // 服务端注入 ClockConfig 的 Clock
FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);

ObstacleEvent e = engine.newEvent(TypeParams.of("A01", Duration.ofHours(2)));
engine.apply(e, Evidence.report(userId, reputation.reliability(), aiProb));   // 返回 EvidenceRecord，存进 obstacle_evidence
double p = engine.credibility(e);                                              // 惰性计算当前可信度

// 定时任务：WHERE next_transition_at <= now
TickOutcome o = engine.tick(e);   // statusChanged → 刷新路网惩罚；expectedEndReached → 推送主动求证
```

- 仿真和测试用 `VirtualClock` 推进虚拟时间。
- 引擎不是线程安全的：同一事件的并发更新由服务端用乐观锁（`obstacle_event.version`）串行化。
- 结束的事件（失效、驳回、办结）不再接收证据，新证据由关联层新建事件并记录 `previous_event_id`（§6.2.1）。
- 参数默认值与规划 §6.2.8 一致；`FusionEngineSelfCheckTest` 复现了规划里的五个参数自检算例，改参数时要同步更新规划。
