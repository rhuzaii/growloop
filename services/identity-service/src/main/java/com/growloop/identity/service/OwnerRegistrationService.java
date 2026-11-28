package com.growloop.identity.service;

import com.growloop.identity.api.Dtos.OwnerActivationRequest;
import com.growloop.identity.api.Dtos.OwnerActivationResponse;
import com.growloop.identity.api.Dtos.OwnerRegistrationRequest;
import com.growloop.identity.api.Dtos.OwnerRegistrationResponse;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.identity.persistence.RegistrationTicketEntity;
import com.growloop.identity.persistence.RegistrationTicketRepository;
import com.growloop.identity.persistence.RoleGrantEntity;
import com.growloop.identity.persistence.RoleGrantRepository;
import com.growloop.platform.web.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owner registration, Identity side (ADR-002 §2–3): pending identity + ticket, then idempotent activation. */
@Service
public class OwnerRegistrationService {

    static final Duration TICKET_TTL = Duration.ofMinutes(60);

    private final IdentityRepository identities;
    private final RegistrationTicketRepository tickets;
    private final RoleGrantRepository grants;
    private final PasswordService passwords;
    private final AuditLog audit;

    public OwnerRegistrationService(IdentityRepository identities, RegistrationTicketRepository tickets,
            RoleGrantRepository grants, PasswordService passwords, AuditLog audit) {
        this.identities = identities;
        this.tickets = tickets;
        this.grants = grants;
        this.passwords = passwords;
        this.audit = audit;
    }

    @Transactional
    public OwnerRegistrationResponse start(OwnerRegistrationRequest request) {
        String email = request.email().trim();
        passwords.validate(request.password(), email);
        String hash = passwords.hash(request.password());
        Optional<IdentityEntity> existing = identities.findStaffByEmail(email);
        IdentityEntity identity;
        if (existing.isPresent()) {
            identity = existing.get();
            // An active account, or a pending staff identity that already has grants, can never be taken over.
            if (identity.isActive() || grants.existsByUserId(identity.getId())) {
                throw emailTaken();
            }
            identity.setPasswordHash(hash);
            identity.setDisplayName(request.ownerName().trim());
            tickets.findByIdentityId(identity.getId()).forEach(RegistrationTicketEntity::invalidate);
        } else {
            identity = identities.save(IdentityEntity.pendingStaff(email, request.ownerName().trim(), hash));
        }
        String ticket = "rt_" + Secrets.randomToken(32);
        Instant expiresAt = Instant.now().plus(TICKET_TTL);
        tickets.save(new RegistrationTicketEntity(identity.getId(), Secrets.sha256Hex(ticket), expiresAt));
        audit.record("ANONYMOUS", null, null, "OWNER_REGISTRATION_STARTED", "IDENTITY", identity.getId(), null);
        return new OwnerRegistrationResponse(ticket, expiresAt);
    }

    /** Idempotent by registrationId: a repeat returns the same userId even after the ticket would have expired. */
    @Transactional
    public OwnerActivationResponse activate(OwnerActivationRequest request, String callerClientId) {
        RegistrationTicketEntity ticket = tickets.findByTicketHash(Secrets.sha256Hex(request.registrationTicket()))
                .orElseThrow(() -> rejection("REGISTRATION_TICKET_INVALID", "The registration ticket is not valid."));
        if (request.registrationId().equals(ticket.getConsumedByRegistrationId())) {
            IdentityEntity owner = identities.findById(ticket.getIdentityId()).orElseThrow();
            return new OwnerActivationResponse(owner.getId(), owner.getEmail(), owner.getDisplayName());
        }
        if (ticket.getConsumedAt() != null) {
            throw rejection("TICKET_ALREADY_USED_BY_OTHER_REGISTRATION", "The ticket was used by another registration.");
        }
        if (ticket.getInvalidatedAt() != null) {
            throw rejection("REGISTRATION_TICKET_INVALID", "The registration ticket is not valid.");
        }
        if (Instant.now().isAfter(ticket.getExpiresAt())) {
            throw rejection("REGISTRATION_TICKET_EXPIRED", "The registration ticket has expired.");
        }
        IdentityEntity identity = identities.findById(ticket.getIdentityId())
                .orElseThrow(() -> rejection("REGISTRATION_TICKET_INVALID", "The registration ticket is not valid."));
        if (identity.isActive()) {
            throw rejection("EMAIL_ALREADY_REGISTERED", "The email already belongs to an active account.");
        }
        identity.setStatus(IdentityEntity.ACTIVE);
        grants.save(new RoleGrantEntity(identity.getId(), request.businessId(), "OWNER", request.businessLabel().trim()));
        ticket.consume(request.registrationId());
        audit.record("SERVICE", callerClientId, request.businessId(), "OWNER_ACTIVATED", "IDENTITY", identity.getId(), null);
        return new OwnerActivationResponse(identity.getId(), identity.getEmail(), identity.getDisplayName());
    }

    private static ApiException rejection(String code, String detail) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, "Registration rejected", detail);
    }

    private static ApiException emailTaken() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email already registered",
                "An account with this email already exists.");
    }
}
