package com.growloop.customer;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Stub Identity (JWKS, token, contact) and Business (public slug lookup) with switchable failure modes. */
final class Stubs {

    static final String ISSUER = "http://identity.test";
    static final RSAKey KEY = key();
    static final Map<String, UUID> BUSINESSES = new ConcurrentHashMap<>();
    static final Map<String, String> MOBILES = new ConcurrentHashMap<>();
    static final AtomicInteger contactCalls = new AtomicInteger();
    static volatile String identityMode = "OK";
    static volatile String businessMode = "OK";
    static final HttpServer SERVER = start();

    private Stubs() {
    }

    static String uri() {
        return "http://localhost:" + SERVER.getAddress().getPort();
    }

    static String customerToken(UUID customerId, Instant authTime) {
        return token(customerId, "CUSTOMER", List.of("ROLE_CUSTOMER"), null, authTime);
    }

    static String customerToken(UUID customerId) {
        return token(customerId, "CUSTOMER", List.of("ROLE_CUSTOMER"), null);
    }

    static String staffToken(UUID userId, UUID businessId) {
        return staffToken(userId, businessId, "OWNER");
    }

    static String staffToken(UUID userId, UUID businessId, String role) {
        return token(userId, "STAFF", List.of("ROLE_" + role), businessId);
    }

    private static String token(UUID subject, String type, List<String> authorities, UUID businessId) {
        return token(subject, type, authorities, businessId, Instant.now());
    }

    private static String token(UUID subject, String type, List<String> authorities, UUID businessId, Instant authTime) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder c = new JWTClaimsSet.Builder().issuer(ISSUER).audience(List.of("growloop-api"))
                    .subject(subject.toString()).issueTime(Date.from(now)).notBeforeTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(900))).jwtID(UUID.randomUUID().toString())
                    .claim("principal_type", type).claim("authorities", authorities);
            if (authTime != null) {
                c.claim("auth_time", authTime.getEpochSecond());
            }
            if (businessId != null) {
                c.claim("business_id", businessId.toString());
            }
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), c.build());
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/.well-known/jwks.json", ex -> send(ex, 200, new JWKSet(KEY.toPublicJWK()).toString()));
            s.createContext("/internal/v1/oauth/token", ex -> send(ex, 200,
                    "{\"access_token\":\"stub\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"identity.customer-contact\"}"));
            s.createContext("/internal/v1/customer-identities/", Stubs::contact);
            s.createContext("/api/v1/businesses/public/", Stubs::business);
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void contact(HttpExchange ex) throws IOException {
        contactCalls.incrementAndGet();
        if (!"Bearer stub".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            send(ex, 401, "{\"code\":\"UNAUTHENTICATED\"}");
            return;
        }
        String id = ex.getRequestURI().getPath().split("/")[4];
        switch (identityMode) {
            case "UNAVAILABLE" -> send(ex, 503, "{\"code\":\"SERVICE_UNAVAILABLE\"}");
            case "NOT_FOUND" -> send(ex, 404, "{\"code\":\"NOT_FOUND\"}");
            default -> send(ex, 200, "{\"customerId\":\"" + id + "\",\"mobileNumber\":\"" + MOBILES.getOrDefault(id, "+919876543210")
                    + "\",\"verifiedAt\":\"2026-11-28T10:00:00Z\",\"status\":\"ACTIVE\"}");
        }
    }

    private static void business(HttpExchange ex) throws IOException {
        String slug = ex.getRequestURI().getPath().substring("/api/v1/businesses/public/".length());
        if ("UNAVAILABLE".equals(businessMode)) {
            send(ex, 503, "{\"code\":\"SERVICE_UNAVAILABLE\"}");
            return;
        }
        UUID id = BUSINESSES.get(slug);
        if (id == null) {
            send(ex, 404, "{\"code\":\"BUSINESS_NOT_FOUND\"}");
            return;
        }
        send(ex, 200, "{\"businessId\":\"" + id + "\",\"name\":\"Cafe\",\"logoUrl\":null,\"joinSlug\":\"" + slug + "\",\"status\":\"ACTIVE\"}");
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static RSAKey key() {
        try {
            return new RSAKeyGenerator(2048).keyID("stub").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
