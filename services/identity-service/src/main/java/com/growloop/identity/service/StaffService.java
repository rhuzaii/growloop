package com.growloop.identity.service;

import com.growloop.identity.api.Dtos.ActivationCodeResponse;
import com.growloop.identity.api.Dtos.BusinessLabelRequest;
import com.growloop.identity.api.Dtos.Grant;
import com.growloop.identity.api.Dtos.GrantUpdateRequest;
import com.growloop.identity.api.Dtos.StaffActivationRequest;
import com.growloop.identity.api.Dtos.StaffProvisioningRequest;
import com.growloop.identity.api.Dtos.StaffProvisioningResponse;
import com.growloop.identity.config.IdentityProperties;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.identity.persistence.RoleGrantEntity;
import com.growloop.identity.persistence.RoleGrantRepository;
import com.growloop.identity.persistence.StaffActivationCodeEntity;
import com.growloop.identity.persistence.StaffActivationCodeRepository;
import com.growloop.platform.web.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Staff provisioning, one-time activation codes, staff activation, grants and labels (ADR-002 §4, Phase 2 C2/C3). */
@Service
public class StaffService {

    static final Duration CODE_TTL = Duration.ofHours(72);
    static final int CODE_MAX_ATTEMPTS = 5;

    private final IdentityRepository identities;
    private final RoleGrantRepository grants;
    private final StaffActivationCodeRepository codes;
    private final PasswordService passwords;
    private final InternalOperations operations;
    private final SessionService sessions;
    private final IdentityProperties properties;
    private final AuditLog audit;

    public StaffService(IdentityRepository identities, RoleGrantRepository grants, StaffActivationCodeRepository codes,
            PasswordService passwords, InternalOperations operations, SessionService sessions, IdentityProperties properties,
            AuditLog audit) {
        this.identities = identities;
        this.grants = grants;
        this.codes = codes;
        this.passwords = passwords;
        this.operations = operations;
        this.sessions = sessions;
        this.properties = properties;
        this.audit = audit;
    }

    @Transactional
    public StaffProvisioningResponse provision(StaffProvisioningRequest request, String clientId) {
        return operations.once(request.operationId(), "STAFF_PROVISIONING", request, StaffProvisioningResponse.class, () -> {
            IdentityEntity identity = identities.findStaffByEmail(request.email().trim())
                    .orElseGet(() -> identities.save(IdentityEntity.pendingStaff(request.email().trim(),
                            request.displayName().trim(), null)));
            if (grants.findByUserIdAndBusinessId(identity.getId(), request.businessId()).isPresent()) {
                throw new ApiException(HttpStatus.CONFLICT, "GRANT_ALREADY_EXISTS", "Grant already exists",
                        "This person already has access to the business.");
            }
            grants.save(new RoleGrantEntity(identity.getId(), request.businessId(), request.role(), request.businessLabel().trim()));
            audit.record("SERVICE", clientId, request.businessId(), "STAFF_PROVISIONED", "IDENTITY", identity.getId(), request.role());
            return new StaffProvisioningResponse(identity.getId(), identity.getStatus());
        });
    }

    @Transactional
    public ActivationCodeResponse issueActivationCode(UUID userId, UUID businessId, String clientId) {
        IdentityEntity identity = identities.findById(userId)
                .filter(i -> IdentityEntity.STAFF.equals(i.getPrincipalType()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Identity not found."));
        if (grants.findByUserIdAndBusinessId(userId, businessId).isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "GRANT_NOT_FOUND", "Grant not found",
                    "The identity has no grant for this business.");
        }
        if (identity.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "IDENTITY_ALREADY_ACTIVE", "Already active",
                    "This person has already activated their account.");
        }
        codes.findByIdentityIdOrderByCreatedAtDesc(userId).forEach(StaffActivationCodeEntity::invalidate);
        String code = Secrets.activationCode();
        Instant expiresAt = Instant.now().plus(CODE_TTL);
        codes.save(new StaffActivationCodeEntity(userId, businessId, hash(code), expiresAt));
        audit.record("SERVICE", clientId, businessId, "STAFF_ACTIVATION_CODE_ISSUED", "IDENTITY", userId, null);
        return new ActivationCodeResponse(code, expiresAt);
    }

