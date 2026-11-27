-- V1：核心表（规划 §5.3）。坐标一律存 WGS-84（铁律 1）。
-- 已执行过的迁移不许修改，只能新增（铁律 4）。用户、组织、复核、工单、求助等表随各模块在后续迁移中新增。

CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS pgrouting;

-- ---------------------------------------------------------------- 分类体系（§3.3，种子数据见 V3）
CREATE TABLE obstacle_type (
  code             VARCHAR(8)       PRIMARY KEY,
  category         CHAR(1)          NOT NULL CHECK (category IN ('A', 'B', 'C', 'D', 'E')),
  name             VARCHAR(64)      NOT NULL,
  example          VARCHAR(128),
  default_severity SMALLINT         NOT NULL CHECK (default_severity BETWEEN 1 AND 5),
  half_life_hours  DOUBLE PRECISION CHECK (half_life_hours > 0),      -- NULL 表示永久，不衰减
  prior            DOUBLE PRECISION NOT NULL DEFAULT 0.3 CHECK (prior > 0 AND prior < 1),
  affects_routing  BOOLEAN          NOT NULL DEFAULT TRUE,
  profile_effect   JSONB            NOT NULL,                          -- 各画像：倍率、"BLOCK" 或 "SLOPE_RULE"
  updated_at       TIMESTAMPTZ      NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- 人行路网（§5.6）
CREATE TABLE ped_node (
  id        BIGSERIAL PRIMARY KEY,
  node_type VARCHAR(16) NOT NULL DEFAULT 'JUNCTION',   -- JUNCTION/METRO_ENTRANCE/STATION_HALL/...
  geom      GEOMETRY(Point, 4326) NOT NULL
);
CREATE INDEX idx_ped_node_geom ON ped_node USING GIST (geom);

-- 有向边：cost 对应 source → target，reverse_cost 对应反向
CREATE TABLE ped_edge (
  id             BIGSERIAL PRIMARY KEY,
  source         BIGINT NOT NULL,                      -- 起点 ped_node.id
  target         BIGINT NOT NULL,                      -- 终点 ped_node.id
  edge_type      VARCHAR(16) NOT NULL CHECK (edge_type IN
                   ('SIDEWALK', 'CROSSING', 'CURB_RAMP', 'RAMP', 'STAIRS', 'ELEVATOR', 'ESCALATOR', 'FOOTWAY')),
  length_m       DOUBLE PRECISION NOT NULL CHECK (length_m >= 0),
  slope_pct      DOUBLE PRECISION DEFAULT 0,           -- 沿 source → target 方向的坡度，上坡为正
  width_m        DOUBLE PRECISION,                     -- 通行净宽
  surface        VARCHAR(16),                          -- PAVED/TILE/BRICK/GRAVEL/...
  tactile        BOOLEAN DEFAULT FALSE,                -- 是否有盲道
  kerb_height_cm DOUBLE PRECISION,                     -- 路口路缘高差
  signal         BOOLEAN,                              -- 过街是否有信号灯
  audible_signal BOOLEAN,                              -- 是否有过街提示音
  geom           GEOMETRY(LineString, 4326) NOT NULL,
  updated_at     TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX idx_ped_edge_geom ON ped_edge USING GIST (geom);

-- 地铁站出入口属性（规划 v1.8）：界面用它说明“为什么推荐这个口”
CREATE TABLE metro_entrance (
  id            BIGSERIAL PRIMARY KEY,
  station_name  VARCHAR(64) NOT NULL,
  entrance_code VARCHAR(16) NOT NULL,                  -- 如 A2
  node_id       BIGINT NOT NULL REFERENCES ped_node (id),
  has_elevator  BOOLEAN NOT NULL DEFAULT FALSE,
  escalator     VARCHAR(8) NOT NULL DEFAULT 'NONE' CHECK (escalator IN ('UP', 'DOWN', 'BOTH', 'NONE')),  -- 以进站方向为准
  has_ramp      BOOLEAN NOT NULL DEFAULT FALSE,
  source        VARCHAR(16) NOT NULL CHECK (source IN ('OSM', 'OFFICIAL', 'MANUAL')),
  verified_at   TIMESTAMPTZ,
  UNIQUE (station_name, entrance_code)
);

-- 边惩罚：事件状态或可信度变化时增量更新，另外每 5 分钟刷新一次（§5.6）
CREATE TABLE edge_penalty (
  edge_id    BIGINT NOT NULL REFERENCES ped_edge (id),
  profile    VARCHAR(8) NOT NULL CHECK (profile IN ('WC_M', 'WC_E', 'STR', 'LUG', 'VI', 'ELD')),
  factor     DOUBLE PRECISION NOT NULL DEFAULT 1 CHECK (factor >= 1),
  blocked    BOOLEAN NOT NULL DEFAULT FALSE,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (edge_id, profile)
);

-- ---------------------------------------------------------------- 障碍事件（融合后的实体，§6.2）
CREATE TABLE obstacle_event (
  id                 BIGSERIAL PRIMARY KEY,
  type_code          VARCHAR(8) NOT NULL REFERENCES obstacle_type (code),
  severity           SMALLINT NOT NULL CHECK (severity BETWEEN 1 AND 5),
  status             VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'EXPIRED', 'REJECTED', 'RESOLVED')),
  geom               GEOMETRY(Point, 4326) NOT NULL,
  pos_sigma_m        DOUBLE PRECISION,                  -- 融合后的位置不确定度
  edge_id            BIGINT REFERENCES ped_edge (id),   -- 路网吸附结果
  edge_fraction      DOUBLE PRECISION CHECK (edge_fraction BETWEEN 0 AND 1),  -- 在边上的线性参考位置
  log_odds           DOUBLE PRECISION NOT NULL,         -- 最近一次更新后的对数几率 ℓk
  log_odds_at        TIMESTAMPTZ NOT NULL,              -- 对应时刻 tk
  next_transition_at TIMESTAMPTZ,                       -- 解析求出的下一次状态检查时刻
  evidence_count     INT NOT NULL DEFAULT 0,
  reporter_count     INT NOT NULL DEFAULT 0,            -- 独立上报人数
  previous_event_id  BIGINT REFERENCES obstacle_event (id),  -- 同一位置复发时关联上一个事件
  recurrence_count   INT NOT NULL DEFAULT 0,            -- 复发次数：上一事件的值 + 1，≥ 2 即“反复点位”
  expected_end_at    TIMESTAMPTZ,                       -- 预计结束时间（如施工期限），到期前不衰减
  first_seen_at      TIMESTAMPTZ NOT NULL,
  last_evidence_at   TIMESTAMPTZ NOT NULL,
  version            INT NOT NULL DEFAULT 0             -- 乐观锁，防并发融合冲突
);
-- 只给“活着”的事件建空间索引；按 geography 建表达式索引，ST_DWithin(geom::geography, ...) 才能走索引
CREATE INDEX idx_event_live_geog ON obstacle_event USING GIST ((geom::geography))
  WHERE status IN ('PENDING', 'ACTIVE');
