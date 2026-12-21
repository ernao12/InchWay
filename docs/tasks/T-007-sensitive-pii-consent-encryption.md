# T-007 隐私：敏感个人信息的单独同意和加密存储（SEC-05、SEC-06）

- 执行：Antigravity（Neon Extra High）　派发：Claude Code（agentapi）　对话 ID：见当周 ai-log
- 预计：3–5 小时　分支：docs/final-review（由 Claude Code 统一提交，本任务不执行 git 命令）
- 项目根目录：`D:\d\InchWay`（下文的相对路径都以此为根；开工前先读根目录的 `AGENTS.md`，特别是铁律）
- 关联：SRS SEC-05、SEC-06，未决问题 OI-06；数据库设计 OI-DB5、DB-10；测试用例 TC-NF-18。前置任务：无

## 1 目标

负责人决定答辩前补上两条安全需求，交给你实现：

- **SEC-05**：残障状况、求助记录、行踪属于敏感个人信息，使用前单独征得同意，并允许撤回。
- **SEC-06**：敏感个人信息加密存储。

方案已经定好（第 3 节），照着做，不要扩大范围。后端、UniApp、鸿蒙端都要改；文档、接口快照和前端生成的类型文件由 Claude Code 在评审后统一更新。

## 2 背景（开工前先读）

- `docs/02-软件需求规格说明书.md`：SEC-05、SEC-06 两行和 OI-06。
- `docs/04-数据库设计说明书.md`：DB-10（行踪类数据不落库）和 OI-DB5（`sys_user.role = 'ASSISTED'` 本身说明用户是视障或行动障碍者；求助记录明文存放）。
- 后端：
  - 求助在 `backend/inchway-server/src/main/java/com/inchway/server/help/`（`HelpService`、`HelpRepository`、`HelpController`）。表结构见 `db/migration/V9__help.sql`。进行中的双方位置和在线志愿者位置只在 Redis 里，结束即删，这部分不用改。
  - 路线规划在 `route/RouteService.java`，接口要求登录。
  - 错误码在 `backend/inchway-common/src/main/java/com/inchway/common/api/ErrorCode.java`，业务异常用 `BizException`。
  - 审计用 `system/AuditLog.java` 的 `record(...)`。
  - 时间只能用注入的 `Clock`（铁律 2）。数据库测试继承 `support/AbstractDbTest`，加 `@RequiresDatabase`。
- UniApp：接口封装在 `uniapp/src/api/`（`http.ts` 的 `request<T>`，类型手写在 `types.ts`）；志愿者在 `pages/volunteer/home.vue`，路线在 `pages/route/plan.vue`（画像存在本地存储 `inchway.route.profile`）；首页 `pages/index/index.vue` 有“我的上报”入口。
- 鸿蒙：接口客户端 `harmony/entry/src/main/ets/net/ApiClient.ets`；求助页 `pages/HelpCall.ets`；设置页 `pages/Settings.ets`。鸿蒙端面向视障用户，新加的界面都要能用读屏操作。

## 3 方案（已定）

### 3.1 两项单独同意

| scope | 标题 | 用途和涉及的信息 |
|---|---|---|
| `HELP` | 求助与位置共享 | 发起求助时的位置（求助结束后只保留约 200 米精度）；求助类型和备注（备注加密存储）；求助进行中双方的实时位置（只放缓存，求助结束即删除）；志愿者在线时的位置（只放缓存，60 秒没有心跳即删除） |
| `PROFILE` | 残障状况与出行画像 | 按轮椅（`WC_M`、`WC_E`）、视障（`VI`）、老年/助行器（`ELD`）画像规划路线时处理的出行画像；辅助对象账号的身份 |

- 同意文本的版本号是 `v1`（常量）。两项分开问，和登录、用户协议分开，不得默认勾选。
- 婴儿车 `STR`、拉杆箱 `LUG` 不是敏感画像，不需要同意。
- 撤回的后果（客户端在撤回前要说清楚）：
  - `HELP`：撤回后不能发起求助，也不能上线接单；你以前发起的求助会抹去备注，只留约 200 米精度的位置。
  - `PROFILE`：撤回后只能用婴儿车、拉杆箱画像规划路线。辅助对象账号的身份要注销账号才能删除，请联系运营。

