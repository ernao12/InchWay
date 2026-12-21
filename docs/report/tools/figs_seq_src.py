"""报告时序图的 Mermaid 源码（原先写在报告 Markdown 里，改为由 figkit.sequence 按模板样式出图）。"""

SEQ_SRC: dict[str, str] = {
    "5-4": """\
sequenceDiagram
  actor A as 受助者（鸿蒙端）
  participant S as 后端
  participant R as Redis
  actor V as 志愿者（UniApp）
  V->>S: 上线、每 10 秒心跳
  S->>R: 记录在线位置（GEO）
  A->>S: 发起求助（类型、位置、幂等键）
  S->>R: 查 1 公里内在线、空闲的志愿者
  S-->>V: WebSocket 推送新求助
  V->>S: 接单（带版本号的条件更新）
  S-->>A: 推送“已接单”、志愿者距离
  loop 共享位置（志愿者每 5 秒一次）
    V->>S: 上报位置
    S->>R: 写入共享位置
    S-->>A: 转发志愿者位置，端上按 200、100、50、20 米播报
    A->>S: 上报位置
    S-->>V: 转发受助者位置
  end
  S-->>A: 相距 15 米以内，推送“已到达”
  A->>S: 结束服务
  S->>R: 删除双方的共享位置
""",
    "7-4": """\
sequenceDiagram
  actor A as 管理端用户
  participant W as Web 登录页
  participant C as AuthController
  participant US as UserService
  participant PE as PasswordEncoder
  participant ST as Sa-Token（Redis）
  A->>W: 输入用户名、密码
  W->>C: POST /api/v1/auth/login
  C->>US: findByUsername
  US-->>C: 用户或空
  C->>PE: matches（密码，哈希或占位哈希）
  alt 用户不存在或密码错误
    C-->>W: A0210
  else 账号停用
    C-->>W: A0202
  else 通过
    C->>ST: login(userId)
    ST-->>C: 令牌
    C->>US: markLogin
    C-->>W: 令牌、有效期、用户信息
    W->>W: 令牌存入本地存储，按角色生成菜单
  end
  Note over W,C: 刷新页面时用 GET /auth/me 恢复登录状态
""",
    "7-5": """\
sequenceDiagram
  actor SA as 超级管理员
  participant W as Web 用户与角色页
  participant C as AdminUserController
  participant S as AdminUserService
  participant H as HelpService
  participant U as UserService
  participant ST as Sa-Token
  participant AL as AuditLog
  SA->>W: 点“停用”并确认
  W->>C: POST /admin/users/{id}/disable
  C->>S: disable（操作人，id，IP）
  S->>S: 校验操作人是超级管理员、目标不是自己
  S->>H: isServing(id)
  alt 正在提供志愿服务
    S-->>W: A0506 结束后再停用
  else 没有在服务
    S->>U: setStatus(id, DISABLED)
    S->>ST: logout(id)，令牌作废
    S->>H: forceOffline(id)
    S->>AL: record(DISABLE_USER)
    S-->>W: 成功，列表刷新
  end
""",
    "7-9": """\
sequenceDiagram
  actor U as 公众
  participant A as UniApp 随手拍页
  participant C as ReportController
  participant S as ReportService
  participant M as MediaService
  participant O as RustFS
  participant R as ReportRepository
  participant P as ReportAiProcessor
  participant F as FusionService
  participant RV as ReviewRepository
  U->>A: 拍照
  A->>C: POST /reports/drafts（照片、位置、crs、Idempotency-Key）
  C->>S: createDraft
  S->>R: findByIdempotencyKey
  alt Key 已用过
    S-->>A: 本人用过：返回原草稿；别人用过：A0506
  else 新请求
    S->>M: storeReportPhoto（校验格式、大小，读宽高）
    M->>O: 原图写入原始桶
    S->>R: 同一事务 insertDraft、insertMedia
    S-)P: process(reportId)，异步识别
    S-->>A: 草稿（AI_PENDING）
  end
  loop 每秒一次，直到识别结束
    A->>C: GET /reports/{id}
    C-->>A: 状态、AI 结论
  end
  U->>A: 确认或修改后提交
  A->>C: POST /reports/{id}/submit
  C->>S: submit
  alt 识别失败（AI_FAILED）
    S->>R: markInReview
    S->>RV: insertReportTask（原因含 AI_FAILED）
    S-->>A: IN_REVIEW
  else 识别成功（AI_DONE），同一事务
    S->>F: fuseReport（位置、类型、严重度、AI 概率、信誉）
    F-->>S: 事件 ID、是否合并、事件状态、可信度
    S->>R: markSubmitted
    opt 事件还活着且命中复核条件
      S->>RV: upsertEventTask
    end
    S-->>A: SUBMITTED 或 MERGED
  end
""",
    "7-13": """\
sequenceDiagram
  participant P as ReportAiProcessor
  participant O as RustFS
  participant T as ObstacleTypeRepository
  participant R as AutoAiRouter
  participant PA as PythonAiAdapter
  participant AS as AI 服务
  participant D as DirectLlmAdapter
  participant L as 大模型平台
  participant RR as ReportRepository
  P->>O: get（原始桶，原图）
  P->>T: findAll
  P->>R: recognize（图片、分类字典）
  alt 熔断器关闭
    R->>PA: recognize
    PA->>AS: POST /v1/recognize（照片、字典、提示词版本）
    AS->>AS: 摆正、缩图、pHash、人脸模糊、去 EXIF
    AS->>L: 打码后的图 + 提示词
    L-->>AS: JSON 文本
    AS-->>PA: 识别结果、打码图、pHash
    PA-->>R: RecognitionResult
  else AI 服务失败或熔断器打开
    R->>D: recognize
    D->>L: 原图 + 提示词（关闭深度思考）
    L-->>D: JSON 文本
    D->>D: AiResultParser 校验、修正
    D-->>R: RecognitionResult（没有打码图）
  end
  R-->>P: 结果，或两条都失败时抛 AiUnavailableException
  opt 有打码图
    P->>O: put（公开桶，打码图）
  end
  P->>RR: markAiDone 或 markAiFailed
""",
    "7-18": """\
sequenceDiagram
  participant RS as ReportService
  participant FS as FusionService
  participant ER as EventRepository
  participant FE as FusionEngine
  participant PB as 事件发布
  participant SL as EventStatusLog
  participant SN as EdgeSnapper
  participant WO as WorkOrderService
  RS->>FS: fuseReport（点位、精度、类型、严重度、AI 概率、信誉）
  FS->>ER: findLiveCandidate（半径、大类）
  alt 找到候选事件
    FS->>ER: toDomain（含 24 小时内的证据）
    FS->>FE: apply（REPORT 证据）
    FE-->>FS: 证据记录（权重、Δℓ、ℓ、状态）
    FS->>ER: update（按版本号）
    Note over FS,ER: 版本冲突时开新事务重来，最多 3 次
    FS->>ER: insertEvidence
  else 没有候选
    FS->>ER: findRecentlyEnded（90 天内）
    FS->>FE: newEvent、apply
    FS->>ER: insert（带复发次数）、insertEvidence
  end
  FS->>PB: EventUpdated（事件，原状态，新状态，严重度，类型）
  PB->>SL: 状态变了就记一条日志
  PB->>SN: 新建的事件吸附到路网边
  PB->>WO: 生效且严重度 ≥ 3 时建单，失效或驳回时取消
  FS-->>RS: FusionOutcome
""",
    "7-19": """\
sequenceDiagram
  actor U as 公众
  participant A as UniApp 障碍详情页
  participant C as EventController
  participant PS as PublicEventService
  participant RR as ReputationRepository
  participant FS as FusionService
  U->>A: 点“还在”或“没了”
  A->>A: 定位（GCJ-02）
  A->>C: POST /events/{id}/feedback（stillThere、位置、crs）
  C->>PS: feedback
  PS->>PS: 位置转 WGS-84，算到事件的距离
  alt 超过 200 米
    PS-->>A: A0400 走到 200 米以内再反馈
  else 200 米以内
    PS->>RR: find（用户，现在），先遗忘再算信誉
    PS->>FS: applyFeedback（确认或否认，信誉，冷却 10 分钟）
    FS-->>PS: 证据记录、反馈前的状态
    PS-->>A: 权重、Δℓ、前后可信度、前后状态、距离
    A->>A: 当场显示可信度和状态的变化
  end
""",
    "7-22": """\
sequenceDiagram
  actor RV as 审核员
  participant W as Web 复核工作台
  participant C as ReviewController
  participant S as ReviewService
  participant RR as ReviewRepository
  participant FS as FusionService
  participant RP as ReputationRepository
  participant AL as AuditLog
  RV->>W: 打开工作台
  W->>C: GET /admin/review-tasks?page=1
  C->>S: queue
  S->>RR: findOpen（最多 500 条）
  S->>S: 按优先级排序后分页
  S-->>W: 任务列表
  RV->>W: 选一条
  W->>C: GET /admin/review-tasks/{id}?crs=GCJ02
  C->>S: detail（候选事件、相似照片、上报人历史）
  S-->>W: 复核详情（打码图链接）
  opt 申请看原图
    W->>C: GET /admin/review-tasks/{id}/original-photo
    C->>S: originalPhoto（审核员，IP）
    S->>AL: record(VIEW_ORIGINAL_PHOTO)
    S-->>W: 原图链接（15 分钟有效）
  end
  RV->>W: 选择结论并提交
  W->>C: POST /admin/review-tasks/{id}/decision
  C->>S: decide
  S->>RR: findForUpdate（锁定任务）
  alt 通过或合并
    S->>FS: fuseApprovedReport 或 applyReview(approve)
    S->>RP: recordDenialsRefuted、recordConfirmed
  else 驳回
    S->>FS: applyReview(reject)（对象是事件时）
    S->>RP: recordRejected
  end
  S->>RR: close（结论、审核员、时间）
  S-->>W: 结论、上报和事件的新状态、可信度、上报人的新信誉
""",
    "7-25": """\
sequenceDiagram
  actor A as 管理端用户
  participant W as Web 事件地图
  participant C as AdminEventController
  participant DB as PostgreSQL
  participant TS as EventTimelineService
  participant FE as FusionEngine
  A->>W: 打开地图
  W->>C: GET /admin/events/extent?crs=GCJ02
  C->>DB: 活事件的外包框
  C-->>W: 西、南、东、北
  W->>C: GET /admin/events?bbox=…&crs=GCJ02
  C->>DB: bbox 内的活事件，fn_credibility(…, 现在)
  C-->>W: 事件列表（坐标已转 GCJ-02）
  A->>W: 点标记，进入详情
  W->>C: GET /admin/events/{id}/timeline
  C->>TS: timeline(id, crs)
  TS->>DB: 事件、证据链、状态日志
  TS->>FE: logOddsAt（逐段采样）
  TS-->>W: P(t) 采样点、阈值、证据（含处理后的状态）、服务端当前时刻
  loop 每 15 秒（加速时 2 秒）
    W->>C: 重新取时间线
  end
""",
    "7-28": """\
sequenceDiagram
  actor U as 公众
  participant A as UniApp 路线页
  participant PC as PlaceController
  participant PS as PlaceService
  participant AM as 高德 Web 服务
  participant C as RouteController
  participant S as RouteService
  participant R as RouteRepository
  participant DB as PostgreSQL（pgRouting）
  participant D as RouteDetourRecorder
  U->>A: 输入终点关键字
  A->>PC: GET /places/suggest?keyword=…&crs=GCJ02
  PC->>PS: suggest（关键字、附近位置）
  PS->>AM: 输入提示（限定城市，超时 5 秒）
  AM-->>PS: 候选地点
  PS-->>A: 最多 10 个地点
  U->>A: 选画像，点“规划”
  A->>C: POST /routes/plan（画像、起点、终点、crs、compare）
  C->>S: plan
  S->>R: 吸附起点、终点（或站厅）
  S->>DB: pgr_dijkstra（画像边 SQL）
  DB-->>S: 路径（边、长度、代价、坡度、信号灯）
  opt 有路
    S->>D: record（用户、画像、绕开的事件）
    D->>D: Redis 去重：同一用户同一事件每个整点小时只记一次
  end
  opt 对比
    S->>DB: pgr_dijkstra（只按长度）
  end
  S-->>A: 画像路线、最短路、绕开的障碍、不可达原因、出入口选择
  A->>A: 地图画两条路线，列出绕开的障碍
""",
    "7-32": """\
sequenceDiagram
  participant FS as FusionService
  participant PB as 事件发布
  participant WS as WorkOrderService
  participant WR as WorkOrderRepository
  FS->>PB: EventUpdated（变为 ACTIVE，严重度 4）
  PB->>WS: onEventUpdated
  WS->>WR: typeSlaHours（类型）
  WS->>WR: insert（事件、严重度、时限），同一事件只能有一个未结束的工单
  WS->>WR: log(CREATE)
  WS->>WR: orgForPoint（事件位置）
  alt 落在某个单位的责任区
    WS->>WR: transition（DISPATCHED，单位，按版本号）
    WS->>WR: log(DISPATCH，“按责任区自动派单”)
  end
""",
    "7-33": """\
sequenceDiagram
  actor OP as 运营或审核员
  participant W as Web 工单详情
  participant C as WorkOrderController
  participant S as WorkOrderService
  participant WR as WorkOrderRepository
  participant FS as FusionService
  participant RP as ReputationRepository
  OP->>W: 看整改照片，点“验收通过”
  W->>C: POST /admin/work-orders/{id}/verify（passed=true，说明）
  C->>S: verify
  S->>S: 校验角色（运营、审核员、超级管理员）
  S->>WR: find（按查看者的数据范围）
  S->>WR: transition（CLOSED，按版本号）、log(VERIFY_PASS)
  S->>FS: resolveByOrder（事件追加 ORDER_RESOLVED → RESOLVED）
  loop 事件的每个上报人
    S->>RP: recordConfirmed
  end
  S-->>W: 工单概况（已办结）
""",
    "7-38": """\
sequenceDiagram
  actor R as 受助者
  participant H as 鸿蒙呼叫页
  participant C as HelpController
  participant S as HelpService
  participant DB as PostgreSQL
  participant RD as Redis
  participant N as HelpNotifier
  participant V as UniApp 志愿者模式
  actor VO as 志愿者
  VO->>V: 打开志愿者模式
  loop 每 10 秒
    V->>C: POST /volunteers/me/online（位置）
    C->>S: online
    S->>RD: GEO 位置、在线键（60 秒过期）
  end
  R->>H: 点“呼叫志愿者”，3 秒倒计时
  H->>C: POST /help-requests（位置、类型、Idempotency-Key）
  C->>S: create
  S->>DB: 插入求助（BROADCASTING，1000 米）
  S->>RD: 查 1000 米内在线的志愿者
  S->>N: HELP_NEW
  N-)V: WebSocket 推送
  S-->>H: 求助、推送到的人数
  VO->>V: 接单
  V->>C: POST /help-requests/{id}/accept
  C->>S: accept（逐项校验）
  S->>DB: 按版本号改为 MATCHED
  S->>N: HELP_ACCEPTED
  N-)H: 推送，播报“志愿者已接单”和距离
  N-)V: 给其他志愿者：已被接走
  loop 每 5 秒，双方都发
    V->>C: POST /help-requests/{id}/location
    C->>S: location
    S->>RD: 存位置（6 小时过期）
    S->>N: LOC_UPDATE（给另一方）
    N-)H: 推送，跨过 200、100、50、20 米时播报距离
  end
  Note over S: 相距 ≤ 15 米时自动改为 IN_SERVICE，推送 HELP_ARRIVED
  VO->>V: 结束服务
  V->>C: POST /help-requests/{id}/finish
  C->>S: finish
  S->>N: HELP_FINISHED
  N-)H: 推送并播报
""",
    "7-41": """\
sequenceDiagram
  actor A as 管理端用户
  participant W as Web 统计看板
  participant H as 蜂窝图组件
  participant C as StatsController
  participant S as StatsService
  participant R as StatsRepository
  participant DB as PostgreSQL
  A->>W: 打开看板（统计窗口默认 30 天）
  par 五项统计并行请求
    W->>C: GET /admin/stats/kpi?days=30
    C->>S: kpi(days, orgId, 查看者)
    S->>R: eventCounts、orderCounts（按数据范围）
    R->>DB: 聚合查询（“今天”按北京时间划分）
  and
    W->>C: GET /admin/stats/trend、types、compliance（days=30）
  and
    W->>C: GET /admin/stats/recurrent?limit=10&crs=GCJ02
  end
  C-->>W: 统计结果
  H->>C: GET /admin/stats/hex?bbox=…&sizeM=…&crs=GCJ02
  C->>S: hex（bbox 先转成 WGS-84）
  S->>R: hexCells（边长按可视范围中心的纬度换算到 EPSG:3857）
  R->>DB: ST_HexagonGrid 聚合活事件，按权重取前 5000 格
  C-->>H: 有事件的格子（边界坐标转回 GCJ-02）
  W->>W: 每 60 秒（演示加速时 5 秒）刷新五项统计和蜂窝图
""",
    "7-44": """\
sequenceDiagram
  actor U as 受助者
  participant T as Travel 页
  participant L as LocationSource
  participant API as ApiClient
  participant B as 后端 /events/nearby
  participant AE as AlertEngine
  participant P as AlertPresenter
  participant SP as Speaker、Haptics
  U->>T: 开始出行
  T->>L: start(onFix, onEnd)
  T->>P: show（“前方暂无障碍提醒”）
  T->>SP: 播报“开始出行”
  loop 每次定位
    L-->>T: 位置、朝向、速度
    opt 移动 ≥ 100 米或超过 60 秒
      T->>API: nearbyHazards（500 米，crs=WGS84，超时 8 秒）
      API->>B: GET /events/nearby
      B-->>T: 活事件（状态、严重度、可信度、坐标）
    end
    T->>AE: onFix（位置，事件列表）
    AE-->>T: 预警或空
    opt 有预警
      T->>SP: 播报文案、振动节奏
      T->>P: 更新锁屏提示（最小间隔 5 秒）
    end
  end
  U->>T: 结束出行
  T->>L: stop
  T->>P: clear（清除锁屏提示）
  T->>SP: 播报“结束出行”
""",
}
