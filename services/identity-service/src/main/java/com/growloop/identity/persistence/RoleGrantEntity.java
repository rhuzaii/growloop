package com.growloop.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Authoritative (user, business, role) grant (ADR-002). {@code version} is the business-visible grant version. */
@Entity
@Table(name = "role_grants")
public class RoleGrantEntity {

    @Id
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(nullable = false)
    private String role;
    @Column(nullable = false)
    private String status;
    @Column(name = "business_label", nullable = false)
    private String businessLabel;
    @Column(nullable = false)
    private long version;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RoleGrantEntity() {
    }

    public RoleGrantEntity(UUID userId, UUID businessId, String role, String businessLabel) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.businessId = businessId;
        this.role = role;
        this.status = "ACTIVE";
        this.businessLabel = businessLabel;
        this.version = 1;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void change(String role, String status) {
        this.role = role;
        this.status = status;
        this.version++;
        this.updatedAt = Instant.now();
    }

    public void relabel(String label) {
        this.businessLabel = label;
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public UUID getBusinessId() { return businessId; }
    public String getRole() { return role; }
    public String getStatus() { return status; }
    public boolean isActive() { return "ACTIVE".equals(status); }
    public String getBusinessLabel() { return businessLabel; }
    public long getVersion() { return version; }
}
