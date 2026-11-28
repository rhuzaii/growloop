package com.growloop.business.service;

import com.growloop.business.config.BusinessProperties;
import com.growloop.business.persistence.IdentityOperationEntity;
import com.growloop.business.persistence.IdentityOperationRepository;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One attempt of a durable identity operation (ADR-002 §4). The directory copy changes only after Identity confirms. */
@Component
public class IdentityOperationProcessor {

    private static final Logger log = LoggerFactory.getLogger(IdentityOperationProcessor.class);

    private final IdentityOperationRepository operations;
    private final StaffMemberRepository staff;
    private final IdentityClient identity;
    private final BusinessProperties properties;
    private final JsonMapper json;
    private final AuditLog audit;

    public IdentityOperationProcessor(IdentityOperationRepository operations, StaffMemberRepository staff, IdentityClient identity,
            BusinessProperties properties, JsonMapper json, AuditLog audit) {
        this.operations = operations;
        this.staff = staff;
        this.identity = identity;
        this.properties = properties;
        this.json = json;
        this.audit = audit;
    }

    @Transactional
    public void attempt(UUID operationId) {
        IdentityOperationEntity op = operations.lockWorkable(operationId).orElse(null);
        if (op == null) {
            return;
        }
        JsonNode p = json.readTree(op.getPayload());
        StaffMemberEntity member = op.getStaffId() == null ? null : staff.findById(op.getStaffId()).orElse(null);
        Outcome outcome = switch (op.getType()) {
            case "PROVISION_STAFF" -> identity.provisionStaff(op.getId(), op.getBusinessId(), p.get("businessLabel").asString(),
                    member.getEmail(), member.getDisplayName(), member.getRole());
            case "CHANGE_ROLE", "CHANGE_STATUS" -> identity.updateGrant(op.getId(), member.getUserId(), op.getBusinessId(),
                    p.get("role").asString(), p.get("status").asString(), p.get("expectedVersion").asLong());
            case "UPDATE_LABEL" -> identity.updateLabel(op.getId(), op.getBusinessId(), p.get("label").asString());
            default -> new Rejected(400, "UNKNOWN_OPERATION");
        };
        switch (outcome) {
            case Ok ok -> {
                apply(op, member, ok.body());
                op.succeeded();
            }
            case Rejected rejected -> {
                if (member != null) {
                    if ("PROVISION_STAFF".equals(op.getType())) {
                        member.setStatus("PROVISIONING_FAILED");
                    }
                    member.setRolePending(null);
                    member.setStatusPending(null);
                    member.changed();
                }
                op.failed(rejected.code());
                log.warn("Identity operation {} {} rejected: {}", op.getType(), op.getId(), rejected.code());
                audit.record("SYSTEM", null, op.getBusinessId(), "IDENTITY_OPERATION_FAILED", "STAFF", op.getStaffId(), rejected.code());
            }
            case Transient failure -> {
                op.retryLater(failure.reason(), properties.maxAttempts());
                if ("STUCK".equals(op.getState())) {
                    log.error("ALERT identity operation {} {} is STUCK ({})", op.getType(), op.getId(), failure.reason());
                }
            }
        }
    }

    private void apply(IdentityOperationEntity op, StaffMemberEntity member, JsonNode body) {
        switch (op.getType()) {
            case "PROVISION_STAFF" -> {
                member.setUserId(UUID.fromString(body.get("userId").asString()));
                member.setStatus("ACTIVE".equals(body.path("identityStatus").asString()) ? "ACTIVE" : "PENDING_ACTIVATION");
                member.setGrantVersion(1L);
                member.changed();
                audit.record("SYSTEM", null, op.getBusinessId(), "STAFF_PROVISIONED", "STAFF", member.getId(), member.getRole());
            }
            case "CHANGE_ROLE", "CHANGE_STATUS" -> {
                member.setRole(body.get("role").asString());
                boolean suspended = "SUSPENDED".equals(body.get("status").asString());
                boolean identityActive = "ACTIVE".equals(body.path("identityStatus").asString());
                member.setStatus(suspended ? "SUSPENDED" : identityActive ? "ACTIVE" : "PENDING_ACTIVATION");
                member.setGrantVersion(body.get("version").asLong());
                member.setRolePending(null);
                member.setStatusPending(null);
                member.changed();
                audit.record("SYSTEM", null, op.getBusinessId(), "STAFF_GRANT_UPDATED", "STAFF", member.getId(),
                        member.getRole() + "/" + member.getStatus());
            }
            default -> {
            }
        }
    }
}