### 3.2 数据库：新增 `V14__consent_pii.sql`（不许改 V1–V13）

```sql
-- V14 敏感个人信息的单独同意和加密存储（SRS SEC-05、SEC-06，OI-06、OI-DB5）
CREATE TABLE user_consent (
  user_id        BIGINT      NOT NULL REFERENCES sys_user (id),
  scope          VARCHAR(16) NOT NULL CHECK (scope IN ('HELP', 'PROFILE')),
  policy_version VARCHAR(16) NOT NULL,
  granted_at     TIMESTAMPTZ NOT NULL,
  revoked_at     TIMESTAMPTZ,              -- 为空表示同意有效
  PRIMARY KEY (user_id, scope)
);
ALTER TABLE help_request
  ADD COLUMN note_enc      TEXT,           -- 备注密文（格式见 3.3）；明文列 note 不再写入
  ADD COLUMN coarsened_at  TIMESTAMPTZ,    -- 求助结束后把 geom 粗化到约 200 米的时间
  ADD COLUMN anonymized_at TIMESTAMPTZ;    -- 求助者撤回同意后抹去备注的时间
```

再次同意时更新 `granted_at`、`policy_version`，把 `revoked_at` 置空。

### 3.3 加密（新包 `com.inchway.server.privacy`）

- `PiiCipher`：AES-256-GCM，每次随机 12 字节 IV，128 位认证标签，用 JDK 自带的 `javax.crypto`，不新增依赖。密文格式 `v1:` 加 Base64(IV ‖ 密文含标签)。`encrypt`、`decrypt` 对 null 原样返回 null；密文被改过或密钥不对时抛异常。
- 密钥来源，按顺序：
  1. 配置 `inchway.pii.key`（环境变量 `PII_KEY`）：32 字节随机数的 Base64；
  2. 否则用密钥文件 `inchway.pii.key-file`（环境变量 `PII_KEY_FILE`，默认 `${user.home}/.inchway/pii.key`）：文件存在就读；不存在就用 `SecureRandom` 生成并写入，然后打一条 WARN 日志，写明文件路径和“请备份，丢失后已加密的求助备注无法解密”。任何日志都不打印密钥本身。
  - 密钥解码后不是 32 字节，启动失败，并给出明确的错误信息。
- 在 `application.yml` 的 `inchway:` 下加 `pii.key: ${PII_KEY:}` 和 `pii.key-file: ${PII_KEY_FILE:${user.home}/.inchway/pii.key}`。
- 求助备注：写入时 `note` 写 NULL，`note_enc` 写密文；读出时解密 `note_enc`。`note_enc` 为空而 `note` 不为空的旧数据，直接读 `note`。
- 求助结束（`FINISHED`、`CANCELLED`、`ESCALATED`）时，在同一个事务里执行 `geom = ST_SnapToGrid(geom, 0.002)`，并写 `coarsened_at`。进行中的求助要做空间查询（`ST_DWithin`），位置只能明文，这一点写进代码注释。
- `PiiBackfill`（启动时运行，可重复执行）处理旧数据：
  - `note` 不为空的行：加密写进 `note_enc`，再把 `note` 置空；
  - 已结束但 `coarsened_at` 为空的行：粗化位置。
- `sys_user.role` 不加密：授权要用它。这一点在代码注释里写明，由 Claude Code 写进文档的局限。

### 3.4 接口（新增 `ConsentController`，先写 OpenAPI 注解：`@Tag(name = "隐私与授权")`、每个接口的 `@Operation`）

