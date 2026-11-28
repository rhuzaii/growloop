package com.growloop.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "owner_registration_tickets")
public class RegistrationTicketEntity {

    @Id
    private UUID id;
    @Column(name = "identity_id", nullable = false)
    private UUID identityId;
    @Column(name = "ticket_hash", nullable = false)
    private String ticketHash;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "invalidated_at")
    private Instant invalidatedAt;
    @Column(name = "consumed_at")
    private Instant consumedAt;
    @Column(name = "consumed_by_registration_id")
    private UUID consumedByRegistrationId;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected RegistrationTicketEntity() {
    }

    public RegistrationTicketEntity(UUID identityId, String ticketHash, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.identityId = identityId;
        this.ticketHash = ticketHash;
        this.expiresAt = expiresAt;
        this.createdAt = Instant.now();
    }

    public void invalidate() {
        if (invalidatedAt == null && consumedAt == null) {
            invalidatedAt = Instant.now();
        }
    }

    public void consume(UUID registrationId) {
        consumedAt = Instant.now();
        consumedByRegistrationId = registrationId;
    }

    public UUID getIdentityId() { return identityId; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getInvalidatedAt() { return invalidatedAt; }
    public Instant getConsumedAt() { return consumedAt; }
    public UUID getConsumedByRegistrationId() { return consumedByRegistrationId; }
}
