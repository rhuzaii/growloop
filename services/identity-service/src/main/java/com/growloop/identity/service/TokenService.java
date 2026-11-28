package com.growloop.identity.service;

import com.growloop.identity.config.IdentityProperties;
import com.growloop.platform.security.GrowLoopClaims;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Mints RS256 access and service tokens with exactly the ADR-004 claims (no personal data). */
@Service
public class TokenService {

    private final JwtEncoder encoder;
    private final IdentityProperties properties;
    private final String keyId;

    public TokenService(JwtEncoder encoder, IdentityProperties properties, RSAKey signingKey) {
        this.encoder = encoder;
        this.properties = properties;
        this.keyId = signingKey.getKeyID();
    }

    /**
     * @param role      OWNER/MANAGER/STAFF for a business-scoped staff token, CUSTOMER for customers, null for an
     *                  unscoped staff token (no authorities)
     * @param businessId only for business-scoped staff tokens
     */
    public String accessToken(UUID subject, String principalType, @Nullable String role, @Nullable UUID businessId,
            Instant authTime) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(GrowLoopClaims.USER_AUDIENCE))
                .subject(subject.toString())
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(now.plus(properties.accessTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim(GrowLoopClaims.AUTH_TIME, authTime.getEpochSecond())
                .claim(GrowLoopClaims.PRINCIPAL_TYPE, principalType)
                .claim(GrowLoopClaims.AUTHORITIES, role == null ? List.of() : List.of("ROLE_" + role));
        if (businessId != null) {
            claims.claim(GrowLoopClaims.BUSINESS_ID, businessId.toString());
        }
        return encode(claims.build());
    }

    public String serviceToken(String clientId, String audience, List<String> scopes) {
        Instant now = Instant.now();
        return encode(JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(audience))
                .subject(clientId)
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(now.plus(properties.serviceTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim(GrowLoopClaims.PRINCIPAL_TYPE, "SERVICE")
                .claim(GrowLoopClaims.AUTHORITIES, List.of("ROLE_SERVICE"))
                .claim(GrowLoopClaims.SCOPE, String.join(" ", scopes))
                .build());
    }

    public long accessTokenSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }

    private String encode(JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).type("JWT").build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
