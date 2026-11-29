package com.growloop.identity;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.growloop.identity.service.Secrets;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared real infrastructure (PostgreSQL + Redis via Testcontainers) and HTTP helpers for Identity ITs. */
@SpringBootTest(properties = {
        "growloop.identity.issuer=http://identity.test",
        "growloop.identity.allowed-origins=http://localhost:5173,http://localhost:5174",
        "growloop.identity.hmac-key=test-hmac-key-0123456789abcdef0123456789",
        "growloop.identity.otp.sender=dev-fixed-code",
        "growloop.identity.otp.dev-code=123456"
})
@AutoConfigureMockMvc
public abstract class IdentityIntegrationTest {

    static final String BUSINESS_SECRET = "business-secret-for-tests-only-0001";
    static final String CUSTOMER_SECRET = "customer-secret-for-tests-only-0002";
    static final String REWARDS_SECRET = "rewards-secret-for-tests-only-0003";
    static final String ENGAGEMENT_SECRET = "engagement-secret-for-tests-only-0004";
    static final String ORIGIN = "http://localhost:5173";
    static final String PASSWORD = "correct-horse-battery-staple";

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("identity_db");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> redis = new GenericContainer<>(
            System.getProperty("growloop.redis.image", "redis:8.12.0-alpine")).withExposedPorts(6379);

    static {
        postgres.start();
        redis.start();
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;

    protected JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected String serviceToken(String clientId, String secret, String audience, String scope) throws Exception {
        MvcResult r = mvc.perform(post("/internal/v1/oauth/token")
                        .header(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials").param("audience", audience).param("scope", scope))
                .andReturn();
        if (r.getResponse().getStatus() != 200) {
            throw new IllegalStateException("token request failed: " + r.getResponse().getContentAsString());
        }
        return body(r).get("access_token").asString();
    }

    protected String provisioningToken() throws Exception {
        return serviceToken("business-service", BUSINESS_SECRET, "identity-service", "identity.provisioning identity.grants");
    }

    /** Runs both registration steps and returns {userId, businessId}. */
    protected UUID[] registerOwner(String email) throws Exception {
        JsonNode ticket = body(mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ownerName\":\"Asha\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}")).andReturn());
        UUID businessId = UUID.randomUUID();
        JsonNode activation = body(mvc.perform(post("/internal/v1/owner-activations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + provisioningToken()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"registrationId\":\"" + UUID.randomUUID() + "\",\"registrationTicket\":\"" + ticket.get("registrationTicket").asString()
                        + "\",\"businessId\":\"" + businessId + "\",\"businessLabel\":\"Coffee House\"}")).andReturn());
        return new UUID[] {UUID.fromString(activation.get("userId").asString()), businessId};
    }

    protected MvcResult login(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn();
    }

    protected MvcResult me(String accessToken) throws Exception {
        return mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)).andReturn();
    }

    protected static Cookie refreshCookie(MvcResult result, String name) {
        Cookie cookie = result.getResponse().getCookie(name);
        if (cookie == null) {
            throw new IllegalStateException("no " + name + " cookie");
        }
        return cookie;
    }

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    /** Identity stores only SHA-256 hashes of client secrets; derive them from the test secrets at startup. */
    @DynamicPropertySource
    static void serviceClientSecrets(DynamicPropertyRegistry registry) {
        registry.add("growloop.identity.service-clients.business-service.secret-sha256", () -> Secrets.sha256Hex(BUSINESS_SECRET));
        registry.add("growloop.identity.service-clients.customer-service.secret-sha256", () -> Secrets.sha256Hex(CUSTOMER_SECRET));
        registry.add("growloop.identity.service-clients.rewards-service.secret-sha256", () -> Secrets.sha256Hex(REWARDS_SECRET));
        registry.add("growloop.identity.service-clients.engagement-service.secret-sha256", () -> Secrets.sha256Hex(ENGAGEMENT_SECRET));
    }
}
