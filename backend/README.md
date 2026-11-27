# backend：寸步无碍后端

Maven 多模块，模块划分见规划 §4.4。Java 17，Spring Boot 3.5.16。

| 模块 | 内容 | 状态 |
|---|---|---|
| `inchway-common` | 统一响应 `ApiResponse`、错误码 `ErrorCode`、业务异常、分页；坐标转换 `CoordTransformer`（WGS-84 ↔ GCJ-02，铁律 1）；本地平面坐标系 `LocalProjection`（按经度自动选 CGCS2000 3 度带）。纯 Java | 15 个测试 |
| `fusion-core` | ★ 可信度融合引擎（规划 §6.2）：对数几率融合、类型半衰期衰减、迟滞状态机、有期限事件、上报者信誉。纯 Java，不依赖 Spring（铁律 3），生产与仿真共用 | 30 个测试 |
| `inchway-server` | Spring Boot 应用：全局时钟、追踪号、统一异常处理、OpenAPI；Flyway 迁移 V1 建表、V2 可信度函数、V3 分类种子、V4 用户与组织；分类接口；登录鉴权（Sa-Token）与演示账号；对象存储（S3 协议） | 26 个测试（其中 21 个要连数据库，4 个还要连 RustFS） |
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
- 接口文档：<http://localhost:8080/swagger-ui.html>，OpenAPI JSON：<http://localhost:8080/v3/api-docs>。
- 只想看看效果、不想动开发库时，连测试库启动：`java -jar … --spring.datasource.url=jdbc:postgresql://localhost:15432/inchway_test`（先跑一次测试，让测试库建好）。

## 登录与演示账号

- `deploy/.env` 里配置了 `DEMO_PASSWORD` 时，启动会自动创建演示账号（已存在的不改），所有账号共用这个密码；生产环境不配置就不会创建。
- 账号：`admin`（超级管理员）、`operator`（运营）、`reviewer`（审核员）、`handler-city` / `handler-estate`（处置单位，分属两个演示组织）、`volunteer1` / `volunteer2`（志愿者）、`public1` / `public2`（公众）、`assisted1`（求助用户）。
- 登录：`POST /api/v1/auth/login`，之后请求带 `Authorization: Bearer <token>`。会话先存内存，**服务端重启后要重新登录**（W4 改存 Redis）。
- 鉴权规则在 `SaTokenConfig`：`/api/v1/**` 默认要登录（登录、分类接口除外），`/api/v1/admin/**` 只允许管理端角色。

## 对象存储

- 只走 S3 协议（铁律 7）：业务代码依赖 `ObjectStorage` 接口，实现是 `S3ObjectStorage`（AWS SDK v2）。本地连 RustFS（`http://localhost:19000`），上云换 OSS/COS 只改 `S3_*` 环境变量。
- 启动时桶不存在就自动创建（`inchway-raw` 私有原图、`inchway-public` 打码图）；连不上存储只记警告，不影响启动。
- `MediaService.storeReportPhoto`：按文件内容判断格式（只收 JPEG、PNG，最大 10 MB），读出尺寸，键为 `reports/年/月/日/随机ID.扩展名`。
- 标了 `@RequiresObjectStorage` 的测试要连本地 RustFS，连不上时跳过。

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
