package com.growloop.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_sessions")
public class RefreshSessionEntity {

    public static final String ACTIVE = "ACTIVE";
    public static final String ROTATED = "ROTATED";
    public static final String REVOKED = "REVOKED";

    @Id
    private UUID id;
    @Column(name = "family_id", nullable = false)
    private UUID familyId;
    @Column(name = "parent_id")
    private UUID parentId;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "principal_type", nullable = false)
    private String principalType;
    @Column(name = "active_business_id")
    private UUID activeBusinessId;
    @Column(name = "auth_time", nullable = false)
    private Instant authTime;
    @Column(name = "token_hash", nullable = false)
    private String tokenHash;
    @Column(name = "csrf_token_hash", nullable = false)
    private String csrfTokenHash;
    @Column(nullable = false)
    private String status;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "last_used_at", nullable = false)
    private Instant lastUsedAt;
    @Column(name = "idle_expires_at", nullable = false)
    private Instant idleExpiresAt;
    @Column(name = "absolute_expires_at", nullable = false)
    private Instant absoluteExpiresAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "revoke_reason")
    private String revokeReason;

    protected RefreshSessionEntity() {
    }

    public RefreshSessionEntity(UUID familyId, UUID parentId, UUID userId, String principalType, UUID activeBusinessId,
            Instant authTime, String tokenHash, String csrfTokenHash, Instant idleExpiresAt, Instant absoluteExpiresAt) {
        this.id = UUID.randomUUID();
        this.familyId = familyId;
        this.parentId = parentId;
        this.userId = userId;
        this.principalType = principalType;
        this.activeBusinessId = activeBusinessId;
        this.authTime = authTime;
        this.tokenHash = tokenHash;
        this.csrfTokenHash = csrfTokenHash;
        this.status = ACTIVE;
        this.createdAt = Instant.now();
        this.lastUsedAt = createdAt;
        this.idleExpiresAt = idleExpiresAt;
        this.absoluteExpiresAt = absoluteExpiresAt;
    }

    public void markRotated() {
        status = ROTATED;
        lastUsedAt = Instant.now();
    }

    public void revoke(String reason) {
        if (!REVOKED.equals(status)) {
            status = REVOKED;
            revokedAt = Instant.now();
            revokeReason = reason;
        }
    }

    public boolean isExpired(Instant now) {
        return now.isAfter(idleExpiresAt) || now.isAfter(absoluteExpiresAt);
    }

    public UUID getId() { return id; }
    public UUID getFamilyId() { return familyId; }
    public UUID getUserId() { return userId; }
    public String getPrincipalType() { return principalType; }
    public UUID getActiveBusinessId() { return activeBusinessId; }
    public Instant getAuthTime() { return authTime; }
    public String getCsrfTokenHash() { return csrfTokenHash; }
    public String getStatus() { return status; }
    public Instant getAbsoluteExpiresAt() { return absoluteExpiresAt; }
}
