# AGENTS.md — 寸步无碍（InchWay）

> 本文件是 Claude Code 和 Antigravity 共用的仓库规则。`CLAUDE.md` 通过 `@AGENTS.md` 引用它；派给 Antigravity 的任务会要求它开工前先读本文件。

## 项目一句话

城市微尺度无障碍障碍的众包感知、可信度融合与协同出行平台。三端：Web 管理端（市政/公益运营监管）、UniApp 微信小程序（公众随手拍、画像化路线、志愿者）、鸿蒙原生端（视障/行动障碍者辅助）。完整规划见 `docs/00-软件开发计划.md`。

## 目录地图

| 目录 | 内容 | 创建时间 |
|---|---|---|
| `backend/` | Spring Boot 3（Maven 多模块：inchway-common、fusion-core、fusion-sim、inchway-server） | W2 |
| `ai-service/` | Python FastAPI：多模型识别、隐私打码、图片去重 | W2 |
| `web-admin/` | Vue 3 + Vite + TypeScript + Element Plus + ECharts + 高德 JS API 2.0（地图全部是高德，GCJ-02） | W2 |
| `uniapp/` | uni-app（Vue 3 + Vite + TS，CLI 工程，只编 H5 和微信小程序）+ wot-design-uni | W2 |
| `harmony/` | 鸿蒙原生工程（ArkTS，Stage 模型），由 DevEco Studio 向导创建 | W0 |
| `ml/` | 评测、众包仿真、盲道模型训练脚本与实验报告 | W1 起 |
| `data/` | 试点路网、分类字典、数据集清单（大文件不入库） | W1 起 |
| `deploy/` | docker-compose、数据库初始化脚本、`.env.example` | W0 |
| `docs/` | GB/T 8567-2006 过程文档、ADR、AI 日志、任务卡、周报 | 持续 |

## 常用命令

```bash
# 启动基础设施（PostgreSQL + PostGIS + pgRouting、Redis、RustFS）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d

# 检查空间扩展是否就绪
docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec postgres \
  psql -U inchway -d inchway -c "SELECT postgis_full_version(), pgr_version();"

# 鸿蒙工程命令行构建（Git Bash；DevEco Studio 装在 D:\DevEco Studio）
# 没有签名配置时会跳过签名，产出 harmony/entry/build/default/outputs/default/entry-default-unsigned.hap，可装到模拟器
cd harmony && DEVECO_SDK_HOME="D:\\DevEco Studio\\sdk" "/d/DevEco Studio/tools/node/node.exe" \
  "/d/DevEco Studio/tools/hvigor/bin/hvigorw.js" --mode module -p module=entry@default \
  -p product=default -p buildMode=debug assembleHap --no-daemon

# 鸿蒙本地单测（Hypium，不用模拟器）：结果在 entry/.test/default/intermediates/test/coverage_data/test_result.txt
cd harmony && DEVECO_SDK_HOME="D:\\DevEco Studio\\sdk" "/d/DevEco Studio/tools/node/node.exe" \
  "/d/DevEco Studio/tools/hvigor/bin/hvigorw.js" --mode module -p module=entry@default -p product=default test --no-daemon

# 装到模拟器并运行（模拟器先在 DevEco 的 Device Manager 里启动；命令行启动模拟器会卡住）
HDC="/d/DevEco Studio/sdk/default/openharmony/toolchains/hdc.exe"
"$HDC" install -r harmony/entry/build/default/outputs/default/entry-default-unsigned.hap
"$HDC" rport tcp:8080 tcp:18080               # 应用默认连模拟器里的 http://127.0.0.1:8080，转到电脑上的开发后端 18080（连测试库后端改成 18090）
"$HDC" shell aa force-stop com.inchway.assist && "$HDC" shell aa start -a EntryAbility -b com.inchway.assist
"$HDC" shell hilog | grep INCHWAY_PROBE      # 能力检测结果；看到 done| 后按 Ctrl+C 结束
```

```bash
# 后端（Maven 多模块，Java 17）：编译 + 全部测试 + 打包；不用装 Maven，mvnw 会用缓存或自动下载
cd backend && ./mvnw verify
# 覆盖率报告（JaCoCo）在各模块 target/site/jacoco/index.html；fusion-core 行覆盖率低于 90% 时 verify 失败；-Djacoco.skip=true 跳过统计
# 数据库测试（@RequiresDatabase）要先启动上面的 docker compose（PostgreSQL 和 Redis），连不上时自动跳过；测试库 inchway_test 和 Redis 1 号库每次重建
# 启动服务端（首次启动会在开发库 inchway 上执行 Flyway 迁移）；接口文档 http://localhost:18080/swagger-ui.html
cd backend && ./mvnw -DskipTests package && java -jar inchway-server/target/inchway-server-0.1.0-SNAPSHOT.jar
# 接口系统测试（黑盒，40 条检查，编号同 docs/09-软件测试说明.md）：后端要用测试库、模拟 AI、演示时钟启动（预览配置 backend-testdb，端口 18090）；
# 脚本会写入测试数据，不要对有真实数据的库运行；演示账号的密码在测试夹具 AbstractDbTest 里，脚本不打印密码和令牌
INCHWAY_TEST_PASSWORD=<演示账号的密码> node deploy/api-system-test.mjs --base http://localhost:18090 --json api-result.json
# 答辩前检查（只读，可以对开发库运行）：服务、AI 模式、演示账号、演示时钟；演示准备和排错见 docs/12-部署运维手册.md
INCHWAY_DEMO_PASSWORD=<DEMO_PASSWORD 的值> node deploy/smoke-check.mjs
```

