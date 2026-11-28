package com.growloop.business.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Durable owner-registration workflow row (ADR-002 §3). */
@Entity
@Table(name = "business_registrations")
public class RegistrationEntity {

    public static final String PENDING_IDENTITY = "PENDING_IDENTITY";
    public static final String COMPLETED = "COMPLETED";
    public static final String COMPENSATING = "COMPENSATING";
    public static final String FAILED = "FAILED";
    public static final String STUCK = "STUCK";

    @Id
    private UUID id;
    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;
    @Column(name = "request_fingerprint", nullable = false)
    private String requestFingerprint;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(name = "ticket_ciphertext")
    private String ticketCiphertext;
    @Column(nullable = false)
    private String state;
    @Column(name = "owner_user_id")
    private UUID ownerUserId;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;
    @Column(name = "last_error_code")
    private String lastErrorCode;
    @Column(name = "failure_code")
    private String failureCode;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    private long version;

    protected RegistrationEntity() {
    }

    public RegistrationEntity(String idempotencyKey, String fingerprint, UUID businessId, String ticketCiphertext,
            Instant firstRecoveryAt) {
        this.id = UUID.randomUUID();
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = fingerprint;
        this.businessId = businessId;
        this.ticketCiphertext = ticketCiphertext;
        this.state = PENDING_IDENTITY;
        this.nextAttemptAt = firstRecoveryAt;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void complete(UUID ownerUserId) {
        this.state = COMPLETED;
        this.ownerUserId = ownerUserId;
        this.ticketCiphertext = null;
        this.nextAttemptAt = null;
        this.updatedAt = Instant.now();
    }

    public void compensating(String failureCode) {
        this.state = COMPENSATING;
        this.failureCode = failureCode;
        this.updatedAt = Instant.now();
    }

    public void failed() {
        this.state = FAILED;
        this.ticketCiphertext = null;
        this.nextAttemptAt = null;
        this.updatedAt = Instant.now();
    }

    public void retryLater(String errorCode, int maxAttempts, Duration maxAge) {
        attempts++;
        lastErrorCode = errorCode;
        Instant now = Instant.now();
        if (attempts >= maxAttempts || createdAt.plus(maxAge).isBefore(now)) {
            state = STUCK;
            nextAttemptAt = now.plus(Duration.ofHours(1)); // hourly reconciliation; activation is idempotent
        } else {
            state = PENDING_IDENTITY;
            nextAttemptAt = now.plus(Duration.ofSeconds(Math.min(300, 5L << Math.min(attempts - 1, 6))));
        }
        updatedAt = now;
    }

    public UUID getId() { return id; }
    public String getRequestFingerprint() { return requestFingerprint; }
    public UUID getBusinessId() { return businessId; }
    public String getTicketCiphertext() { return ticketCiphertext; }
    public String getState() { return state; }
    public int getAttempts() { return attempts; }
    public String getFailureCode() { return failureCode; }
    public UUID getOwnerUserId() { return ownerUserId; }
}
