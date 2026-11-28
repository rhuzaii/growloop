package com.growloop.business.service;

import com.growloop.platform.web.CorrelationId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Append-only audit trail in the caller's transaction (ADR-011 §2). IDs only. */
@Component
public class AuditLog {

    private final JdbcTemplate jdbc;

    public AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String actorType, Object actorId, UUID businessId, String action, String targetType, Object targetId,
            String reason) {
        jdbc.update("""
                insert into audit_log (id, occurred_at, actor_type, actor_id, business_id, action, target_type, target_id, reason,
                    correlation_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), Timestamp.from(Instant.now()), actorType, actorId == null ? null : actorId.toString(),
                businessId, action, targetType, targetId == null ? null : targetId.toString(), reason,
                CorrelationId.current().orElse(null));
    }
}
