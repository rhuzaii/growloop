package com.growloop.identity.service;

import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.identity.persistence.RoleGrantRepository;
import com.growloop.platform.web.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Email/password login with account lockout (ADR-005 §6): 5 consecutive failures lock the account for 15 minutes,
 * doubling on each further lock. Every credential failure — unknown email, wrong password, locked — returns the
 * same generic 401 INVALID_CREDENTIALS.
 */
@Service
public class LoginService {

    static final int MAX_FAILURES = 5;
    static final Duration BASE_LOCK = Duration.ofMinutes(15);

    private final IdentityRepository identities;
    private final RoleGrantRepository grants;
    private final PasswordService passwords;
    private final AuditLog audit;

    public LoginService(IdentityRepository identities, RoleGrantRepository grants, PasswordService passwords, AuditLog audit) {
        this.identities = identities;
        this.grants = grants;
        this.passwords = passwords;
        this.audit = audit;
    }

    /** Returns the authenticated identity; failures are committed (noRollbackFor) so lockout counters persist. */
    @Transactional(noRollbackFor = ApiException.class)
    public IdentityEntity authenticate(String email, String password) {
        Optional<IdentityEntity> found = identities.findStaffByEmail(email.trim());
        if (found.isEmpty()) {
            passwords.burnTime(password);
            throw invalid();
        }
        IdentityEntity identity = found.get();
        Instant now = Instant.now();
        if (identity.getLockedUntil() != null && now.isBefore(identity.getLockedUntil())) {
            passwords.burnTime(password);
            throw invalid();
        }
        if (!passwords.matches(password, identity.getPasswordHash())) {
            int failures = identity.getFailedLoginCount() + 1;
            if (failures >= MAX_FAILURES) {
                identity.setLockedUntil(now.plus(BASE_LOCK.multipliedBy(1L << Math.min(identity.getLockLevel(), 6))));
                identity.setLockLevel(identity.getLockLevel() + 1);
                identity.setFailedLoginCount(0);
                audit.record("ANONYMOUS", null, null, "LOGIN_LOCKOUT", "IDENTITY", identity.getId(), null);
            } else {
                identity.setFailedLoginCount(failures);
            }
            audit.record("ANONYMOUS", null, null, "LOGIN_FAILED", "IDENTITY", identity.getId(), null);
            throw invalid();
        }
        identity.setFailedLoginCount(0);
        identity.setLockLevel(0);
        identity.setLockedUntil(null);
        if (!identity.isActive()) {
            boolean ownerAwaitingBusiness = !grants.existsByUserId(identity.getId());
            throw ownerAwaitingBusiness
                    ? new ApiException(HttpStatus.FORBIDDEN, "REGISTRATION_INCOMPLETE", "Registration incomplete",
                            "Your business registration has not completed yet.")
                    : invalid();
        }
        audit.record("STAFF", identity.getId(), null, "LOGIN_SUCCEEDED", "IDENTITY", identity.getId(), null);
        return identity;
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials",
                "The email or password is incorrect.");
    }
}
