package com.growloop.identity.service;

import com.growloop.identity.api.Dtos.Membership;
import com.growloop.identity.api.Dtos.TokenResponse;
import com.growloop.identity.config.IdentityProperties;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.identity.persistence.RefreshSessionEntity;
import com.growloop.identity.persistence.RefreshSessionRepository;
import com.growloop.identity.persistence.RoleGrantEntity;
import com.growloop.identity.persistence.RoleGrantRepository;
import com.growloop.platform.web.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh sessions (ADR-005 §2): opaque refresh tokens stored as SHA-256, rotation within a family, family-wide
 * revocation on reuse, session-bound CSRF synchronizer tokens and exact-Origin checks (ADR-005 §4), and the
 * active-business selection that scopes staff tokens (ADR-004).
 */
@Service
public class SessionService {

    public record Authenticated(TokenResponse body, String refreshToken, String principalType, Duration cookieMaxAge) {
    }

    private final RefreshSessionRepository sessions;
    private final RoleGrantRepository grants;
    private final IdentityRepository identities;
    private final TokenService tokens;
    private final IdentityProperties properties;
    private final AuditLog audit;

    public SessionService(RefreshSessionRepository sessions, RoleGrantRepository grants, IdentityRepository identities,
            TokenService tokens, IdentityProperties properties, AuditLog audit) {
        this.sessions = sessions;
        this.grants = grants;
        this.identities = identities;
        this.tokens = tokens;
        this.properties = properties;
        this.audit = audit;
    }

