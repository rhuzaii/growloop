package com.growloop.business.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** Role rules of ADR-011 §3. The business comes ONLY from the token's business_id claim (ADR-004). */
public final class Access {

    public static final Set<String> ANY_STAFF = Set.of("OWNER", "MANAGER", "STAFF");
    public static final Set<String> OWNER_MANAGER = Set.of("OWNER", "MANAGER");
    public static final Set<String> OWNER = Set.of("OWNER");

    private Access() {
    }

    public record Caller(UUID userId, UUID businessId, String role) {
        public boolean isOwner() {
            return "OWNER".equals(role);
        }
    }

    public static Caller require(Set<String> roles) {
        GrowLoopPrincipal p = GrowLoopPrincipal.require();
        if (!p.isStaff() || p.businessId() == null || !p.hasRole(roles)) {
            throw denied();
        }
        return new Caller(p.subjectId(), p.businessId(), p.role());
    }

    /** OWNER may act on MANAGER/STAFF; MANAGER only on STAFF; nobody acts on the OWNER here. */
    public static void requireCanManage(Caller caller, String targetRole) {
        boolean allowed = "OWNER".equals(caller.role()) ? !"OWNER".equals(targetRole) : "STAFF".equals(targetRole);
        if (!allowed) {
            throw denied();
        }
    }

    public static ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "You are not allowed to perform this operation.");
    }
}
