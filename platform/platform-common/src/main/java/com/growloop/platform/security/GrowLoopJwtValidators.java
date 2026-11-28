package com.growloop.platform.security;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

/**
 * Token validation rules (ADR-005 §1): issuer, audience, expiry/not-before with 30 s clock skew and principal type.
 * Signature and algorithm (RS256 only) are enforced by the decoder.
 */
public final class GrowLoopJwtValidators {

    public static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    private GrowLoopJwtValidators() {
    }

    /** User access tokens: aud contains growloop-api and principal_type is STAFF or CUSTOMER. */
    public static OAuth2TokenValidator<Jwt> userTokens(String issuer) {
        return validators(issuer, GrowLoopClaims.USER_AUDIENCE, Set.of(PrincipalType.STAFF.name(), PrincipalType.CUSTOMER.name()));
    }

    /** Service tokens addressed to {@code serviceId}: aud contains the service id and principal_type is SERVICE. */
    public static OAuth2TokenValidator<Jwt> serviceTokens(String issuer, String serviceId) {
        return validators(issuer, serviceId, Set.of(PrincipalType.SERVICE.name()));
    }

    private static OAuth2TokenValidator<Jwt> validators(String issuer, String audience, Set<String> principalTypes) {
        return new DelegatingOAuth2TokenValidator<>(List.of(
                new JwtTimestampValidator(CLOCK_SKEW),
                new JwtIssuerValidator(issuer),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience)),
                new JwtClaimValidator<String>(GrowLoopClaims.PRINCIPAL_TYPE, principalTypes::contains),
                new JwtClaimValidator<Object>("nbf", nbf -> nbf != null),
                new JwtClaimValidator<Object>("jti", jti -> jti != null)));
    }
}