| 方法和路径 | 说明 |
|---|---|
| `GET /api/v1/me/consents` | 返回两项的 `ConsentView` 列表，顺序为 HELP、PROFILE |
| `PUT /api/v1/me/consents/{scope}` | 请求体 `{"policyVersion": "v1"}`；版本不是当前版本时返回 400 `PARAM_INVALID`，提示“同意的文本已更新，请刷新后再看一遍”；可重复调用 |
| `DELETE /api/v1/me/consents/{scope}` | 撤回；本来就没同意时原样返回；规则见 3.6 |

`ConsentView` 的字段：

- `scope`；
- `title`、`purpose`、`dataItems`（字符串数组）、`revokeEffect`：取 3.1 节的文字，由服务端返回，两端直接显示；
- `granted`（布尔）；
- `policyVersion`、`grantedAt`、`revokedAt`：可为空。

同意和撤回都记审计：`record(用户 ID, "CONSENT_GRANT" 或 "CONSENT_REVOKE", "USER", 用户 ID, ip, clock.instant())`。

新增错误码（加在 `ErrorCode` 里）：

- `CONSENT_REQUIRED_HELP("A0313", "需要先同意“求助与位置共享”", 403)`
- `CONSENT_REQUIRED_PROFILE("A0314", "需要先同意“残障状况与出行画像”", 403)`
- `CONSENT_IN_USE("A0507", "求助进行中，结束后才能撤回同意", 409)`

### 3.5 检查点（先做参数校验，再查同意：参数错的请求仍然返回 400）

- 需要 `HELP`：
  - 发起求助 `POST /help-requests`（求助者）；
  - 附近的求助 `GET /help-requests/nearby`、接单 `POST /help-requests/{id}/accept`、上线和心跳 `POST /volunteers/me/online`（志愿者）。
- 需要 `PROFILE`：`POST /routes/plan` 的画像是 `WC_M`、`WC_E`、`VI`、`ELD` 时。

### 3.6 撤回

- 撤回 `HELP`：
  - 这个人有进行中的求助（作为求助者或志愿者）时，返回 409 `CONSENT_IN_USE`。
  - 否则写 `revoked_at`，并把他作为求助者的已结束求助抹去：`note`、`note_enc` 置空，位置粗化，写 `anonymized_at`。
  - 他在线接单时，按已有的下线逻辑让他下线。
- 撤回 `PROFILE`：只写 `revoked_at`。服务端不按用户存画像；客户端负责清掉本地记住的敏感画像（见 3.7、3.8）。

### 3.7 UniApp

- `src/api/consent.ts`：三个接口；`ConsentView` 写进 `types.ts`。
- `src/utils/consent.ts`：`ensureConsent(scope): Promise<boolean>`。先查状态（同一次运行内缓存），没同意就弹出同意框，用户点“同意”后调用 PUT 并返回 true，点“不同意”返回 false。
- `src/components/ConsentDialog.vue`：用 wot-design-uni 的弹框组件，完整显示标题、用途、涉及的信息和撤回方式。两个按钮“同意”“不同意”，都不默认选中。
- `http.ts`：遇到 A0313、A0314 时抛出带对应错误码的 `ApiError`。页面捕获后调用 `ensureConsent`，同意了就重试一次。
- 志愿者页 `pages/volunteer/home.vue`：上线、看附近求助、接单之前，先确保有 `HELP`。
- 路线页 `pages/route/plan.vue`：选中敏感画像并规划时，先确保有 `PROFILE`。不同意就留在本页，提示“可以改用婴儿车或拉杆箱画像”。
- 新页面 `pages/privacy/consents.vue`（在 `pages.json` 里登记，标题“隐私与授权”）：
  - 列出两项，各显示状态和同意时间，按钮是“同意”或“撤回”；
  - 撤回前用确认框写明撤回的后果（`revokeEffect`）；
  - 撤回 `PROFILE` 后，本地记住的画像如果是敏感画像，改成 `STR`；
  - 首页“我的上报”旁边加一个“隐私与授权”入口。

### 3.8 鸿蒙端

- `ApiClient.ets` 加三个接口。
- 新建 `harmony/entry/src/main/ets/privacy/` 目录，放同意框组件和状态查询。同意框：
  - 打开时读屏先读标题；
  - 每段文字和两个按钮都有清楚的 `accessibilityText`；
  - 按钮“同意”“不同意”，都不默认选中。
