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
