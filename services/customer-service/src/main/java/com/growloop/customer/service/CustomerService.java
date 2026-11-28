package com.growloop.customer.service;

import com.growloop.customer.api.Dtos.CustomerProfile;
import com.growloop.customer.api.Dtos.CustomerRegistration;
import com.growloop.customer.api.Dtos.Membership;
import com.growloop.customer.api.Dtos.Preferences;
import com.growloop.customer.api.Dtos.RegisterCustomerRequest;
import com.growloop.customer.config.CustomerProperties;
import com.growloop.customer.config.MessagingConfig;
import com.growloop.customer.persistence.CustomerEntity;
import com.growloop.customer.persistence.CustomerRepository;
import com.growloop.customer.persistence.MembershipEntity;
import com.growloop.customer.persistence.MembershipRepository;
import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.platform.web.CorrelationId;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** Customer registration, profile and preferences (ADR-003, ADR-006). The customer is ALWAYS the token's sub. */
@Service
public class CustomerService {

    private final CustomerRepository customers;
    private final MembershipRepository memberships;
    private final RemoteLookups lookups;
    private final OutboxWriter outbox;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CustomerProperties properties;

    public CustomerService(CustomerRepository customers, MembershipRepository memberships, RemoteLookups lookups, OutboxWriter outbox,
            JdbcTemplate jdbc, TransactionTemplate tx, CustomerProperties properties) {
        this.customers = customers;
        this.memberships = memberships;
        this.lookups = lookups;
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.tx = tx;
        this.properties = properties;
    }

    public record Registered(CustomerRegistration body, boolean created) {
    }

