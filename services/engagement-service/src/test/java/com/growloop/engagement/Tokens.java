package com.growloop.engagement;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** A stub Identity JWKS endpoint and token minting for tests, including deliberately invalid tokens. */
final class Tokens {

    static final String ISSUER = "http://identity.test";
    static final RSAKey KEY = key();
    static final RSAKey OTHER_KEY = key();
    static final HttpServer JWKS = start();

    private Tokens() {
    }

    static String jwksUri() {
        return "http://localhost:" + JWKS.getAddress().getPort() + "/.well-known/jwks.json";
    }

    static String staff(UUID userId, UUID businessId, String role) {
        return sign(KEY, base(userId, "STAFF", "ROLE_" + role).claim("business_id", businessId.toString()).build());
    }

    /** A staff token before business selection: no business_id claim. */
    static String staffWithoutBusiness(UUID userId) {
        return sign(KEY, base(userId, "STAFF", "ROLE_OWNER").build());
    }

    static String customer(UUID customerId) {
        return sign(KEY, base(customerId, "CUSTOMER", "ROLE_CUSTOMER").build());
    }

    static String staffWith(UUID userId, UUID businessId, Consumer<JWTClaimsSet.Builder> change) {
        JWTClaimsSet.Builder b = base(userId, "STAFF", "ROLE_OWNER").claim("business_id", businessId.toString());
        change.accept(b);
        return sign(KEY, b.build());
    }

    /** A service token (client credentials) for {@code audience} with the given space-separated scopes. */
    static String service(String clientId, String audience, String scopes) {
        Instant now = Instant.now();
        return sign(KEY, new JWTClaimsSet.Builder().issuer(ISSUER).audience(List.of(audience)).subject(clientId)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                .jwtID(UUID.randomUUID().toString()).claim("principal_type", "SERVICE").claim("authorities", List.of("ROLE_SERVICE"))
                .claim("scope", scopes).build());
    }

    static String rewardsService() {
        return service("rewards-service", "loyalty-service", "loyalty.holds loyalty.programs.read");
    }

    static String engagementService() {
        return service("engagement-service", "loyalty-service", "loyalty.bonuses loyalty.programs.read");
    }

    static String signedByUnknownKey(UUID userId, UUID businessId) {
        return sign(OTHER_KEY, base(userId, "STAFF", "ROLE_OWNER").claim("business_id", businessId.toString()).build());
    }

    static String hs256(UUID userId, UUID businessId) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                    base(userId, "STAFF", "ROLE_OWNER").claim("business_id", businessId.toString()).build());
            jwt.sign(new MACSigner("0123456789abcdef0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JWTClaimsSet.Builder base(UUID subject, String type, String authority) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(ISSUER).audience(List.of("growloop-api")).subject(subject.toString())
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(900)))
                .jwtID(UUID.randomUUID().toString()).claim("principal_type", type).claim("authorities", List.of(authority))
                .claim("auth_time", now.getEpochSecond());
    }

    private static String sign(RSAKey key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            s.createContext("/.well-known/jwks.json", ex -> {
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAKey key() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
