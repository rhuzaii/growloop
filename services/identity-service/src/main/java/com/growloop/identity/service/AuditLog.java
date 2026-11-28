package com.growloop.identity.service;

import com.growloop.platform.web.CorrelationId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Append-only audit trail written in the caller's transaction (ADR-011 §2). IDs only; never secrets or PII. */
@Component
public class AuditLog {

    private final JdbcTemplate jdbc;

    public AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String actorType, @Nullable Object actorId, @Nullable UUID businessId, String action,
            @Nullable String targetType, @Nullable Object targetId, @Nullable String reason) {
        jdbc.update("""
                insert into audit_log (id, occurred_at, actor_type, actor_id, business_id, action, target_type, target_id,
                    reason, correlation_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), Timestamp.from(Instant.now()), actorType, actorId == null ? null : actorId.toString(),
                businessId, action, targetType, targetId == null ? null : targetId.toString(), reason,
                CorrelationId.current().orElse(null));
    }
}
