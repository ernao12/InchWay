package com.inchway.server.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIf;

/** 需要本地 PostgreSQL 和 Redis 的测试：连不上时跳过（如 GitHub CI），而不是失败。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Tag("db")
@EnabledIf(value = "com.inchway.server.support.DbSettings#reachable",
        disabledReason = "连不上本地 PostgreSQL 或 Redis：先执行 docker compose up（见 AGENTS.md 常用命令）")
public @interface RequiresDatabase {
}