```bash
# Python AI 服务（本机不装 Python，都在 Docker 里；在仓库根目录执行）
docker build -f ai-service/Dockerfile --target test .     # ruff + pytest
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build ai-service   # http://localhost:18000/docs
```

```bash
# Web 管理端：开发服务器 http://localhost:15173（/api 转发到开发后端 18080）；npm run dev:test 是测试用的一套（15183，转发到测试库后端 18090）；登录要管理端账号
cd web-admin && npm install && npm run dev
cd web-admin && npm run build          # vue-tsc 类型检查 + 打包
cd web-admin && npm run api:types      # 后端接口改了以后，从运行中的后端重新生成 src/api/schema.d.ts（铁律 6）

# UniApp：H5 开发服务器 http://localhost:15174（转发到 18080）；npm run dev:h5:test 是测试用的一套（15184，转发到 18090）；小程序产物在 dist/build/mp-weixin，用微信开发者工具导入
cd uniapp && npm install && npm run dev:h5
cd uniapp && npm run type-check && npm run build:h5 && npm run build:mp-weixin
cd uniapp && npm run api:types
```

```bash
# 试点路网（两个片区：校园 + 花庄站）：下载 OSM 数据并生成 R__pilot_network.sql 和 data/pilot/network.geojson，详见 data/pilot/README.md
cd backend && ./mvnw -q -pl network-import -am package -DskipTests && cd ..
java -jar backend/network-import/target/network-import-0.1.0-SNAPSHOT.jar fetch
java -jar backend/network-import/target/network-import-0.1.0-SNAPSHOT.jar build
```

- 本机开发端口都放在 1xxxx 段（开发库那套：后端 18080、Web 15173、H5 15174；测试库那套：后端 18090、Web 15183、H5 15184）：Windows 重启或 Docker/WSL 启动后会重新保留一批端口，5173、8080 都曾落在保留段里（`netsh interface ipv4 show excludedportrange protocol=tcp` 可查，见 `deploy/README.md`）。后端端口可用环境变量 `SERVER_PORT` 改。
- Claude 桌面版的预览配置在 `.claude/launch.json`：`backend`（开发库，18080）、`web-admin`、`uniapp-h5` 是负责人演示用的一套；`backend-testdb`（测试库 + 测试夹具里的演示密码 + 模拟 AI + 演示时钟，18090；跑后端测试前先停掉它，测试会强制重建测试库）、`web-admin-test`、`uniapp-h5-test` 是 Claude Code 测试用的一套，两套可以同时开。
- **开发库归负责人演示用，Claude Code 测试只用测试库**，不改开发库的数据和账号。演示前清空开发库用 `deploy/reset-dev-db.ps1`（见 `deploy/README.md`），不要 `docker compose down -v`（会连测试库一起删）。

各模块建好后在这里补充它的构建和测试命令。

## 铁律

1. 数据库坐标一律存 WGS-84（EPSG:4326）。客户端请求用 `crs` 参数声明坐标系（`GCJ02` 或 `WGS84`），转换只在 API 边界通过 `CoordTransformer` 完成。
2. 业务代码取时间只能用注入的 `Clock`（演示时钟依赖它），禁止直接调用 `now()`。
3. `fusion-core` 不得依赖 Spring。
4. 已执行过的 Flyway 迁移脚本不许修改，只能新增。
5. 不提交任何密钥：`deploy/.env` 不入库；新增配置项同步更新 `deploy/.env.example`。
6. 新接口先写 OpenAPI 注解，再生成前端类型。
7. 对象存储只走 S3 协议：本地用 RustFS，上云换 OSS/COS 时只改配置。
8. 不提交大文件（模型权重、数据集、视频）；数据集在 `data/` 中只保留清单和校验和。
9. 仓库路径和所有目录名、代码文件名只用英文、数字、连字符和下划线（Flyway 迁移脚本 `V1__xxx.sql`、Python 模块名需要下划线），不用空格、中文和其他符号：DevEco 的构建工具不接受含中文或特殊字符的路径（ADR-009）。只有 `docs/` 下的 Markdown 文档可以用中文文件名。

## 协作约定

- **提交信息**：Conventional Commits，如 `feat(backend): 新增证据融合接口`。AI 参与的提交加尾注 `AI-Assisted: claude-code` 或 `AI-Assisted: antigravity`。
- **分支**：`main` 受保护；功能分支用 `feat/`、`fix/`、`docs/` 前缀。Antigravity 的任务在 `feat/T-xxx` 分支或单独的工作树中进行，不与 Claude Code 同时改同一批文件。
- **任务卡**：放在 `docs/tasks/T-xxx-*.md`。执行者只改任务卡白名单内的文件，完成后在任务卡的“执行记录”一节追加记录。
- **文档**：Markdown + Mermaid，文件名用中文编号（如 `02-软件需求规格说明书.md`），首页带修订记录表。

## 完成定义（DoD）

编译通过；相关测试通过；没有新增 lint 错误；同步更新了相关文档或任务卡的执行记录。