CREATE INDEX idx_event_transition ON obstacle_event (next_transition_at)
  WHERE status IN ('PENDING', 'ACTIVE');

-- 证据：每一条都记下贡献值，可信度时间线的解释来源（FR-W04）
CREATE TABLE obstacle_evidence (
  id             BIGSERIAL PRIMARY KEY,
  event_id       BIGINT NOT NULL REFERENCES obstacle_event (id),
  kind           VARCHAR(16) NOT NULL CHECK (kind IN
                   ('REPORT', 'CONFIRM', 'DENY', 'REVIEW_APPROVE', 'REVIEW_REJECT', 'ORDER_RESOLVED')),
  user_id        BIGINT,
  report_id      BIGINT,
  reliability    DOUBLE PRECISION,                      -- 当时的上报者信誉 r_u
  ai_prob        DOUBLE PRECISION,                      -- 校准后的 AI 概率 a
  weight         DOUBLE PRECISION,                      -- 多样性折扣后的权重
  delta_log_odds DOUBLE PRECISION NOT NULL,             -- 本条证据贡献的 Δℓ
  log_odds_after DOUBLE PRECISION NOT NULL,
  status_after   VARCHAR(16) NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_evidence_event ON obstacle_evidence (event_id, created_at);

-- ---------------------------------------------------------------- 众包上报（原始数据）
CREATE TABLE obstacle_report (
  id                 BIGSERIAL PRIMARY KEY,
  user_id            BIGINT NOT NULL,
  status             VARCHAR(16) NOT NULL CHECK (status IN
                       ('AI_PENDING', 'AI_DONE', 'AI_FAILED', 'SUBMITTED', 'MERGED', 'REJECTED')),
  geom               GEOMETRY(Point, 4326) NOT NULL,
  accuracy_m         DOUBLE PRECISION,                  -- GNSS 精度
  heading_deg        DOUBLE PRECISION,                  -- 拍摄朝向
  loc_source         VARCHAR(16),                       -- GNSS/EXIF/CUE/MANUAL：最终采用的定位来源
  ai_result          JSONB,                             -- 大模型原始结构化输出
  ai_model           VARCHAR(64),
  ai_prompt_ver      VARCHAR(16),
  ai_prob            DOUBLE PRECISION,                  -- 校准后概率
  user_type_code     VARCHAR(8) REFERENCES obstacle_type (code),  -- 用户确认或修正后的类型
  user_severity      SMALLINT CHECK (user_severity BETWEEN 1 AND 5),
  slope_measured_pct DOUBLE PRECISION,                  -- 手机测坡结果，可空
  reported_end_at    DATE,                              -- 用户填写或 AI 从围挡公示牌读出的预计结束日期，可空
  event_id           BIGINT REFERENCES obstacle_event (id),
  idempotency_key    VARCHAR(64) UNIQUE,
  created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_report_geom ON obstacle_report USING GIST (geom);
CREATE INDEX idx_report_created ON obstacle_report USING BRIN (created_at);
CREATE INDEX idx_report_ai_pending ON obstacle_report (created_at) WHERE status = 'AI_PENDING';

CREATE TABLE report_media (
  id                BIGSERIAL PRIMARY KEY,
  report_id         BIGINT NOT NULL REFERENCES obstacle_report (id),
  object_key_raw    VARCHAR(256) NOT NULL,              -- 私有桶里的原图
  object_key_public VARCHAR(256),                       -- 打码后的公开图（FR-S02）
  phash             BIGINT,                             -- 64 位感知哈希，用于去重
  width             INT,
  height            INT,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_media_report ON report_media (report_id);

-- 上报者信誉（Beta 模型，§6.2.5）；user_id 的外键等用户表建好后补
CREATE TABLE user_reputation (
  user_id    BIGINT PRIMARY KEY,
  alpha      DOUBLE PRECISION NOT NULL DEFAULT 3 CHECK (alpha > 0),
  beta       DOUBLE PRECISION NOT NULL DEFAULT 2 CHECK (beta > 0),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
