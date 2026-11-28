package com.growloop.business.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Staff directory row. {@code role} is a display copy; Identity's grant is authoritative (ADR-002). */
@Entity
@Table(name = "staff_directory")
public class StaffMemberEntity {

    @Id
    private UUID id;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(name = "user_id")
    private UUID userId;
    @Column(nullable = false)
    private String email;
    @Column(name = "display_name", nullable = false)
    private String displayName;
    @Column(nullable = false)
    private String role;
    @Column(nullable = false)
    private String status;
    @Column(name = "role_pending")
    private String rolePending;
    @Column(name = "status_pending")
    private String statusPending;
    @Column(name = "grant_version")
    private Long grantVersion;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(nullable = false)
    private long version;

    protected StaffMemberEntity() {
    }

    public StaffMemberEntity(UUID businessId, UUID userId, String email, String displayName, String role, String status) {
        this.id = UUID.randomUUID();
        this.businessId = businessId;
        this.userId = userId;
        this.email = email;
        this.displayName = displayName;
        this.role = role;
        this.status = status;
        this.grantVersion = userId == null ? null : 1L;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
        this.version = 1;
    }

    public void changed() {
        version++;
        updatedAt = Instant.now();
    }

    public boolean hasPendingChange() {
        return rolePending != null || statusPending != null;
    }

    public UUID getId() { return id; }
    public UUID getBusinessId() { return businessId; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public String getEmail() { return email; }
    public String getDisplayName() { return displayName; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getRolePending() { return rolePending; }
    public void setRolePending(String rolePending) { this.rolePending = rolePending; }
    public String getStatusPending() { return statusPending; }
    public void setStatusPending(String statusPending) { this.statusPending = statusPending; }
    public Long getGrantVersion() { return grantVersion; }
    public void setGrantVersion(Long grantVersion) { this.grantVersion = grantVersion; }
    public long getVersion() { return version; }
}
