package com.inchway.server.support;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 数据库测试的基类：所有子类共用同一个 Spring 上下文（配置相同才能被缓存），连的是重建过的测试库。
 * 子类还要加 {@link RequiresDatabase}。
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractDbTest {

    /** 测试库里演示账号的密码（只在测试中使用，与 deploy/.env 无关）。 */
    public static final String DEMO_PASSWORD = "Test-Pass-2026";

    @DynamicPropertySource
    public static void testDatabase(DynamicPropertyRegistry registry) {
        DbSettings s = DbSettings.get();
        s.recreateTestDatabaseOnce();
        registry.add("spring.datasource.url", s::testUrl);
        registry.add("spring.datasource.username", s::user);
        registry.add("spring.datasource.password", s::password);
        registry.add("inchway.demo.password", () -> DEMO_PASSWORD);
        registry.add("spring.data.redis.database", () -> DbSettings.TEST_REDIS_DATABASE);
        // 测试里 AI 用模拟模式并同步执行；关掉状态跃迁定时任务，避免和测试数据互相干扰
        registry.add("inchway.ai.mode", () -> "mock");
        registry.add("inchway.ai.async", () -> "false");
        registry.add("inchway.fusion.scheduler-enabled", () -> "false");
    }
}
