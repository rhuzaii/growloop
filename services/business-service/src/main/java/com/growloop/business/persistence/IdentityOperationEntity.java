package com.growloop.business.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Durable command for Identity (ADR-002 §4). The id is the Identity-side operationId (idempotency key). */
@Entity
@Table(name = "identity_operations")
public class IdentityOperationEntity {

    @Id
    private UUID id;
    @Column(nullable = false)
    private String type;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(name = "staff_id")
    private UUID staffId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;
    @Column(nullable = false)
    private String state;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;
    @Column(name = "last_error_code")
    private String lastErrorCode;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected IdentityOperationEntity() {
    }

    public IdentityOperationEntity(String type, UUID businessId, UUID staffId, String payload) {
        this.id = UUID.randomUUID();
        this.type = type;
        this.businessId = businessId;
        this.staffId = staffId;
        this.payload = payload;
        this.state = "PENDING";
        this.createdAt = Instant.now();
        this.nextAttemptAt = createdAt.plusSeconds(30); // inline attempt first; recovery afterwards
        this.updatedAt = createdAt;
    }

    /** For operations that are not attempted inline (e.g. label updates): let the worker pick them up immediately. */
    public IdentityOperationEntity dueNow() {
        this.nextAttemptAt = Instant.now();
        return this;
    }

    public void succeeded() {
        state = "SUCCEEDED";
        updatedAt = Instant.now();
    }

    public void failed(String code) {
        state = "FAILED";
        lastErrorCode = code;
        updatedAt = Instant.now();
    }

    public void retryLater(String code, int maxAttempts) {
        attempts++;
        lastErrorCode = code;
        Instant now = Instant.now();
        if (attempts >= maxAttempts) {
            state = "STUCK";
            nextAttemptAt = now.plus(Duration.ofHours(1));
        } else {
            nextAttemptAt = now.plus(Duration.ofSeconds(Math.min(300, 5L << Math.min(attempts - 1, 6))));
        }
        updatedAt = now;
    }

    public UUID getId() { return id; }
    public String getType() { return type; }
    public UUID getBusinessId() { return businessId; }
    public UUID getStaffId() { return staffId; }
    public String getPayload() { return payload; }
    public String getState() { return state; }
}
