package com.growloop.business;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "growloop.business.service-client-secret=test-secret",
        "growloop.business.worker-delay=200ms",
        "growloop.business.max-attempts=3",
        "growloop.business.customer-portal-base-url=http://localhost:5174"
})
@AutoConfigureMockMvc
abstract class BusinessIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("business_db");

    static {
        postgres.start();
    }

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        // A fresh random AES-256 key per test JVM; no fixed key material in the repository.
        byte[] ticketKey = new byte[32];
        new java.security.SecureRandom().nextBytes(ticketKey);
        registry.add("growloop.business.ticket-encryption-key", () -> java.util.Base64.getEncoder().encodeToString(ticketKey));
        registry.add("growloop.business.issuer", () -> StubIdentity.ISSUER);
        registry.add("growloop.business.jwks-uri", () -> StubIdentity.uri() + "/.well-known/jwks.json");
        registry.add("growloop.business.identity-internal-uri", StubIdentity::uri);
        registry.add("growloop.business.identity-token-uri", () -> StubIdentity.uri() + "/internal/v1/oauth/token");
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected JdbcTemplate jdbc;

    protected JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected MvcResult register(String key, String name) throws Exception {
        return mvc.perform(post("/api/v1/businesses/register").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"registrationTicket\":\"rt_" + key + "\",\"businessName\":\"" + name + "\"}")).andReturn();
    }

    /** Registers an ACTIVE business and returns {businessId, ownerUserId}. */
    protected UUID[] activeBusiness(String name) throws Exception {
        StubIdentity.activationMode = "OK";
        JsonNode r = body(register(key(), name));
        UUID businessId = UUID.fromString(r.get("businessId").asString());
        UUID owner = jdbc.queryForObject("select owner_user_id from business_registrations where business_id = ?", UUID.class, businessId);
        return new UUID[] {businessId, owner};
    }

    protected String state(UUID registrationId) {
        return jdbc.queryForObject("select state from business_registrations where id = ?", String.class, registrationId);
    }

    protected static String key() {
        return "key-" + UUID.randomUUID();
    }

    protected static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within " + timeoutMillis + " ms");
            }
            Thread.sleep(100);
        }
    }
}
