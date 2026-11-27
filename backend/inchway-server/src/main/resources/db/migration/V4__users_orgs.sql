-- V4：组织与用户（规划 §5.3 其余表、FR-W01 RBAC）。一个用户一个角色，隐含关系在应用层处理（如志愿者也有公众的权限）。

CREATE TABLE sys_org (
  id           BIGSERIAL PRIMARY KEY,
  name         VARCHAR(64) NOT NULL UNIQUE,
  org_type     VARCHAR(16) NOT NULL CHECK (org_type IN
                 ('MUNICIPAL', 'PROPERTY', 'METRO', 'BIKE_SHARING', 'NGO', 'PLATFORM')),
  service_area GEOMETRY(MultiPolygon, 4326),            -- 责任区（FR-W08），派单时按它匹配
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_org_area ON sys_org USING GIST (service_area);

CREATE TABLE sys_user (
  id            BIGSERIAL PRIMARY KEY,
  username      VARCHAR(32) NOT NULL UNIQUE,
  password_hash VARCHAR(100),                           -- BCrypt；只用微信登录的用户为空
  display_name  VARCHAR(32) NOT NULL,
  role          VARCHAR(16) NOT NULL CHECK (role IN
                  ('SUPER_ADMIN', 'OPERATOR', 'REVIEWER', 'ORG_HANDLER', 'VOLUNTEER', 'PUBLIC', 'ASSISTED')),
  org_id        BIGINT REFERENCES sys_org (id),          -- 处置单位账号所属组织
  wx_openid     VARCHAR(64) UNIQUE,
  status        VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_login_at TIMESTAMPTZ,
  CHECK (role <> 'ORG_HANDLER' OR org_id IS NOT NULL)
);

-- V1 里预留的用户字段补上外键
ALTER TABLE user_reputation   ADD CONSTRAINT fk_reputation_user FOREIGN KEY (user_id) REFERENCES sys_user (id);
ALTER TABLE obstacle_report   ADD CONSTRAINT fk_report_user     FOREIGN KEY (user_id) REFERENCES sys_user (id);
ALTER TABLE obstacle_evidence ADD CONSTRAINT fk_evidence_user   FOREIGN KEY (user_id) REFERENCES sys_user (id);