    /** Login: one ACTIVE grant → scoped; several → unscoped with selection required; none → 403. */
    @Transactional
    public Authenticated startStaffSession(IdentityEntity identity, Instant authTime) {
        List<RoleGrantEntity> active = activeGrants(identity.getId());
        if (active.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NO_ACTIVE_BUSINESS_MEMBERSHIP", "No active business",
                    "This account has no active business membership.");
        }
        UUID business = active.size() == 1 ? active.getFirst().getBusinessId() : null;
        return issue(identity, UUID.randomUUID(), null, business, authTime, null);
    }

    @Transactional
    public Authenticated startCustomerSession(IdentityEntity identity, Instant authTime) {
        return issue(identity, UUID.randomUUID(), null, null, authTime, null);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Authenticated refresh(String principalType, @Nullable String rawToken, @Nullable String csrfToken,
            @Nullable String origin) {
        checkOrigin(origin);
        RefreshSessionEntity session = lockSession(rawToken, principalType);
        if (!RefreshSessionEntity.ACTIVE.equals(session.getStatus())) {
            revokeFamily(session.getFamilyId(), "REUSE_DETECTED");
            audit.record("ANONYMOUS", null, null, "SECURITY_REFRESH_TOKEN_REUSE", "SESSION_FAMILY", session.getFamilyId(), null);
            throw revoked();
        }
        checkCsrf(session, csrfToken);
        if (session.isExpired(Instant.now())) {
            session.revoke("EXPIRED");
            throw expired();
        }
        IdentityEntity identity = identities.findById(session.getUserId()).orElseThrow(SessionService::revoked);
        if (!identity.isActive()) {
            revokeFamily(session.getFamilyId(), "IDENTITY_INACTIVE");
            throw revoked();
        }
        UUID business = session.getActiveBusinessId();
        if (IdentityEntity.STAFF.equals(principalType)) {
            List<RoleGrantEntity> active = activeGrants(identity.getId());
            if (active.isEmpty()) {
                revokeFamily(session.getFamilyId(), "NO_ACTIVE_GRANT");
                throw new ApiException(HttpStatus.FORBIDDEN, "NO_ACTIVE_BUSINESS_MEMBERSHIP", "No active business",
                        "This account has no active business membership.");
            }
            UUID current = business;
            if (current != null && active.stream().noneMatch(g -> g.getBusinessId().equals(current))) {
                business = null;
            }
            if (business == null && active.size() == 1) {
                business = active.getFirst().getBusinessId();
            }
        }
        session.markRotated();
        return issue(identity, session.getFamilyId(), session.getId(), business, session.getAuthTime(),
                session.getAbsoluteExpiresAt());
    }

    /** Staff active-business selection/switch: the requested business must be an ACTIVE grant of the caller. */
    @Transactional
    public Authenticated selectBusiness(UUID userId, UUID businessId, @Nullable String rawToken) {
        RoleGrantEntity grant = grants.findByUserIdAndBusinessId(userId, businessId).filter(RoleGrantEntity::isActive)
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "BUSINESS_ACCESS_DENIED", "Business access denied",
                        "You do not have access to this business."));
        RefreshSessionEntity session = lockSession(rawToken, IdentityEntity.STAFF);
        if (!RefreshSessionEntity.ACTIVE.equals(session.getStatus()) || !session.getUserId().equals(userId)
                || session.isExpired(Instant.now())) {
            throw expired();
        }
        IdentityEntity identity = identities.findById(userId).filter(IdentityEntity::isActive).orElseThrow(SessionService::revoked);
        session.markRotated();
        audit.record("STAFF", userId, grant.getBusinessId(), "ACTIVE_BUSINESS_SELECTED", "BUSINESS", businessId, null);
        return issue(identity, session.getFamilyId(), session.getId(), grant.getBusinessId(), session.getAuthTime(),
                session.getAbsoluteExpiresAt());
    }

    /** Logout revokes the whole family. Idempotent: no session → nothing to do. */
    @Transactional(noRollbackFor = ApiException.class)
    public void logout(String principalType, @Nullable String rawToken, @Nullable String csrfToken, @Nullable String origin) {
        checkOrigin(origin);
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        sessions.findByTokenHashForUpdate(Secrets.sha256Hex(rawToken))
                .filter(s -> s.getPrincipalType().equals(principalType))
                .ifPresent(s -> {
                    checkCsrf(s, csrfToken);
                    revokeFamily(s.getFamilyId(), "LOGOUT");
                });
    }

    /** Suspension/removal of a grant immediately revokes the user's sessions for that business (ADR-002 §4). */
    @Transactional
    public void revokeUserBusinessSessions(UUID userId, UUID businessId, String reason) {
        sessions.findActiveByUserAndBusiness(userId, businessId).forEach(s -> revokeFamily(s.getFamilyId(), reason));
    }

    public List<Membership> memberships(UUID userId) {
        return activeGrants(userId).stream()
                .map(g -> new Membership(g.getBusinessId(), g.getBusinessLabel(), g.getRole())).toList();
    }

    private Authenticated issue(IdentityEntity identity, UUID familyId, @Nullable UUID parentId, @Nullable UUID business,
            Instant authTime, @Nullable Instant absoluteExpiry) {
        boolean staff = IdentityEntity.STAFF.equals(identity.getPrincipalType());
        Instant now = Instant.now();
        Duration idle = staff ? properties.sessions().staffIdle() : properties.sessions().customerIdle();
        Instant absolute = absoluteExpiry != null ? absoluteExpiry
                : now.plus(staff ? properties.sessions().staffAbsolute() : properties.sessions().customerAbsolute());
        Instant idleExpiry = now.plus(idle).isBefore(absolute) ? now.plus(idle) : absolute;
        String refreshToken = Secrets.randomToken(32);
        String csrfToken = Secrets.randomToken(16);
        sessions.save(new RefreshSessionEntity(familyId, parentId, identity.getId(), identity.getPrincipalType(), business,
                authTime, Secrets.sha256Hex(refreshToken), Secrets.sha256Hex(csrfToken), idleExpiry, absolute));

        TokenResponse body;
        if (staff) {
            List<Membership> memberships = memberships(identity.getId());
            String role = business == null ? null : memberships.stream().filter(m -> m.businessId().equals(business))
                    .map(Membership::role).findFirst().orElse(null);
            UUID scoped = role == null ? null : business;
            String token = tokens.accessToken(identity.getId(), IdentityEntity.STAFF, role, scoped, authTime);
            body = new TokenResponse(token, "Bearer", tokens.accessTokenSeconds(), csrfToken, IdentityEntity.STAFF, scoped, role,
                    scoped == null, memberships);
        } else {
            String token = tokens.accessToken(identity.getId(), IdentityEntity.CUSTOMER, "CUSTOMER", null, authTime);
            body = new TokenResponse(token, "Bearer", tokens.accessTokenSeconds(), csrfToken, IdentityEntity.CUSTOMER, null,
                    "CUSTOMER", false, null);
        }
        return new Authenticated(body, refreshToken, identity.getPrincipalType(), Duration.between(now, absolute));
    }

    private RefreshSessionEntity lockSession(@Nullable String rawToken, String principalType) {
        if (rawToken == null || rawToken.isBlank()) {
            throw expired();
        }
        return sessions.findByTokenHashForUpdate(Secrets.sha256Hex(rawToken))
                .filter(s -> s.getPrincipalType().equals(principalType))
                .orElseThrow(SessionService::expired);
    }

    private void revokeFamily(UUID familyId, String reason) {
        sessions.findByFamilyId(familyId).forEach(s -> s.revoke(reason));
    }

    private void checkOrigin(@Nullable String origin) {
        if (origin == null || !properties.allowedOrigins().contains(origin)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CSRF_ORIGIN_REJECTED", "Origin not allowed",
                    "This request must come from an allowed application origin.");
        }
    }

    private static void checkCsrf(RefreshSessionEntity session, @Nullable String csrfToken) {
        if (csrfToken == null || !Secrets.constantTimeEquals(Secrets.sha256Hex(csrfToken), session.getCsrfTokenHash())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CSRF_TOKEN_INVALID", "Invalid CSRF token",
                    "The request is missing a valid CSRF token.");
        }
    }

    private List<RoleGrantEntity> activeGrants(UUID userId) {
        return grants.findByUserIdOrderByCreatedAt(userId).stream().filter(RoleGrantEntity::isActive).toList();
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "Session expired", "Please sign in again.");
    }

    private static ApiException revoked() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED", "Session revoked", "Please sign in again.");
    }
}
