package com.growloop.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;

class GrowLoopJwtValidatorsTest {

    private static final String ISSUER = "http://identity.test";
    private final OAuth2TokenValidator<Jwt> users = GrowLoopJwtValidators.userTokens(ISSUER);
    private final OAuth2TokenValidator<Jwt> services = GrowLoopJwtValidators.serviceTokens(ISSUER, "identity-service");

    private static Jwt token(Map<String, Object> overrides) {
        Instant now = Instant.now();
        Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuer(ISSUER).subject(UUID.randomUUID().toString()).audience(List.of("growloop-api"))
                .issuedAt(now).notBefore(now).expiresAt(now.plusSeconds(900)).jti(UUID.randomUUID().toString())
                .claim("principal_type", "STAFF").claim("authorities", List.of("ROLE_OWNER"));
        overrides.forEach(b::claim);
        return b.build();
    }

    @Test
    void acceptsValidUserToken() {
        assertThat(users.validate(token(Map.of())).hasErrors()).isFalse();
    }

    @Test
    void rejectsWrongIssuer() {
        assertThat(users.validate(token(Map.of("iss", "http://evil.test"))).hasErrors()).isTrue();
    }

    @Test
    void rejectsWrongAudience() {
        assertThat(users.validate(token(Map.of("aud", List.of("other-api")))).hasErrors()).isTrue();
    }

    @Test
    void rejectsExpiredToken() {
        Instant past = Instant.now().minusSeconds(3600);
        assertThat(users.validate(token(Map.of("iat", past, "nbf", past, "exp", past.plusSeconds(60)))).hasErrors()).isTrue();
    }

    @Test
    void rejectsServiceTokensWhereUserTokensAreExpectedAndViceVersa() {
        Jwt service = token(Map.of("principal_type", "SERVICE", "aud", List.of("identity-service")));
        assertThat(users.validate(service).hasErrors()).isTrue();
        assertThat(services.validate(service).hasErrors()).isFalse();
        assertThat(services.validate(token(Map.of())).hasErrors()).isTrue();
    }

    @Test
    void rejectsServiceTokenForAnotherService() {
        Jwt service = token(Map.of("principal_type", "SERVICE", "aud", List.of("loyalty-service")));
        assertThat(services.validate(service).hasErrors()).isTrue();
    }

    @Test
    void principalReadsOnlyTokenClaims() {
        UUID business = UUID.randomUUID();
        GrowLoopPrincipal p = GrowLoopPrincipal.from(token(Map.of("business_id", business.toString())));
        assertThat(p.type()).isEqualTo(PrincipalType.STAFF);
        assertThat(p.businessId()).isEqualTo(business);
        assertThat(p.role()).isEqualTo("OWNER");
    }

    @Test
    void converterMapsAuthoritiesAndScopes() {
        Jwt service = token(Map.of("principal_type", "SERVICE", "authorities", List.of("ROLE_SERVICE"),
                "scope", "identity.grants identity.provisioning"));
        var auth = new GrowLoopJwtAuthenticationConverter().convert(service);
        assertThat(auth.getAuthorities()).extracting(Object::toString)
                .containsExactlyInAnyOrder("ROLE_SERVICE", "SCOPE_identity.grants", "SCOPE_identity.provisioning");
    }
}
