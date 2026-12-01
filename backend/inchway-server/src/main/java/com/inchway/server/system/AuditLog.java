package com.inchway.server.system;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 敏感操作审计（audit_log，规划 §5.3）：审核志愿者、改角色、停用账号等，记下操作人、对象和客户端地址。 */
@Component
public class AuditLog {

    private final JdbcClient jdbc;

    public AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(long operatorId, String action, String targetType, long targetId, String ip, Instant at) {
        jdbc.sql("""
                        INSERT INTO audit_log (operator_id, action, target_type, target_id, ip, created_at)
                        VALUES (:op, :action, :type, :target, :ip, :at)
                        """)
                .param("op", operatorId).param("action", action).param("type", targetType).param("target", targetId)
                .param("ip", ip).param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }
}