    /** Public staff activation. Failed attempts persist (noRollbackFor); every failure is the same generic error. */
    @Transactional(noRollbackFor = ApiException.class)
    public void activate(StaffActivationRequest request) {
        IdentityEntity identity = identities.findStaffByEmail(request.email().trim())
                .filter(i -> IdentityEntity.PENDING_ACTIVATION.equals(i.getStatus()))
                .orElseThrow(StaffService::invalidCode);
        Instant now = Instant.now();
        StaffActivationCodeEntity code = codes.findByIdentityIdOrderByCreatedAtDesc(identity.getId()).stream()
                .filter(c -> c.isUsable(now)).findFirst()
                .orElseThrow(StaffService::invalidCode);
        if (!Secrets.constantTimeEquals(hash(request.activationCode()), code.getCodeHash())) {
            code.recordFailure(CODE_MAX_ATTEMPTS);
            audit.record("ANONYMOUS", null, null, "STAFF_ACTIVATION_FAILED", "IDENTITY", identity.getId(), null);
            throw invalidCode();
        }
        passwords.validate(request.password(), identity.getEmail());
        identity.setPasswordHash(passwords.hash(request.password()));
        identity.setStatus(IdentityEntity.ACTIVE);
        code.consume();
        audit.record("STAFF", identity.getId(), null, "STAFF_ACTIVATED", "IDENTITY", identity.getId(), null);
    }

    @Transactional(readOnly = true)
    public List<Grant> grantsOf(UUID businessId) {
        List<RoleGrantEntity> list = grants.findByBusinessIdOrderByCreatedAt(businessId);
        Map<UUID, IdentityEntity> people = identities.findAllById(list.stream().map(RoleGrantEntity::getUserId).toList())
                .stream().collect(Collectors.toMap(IdentityEntity::getId, Function.identity()));
        return list.stream().map(g -> toGrant(g, people.get(g.getUserId()))).toList();
    }

    @Transactional
    public Grant updateGrant(UUID userId, UUID businessId, GrantUpdateRequest request, String clientId) {
        return operations.once(request.operationId(), "GRANT_UPDATE", List.of(userId, businessId, request), Grant.class, () -> {
            RoleGrantEntity grant = grants.findByUserIdAndBusinessId(userId, businessId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Grant not found."));
            if ("OWNER".equals(grant.getRole())) {
                throw new ApiException(HttpStatus.CONFLICT, "OWNER_GRANT_IMMUTABLE", "Owner grant is immutable",
                        "The owner's role and status cannot be changed.");
            }
            if (grant.getVersion() != request.expectedVersion()) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Version conflict",
                        "The grant was changed concurrently; reload and retry.");
            }
            grant.change(request.role(), request.status());
            grants.flush();
            if (!grant.isActive()) {
                sessions.revokeUserBusinessSessions(userId, businessId, "GRANT_SUSPENDED");
            }
            audit.record("SERVICE", clientId, businessId, "GRANT_UPDATED", "IDENTITY", userId,
                    request.role() + "/" + request.status());
            return toGrant(grant, identities.findById(userId).orElse(null));
        });
    }

    @Transactional
    public void relabel(UUID businessId, BusinessLabelRequest request, String clientId) {
        operations.once(request.operationId(), "BUSINESS_LABEL", List.of(businessId, request), String.class, () -> {
            grants.findByBusinessIdOrderByCreatedAt(businessId).forEach(g -> g.relabel(request.label().trim()));
            audit.record("SERVICE", clientId, businessId, "BUSINESS_LABEL_UPDATED", "BUSINESS", businessId, null);
            return "OK";
        });
    }

    private String hash(String rawCode) {
        return Secrets.hmacHex(properties.hmacKey(), "activation:" + Secrets.normalizeCode(rawCode));
    }

    private static Grant toGrant(RoleGrantEntity g, IdentityEntity identity) {
        return new Grant(g.getUserId(), g.getBusinessId(), g.getRole(), g.getStatus(),
                identity == null ? "PENDING_ACTIVATION" : identity.getStatus(), g.getVersion());
    }

    private static ApiException invalidCode() {
        return new ApiException(HttpStatus.BAD_REQUEST, "ACTIVATION_CODE_INVALID", "Invalid activation code",
                "The activation code is invalid or has expired.");
    }
}
