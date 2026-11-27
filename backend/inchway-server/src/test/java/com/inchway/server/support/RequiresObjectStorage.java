package com.inchway.server.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIf;

/** 需要本地 RustFS 的测试：连不上时跳过。和 {@link RequiresDatabase} 一起用（Spring 上下文还要连数据库）。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Tag("s3")
@EnabledIf(value = "com.inchway.server.support.S3Reachability#reachable",
        disabledReason = "连不上本地 RustFS：先执行 docker compose up（见 AGENTS.md 常用命令）")
public @interface RequiresObjectStorage {
}
