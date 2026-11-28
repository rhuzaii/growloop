package com.growloop.business.service;

import com.growloop.business.api.Dtos.RegisterBusinessRequest;
import com.growloop.business.api.Dtos.RegistrationStatus;
import com.growloop.business.persistence.BusinessEntity;
import com.growloop.business.persistence.BusinessRepository;
import com.growloop.business.persistence.RegistrationEntity;
import com.growloop.business.persistence.RegistrationRepository;
import com.growloop.platform.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Public owner-registration step 2 (ADR-002 §3): accept durably, attempt inline, report the current state. */
@Service
public class RegistrationService {

    private final RegistrationRepository registrations;
    private final BusinessRepository businesses;
    private final RegistrationProcessor processor;
    private final SlugGenerator slugs;
    private final TicketCipher cipher;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final AuditLog audit;

    public RegistrationService(RegistrationRepository registrations, BusinessRepository businesses, RegistrationProcessor processor,
            SlugGenerator slugs, TicketCipher cipher, TransactionTemplate tx, JsonMapper json, AuditLog audit) {
        this.registrations = registrations;
        this.businesses = businesses;
        this.processor = processor;
        this.slugs = slugs;
        this.cipher = cipher;
        this.tx = tx;
        this.json = json;
        this.audit = audit;
    }

    public record Result(RegistrationStatus status, int httpStatus) {
    }

    public Result register(String idempotencyKey, RegisterBusinessRequest request) {
        if (idempotencyKey == null || !idempotencyKey.matches("^[A-Za-z0-9_-]{16,64}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key required",
                    "Send a 16–64 character Idempotency-Key header.");
        }
        String fingerprint = sha256(json.writeValueAsString(request));
        Optional<RegistrationEntity> existing = registrations.findByIdempotencyKey(idempotencyKey);
        RegistrationEntity registration;
        if (existing.isPresent()) {
            if (!existing.get().getRequestFingerprint().equals(fingerprint)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", "Idempotency key reused",
                        "This Idempotency-Key was used with a different request.");
            }
            registration = existing.get();
        } else {
            try {
                registration = tx.execute(status -> accept(idempotencyKey, fingerprint, request));
            } catch (DataIntegrityViolationException race) {
                registration = registrations.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> race);
            }
        }
        processor.attempt(registration.getId());
        return result(registrations.findById(registration.getId()).orElseThrow());
    }

    public RegistrationStatus status(UUID registrationId) {
        return registrations.findById(registrationId).map(r -> result(r).status())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Registration not found."));
    }

    private RegistrationEntity accept(String key, String fingerprint, RegisterBusinessRequest request) {
        String name = request.businessName().trim();
        BusinessEntity business = new BusinessEntity("CAF-" + businesses.nextBusinessCode(), name, slugs.uniqueSlugFor(name));
        business.setDescription(request.description());
        business.setPhone(request.phone());
        if (request.address() != null) {
            var a = request.address();
            business.setAddress(a.line1(), a.line2(), a.city(), a.state(), a.postalCode(), a.country());
        }
        businesses.saveAndFlush(business);
        // First recovery attempt is scheduled after the inline attempt window.
        RegistrationEntity registration = registrations.saveAndFlush(new RegistrationEntity(key, fingerprint, business.getId(),
                cipher.encrypt(request.registrationTicket()), Instant.now().plusSeconds(30)));
        audit.record("ANONYMOUS", null, business.getId(), "BUSINESS_REGISTRATION_ACCEPTED", "REGISTRATION", registration.getId(), null);
        return registration;
    }

    /** Public view: internal states collapse to IN_PROGRESS / COMPLETED / FAILED; failures become problems on POST. */
    private static Result result(RegistrationEntity r) {
        return switch (r.getState()) {
            case RegistrationEntity.COMPLETED ->
                    new Result(new RegistrationStatus(r.getId(), "COMPLETED", r.getBusinessId(), null), 201);
            case RegistrationEntity.FAILED -> {
                String code = "EMAIL_ALREADY_REGISTERED".equals(r.getFailureCode()) ? "EMAIL_ALREADY_REGISTERED"
                        : "REGISTRATION_TICKET_INVALID";
                yield new Result(new RegistrationStatus(r.getId(), "FAILED", null, code),
                        "EMAIL_ALREADY_REGISTERED".equals(code) ? 409 : 422);
            }
            default -> new Result(new RegistrationStatus(r.getId(), "IN_PROGRESS", r.getBusinessId(), null), 202);
        };
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