    public Registered register(RegisterCustomerRequest request) {
        UUID customerId = GrowLoopPrincipal.require().subjectId();
        if (!Boolean.TRUE.equals(request.termsAccepted())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TERMS_NOT_ACCEPTED", "Terms not accepted",
                    "You must accept the terms to join.");
        }
        if (!properties.termsVersion().equals(request.termsVersion())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TERMS_VERSION_OUTDATED", "Terms updated",
                    "The terms have changed. Review and accept the current version.");
        }
        // Remote, read-only lookups happen before any write (C7): on failure nothing is stored.
        RemoteLookups.PublicBusiness business = lookups.businessBySlug(request.joinSlug());
        Optional<CustomerEntity> existingProfile = customers.findById(customerId);
        String verifiedMobile = existingProfile.isPresent() ? null : lookups.verifiedMobile(customerId);
        try {
            return tx.execute(status -> join(customerId, business.businessId(), request, verifiedMobile));
        } catch (DataIntegrityViolationException concurrentJoin) {
            // A concurrent identical request created the profile/membership first: report the stored result.
            MembershipEntity m = memberships.findByCustomerIdAndBusinessId(customerId, business.businessId()).orElseThrow(() -> concurrentJoin);
            return new Registered(view(customers.findById(customerId).orElseThrow(), m), false);
        }
    }

    private Registered join(UUID customerId, UUID businessId, RegisterCustomerRequest request, String verifiedMobile) {
        Optional<MembershipEntity> existing = memberships.findByCustomerIdAndBusinessId(customerId, businessId);
        if (existing.isPresent()) {
            return new Registered(view(customers.findById(customerId).orElseThrow(), existing.get()), false);
        }
        CustomerEntity customer = customers.findById(customerId).orElseGet(() -> {
            CustomerEntity created = customers.saveAndFlush(new CustomerEntity(customerId, request.fullName().trim(), verifiedMobile,
                    blankToNull(request.email()), request.dateOfBirth()));
            jdbc.update("insert into communication_preferences (customer_id, marketing_consent, updated_at) values (?, ?, now())",
                    customerId, request.marketingConsent());
            return created;
        });
        MembershipEntity membership = memberships.saveAndFlush(new MembershipEntity(customerId, businessId));
        consent(customerId, businessId, "TERMS", true, request.termsVersion());
        consent(customerId, businessId, "MARKETING", request.marketingConsent(), null);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("membershipId", membership.getId());
        payload.put("customerId", customerId);
        payload.put("businessId", businessId);
        payload.put("membershipStatus", membership.getStatus());
        payload.put("membershipVersion", membership.getMembershipVersion());
        payload.put("joinedAt", membership.getJoinedAt().toString());
        outbox.append(MessagingConfig.TOPIC, customerId.toString(), "CustomerRegistered", 1, "CustomerMembership",
                membership.getId(), businessId, null, payload);
        audit(customerId, businessId, "CUSTOMER_MEMBERSHIP_CREATED", membership.getId());
        return new Registered(view(customer, membership), true);
    }

    @Transactional(readOnly = true)
    public CustomerProfile me() {
        UUID customerId = GrowLoopPrincipal.require().subjectId();
        CustomerEntity customer = customers.findById(customerId).orElseThrow(CustomerService::profileNotFound);
        return profile(customer);
    }

    /** JSON merge semantics: absent = unchanged, null clears email/dateOfBirth; mobile number is not updatable. */
    @Transactional
    public CustomerProfile update(JsonNode patch) {
        UUID customerId = GrowLoopPrincipal.require().subjectId();
        CustomerEntity customer = customers.findById(customerId).orElseThrow(CustomerService::profileNotFound);
        if (patch == null || !patch.isObject() || patch.isEmpty()) {
            throw invalid("body", "must contain at least one field");
        }
        for (String field : patch.propertyNames()) {
            JsonNode value = patch.get(field);
            switch (field) {
                case "fullName" -> {
                    if (!value.isString() || value.asString().isBlank() || value.asString().length() > 120) {
                        throw invalid("fullName", "must be 1 to 120 characters");
                    }
                    customer.setFullName(value.asString().trim());
                }
                case "email" -> {
                    if (value.isNull()) {
                        customer.setEmail(null);
                    } else if (!value.isString() || !value.asString().matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
                            || value.asString().length() > 254) {
                        throw invalid("email", "must be a valid email address");
                    } else {
                        customer.setEmail(value.asString().trim());
                    }
                }
                case "dateOfBirth" -> {
                    if (value.isNull()) {
                        customer.setDateOfBirth(null);
                    } else {
                        try {
                            LocalDate dob = LocalDate.parse(value.asString());
                            if (!dob.isBefore(LocalDate.now())) {
                                throw invalid("dateOfBirth", "must be in the past");
                            }
                            customer.setDateOfBirth(dob);
                        } catch (java.time.format.DateTimeParseException e) {
                            throw invalid("dateOfBirth", "must be an ISO date (YYYY-MM-DD)");
                        }
                    }
                }
                default -> throw invalid(field, "cannot be changed");
            }
        }
        customer.touch();
        audit(customerId, null, "CUSTOMER_PROFILE_UPDATED", customerId);
        return profile(customer);
    }

    @Transactional(readOnly = true)
    public Preferences preferences() {
        UUID customerId = GrowLoopPrincipal.require().subjectId();
        return loadPreferences(customerId);
    }

    @Transactional
    public Preferences updatePreferences(boolean marketingConsent) {
        UUID customerId = GrowLoopPrincipal.require().subjectId();
        Preferences current = loadPreferences(customerId);
        if (current.marketingConsent() != marketingConsent) {
            jdbc.update("update communication_preferences set marketing_consent = ?, updated_at = now() where customer_id = ?",
                    marketingConsent, customerId);
            consent(customerId, null, "MARKETING", marketingConsent, null);
            audit(customerId, null, "CUSTOMER_CONSENT_CHANGED", customerId);
        }
        return loadPreferences(customerId);
    }

    private Preferences loadPreferences(UUID customerId) {
        return jdbc.query("select marketing_consent, updated_at from communication_preferences where customer_id = ?",
                (rs, i) -> new Preferences(rs.getBoolean(1), rs.getTimestamp(2).toInstant()), customerId)
                .stream().findFirst().orElseThrow(CustomerService::profileNotFound);
    }

    private CustomerProfile profile(CustomerEntity c) {
        return new CustomerProfile(c.getId(), c.getFullName(), c.getMobileNumber(), c.getEmail(), c.getDateOfBirth(), c.getCreatedAt(),
                memberships.findByCustomerIdOrderByJoinedAt(c.getId()).stream()
                        .map(m -> new Membership(m.getBusinessId(), m.getStatus(), m.getJoinedAt())).toList());
    }

    private void consent(UUID customerId, UUID businessId, String type, boolean granted, String termsVersion) {
        jdbc.update("insert into consent_records (id, customer_id, business_id, consent_type, granted, terms_version, recorded_at) "
                + "values (?, ?, ?, ?, ?, ?, now())", UUID.randomUUID(), customerId, businessId, type, granted, termsVersion);
    }

    private void audit(UUID customerId, UUID businessId, String action, UUID target) {
        jdbc.update("insert into audit_log (id, occurred_at, actor_type, actor_id, business_id, action, target_type, target_id, correlation_id) "
                + "values (?, ?, 'CUSTOMER', ?, ?, ?, 'CUSTOMER', ?, ?)", UUID.randomUUID(), Timestamp.from(Instant.now()),
                customerId.toString(), businessId, action, target.toString(), CorrelationId.current().orElse(null));
    }

    private static CustomerRegistration view(CustomerEntity c, MembershipEntity m) {
        return new CustomerRegistration(c.getId(), m.getBusinessId(), c.getFullName(), m.getStatus());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException profileNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_PROFILE_NOT_FOUND", "Profile not found",
                "Join a café to create your profile.");
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", field + " " + message);
    }
}
