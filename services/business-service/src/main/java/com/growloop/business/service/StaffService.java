package com.growloop.business.service;

import com.growloop.business.api.Dtos.ActivationCode;
import com.growloop.business.api.Dtos.AddStaffRequest;
import com.growloop.business.api.Dtos.StaffMember;
import com.growloop.business.api.Dtos.StaffPage;
import com.growloop.business.persistence.BusinessEntity;
import com.growloop.business.persistence.BusinessRepository;
import com.growloop.business.persistence.IdentityOperationEntity;
import com.growloop.business.persistence.IdentityOperationRepository;
import com.growloop.business.persistence.StaffMemberEntity;
import com.growloop.business.persistence.StaffMemberRepository;
import com.growloop.business.service.Access.Caller;
import com.growloop.business.service.IdentityClient.Ok;
import com.growloop.business.service.IdentityClient.Outcome;
import com.growloop.business.service.IdentityClient.Rejected;
import com.growloop.platform.web.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Staff directory and staff identity operations (ADR-002 §4, ADR-011 §3). Every query is scoped to the token's business. */
@Service
public class StaffService {

    private final StaffMemberRepository staff;
    private final BusinessRepository businesses;
    private final IdentityOperationRepository operations;
    private final IdentityOperationProcessor processor;
    private final IdentityClient identity;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final AuditLog audit;

