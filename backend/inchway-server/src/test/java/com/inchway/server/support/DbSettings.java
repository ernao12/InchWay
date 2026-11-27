package com.inchway.server.support;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * 数据库测试的连接参数：优先读环境变量，否则读本地的 deploy/.env（不入库）。
 *
 * <p>测试使用独立的数据库 {@value #TEST_DATABASE}：每次测试运行开始时删掉重建，迁移脚本只在这个库里执行，
 * 不碰开发库，也就不会因为测试让开发库“执行过”一个还在修改的迁移（铁律 4）。
 */
public final class DbSettings {

    public static final String TEST_DATABASE = "inchway_test";

    private static final DbSettings INSTANCE = load();

    private final String host;
    private final int port;
    private final String user;
    private final String password;
    private final String database;
    private final Properties envFile;
    private boolean testDatabaseReady;

    private DbSettings(String host, int port, String user, String password, String database, Properties envFile) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.password = password;
        this.database = database;
        this.envFile = envFile;
    }

    public static DbSettings get() {
        return INSTANCE;
    }

    /** 读一项配置：环境变量优先，其次 deploy/.env。 */
    public String env(String key, String fallback) {
        return pick(key, envFile, fallback);
    }

    /** JUnit 的 {@code @EnabledIf} 条件：能连上开发库所在的 PostgreSQL 才跑数据库测试。 */
    public static boolean reachable() {
        try (Connection c = INSTANCE.connect(INSTANCE.database)) {
            return c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    /** 每次测试运行（JVM）只重建一次测试库，避免删掉别的 Spring 上下文正在用的库。 */
    public synchronized void recreateTestDatabaseOnce() {
        if (testDatabaseReady) {
            return;
        }
        try (Connection c = connect(database); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + TEST_DATABASE + " WITH (FORCE)");
            s.execute("CREATE DATABASE " + TEST_DATABASE);
        } catch (SQLException e) {
            throw new IllegalStateException("重建测试库 " + TEST_DATABASE + " 失败", e);
        }
        testDatabaseReady = true;
    }

    public String testUrl() {
        return url(TEST_DATABASE);
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }

    private Connection connect(String db) throws SQLException {
        DriverManager.setLoginTimeout(3);
        return DriverManager.getConnection(url(db), user, password);
    }

    private String url(String db) {
        return "jdbc:postgresql://" + host + ":" + port + "/" + db;
    }

    private static DbSettings load() {
        Properties file = readEnvFile();
        return new DbSettings(
                pick("POSTGRES_HOST", file, "localhost"),
                Integer.parseInt(pick("POSTGRES_PORT", file, "15432")),
                pick("POSTGRES_USER", file, "inchway"),
                pick("POSTGRES_PASSWORD", file, ""),
                pick("POSTGRES_DB", file, "inchway"),
                file);
    }

    private static String pick(String key, Properties file, String fallback) {
        String env = System.getenv(key);
        if (env != null && !env.isBlank()) {
            return env;
        }
        return file.getProperty(key, fallback).trim();
    }

    /** 从当前目录往上找 deploy/.env；找不到就返回空配置（例如 CI）。 */
    private static Properties readEnvFile() {
        Properties p = new Properties();
        for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path env = dir.resolve("deploy").resolve(".env");
            if (Files.isRegularFile(env)) {
                try (Reader r = Files.newBufferedReader(env, StandardCharsets.UTF_8)) {
                    p.load(r);
                } catch (IOException e) {
                    throw new IllegalStateException("读取 " + env + " 失败", e);
                }
                break;
            }
        }
        return p;
    }
}
