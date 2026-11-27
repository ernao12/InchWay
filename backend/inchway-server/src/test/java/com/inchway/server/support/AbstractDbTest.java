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

    @DynamicPropertySource
    static void testDatabase(DynamicPropertyRegistry registry) {
        DbSettings s = DbSettings.get();
        s.recreateTestDatabaseOnce();
        registry.add("spring.datasource.url", s::testUrl);
        registry.add("spring.datasource.username", s::user);
        registry.add("spring.datasource.password", s::password);
    }
}
