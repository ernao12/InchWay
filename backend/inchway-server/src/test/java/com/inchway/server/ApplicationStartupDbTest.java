package com.inchway.server;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.inchway.server.obstacle.TransitionScheduler;
import com.inchway.server.report.ReportAiProcessor;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.DbSettings;
import com.inchway.server.support.RequiresDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 按生产默认配置启动整个应用：状态跃迁定时任务开着、AI 识别异步。
 * 其他数据库测试（{@link AbstractDbTest}）为了互不干扰关掉了定时任务，曾因此漏掉“定时任务一开就有两个
 * TaskExecutor、应用起不来”的问题（2026-11-27）。测试结束即关闭上下文，免得定时任务在后面的测试里继续跑。
 */
@RequiresDatabase
@SpringBootTest
@DirtiesContext
class ApplicationStartupDbTest {

    @DynamicPropertySource
    static void productionDefaults(DynamicPropertyRegistry registry) {
        DbSettings s = DbSettings.get();
        s.recreateTestDatabaseOnce();
        registry.add("spring.datasource.url", s::testUrl);
        registry.add("spring.datasource.username", s::user);
        registry.add("spring.datasource.password", s::password);
        // 演示账号密码必须和其他测试一致：账号已存在时不会再改密码
        registry.add("inchway.demo.password", () -> AbstractDbTest.DEMO_PASSWORD);
        registry.add("inchway.pii.key", () -> AbstractDbTest.TEST_PII_KEY);
        // 不调用外部服务；定时任务启动时跑一次，之后间隔拉长
        registry.add("inchway.ai.mode", () -> "mock");
        registry.add("inchway.fusion.tick-interval", () -> "1h");
    }

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("定时任务开着、AI 异步时应用能正常启动")
    void startsWithSchedulerAndAsyncAi() {
        assertNotNull(context.getBean(TransitionScheduler.class));
        assertNotNull(context.getBean(ReportAiProcessor.class));
    }
}