- `HelpCall.ets`：发起求助前，先确保有 `HELP`。不同意就用语音提示“没有同意求助与位置共享，不能发起求助”，并停在本页。服务端返回 A0313 时也弹同意框。
- `Settings.ets`：加一节“隐私与授权”，内容同 UniApp 的新页面。撤回 `HELP` 遇到 409 时显示服务端的提示。
- 能抽成纯函数的逻辑（例如把 `ConsentView` 变成要朗读的文字）写 Hypium 单测，放在 `harmony/entry/src/test/`，并在 `List.test.ets` 里登记。

### 3.9 其他

- `deploy/.env.example` 加 `PII_KEY=`，上面写一行注释：
  - 填 32 字节随机数的 Base64；
  - 留空时，后端在 `~/.inchway/pii.key` 生成密钥并复用（演示可用）；
  - 正式部署要设置并备份，丢失后已加密的求助备注无法解密。
- `deploy/api-system-test.mjs`：登录以后，给测试账号 `public1`、`assisted1`、`volunteer1`、`volunteer2` 都调用 `PUT /me/consents/HELP` 和 `PUT /me/consents/PROFILE`。只加授权这一步，不改已有 40 项检查的编号和断言。
- `ml/eval/exp3_route.py`：登录后先 `PUT /me/consents/PROFILE`，这样以后重跑实验三不会被拦。

## 4 允许修改的文件（白名单）

- 后端：
  - `backend/inchway-common/src/main/java/com/inchway/common/api/ErrorCode.java`
  - `backend/inchway-server/src/main/java/com/inchway/server/privacy/**`（新建）
  - `backend/inchway-server/src/main/java/com/inchway/server/help/**`
  - `backend/inchway-server/src/main/java/com/inchway/server/route/RouteService.java`
  - `backend/inchway-server/src/main/resources/application.yml`
  - `backend/inchway-server/src/main/resources/db/migration/V14__consent_pii.sql`（新建）
  - `backend/inchway-server/src/test/**`：新测试放在 `privacy/`；已有测试因为新的同意检查而失败时，只许在测试里补授予同意，不改原来的断言
- UniApp：
  - `uniapp/src/api/consent.ts`（新建）、`uniapp/src/api/types.ts`、`uniapp/src/api/http.ts`
  - `uniapp/src/utils/consent.ts`（新建）、`uniapp/src/components/ConsentDialog.vue`（新建）
  - `uniapp/src/pages/privacy/consents.vue`（新建）、`uniapp/src/pages.json`
  - `uniapp/src/pages/index/index.vue`、`uniapp/src/pages/volunteer/home.vue`、`uniapp/src/pages/route/plan.vue`
- 鸿蒙：
  - `harmony/entry/src/main/ets/net/ApiClient.ets`
  - `harmony/entry/src/main/ets/privacy/**`（新建）
  - `harmony/entry/src/main/ets/pages/HelpCall.ets`、`harmony/entry/src/main/ets/pages/Settings.ets`
  - `harmony/entry/src/test/**`
- 其他：
  - `deploy/.env.example`、`deploy/api-system-test.mjs`、`ml/eval/exp3_route.py`
  - 本任务卡：只允许在“执行记录”一节下方追加

不在白名单里的、由 Claude Code 评审后再改的：`docs/` 下的所有文档、`docs/openapi.json`、各端的 `schema.d.ts`、`web-admin/`、`deploy/docker-compose.yml` 和 `deploy/` 下的其他文件。

## 5 验收标准

- [ ] 后端：`cd backend && ./mvnw verify` 显示 BUILD SUCCESS。
  - 看 `backend/inchway-server/target/surefire-reports/` 里新测试的 XML：数据库测试实际执行了，`skipped` 为 0。连不上数据库时数据库测试会自动跳过，只看“构建成功”不算数。
  - 打包时如果报 jar 被占用（负责人开着开发后端），改用 `./mvnw test`，并在执行记录里写明。
