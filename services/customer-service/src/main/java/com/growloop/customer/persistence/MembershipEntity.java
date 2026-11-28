package com.growloop.customer.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Customer ↔ business membership; unique per pair (no duplicate memberships). */
@Entity
@Table(name = "customer_memberships")
public class MembershipEntity {

    @Id
    private UUID id;
    @Column(name = "customer_id", nullable = false)
    private UUID customerId;
    @Column(name = "business_id", nullable = false)
    private UUID businessId;
    @Column(nullable = false)
    private String status;
    @Column(name = "membership_version", nullable = false)
    private int membershipVersion;
    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected MembershipEntity() {
    }

    public MembershipEntity(UUID customerId, UUID businessId) {
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.businessId = businessId;
        this.status = "ACTIVE";
        this.membershipVersion = 1;
        this.joinedAt = Instant.now();
        this.updatedAt = joinedAt;
    }

    public UUID getId() { return id; }
    public UUID getCustomerId() { return customerId; }
    public UUID getBusinessId() { return businessId; }
    public String getStatus() { return status; }
    public int getMembershipVersion() { return membershipVersion; }
    public Instant getJoinedAt() { return joinedAt; }
}