    public StaffService(StaffMemberRepository staff, BusinessRepository businesses, IdentityOperationRepository operations,
            IdentityOperationProcessor processor, IdentityClient identity, TransactionTemplate tx, JdbcTemplate jdbc, JsonMapper json,
            AuditLog audit) {
        this.staff = staff;
        this.businesses = businesses;
        this.operations = operations;
        this.processor = processor;
        this.identity = identity;
        this.tx = tx;
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    public StaffPage list(int page, int size, String status) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        reconcileActivations(caller.businessId());
        PageRequest pageable = PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), 100), Sort.by("createdAt"));
        Page<StaffMemberEntity> result = status == null ? staff.findByBusinessId(caller.businessId(), pageable)
                : staff.findByBusinessIdAndStatus(caller.businessId(), status, pageable);
        return new StaffPage(result.getContent().stream().map(StaffService::view).toList(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages());
    }

    public StaffMember get(UUID staffId) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        reconcileActivations(caller.businessId());
        return view(find(caller, staffId));
    }

    public StaffMember add(String idempotencyKey, AddStaffRequest request) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        Access.requireCanManage(caller, request.role());
        if (idempotencyKey == null || !idempotencyKey.matches("^[A-Za-z0-9_-]{16,64}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key required",
                    "Send a 16–64 character Idempotency-Key header.");
        }
        String scope = "staff:" + caller.businessId();
        String fingerprint = sha256(json.writeValueAsString(request));
        List<Map<String, Object>> replay = jdbc.queryForList(
                "select request_fingerprint, resource_id from idempotency_records where scope = ? and idem_key = ? and expires_at > now()",
                scope, idempotencyKey);
        if (!replay.isEmpty()) {
            if (!fingerprint.equals(replay.getFirst().get("request_fingerprint"))) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", "Idempotency key reused",
                        "This Idempotency-Key was used with a different request.");
            }
            return view(staff.findById((UUID) replay.getFirst().get("resource_id")).orElseThrow());
        }
        UUID[] ids = tx.execute(s -> {
            BusinessEntity business = activeBusiness(caller);
            if (staff.findByBusinessIdAndEmail(caller.businessId(), request.email().trim()).isPresent()) {
                throw new ApiException(HttpStatus.CONFLICT, "STAFF_ALREADY_EXISTS", "Staff already exists",
                        "This email is already in the staff directory.");
            }
            StaffMemberEntity member = staff.save(new StaffMemberEntity(caller.businessId(), null, request.email().trim(),
                    request.displayName().trim(), request.role(), "PENDING_PROVISIONING"));
            IdentityOperationEntity op = operations.save(new IdentityOperationEntity("PROVISION_STAFF", caller.businessId(),
                    member.getId(), json.writeValueAsString(Map.of("businessLabel", business.getName()))));
            jdbc.update("insert into idempotency_records (scope, idem_key, request_fingerprint, resource_id, created_at, expires_at) "
                    + "values (?, ?, ?, ?, now(), ?)", scope, idempotencyKey, fingerprint, member.getId(),
                    Timestamp.from(Instant.now().plus(24, ChronoUnit.HOURS)));
            audit.record("STAFF", caller.userId(), caller.businessId(), "STAFF_ADDED", "STAFF", member.getId(), request.role());
            return new UUID[] {member.getId(), op.getId()};
        });
        processor.attempt(ids[1]);
        return view(staff.findById(ids[0]).orElseThrow());
    }

    public ActivationCode activationCode(UUID staffId) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        StaffMemberEntity member = find(caller, staffId);
        Access.requireCanManage(caller, member.getRole());
        reconcileActivations(caller.businessId());
        member = find(caller, staffId);
        if (!"PENDING_ACTIVATION".equals(member.getStatus()) || member.getUserId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "STAFF_NOT_PENDING_ACTIVATION", "Not pending activation",
                    "An activation code can only be issued while the staff member is pending activation.");
        }
        Outcome outcome = identity.activationCode(member.getUserId(), caller.businessId());
        if (outcome instanceof Ok ok) {
            audit.record("STAFF", caller.userId(), caller.businessId(), "STAFF_ACTIVATION_CODE_ISSUED", "STAFF", member.getId(), null);
            return new ActivationCode(ok.body().get("activationCode").asString(), ok.body().get("expiresAt").asString());
        }
        if (outcome instanceof Rejected rejected && "IDENTITY_ALREADY_ACTIVE".equals(rejected.code())) {
            throw new ApiException(HttpStatus.CONFLICT, "STAFF_NOT_PENDING_ACTIVATION", "Not pending activation",
                    "This staff member has already activated their account.");
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE", "Identity unavailable",
                "The identity service is temporarily unavailable. Retry shortly.", true);
    }

    public StaffMember changeRole(UUID staffId, long expectedVersion, String role) {
        Caller caller = Access.require(Access.OWNER);
        return queueGrantChange(caller, staffId, expectedVersion, "CHANGE_ROLE", role, null);
    }

    public StaffMember suspend(UUID staffId) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        return queueGrantChange(caller, staffId, null, "CHANGE_STATUS", null, "SUSPENDED");
    }

    public StaffMember reactivate(UUID staffId) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        return queueGrantChange(caller, staffId, null, "CHANGE_STATUS", null, "ACTIVE");
    }

    private StaffMember queueGrantChange(Caller caller, UUID staffId, Long expectedVersion, String type, String newRole,
            String newStatus) {
        UUID opId = tx.execute(s -> {
            StaffMemberEntity member = find(caller, staffId);
            if ("OWNER".equals(member.getRole())) {
                throw new ApiException(HttpStatus.CONFLICT, newStatus != null ? "OWNER_CANNOT_BE_SUSPENDED" : "OWNER_ROLE_IMMUTABLE",
                        "Owner cannot be changed", "The owner's role and access cannot be changed.");
            }
            Access.requireCanManage(caller, member.getRole());
            if (expectedVersion != null && member.getVersion() != expectedVersion) {
                throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Precondition failed",
                        "The staff member was changed; reload and retry.");
            }
            if (member.hasPendingChange() || member.getUserId() == null) {
                throw new ApiException(HttpStatus.CONFLICT, "ROLE_CHANGE_PENDING", "Change pending",
                        "Another change for this staff member is still in progress.");
            }
            String status = newStatus != null ? newStatus : ("SUSPENDED".equals(member.getStatus()) ? "SUSPENDED" : "ACTIVE");
            if ("SUSPENDED".equals(newStatus) && "SUSPENDED".equals(member.getStatus())) {
                throw new ApiException(HttpStatus.CONFLICT, "STAFF_NOT_ACTIVE", "Not active", "The staff member is already suspended.");
            }
            if ("ACTIVE".equals(newStatus) && !"SUSPENDED".equals(member.getStatus())) {
                throw new ApiException(HttpStatus.CONFLICT, "STAFF_NOT_SUSPENDED", "Not suspended", "The staff member is not suspended.");
            }
            String role = newRole != null ? newRole : member.getRole();
            if (newRole != null) {
                member.setRolePending(newRole);
            } else {
                member.setStatusPending(newStatus);
            }
            member.changed();
            IdentityOperationEntity op = operations.save(new IdentityOperationEntity(type, caller.businessId(), member.getId(),
                    json.writeValueAsString(Map.of("role", role, "status", status, "expectedVersion", member.getGrantVersion()))));
            audit.record("STAFF", caller.userId(), caller.businessId(), "STAFF_" + type, "STAFF", member.getId(), role + "/" + status);
            return op.getId();
        });
        processor.attempt(opId);
        return view(find(caller, staffId));
    }

    /** Lazily learns staff activations from Identity (Phase 2 C2). Failures leave the directory as it is. */
    private void reconcileActivations(UUID businessId) {
        if (!staff.existsByBusinessIdAndStatus(businessId, "PENDING_ACTIVATION")) {
            return;
        }
        if (identity.grants(businessId) instanceof Ok ok) {
            tx.executeWithoutResult(s -> {
                for (JsonNode grant : IdentityClient.list(ok.body())) {
                    if (!"ACTIVE".equals(grant.path("identityStatus").asString())) {
                        continue;
                    }
                    UUID userId = UUID.fromString(grant.get("userId").asString());
                    staff.findByBusinessId(businessId, PageRequest.of(0, 500)).stream()
                            .filter(m -> userId.equals(m.getUserId()) && "PENDING_ACTIVATION".equals(m.getStatus()))
                            .forEach(m -> {
                                m.setStatus("ACTIVE".equals(grant.path("status").asString()) ? "ACTIVE" : "SUSPENDED");
                                m.changed();
                            });
                }
            });
        }
    }

    private BusinessEntity activeBusiness(Caller caller) {
        BusinessEntity business = businesses.findById(caller.businessId()).orElseThrow(Access::denied);
        if (!"ACTIVE".equals(business.getStatus()) && !"INACTIVE".equals(business.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "BUSINESS_NOT_ACTIVE", "Business not active",
                    "The business registration has not completed.");
        }
        return business;
    }

    private StaffMemberEntity find(Caller caller, UUID staffId) {
        return staff.findByIdAndBusinessId(staffId, caller.businessId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Staff member not found."));
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static StaffMember view(StaffMemberEntity m) {
        return new StaffMember(m.getId(), m.getUserId(), m.getDisplayName(), m.getEmail(), m.getRole(), m.getStatus(),
                m.getRolePending(), m.getVersion());
    }
}
