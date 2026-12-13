-- V9 求助（FR-H04、FR-H05、FR-S07、FR-U08，规划 §4.5(b) 时序、§5.3、§7.1 求助状态机）。
-- 在线志愿者的位置放 Redis GEO（60 秒没心跳就算下线），求助进行中的双方位置也放 Redis，结束即删；这里只存求助本身。

CREATE TABLE help_request (
  id              BIGSERIAL PRIMARY KEY,
  requester_id    BIGINT      NOT NULL REFERENCES sys_user (id),
  status          VARCHAR(16) NOT NULL CHECK (status IN
                    ('BROADCASTING', 'MATCHED', 'IN_SERVICE', 'FINISHED', 'CANCELLED', 'ESCALATED')),
  need_type       VARCHAR(16) NOT NULL CHECK (need_type IN ('GUIDE_CROSSING', 'FIND_ENTRANCE', 'CARRY', 'OTHER')),
  note            VARCHAR(200),
  geom            GEOMETRY(Point, 4326) NOT NULL,            -- 发起求助时的位置
  radius_m        INT         NOT NULL CHECK (radius_m > 0),  -- 当前广播半径：先 1 公里，60 秒无人接单扩大到 3 公里
  volunteer_id    BIGINT      REFERENCES sys_user (id),
  idempotency_key VARCHAR(64) UNIQUE,                         -- 发起求助必须带 Idempotency-Key（§4.6）
  broadcast_at    TIMESTAMPTZ NOT NULL,                       -- 最近一次广播（扩大范围时更新）
  created_at      TIMESTAMPTZ NOT NULL,
  matched_at      TIMESTAMPTZ,
  arrived_at      TIMESTAMPTZ,
  finished_at     TIMESTAMPTZ,
  cancelled_by    VARCHAR(16) CHECK (cancelled_by IN ('REQUESTER', 'VOLUNTEER')),
  version         INT         NOT NULL DEFAULT 0              -- 乐观锁：多个志愿者同时接单，只有一个成功
);
-- 一个人同时只有一个进行中的求助；志愿者同时只服务一个求助
CREATE UNIQUE INDEX uq_help_open_requester ON help_request (requester_id)
  WHERE status IN ('BROADCASTING', 'MATCHED', 'IN_SERVICE');
CREATE UNIQUE INDEX uq_help_open_volunteer ON help_request (volunteer_id)
  WHERE status IN ('MATCHED', 'IN_SERVICE');
-- 定时任务找该扩大范围或该结束广播的求助
CREATE INDEX idx_help_broadcasting ON help_request (broadcast_at) WHERE status = 'BROADCASTING';
