-- 只在数据库第一次初始化（数据卷为空）时由官方镜像自动执行。
-- 这里只负责启用空间扩展；业务表结构从 W2 起由 Flyway 管理。

CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS pgrouting;
