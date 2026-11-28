package com.growloop.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "staff_activation_codes")
public class StaffActivationCodeEntity {

    @Id
    private UUID id;
    @Column(name = "identity_id", nullable = false)
    private UUID identityId;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(name = "code_hash", nullable = false)
    private String codeHash;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;
    @Column(name = "consumed_at")
    private Instant consumedAt;
    @Column(name = "invalidated_at")
    private Instant invalidatedAt;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected StaffActivationCodeEntity() {
    }

    public StaffActivationCodeEntity(UUID identityId, UUID businessId, String codeHash, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.identityId = identityId;
        this.businessId = businessId;
        this.codeHash = codeHash;
        this.expiresAt = expiresAt;
        this.createdAt = Instant.now();
    }

    public boolean isUsable(Instant now) {
        return consumedAt == null && invalidatedAt == null && now.isBefore(expiresAt);
    }

    public void recordFailure(int maxAttempts) {
        failedAttempts++;
        if (failedAttempts >= maxAttempts) {
            invalidatedAt = Instant.now();
        }
    }

    public void consume() {
        consumedAt = Instant.now();
    }

    public void invalidate() {
        if (invalidatedAt == null && consumedAt == null) {
            invalidatedAt = Instant.now();
        }
    }

    public String getCodeHash() { return codeHash; }
    public Instant getExpiresAt() { return expiresAt; }
}
