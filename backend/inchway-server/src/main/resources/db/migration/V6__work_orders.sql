-- W4 工单（FR-W05）：状态机见规划 §7.1；超时是标志位不是状态，查询时按 sla_deadline 与当前时刻现算

-- 处置时限（小时）；NULL 时按严重度取默认值：5 级 24 h、4 级 48 h、3 级 72 h
ALTER TABLE obstacle_type ADD COLUMN sla_hours DOUBLE PRECISION CHECK (sla_hours > 0);

CREATE TABLE work_order (
  id            BIGSERIAL PRIMARY KEY,
  event_id      BIGINT      NOT NULL REFERENCES obstacle_event (id),
  org_id        BIGINT      REFERENCES sys_org (id),              -- 派给的处置单位；待派单时为空
  status        VARCHAR(16) NOT NULL CHECK (status IN
                  ('TO_DISPATCH', 'DISPATCHED', 'ACCEPTED', 'PROCESSING', 'TO_VERIFY', 'CLOSED', 'CANCELLED')),
  severity      SMALLINT    NOT NULL CHECK (severity BETWEEN 1 AND 5),  -- 建单时的严重度，决定时限
  sla_deadline  TIMESTAMPTZ NOT NULL,
  dispatched_at TIMESTAMPTZ,
  closed_at     TIMESTAMPTZ,
  created_at    TIMESTAMPTZ NOT NULL,
  version       INT         NOT NULL DEFAULT 0                    -- 乐观锁，防两个人同时操作同一张工单
);
-- 一个事件同时只有一张没结束的工单
CREATE UNIQUE INDEX uq_order_open_event ON work_order (event_id) WHERE status NOT IN ('CLOSED', 'CANCELLED');
CREATE INDEX idx_order_org_status ON work_order (org_id, status);

CREATE TABLE work_order_log (
  id          BIGSERIAL PRIMARY KEY,
  order_id    BIGINT      NOT NULL REFERENCES work_order (id),
  action      VARCHAR(16) NOT NULL,     -- CREATE、DISPATCH、RETURN、ACCEPT、START、RECTIFY、VERIFY_PASS、VERIFY_FAIL、CANCEL
  from_status VARCHAR(16),
  to_status   VARCHAR(16) NOT NULL,
  operator_id BIGINT      REFERENCES sys_user (id),               -- 系统自动操作（建单、按责任区派单、自动取消）为空
  org_id      BIGINT      REFERENCES sys_org (id),                -- 派单时的目标单位
  comment     VARCHAR(200),
  photo_key   VARCHAR(256),                                       -- 整改照片（私有桶）
  created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_order_log ON work_order_log (order_id, created_at);
