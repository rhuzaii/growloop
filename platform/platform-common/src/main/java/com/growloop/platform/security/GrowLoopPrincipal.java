package com.growloop.platform.security;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The authenticated caller, read ONLY from a validated JWT (ADR-004). Business scope comes from the
 * {@code business_id} claim and never from request input; customers are identified by {@code sub}.
 */
public record GrowLoopPrincipal(
        PrincipalType type, String subject, @Nullable UUID businessId, @Nullable String role, Set<String> scopes) {

    public static GrowLoopPrincipal from(Jwt jwt) {
        PrincipalType type = PrincipalType.valueOf(jwt.getClaimAsString(GrowLoopClaims.PRINCIPAL_TYPE));
        String businessId = jwt.getClaimAsString(GrowLoopClaims.BUSINESS_ID);
        List<String> authorities = jwt.getClaimAsStringList(GrowLoopClaims.AUTHORITIES);
        String role = authorities == null || authorities.isEmpty() ? null : authorities.getFirst().replaceFirst("^ROLE_", "");
        String scope = jwt.getClaimAsString(GrowLoopClaims.SCOPE);
        Set<String> scopes = scope == null || scope.isBlank() ? Set.of() : Set.of(scope.trim().split("\\s+"));
        return new GrowLoopPrincipal(type, jwt.getSubject(), businessId == null ? null : UUID.fromString(businessId), role, scopes);
    }

    /** The principal of the current request; empty when unauthenticated. */
    public static Optional<GrowLoopPrincipal> current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return Optional.of(from(token.getToken()));
        }
        return Optional.empty();
    }

    /** The current principal; throws if the request is not JWT-authenticated (a programming error behind security). */
    public static GrowLoopPrincipal require() {
        return current().orElseThrow(() -> new IllegalStateException("No authenticated GrowLoop principal"));
    }

    public UUID subjectId() {
        return UUID.fromString(subject);
    }

    public boolean isStaff() {
        return type == PrincipalType.STAFF;
    }

    public boolean isCustomer() {
        return type == PrincipalType.CUSTOMER;
    }

    public boolean hasRole(Collection<String> roles) {
        return role != null && roles.contains(role);
    }
}