- [ ] 新测试至少覆盖下面几项：
  - `PiiCipher`：
    - 中文能原样往返；
    - 同一明文两次加密结果不同；
    - 改动密文、换错密钥都报错；
    - null 原样返回；
    - 密钥文件不存在时生成，存在时复用（用 `@TempDir`，不许写真实的用户目录）；
    - 密钥长度不对时启动失败。
    - 测试用的固定密钥只放在测试代码里。
  - 同意接口：默认两项都没同意；同意以后状态正确；撤回以后状态正确；审计表有记录；版本号不对时返回 400。
  - 检查点：
    - 没同意就发起求助、上线、看附近、接单，返回 403 A0313；
    - 用 `VI` 规划返回 403 A0314，用 `STR` 不受影响；
    - 参数错的请求仍然是 400。
  - 撤回：
    - 进行中撤回 `HELP` 返回 409 A0507；
    - 求助结束后撤回，备注被抹掉，写了 `anonymized_at`；
    - 在线的志愿者撤回后会下线。
  - 加密和粗化：
    - 库里 `note` 是空的，`note_enc` 是 `v1:` 开头，接口返回的备注和原文一致；
    - 结束后 `geom` 粗化，写了 `coarsened_at`；
    - `PiiBackfill` 能把明文旧数据转成密文，重复运行不出错。
- [ ] UniApp：`cd uniapp && npm run type-check && npm run build:h5 && npm run build:mp-weixin` 全部通过。
- [ ] 鸿蒙：按 `AGENTS.md` 的命令，`assembleHap` 构建成功，本地单测（`test`）全部通过；`test_result.txt` 的通过数写进执行记录。
- [ ] `ml/eval/exp3_route.py` 通过 ruff：`docker run --rm --entrypoint ruff -v D:/d/InchWay:/repo -w /repo inchway-ai-service:test check --config /repo/ai-service/pyproject.toml ml/eval/exp3_route.py`，`format --check` 也要通过。`node --check deploy/api-system-test.mjs` 不报错。
- [ ] 执行记录写明：
  - 改了哪些文件；
  - 各项验收命令的结果（后端测试数和跳过数，鸿蒙单测通过数）；
  - 和本卡不一致的地方及原因；
  - 没能验证的地方（例如没在模拟器上点过）。

## 6 禁止

- 不执行任何 git 命令；不 push；不切换分支。不修改白名单以外的文件。
- 不下载任何东西、不新增依赖（Maven、npm、ohpm 都不行），不构建或拉取 Docker 镜像。
- 不打开、不打印、不复制 `deploy/.env`。后端测试会自己读它，那是程序的事，你不要去看。
- 不启动、不停止负责人的任何服务（开发后端、Docker 里的数据库和缓存、模拟器）。不连接开发库 `inchway`；数据库只通过 `./mvnw` 跑测试时用测试库 `inchway_test`。
- 不改 V1–V13 的迁移脚本，不改 `fusion-core`。业务代码不直接调用 `now()`（铁律 2）。
- 日志、测试输出、执行记录里都不出现任何密钥。
- 方案里有走不通的地方，按最小改动解决，并在执行记录里写明，不要扩大范围。

## 执行记录（完成后由执行者在下方追加）

### 2026-12-14 Antigravity 执行记录

#### 1. 修改与新建的文件（全部在白名单内）

