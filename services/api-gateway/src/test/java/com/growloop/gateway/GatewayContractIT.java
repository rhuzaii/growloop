package com.growloop.gateway;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Verifies contracts/gateway/README.md against stub backends, a stub JWKS and real Redis. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers
class GatewayContractIT {

    static final String ISSUER = "http://identity.test";
    static final String ALLOWED_ORIGIN = "http://localhost:5173";
    static final RSAKey KEY = generate();
    static final Map<String, HttpServer> BACKENDS = new ConcurrentHashMap<>();
    static final Map<String, Map<String, String>> LAST_HEADERS = new ConcurrentHashMap<>();
    static HttpServer jwks;

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> redis =
            new GenericContainer<>(System.getProperty("growloop.redis.image", "redis:8.12.0-alpine")).withExposedPorts(6379);

    @Autowired
    WebTestClient client;
    @Autowired
    StringRedisTemplate redisTemplate;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        for (String target : List.of("identity", "business", "customer", "purchase", "rewards", "engagement")) {
            HttpServer server = backend(target);
            registry.add(target.toUpperCase() + "_URI", () -> "http://localhost:" + server.getAddress().getPort());
        }
        try (ServerSocket closed = new ServerSocket(0)) {
            int unusedPort = closed.getLocalPort();
            registry.add("LOYALTY_URI", () -> "http://localhost:" + unusedPort); // nothing listens: 503 test
        }
        jwks = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        byte[] keys = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwks.createContext("/", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, keys.length);
            ex.getResponseBody().write(keys);
            ex.close();
        });
        jwks.start();
        registry.add("growloop.gateway.jwks-uri", () -> "http://localhost:" + jwks.getAddress().getPort() + "/jwks");
        registry.add("growloop.gateway.issuer", () -> ISSUER);
        registry.add("growloop.gateway.cors-allowed-origins", () -> ALLOWED_ORIGIN + ",http://localhost:5174");
    }

    @BeforeEach
    void resetRateLimits() {
        var keys = redisTemplate.keys("gateway:rl:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        LAST_HEADERS.clear();
    }

    @Test
    void publicRoutesReachTheirServicesWithoutAToken() {
        expectTarget(HttpMethod.POST, "/api/v1/auth/login", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/auth/owner-registrations", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/auth/staff-activations", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/auth/customer/otp/request", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/auth/customer/otp/verify", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/auth/refresh", null, "identity");
        expectTarget(HttpMethod.POST, "/api/v1/businesses/register", null, "business");
        expectTarget(HttpMethod.GET, "/api/v1/businesses/public/coffee-house", null, "business");
        expectTarget(HttpMethod.GET, "/api/v1/businesses/registrations/" + UUID.randomUUID(), null, "business");
    }

    @Test
    void bearerRoutesRequireAValidUserTokenAndKeepTheRouteOrder() {
        String token = userToken(Map.of());
        String[][] routes = {
                {"GET", "/api/v1/auth/me", "identity"}, {"POST", "/api/v1/auth/session/active-business", "identity"},
                {"GET", "/api/v1/businesses/me", "business"}, {"GET", "/api/v1/staff", "business"},
                {"GET", "/api/v1/customers/me", "customer"}, {"POST", "/api/v1/customers/register", "customer"},
                {"GET", "/api/v1/customers/me/purchases", "purchase"}, {"GET", "/api/v1/purchases", "purchase"},
                {"GET", "/api/v1/rewards", "rewards"}, {"POST", "/api/v1/rewards/redemptions/verify", "rewards"},
                {"GET", "/api/v1/engagement/me", "engagement"}, {"POST", "/api/v1/engagement/missions", "engagement"}};
        for (String[] r : routes) {
            client.method(HttpMethod.valueOf(r[0])).uri(r[1]).exchange()
                    .expectStatus().isUnauthorized()
                    .expectHeader().contentType("application/problem+json")
                    .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
            expectTarget(HttpMethod.valueOf(r[0]), r[1], token, r[2]);
            assertThat(LAST_HEADERS.get(r[2]).get("authorization")).isEqualTo("Bearer " + token);
        }
    }

    @Test
    void internalAndKeyPathsAreNeverRouted() {
        String token = userToken(Map.of());
        for (String path : List.of("/internal/v1/customer-identities/" + UUID.randomUUID() + "/contact",
                "/internal/v1/oauth/token", "/.well-known/jwks.json", "/api/v1/unknown")) {
            client.get().uri(path).exchange().expectStatus().isNotFound()
                    .expectBody().jsonPath("$.code").isEqualTo("NOT_FOUND");
            client.post().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange().expectStatus().isNotFound();
        }
        assertThat(LAST_HEADERS).isEmpty();
    }

    @Test
    void invalidTokensAreRejected() throws Exception {
        Instant future = Instant.now().plusSeconds(600);
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID(KEY.getKeyID()).generate();
        List<String> bad = List.of(
                sign(otherKey, claims(ISSUER, "growloop-api", future, "STAFF")),
                sign(KEY, claims("http://evil.test", "growloop-api", future, "STAFF")),
                sign(KEY, claims(ISSUER, "other-api", future, "STAFF")),
                sign(KEY, claims(ISSUER, "growloop-api", Instant.now().minusSeconds(600), "STAFF")),
                sign(KEY, claims(ISSUER, "business-service", future, "SERVICE")),
                hs256(claims(ISSUER, "growloop-api", future, "STAFF")),
                "not-a-jwt");
        for (String token : bad) {
            client.get().uri("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange()
                    .expectStatus().isUnauthorized().expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
        }
        assertThat(LAST_HEADERS).isEmpty();
    }

    @Test
    void spoofedHeadersAreStrippedAndCorrelationIdIsPropagated() {
        String correlationId = UUID.randomUUID().toString();
        client.post().uri("/api/v1/auth/login")
                .header("X-User-Id", "attacker").header("X-Internal-Service", "identity-service")
                .header("X-Forwarded-For", "10.0.0.1").header("Forwarded", "for=10.0.0.1")
                .header("X-Correlation-Id", correlationId)
                .exchange().expectStatus().isOk().expectHeader().valueEquals("X-Correlation-Id", correlationId);
        Map<String, String> seen = LAST_HEADERS.get("identity");
        assertThat(seen).doesNotContainKeys("x-user-id", "x-internal-service", "x-forwarded-for", "forwarded");
        assertThat(seen.get("x-correlation-id")).isEqualTo(correlationId);

        client.post().uri("/api/v1/auth/login").header("X-Correlation-Id", "<not-a-uuid>").exchange()
                .expectHeader().value("X-Correlation-Id", v -> assertThat(v).matches("^[0-9a-f-]{36}$"));
    }

    @Test
    void corsAllowsOnlyTheAllowlistedOrigins() {
        client.options().uri("/api/v1/auth/login").header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type,x-csrf-token")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN)
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
        client.options().uri("/api/v1/auth/login").header(HttpHeaders.ORIGIN, "https://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .exchange().expectStatus().isForbidden();
        client.post().uri("/api/v1/auth/login").header(HttpHeaders.ORIGIN, "https://evil.example").exchange()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    @Test
    void rateLimitReturns429ProblemWithRetryAfter() {
        for (int i = 0; i < 5; i++) {
            client.post().uri("/api/v1/auth/customer/otp/request").exchange().expectStatus().isOk();
        }
        client.post().uri("/api/v1/auth/customer/otp/request").exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After")
                .expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED").jsonPath("$.retryable").isEqualTo(true);
    }

    @Test
    void unreachableServiceIsARetryable503() {
        client.get().uri("/api/v1/loyalty/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken(Map.of())).exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("SERVICE_UNAVAILABLE").jsonPath("$.retryable").isEqualTo(true);
    }

    @Test
    void healthAndAuthCacheHeaders() {
        client.get().uri("/actuator/health/readiness").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.components.redis.status").isEqualTo("UP");
        client.post().uri("/api/v1/auth/login").exchange().expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer");
    }

    private void expectTarget(HttpMethod method, String path, String token, String target) {
        WebTestClient.RequestBodySpec spec = client.method(method).uri(path);
        if (token != null) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        spec.exchange().expectStatus().isOk().expectBody().jsonPath("$.target").isEqualTo(target);
    }

    private static HttpServer backend(String name) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            Map<String, String> headers = new ConcurrentHashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), String.join(",", v)));
            LAST_HEADERS.put(name, headers);
            byte[] body = ("{\"target\":\"" + name + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        BACKENDS.put(name, server);
        return server;
    }

    private static String userToken(Map<String, Object> extra) {
        try {
            JWTClaimsSet.Builder b = new JWTClaimsSet.Builder(claims(ISSUER, "growloop-api", Instant.now().plusSeconds(600), "STAFF"));
            extra.forEach(b::claim);
            return sign(KEY, b.build());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JWTClaimsSet claims(String issuer, String audience, Instant expiry, String principalType) {
        return new JWTClaimsSet.Builder().issuer(issuer).audience(List.of(audience)).subject(UUID.randomUUID().toString())
                .issueTime(Date.from(expiry.minusSeconds(900))).notBeforeTime(Date.from(expiry.minusSeconds(900)))
                .expirationTime(Date.from(expiry)).jwtID(UUID.randomUUID().toString())
                .claim("principal_type", principalType).claim("authorities", List.of("ROLE_OWNER"))
                .claim("business_id", UUID.randomUUID().toString()).build();
    }

    private static String sign(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static String hs256(JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner("0123456789abcdef0123456789abcdef0123456789abcdef"));
        return jwt.serialize();
    }

    private static RSAKey generate() {
        try {
            return new RSAKeyGenerator(2048).keyID("gateway-test").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
