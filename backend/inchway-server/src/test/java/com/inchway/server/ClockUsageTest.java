package com.inchway.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 铁律 2：业务代码取时间只能用注入的 Clock（演示时钟依赖它）。扫描后端各模块的主代码，禁止不带 Clock 参数的
 * now()、System.currentTimeMillis()、new Date()。规划 §7.1 原计划用 ArchUnit 写这条规则；
 * ArchUnit 要新增依赖，先用源码扫描代替，效果相同。
 */
class ClockUsageTest {

    private static final Pattern FORBIDDEN = Pattern.compile(
            "\\b(Instant|LocalDateTime|LocalDate|LocalTime|OffsetDateTime|ZonedDateTime|Year|YearMonth)\\.now\\(\\s*\\)"
                    + "|System\\.currentTimeMillis\\(\\)|new\\s+(java\\.util\\.)?Date\\(\\s*\\)");

    @Test
    @DisplayName("后端主代码不直接取系统时间")
    void businessCodeUsesInjectedClock() throws IOException {
        Path backend = backendRoot();
        List<String> violations = new ArrayList<>();
        for (String module : List.of("inchway-common", "fusion-core", "inchway-server")) {
            Path src = backend.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(src)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(src)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    List<String> lines = Files.readAllLines(file);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i).strip();
                        if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) {
                            continue;
                        }
                        if (FORBIDDEN.matcher(line).find()) {
                            violations.add(backend.relativize(file) + ":" + (i + 1) + "  " + line);
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "改用注入的 Clock（如 OffsetDateTime.now(clock)）：\n" + String.join("\n", violations));
    }

    /** Maven 在模块目录里跑测试，IDE 可能在仓库根目录；往上找到含 fusion-core 的 backend 目录。 */
    private static Path backendRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path p = dir; p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("fusion-core"))) {
                return p;
            }
            if (Files.isDirectory(p.resolve("backend/fusion-core"))) {
                return p.resolve("backend");
            }
        }
        throw new IllegalStateException("找不到 backend 目录，当前目录：" + dir);
    }
}
