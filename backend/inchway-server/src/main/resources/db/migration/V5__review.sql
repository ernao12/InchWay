-- W3 人工复核（FR-W03）：进入条件见规划 §4.8(a)，复核证据见 §6.2.2，信誉回写见 §6.2.5，工作台见 §7.3

-- AI 识别失败的上报提交后先等人工复核，审核通过前不参与融合（规划 v1.14）
ALTER TABLE obstacle_report DROP CONSTRAINT obstacle_report_status_check;
ALTER TABLE obstacle_report ADD CONSTRAINT obstacle_report_status_check CHECK (status IN
  ('AI_PENDING', 'AI_DONE', 'AI_FAILED', 'IN_REVIEW', 'SUBMITTED', 'MERGED', 'REJECTED'));

CREATE TABLE review_task (
  id               BIGSERIAL PRIMARY KEY,
  target_type      VARCHAR(8)  NOT NULL CHECK (target_type IN ('REPORT', 'EVENT')),  -- REPORT：还没融合的上报；EVENT：已融合的事件
  report_id        BIGINT      NOT NULL REFERENCES obstacle_report (id),             -- 触发复核的上报，照片和 AI 结论来自它
  event_id         BIGINT      REFERENCES obstacle_event (id),                       -- EVENT 类为复核的事件；REPORT 类审核通过后回填
  reasons          TEXT[]      NOT NULL,                                             -- AI_FAILED、HIGH_SEVERITY、UNCERTAIN、LOW_REPUTATION、TYPE_CHANGED
  status           VARCHAR(8)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'DONE')),
  assignee         BIGINT,                                                           -- 领取人；W3 先不分配，谁打开谁处理
  decision         VARCHAR(8)  CHECK (decision IN ('APPROVE', 'REJECT', 'MERGE')),
  decided_type     VARCHAR(8)  REFERENCES obstacle_type (code),                      -- 审核员确认（或改成）的类型
  decided_severity SMALLINT    CHECK (decided_severity BETWEEN 1 AND 5),
  decided_by       BIGINT,
  decided_at       TIMESTAMPTZ,
  note             VARCHAR(200),                                                     -- 处理说明，例如“事件已结束，只记录审核结论”
  created_at       TIMESTAMPTZ NOT NULL
);
-- 同一条上报、同一个事件同时只有一个待复核任务；同一事件再进来的原因合并进已有任务
CREATE UNIQUE INDEX uq_review_open_report ON review_task (report_id) WHERE status = 'OPEN';
CREATE UNIQUE INDEX uq_review_open_event ON review_task (event_id) WHERE status = 'OPEN' AND event_id IS NOT NULL;
CREATE INDEX idx_review_open ON review_task (created_at) WHERE status = 'OPEN';

-- 审计：查看原图等敏感操作（规划 §7.3：照片默认显示打码版，看原图需权限并记审计）
CREATE TABLE audit_log (
  id          BIGSERIAL PRIMARY KEY,
  operator_id BIGINT      NOT NULL,
  action      VARCHAR(32) NOT NULL,        -- VIEW_ORIGINAL_PHOTO 等
  target_type VARCHAR(16) NOT NULL,
  target_id   BIGINT      NOT NULL,
  ip          VARCHAR(45),                 -- 客户端地址（IPv6 最长 45 个字符）
  created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_audit_target ON audit_log (target_type, target_id);

-- 相似图片查询（pHash 汉明距离 ≤ 8，§6.2.1）先全表比对；数据量上来后再考虑 BK 树或分段索引
