-- FR-U04 我的上报：状态时间线，和“你的上报已帮助 N 次路线绕开障碍”

-- ---------------------------------------------------------------- 上报的两个时刻
ALTER TABLE obstacle_report
  ADD COLUMN ai_done_at   TIMESTAMPTZ,                  -- AI 初筛结束（成功或失败）
  ADD COLUMN submitted_at TIMESTAMPTZ;                  -- 用户确认提交

-- 回填已有上报的提交时刻：识别失败进复核的取复核任务建立的时刻，其余取它那条上报证据的时刻。
-- AI 初筛结束的时刻以前没记，留空（时间线上这一步不显示时刻）
UPDATE obstacle_report r SET submitted_at = s.at
FROM (SELECT report_id, min(created_at) AS at FROM review_task WHERE target_type = 'REPORT' GROUP BY report_id) s
WHERE s.report_id = r.id;

UPDATE obstacle_report r SET submitted_at = s.at
FROM (SELECT report_id, min(created_at) AS at FROM obstacle_evidence
      WHERE kind = 'REPORT' AND report_id IS NOT NULL GROUP BY report_id) s
WHERE s.report_id = r.id AND r.submitted_at IS NULL;

-- ---------------------------------------------------------------- 事件的状态变化
-- 证据引起的和定时任务按衰减判定的都记；obstacle_evidence 只记每条证据之后的状态，衰减引起的变化原来没有记录
CREATE TABLE obstacle_event_status_log (
  id          BIGSERIAL PRIMARY KEY,
  event_id    BIGINT      NOT NULL REFERENCES obstacle_event (id),
  from_status VARCHAR(16),                              -- 新建的事件为 NULL
  to_status   VARCHAR(16) NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_event_status_log ON obstacle_event_status_log (event_id, created_at);

-- 回填：按证据先后取状态变化（第一条证据就是建事件）
INSERT INTO obstacle_event_status_log (event_id, from_status, to_status, created_at)
SELECT event_id, prev, status_after, created_at
FROM (SELECT event_id, status_after, created_at,
             lag(status_after) OVER (PARTITION BY event_id ORDER BY created_at, id) AS prev
      FROM obstacle_evidence) x
WHERE prev IS DISTINCT FROM status_after;

-- 最后一条证据之后的变化（定时任务判为失效等）：取事件现在的状态，时刻取 log_odds_at（定时任务判定时写入的时刻）
INSERT INTO obstacle_event_status_log (event_id, from_status, to_status, created_at)
SELECT e.id, last.status_after, e.status, e.log_odds_at
FROM obstacle_event e
JOIN LATERAL (SELECT status_after FROM obstacle_evidence v WHERE v.event_id = e.id
              ORDER BY v.created_at DESC, v.id DESC LIMIT 1) last ON TRUE
WHERE last.status_after <> e.status;

-- ---------------------------------------------------------------- 路线绕开障碍
-- 一次规划里，同一画像不考虑障碍时会经过、实际路线因为障碍没有经过的活事件，每个记一行。
-- 不记是谁规划的、从哪到哪（行踪属于敏感个人信息）；同一用户对同一事件每个整点小时最多记一次，在 Redis 里去重
CREATE TABLE route_detour (
  id         BIGSERIAL PRIMARY KEY,
  event_id   BIGINT      NOT NULL REFERENCES obstacle_event (id),
  profile    VARCHAR(8)  NOT NULL,
  created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_route_detour_event ON route_detour (event_id, created_at);
