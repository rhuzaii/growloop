package com.growloop.business;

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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Programmable stand-in for Identity's internal API + JWKS, so failures can be injected deterministically. */
final class StubIdentity {

    static final String ISSUER = "http://identity.test";
    static final RSAKey KEY = key();
    static final HttpServer SERVER = start();

    /** owner-activations behaviour: OK, UNAVAILABLE (503), SLOW (sleeps past the 3 s read timeout), REJECT_TICKET, REJECT_EMAIL. */
    static volatile String activationMode = "OK";
    static volatile String provisionMode = "OK";
    static volatile String provisionedIdentityStatus = "PENDING_ACTIVATION";
    static final AtomicInteger activationCalls = new AtomicInteger();
    static final Map<String, String> grantIdentityStatus = new ConcurrentHashMap<>();
    static final List<String> labelCalls = new CopyOnWriteArrayList<>();
    static final Map<String, UUID> provisionedUsers = new ConcurrentHashMap<>();

    private StubIdentity() {
    }

    static String uri() {
        return "http://localhost:" + SERVER.getAddress().getPort();
    }

    static String staffToken(UUID userId, UUID businessId, String role) {
        return token(userId, "STAFF", role == null ? List.of() : List.of("ROLE_" + role), businessId);
    }

    static String customerToken(UUID userId) {
        return token(userId, "CUSTOMER", List.of("ROLE_CUSTOMER"), null);
    }

    private static String token(UUID subject, String type, List<String> authorities, UUID businessId) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience(List.of("growloop-api"))
                    .subject(subject.toString()).issueTime(Date.from(now)).notBeforeTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(900))).jwtID(UUID.randomUUID().toString())
                    .claim("principal_type", type).claim("authorities", authorities).claim("auth_time", now.getEpochSecond());
            if (businessId != null) {
                claims.claim("business_id", businessId.toString());
            }
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/.well-known/jwks.json", ex -> send(ex, 200, new JWKSet(KEY.toPublicJWK()).toString()));
            server.createContext("/internal/v1/oauth/token", ex -> send(ex, 200,
                    "{\"access_token\":\"stub-service-token\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"identity.provisioning identity.grants\"}"));
            server.createContext("/internal/v1/owner-activations", StubIdentity::ownerActivation);
            server.createContext("/internal/v1/staff-provisionings", StubIdentity::provision);
            server.createContext("/internal/v1/staff/", ex -> send(ex, 200,
                    "{\"activationCode\":\"K7Q2M-9XPLW\",\"expiresAt\":\"2030-01-01T00:00:00Z\"}"));
            server.createContext("/internal/v1/grants", StubIdentity::grants);
            server.createContext("/internal/v1/business-labels/", ex -> {
                labelCalls.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                ex.sendResponseHeaders(204, -1);
                ex.close();
            });
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void ownerActivation(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        activationCalls.incrementAndGet();
        switch (activationMode) {
            case "UNAVAILABLE" -> send(ex, 503, "{\"code\":\"SERVICE_UNAVAILABLE\"}");
            case "SLOW" -> {
                sleep(4500);
                send(ex, 200, "{\"userId\":\"" + UUID.randomUUID() + "\"}");
            }
            case "REJECT_TICKET" -> send(ex, 422, "{\"code\":\"REGISTRATION_TICKET_EXPIRED\",\"status\":422}");
            case "REJECT_EMAIL" -> send(ex, 422, "{\"code\":\"EMAIL_ALREADY_REGISTERED\",\"status\":422}");
            default -> {
                // Idempotent by registrationId, like the real Identity.
                String registrationId = body.replaceAll(".*\"registrationId\"\\s*:\\s*\"([^\"]+)\".*", "$1");
                UUID userId = UUID.nameUUIDFromBytes(registrationId.getBytes(StandardCharsets.UTF_8));
                send(ex, 200, "{\"userId\":\"" + userId + "\",\"email\":\"owner@example.com\",\"displayName\":\"Asha Rao\"}");
            }
        }
    }

    private static void provision(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if ("UNAVAILABLE".equals(provisionMode)) {
            send(ex, 503, "{\"code\":\"SERVICE_UNAVAILABLE\"}");
            return;
        }
        String operationId = body.replaceAll(".*\"operationId\"\\s*:\\s*\"([^\"]+)\".*", "$1");
        UUID userId = provisionedUsers.computeIfAbsent(operationId, k -> UUID.randomUUID());
        send(ex, 200, "{\"userId\":\"" + userId + "\",\"identityStatus\":\"" + provisionedIdentityStatus + "\"}");
    }

    private static void grants(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if ("GET".equals(ex.getRequestMethod())) {
            StringBuilder sb = new StringBuilder("[");
            grantIdentityStatus.forEach((user, status) -> sb.append(sb.length() > 1 ? "," : "")
                    .append("{\"userId\":\"").append(user).append("\",\"businessId\":\"").append(UUID.randomUUID())
                    .append("\",\"role\":\"STAFF\",\"status\":\"ACTIVE\",\"identityStatus\":\"").append(status).append("\",\"version\":1}"));
            send(ex, 200, sb.append("]").toString());
            return;
        }
        String[] path = ex.getRequestURI().getPath().split("/");
        String role = body.replaceAll(".*\"role\"\\s*:\\s*\"([^\"]+)\".*", "$1");
        String status = body.replaceAll(".*\"status\"\\s*:\\s*\"([^\"]+)\".*", "$1");
        long version = Long.parseLong(body.replaceAll(".*\"expectedVersion\"\\s*:\\s*(\\d+).*", "$1")) + 1;
        send(ex, 200, "{\"userId\":\"" + path[4] + "\",\"businessId\":\"" + path[5] + "\",\"role\":\"" + role + "\",\"status\":\""
                + status + "\",\"identityStatus\":\"ACTIVE\",\"version\":" + version + "}");
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static RSAKey key() {
        try {
            return new RSAKeyGenerator(2048).keyID("stub").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
