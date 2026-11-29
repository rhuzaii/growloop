package com.growloop.engagement.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.CorrelationId;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Append-only audit trail (ADR-011 §2), written in the caller's transaction. IDs only. */
@Component
public class AuditLog {

    private final JdbcTemplate jdbc;

    AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void staff(GrowLoopPrincipal principal, UUID businessId, String action, String targetType, UUID targetId, @Nullable String reason) {
        insert("STAFF", principal.subject(), businessId, action, targetType, targetId.toString(), reason);
    }

    public void system(@Nullable UUID businessId, String action, String targetType, String targetId, @Nullable String reason) {
        insert("SYSTEM", "engagement-service", businessId, action, targetType, targetId, reason);
    }

    /** CUSTOMER, STAFF or SYSTEM actor; IDs only, never codes or proofs. */
    public void write(String actorType, @Nullable UUID actorId, @Nullable UUID businessId, String action, String targetType, String targetId,
            @Nullable String reason) {
        insert(actorType, actorId == null ? "engagement-service" : actorId.toString(), businessId, action, targetType, targetId, reason);
    }

    private void insert(String actorType, String actorId, @Nullable UUID businessId, String action, String targetType, String targetId,
            @Nullable String reason) {
        jdbc.update("""
                insert into audit_log (id, occurred_at, actor_type, actor_id, business_id, action, target_type, target_id, reason, correlation_id)
                values (?, now(), ?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), actorType, actorId, businessId, action, targetType, targetId,
                reason == null ? null : reason.substring(0, Math.min(500, reason.length())), CorrelationId.current().orElse(null));
    }
}
