-- V10 志愿者申请与审核（FR-W10 志愿者审核、FR-U08，规划 §5.3 volunteer 表）。
-- 公众在小程序里申请（擅长的求助类型 + 简短自我介绍，不收身份证号、手机号），运营审核通过后账号角色改为志愿者。

CREATE TABLE volunteer (
  user_id        BIGINT PRIMARY KEY REFERENCES sys_user (id),
  status         VARCHAR(16)   NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED')),
  skills         VARCHAR(16)[] NOT NULL,          -- 擅长的求助类型：GUIDE_CROSSING / FIND_ENTRANCE / CARRY / OTHER
  intro          VARCHAR(200),                    -- 自我介绍
  org_id         BIGINT REFERENCES sys_org (id),  -- 所属公益组织（可选）
  applied_at     TIMESTAMPTZ   NOT NULL,
  reviewed_at    TIMESTAMPTZ,
  reviewed_by    BIGINT REFERENCES sys_user (id),
  review_comment VARCHAR(200),                    -- 驳回或停用的原因
  verified_at    TIMESTAMPTZ,                     -- 审核通过的时间
  version        INT           NOT NULL DEFAULT 0
);
CREATE INDEX idx_volunteer_status ON volunteer (status, applied_at);

-- 已有的志愿者账号（演示账号等）视为已通过审核
INSERT INTO volunteer (user_id, status, skills, applied_at, reviewed_at, verified_at)
SELECT id, 'APPROVED', ARRAY['GUIDE_CROSSING', 'FIND_ENTRANCE', 'CARRY']::VARCHAR(16)[], created_at, created_at, created_at
FROM sys_user WHERE role = 'VOLUNTEER';
