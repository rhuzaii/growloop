package com.growloop.business.service;

import com.growloop.business.config.BusinessProperties;
import com.growloop.business.persistence.BusinessEntity;
import com.growloop.business.persistence.BusinessRepository;
import com.growloop.business.persistence.RegistrationEntity;
import com.growloop.business.persistence.RegistrationRepository;
import com.growloop.business.persistence.StaffMemberEntity;
import com.growloop.business.persistence.StaffMemberRepository;
import com.growloop.business.service.IdentityClient.Ok;
import com.growloop.business.service.IdentityClient.Outcome;
import com.growloop.business.service.IdentityClient.Rejected;
import com.growloop.business.service.IdentityClient.Transient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * One attempt of the owner-activation step (ADR-002 §3), inside one local transaction holding the registration row
 * lock (SKIP LOCKED: inline and worker attempts never overlap). Forward-only once Identity confirms; compensation
 * only on a definitive rejection; transient failures are retried with backoff, then STUCK (hourly reconciliation).
 */
@Component
public class RegistrationProcessor {

    private static final Logger log = LoggerFactory.getLogger(RegistrationProcessor.class);

    private final RegistrationRepository registrations;
    private final BusinessRepository businesses;
    private final StaffMemberRepository staff;
    private final IdentityClient identity;
    private final TicketCipher cipher;
    private final BusinessProperties properties;
    private final AuditLog audit;

    public RegistrationProcessor(RegistrationRepository registrations, BusinessRepository businesses, StaffMemberRepository staff,
            IdentityClient identity, TicketCipher cipher, BusinessProperties properties, AuditLog audit) {
        this.registrations = registrations;
        this.businesses = businesses;
        this.staff = staff;
        this.identity = identity;
        this.cipher = cipher;
        this.properties = properties;
        this.audit = audit;
    }

    @Transactional
    public void attempt(UUID registrationId) {
        RegistrationEntity registration = registrations.lockWorkable(registrationId).orElse(null);
        if (registration == null) {
            return; // completed, failed, or being processed by another attempt right now
        }
        BusinessEntity business = businesses.findById(registration.getBusinessId()).orElseThrow();
        Outcome outcome = identity.activateOwner(registration.getId(), cipher.decrypt(registration.getTicketCiphertext()),
                business.getId(), business.getName());
        switch (outcome) {
            case Ok ok -> {
                UUID ownerId = UUID.fromString(ok.body().get("userId").asString());
                business.setStatus("ACTIVE");
                business.changed();
                staff.save(new StaffMemberEntity(business.getId(), ownerId, ok.body().path("email").asString(""),
                        ok.body().path("displayName").asString("Owner"), "OWNER", "ACTIVE"));
                registration.complete(ownerId);
                audit.record("SYSTEM", null, business.getId(), "BUSINESS_REGISTRATION_COMPLETED", "BUSINESS", business.getId(), null);
            }
            case Rejected rejected -> {
                registration.compensating(rejected.code());
                business.setStatus("REGISTRATION_FAILED"); // releases the join slug (partial unique index)
                business.changed();
                registration.failed();
                audit.record("SYSTEM", null, business.getId(), "BUSINESS_REGISTRATION_FAILED", "BUSINESS", business.getId(),
                        rejected.code());
            }
            case Transient failure -> {
                registration.retryLater(failure.reason(), properties.maxAttempts(), properties.maxPendingAge());
                if (RegistrationEntity.STUCK.equals(registration.getState())) {
                    log.error("ALERT registration {} is STUCK after {} attempts (last error {}); hourly reconciliation continues",
                            registration.getId(), registration.getAttempts(), failure.reason());
                    audit.record("SYSTEM", null, business.getId(), "BUSINESS_REGISTRATION_STUCK", "REGISTRATION",
                            registration.getId(), failure.reason());
                }
            }
        }
    }
}