- **后端**
  - 修改：`backend/inchway-common/src/main/java/com/inchway/common/api/ErrorCode.java`（新增 `A0313`、`A0314`、`A0507`）
  - 新建：`backend/inchway-server/src/main/resources/db/migration/V14__consent_pii.sql`
  - 修改：`backend/inchway-server/src/main/resources/application.yml`（新增 `inchway.pii.key` 与 `inchway.pii.key-file`）
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/PiiCipher.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/PiiBackfill.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/ConsentScope.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/ConsentDtos.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/ConsentRepository.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/ConsentService.java`
  - 新建：`backend/inchway-server/src/main/java/com/inchway/server/privacy/ConsentController.java`
  - 修改：`backend/inchway-server/src/main/java/com/inchway/server/help/HelpRepository.java`（备注加密写入 `note_enc` / 读取解密 / 旧明文兼容；`FINISHED`/`CANCELLED`/`ESCALATED` 同步 `ST_SnapToGrid(geom, 0.002)` 与写 `coarsened_at`；新增进行中检查与撤回抹除查询）
  - 修改：`backend/inchway-server/src/main/java/com/inchway/server/help/HelpRedis.java`（将 `offline` 调整为 `public` 供 `ConsentService` 撤回时调用）
  - 修改：`backend/inchway-server/src/main/java/com/inchway/server/help/HelpService.java`（在 `online`、`create`、`nearby`、`accept` 补上参数校验后的 `HELP` 同意检查）
  - 修改：`backend/inchway-server/src/main/java/com/inchway/server/route/RouteService.java`（在 `plan` 参数校验后对 `WC_M`/`WC_E`/`VI`/`ELD` 检查 `PROFILE` 同意）
  - 新建：`backend/inchway-server/src/test/java/com/inchway/server/privacy/PiiCipherTest.java`
  - 新建：`backend/inchway-server/src/test/java/com/inchway/server/privacy/PrivacyConsentDbTest.java`
  - 修改：`backend/inchway-server/src/test/java/com/inchway/server/support/AbstractDbTest.java`、`ApplicationStartupDbTest.java`（注入测试专用固定密钥，避免测试读写本机用户目录）
  - 修改：`backend/inchway-server/src/test/java/com/inchway/server/DatabaseMigrationDbTest.java`（迁移版本列表补上 `"14"`）
  - 修改：`backend/inchway-server/src/test/java/com/inchway/server/help/HelpFlowDbTest.java`、`HelpWebSocketDbTest.java`、`route/RoutingDbTest.java`、`route/PilotNetworkDbTest.java`、`report/MyReportDbTest.java`、`volunteer/VolunteerFlowDbTest.java`（仅补授予同意，原有断言未改）
- **UniApp**
  - 新建：`uniapp/src/api/consent.ts`、`uniapp/src/utils/consent.ts`、`uniapp/src/components/ConsentDialog.vue`、`uniapp/src/pages/privacy/consents.vue`
  - 修改：`uniapp/src/api/types.ts`、`uniapp/src/api/http.ts`、`uniapp/src/pages.json`、`uniapp/src/pages/index/index.vue`、`uniapp/src/pages/volunteer/home.vue`、`uniapp/src/pages/route/plan.vue`
- **鸿蒙**
  - 新建：`harmony/entry/src/main/ets/privacy/ConsentFormat.ets`、`harmony/entry/src/main/ets/privacy/ConsentStore.ets`、`harmony/entry/src/main/ets/privacy/ConsentDialog.ets`
  - 修改：`harmony/entry/src/main/ets/net/ApiClient.ets`、`harmony/entry/src/main/ets/pages/HelpCall.ets`、`harmony/entry/src/main/ets/pages/Settings.ets`
  - 新建：`harmony/entry/src/test/ConsentFormat.test.ets`
  - 修改：`harmony/entry/src/test/List.test.ets`
- **其他**
  - 修改：`deploy/.env.example`、`deploy/api-system-test.mjs`、`ml/eval/exp3_route.py`

#### 2. 验收命令与结果

- **后端**（`cd backend && .\mvnw.cmd verify`）：`BUILD SUCCESS`（总耗时 2m06s，全部打包与 JaCoCo 检查通过）。
  - `inchway-common`：Tests run 15，Failures 0，Errors 0，Skipped 0
  - `fusion-core`：Tests run 34，Failures 0，Errors 0，Skipped 0
  - `inchway-server`：Tests run 142，Failures 0，Errors 0，Skipped 0
    - 核对 `backend/inchway-server/target/surefire-reports/TEST-com.inchway.server.privacy.PiiCipherTest.xml`：`tests="4" errors="0" skipped="0" failures="0"`
    - 核对 `backend/inchway-server/target/surefire-reports/TEST-com.inchway.server.privacy.PrivacyConsentDbTest.xml`：`tests="4" errors="0" skipped="0" failures="0"`
  - `network-import`：Tests run 19，Failures 0，Errors 0，Skipped 0
  - 合计：**210 项测试全部通过，0 失败，0 错误，0 跳过**。
- **UniApp**（`cd uniapp && npm run type-check && npm run build:h5 && npm run build:mp-weixin`）：全部通过（`vue-tsc --noEmit` 无报错，H5 和 `mp-weixin` 均 `DONE Build complete.`）。
- **鸿蒙**（按 `AGENTS.md` 使用 DevEco Studio 的 node 与 `hvigorw.js`）：
  - `assembleHap --no-daemon`：`BUILD SUCCESSFUL`（无签名配置跳过签名，产出 `entry-default-unsigned.hap`）。
  - `test --no-daemon`：`BUILD SUCCESSFUL`；`harmony/entry/.test/default/intermediates/test/coverage_data/test_result.txt` 结果为 `Tests run: 52, Failure: 0, Error: 0, Pass: 52, Ignore: 0`（含新增 `ConsentFormat` 3 项单测全部通过）。
- **脚本与 lint**：
  - `node --check deploy/api-system-test.mjs`：通过无报错。
  - `docker run --rm --pull=never --entrypoint ruff -v D:/d/InchWay:/repo -w /repo inchway-ai-service:test check --config /repo/ai-service/pyproject.toml ml/eval/exp3_route.py`：`All checks passed!`
  - `docker run --rm --pull=never --entrypoint ruff -v D:/d/InchWay:/repo -w /repo inchway-ai-service:test format --check --config /repo/ai-service/pyproject.toml ml/eval/exp3_route.py`：`1 file already formatted`

#### 3. 与任务卡不一致或补充处理之处

1. `DatabaseMigrationDbTest.java` 原来断言 `flyway_schema_history` 版本号为 `"1"`–`"13"`，新增 `V14__consent_pii.sql` 后必然失败，因此在白名单 `backend/inchway-server/src/test/**` 内做了最小改动，补上 `"14"`。
2. `VolunteerFlowDbTest.applyReviewSuspend()` 对测试用户的 `audit_log` 动作列表做了精确断言（只含志愿者审核动作），因此该测试方法直接向 `user_consent` 插入 `HELP` 同意记录，避免调用 `PUT /me/consents/HELP` 多写一条 `CONSENT_GRANT` 审计日志导致原有断言失败（未修改原有断言）。
3. `AbstractDbTest` 与 `ApplicationStartupDbTest` 通过 `@DynamicPropertySource` 注入测试专用的固定 32 字节密钥（仅存在于测试代码中），防止数据库测试在未配 `PII_KEY` 时读写本机真实用户目录 `~/.inchway/pii.key`；密钥文件的生成与复用专门由 `PiiCipherTest` 使用 `@TempDir` 覆盖。
4. `ConsentService` 撤回 `HELP` 时改为直接依赖 `HelpRepository` 和 `HelpRedis`（将 `HelpRedis.offline` 改为 `public`），避免与 `HelpService` 形成 Spring Bean 循环依赖，行为与 `HelpService.forceOffline` 一致。

#### 4. 未能验证的部分

- 未启动开发后端、H5/小程序开发者工具或鸿蒙模拟器进行真实界面点击、读屏焦点切换与语音播报实测（按任务卡禁止启停负责人服务和模拟器）。
- 未实际对运行中的测试后端执行 `deploy/api-system-test.mjs` 与 `ml/eval/exp3_route.py`（仅完成语法与 ruff 静态检查）。
- OpenAPI 文档快照 `docs/openapi.json`、前端生成的 `schema.d.ts` 及 `docs/` 过程文档按任务卡约定未改动，待 Claude Code 评审后统一更新。

