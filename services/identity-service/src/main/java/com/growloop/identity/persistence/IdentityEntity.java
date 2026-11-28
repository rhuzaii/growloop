package com.growloop.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identities")
public class IdentityEntity {

    public static final String STAFF = "STAFF";
    public static final String CUSTOMER = "CUSTOMER";
    public static final String PENDING_ACTIVATION = "PENDING_ACTIVATION";
    public static final String ACTIVE = "ACTIVE";

    @Id
    private UUID id;
    @Column(name = "principal_type", nullable = false)
    private String principalType;
    private String email;
    @Column(name = "mobile_number")
    private String mobileNumber;
    @Column(name = "display_name")
    private String displayName;
    @Column(name = "password_hash")
    private String passwordHash;
    @Column(nullable = false)
    private String status;
    @Column(name = "mobile_verified_at")
    private Instant mobileVerifiedAt;
    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;
    @Column(name = "lock_level", nullable = false)
    private int lockLevel;
    @Column(name = "locked_until")
    private Instant lockedUntil;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    private long version;

    protected IdentityEntity() {
    }

    public static IdentityEntity pendingStaff(String email, String displayName, String passwordHash) {
        IdentityEntity e = new IdentityEntity();
        e.id = UUID.randomUUID();
        e.principalType = STAFF;
        e.email = email;
        e.displayName = displayName;
        e.passwordHash = passwordHash;
        e.status = PENDING_ACTIVATION;
        e.createdAt = Instant.now();
        e.updatedAt = e.createdAt;
        return e;
    }

    public static IdentityEntity customer(String mobileNumber) {
        IdentityEntity e = new IdentityEntity();
        e.id = UUID.randomUUID();
        e.principalType = CUSTOMER;
        e.mobileNumber = mobileNumber;
        e.status = ACTIVE;
        e.mobileVerifiedAt = Instant.now();
        e.createdAt = e.mobileVerifiedAt;
        e.updatedAt = e.createdAt;
        return e;
    }

    public void touch() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getPrincipalType() { return principalType; }
    public String getEmail() { return email; }
    public String getMobileNumber() { return mobileNumber; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; touch(); }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; touch(); }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; touch(); }
    public boolean isActive() { return ACTIVE.equals(status); }
    public Instant getMobileVerifiedAt() { return mobileVerifiedAt; }
    public void setMobileVerifiedAt(Instant at) { this.mobileVerifiedAt = at; touch(); }
    public int getFailedLoginCount() { return failedLoginCount; }
    public void setFailedLoginCount(int count) { this.failedLoginCount = count; touch(); }
    public int getLockLevel() { return lockLevel; }
    public void setLockLevel(int lockLevel) { this.lockLevel = lockLevel; }
    public Instant getLockedUntil() { return lockedUntil; }
    public void setLockedUntil(Instant lockedUntil) { this.lockedUntil = lockedUntil; }
}
