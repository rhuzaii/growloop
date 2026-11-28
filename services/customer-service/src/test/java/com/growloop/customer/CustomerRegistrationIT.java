package com.growloop.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Customer registration, verified mobile lookup (OI-1), CustomerRegistered via outbox (ADR-006) and isolation. */
@SpringBootTest(properties = {"growloop.customer.service-client-secret=test", "growloop.outbox.relay-delay=100ms"})
@AutoConfigureMockMvc
@Testcontainers
class CustomerRegistrationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("customer_db");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    @DynamicPropertySource
    static void stubs(DynamicPropertyRegistry r) {
        r.add("growloop.customer.issuer", () -> Stubs.ISSUER);
        r.add("growloop.customer.jwks-uri", () -> Stubs.uri() + "/.well-known/jwks.json");
        r.add("growloop.customer.identity-internal-uri", Stubs::uri);
        r.add("growloop.customer.identity-token-uri", () -> Stubs.uri() + "/internal/v1/oauth/token");
        r.add("growloop.customer.business-public-uri", Stubs::uri);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;

    @AfterEach
    void reset() {
        Stubs.identityMode = "OK";
        Stubs.businessMode = "OK";
    }

    @Test
    void newCustomerJoinsAndCustomerRegisteredIsPublished() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID businessId = cafe("coffee-house");
        Stubs.MOBILES.put(customerId.toString(), "+919811122233");

        // A mobile number sent by the client is never trusted (it is not even part of the request contract).
        MvcResult r = register(customerId, "coffee-house", "\"mobileNumber\":\"+910000000000\",");
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(r).get("customerId").asString()).isEqualTo(customerId.toString());
        mvc.perform(get("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.customerToken(customerId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mobileNumber").value("+919811122233"))
                .andExpect(jsonPath("$.memberships[0].businessId").value(businessId.toString()));

        UUID membershipId = jdbc.queryForObject("select id from customer_memberships where customer_id = ?", UUID.class, customerId);
        ConsumerRecord<String, String> record = awaitEvent(membershipId.toString());
        assertThat(record.key()).isEqualTo(customerId.toString());
        JsonNode envelope = json.readTree(record.value());
        assertThat(envelope.get("eventType").asString()).isEqualTo("CustomerRegistered");
        assertThat(envelope.get("eventVersion").asInt()).isEqualTo(1);
        assertThat(envelope.get("producer").asString()).isEqualTo("customer-service");
        assertThat(envelope.get("aggregateType").asString()).isEqualTo("CustomerMembership");
        assertThat(envelope.get("businessId").asString()).isEqualTo(businessId.toString());
        assertThat(envelope.get("occurredAt").asString()).endsWith("Z");
        JsonNode payload = envelope.get("payload");
        assertThat(payload.get("businessId").asString()).isEqualTo(businessId.toString());
        assertThat(payload.get("membershipVersion").asInt()).isEqualTo(1);
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("membershipId", "customerId", "businessId",
                "membershipStatus", "membershipVersion", "joinedAt");
        assertThat(record.value()).doesNotContain("+9198", "fullName", "email");
        assertThat(jdbc.queryForObject("select status from outbox_events where aggregate_id = ?", String.class, membershipId))
                .isEqualTo("PUBLISHED");
    }

    @Test
    void repeatJoinIsIdempotentAndASecondCafeIsANewMembership() throws Exception {
        UUID customerId = UUID.randomUUID();
        cafe("bean-bar");
        cafe("tea-room");
        assertThat(register(customerId, "bean-bar", "").getResponse().getStatus()).isEqualTo(201);
        int calls = Stubs.contactCalls.get();
        assertThat(register(customerId, "bean-bar", "").getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from outbox_events where partition_key = ?", Integer.class, customerId.toString()))
                .isEqualTo(1);
        assertThat(register(customerId, "tea-room", "").getResponse().getStatus()).isEqualTo(201);
        assertThat(Stubs.contactCalls.get()).as("verified mobile is fetched only for a new profile").isEqualTo(calls);
        assertThat(jdbc.queryForObject("select count(*) from customer_memberships where customer_id = ?", Integer.class, customerId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from customers where id = ?", Integer.class, customerId)).isEqualTo(1);
    }

    @Test
    void termsMustBeAcceptedInTheirCurrentVersion() throws Exception {
        cafe("terms-cafe");
        String token = Stubs.customerToken(UUID.randomUUID());
        mvc.perform(post("/api/v1/customers/register").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"joinSlug\":\"terms-cafe\",\"fullName\":\"R\",\"termsAccepted\":false,\"termsVersion\":\"2026-11\",\"marketingConsent\":false}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("TERMS_NOT_ACCEPTED"));
        mvc.perform(post("/api/v1/customers/register").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"joinSlug\":\"terms-cafe\",\"fullName\":\"R\",\"termsAccepted\":true,\"termsVersion\":\"2020-01\",\"marketingConsent\":false}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("TERMS_VERSION_OUTDATED"));
    }

    @Test
    void dependencyFailuresAreRetryableAndWriteNothing() throws Exception {
        cafe("fragile-cafe");
        UUID a = UUID.randomUUID();
        Stubs.businessMode = "UNAVAILABLE";
        MvcResult r1 = register(a, "fragile-cafe", "");
        assertThat(r1.getResponse().getStatus()).isEqualTo(503);
        assertThat(body(r1).get("code").asString()).isEqualTo("BUSINESS_UNAVAILABLE");
        assertThat(body(r1).get("retryable").asBoolean()).isTrue();
        Stubs.businessMode = "OK";
        Stubs.identityMode = "UNAVAILABLE";
        MvcResult r2 = register(a, "fragile-cafe", "");
        assertThat(r2.getResponse().getStatus()).isEqualTo(503);
        assertThat(body(r2).get("code").asString()).isEqualTo("IDENTITY_UNAVAILABLE");
        assertThat(jdbc.queryForObject("select count(*) from customers where id = ?", Integer.class, a)).isZero();
        Stubs.identityMode = "NOT_FOUND";
        MvcResult r3 = register(a, "fragile-cafe", "");
        assertThat(r3.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r3).get("code").asString()).isEqualTo("CUSTOMER_IDENTITY_NOT_ACTIVE");
        Stubs.identityMode = "OK";
        assertThat(register(a, "unknown-cafe", "").getResponse().getStatus()).isEqualTo(404);
        assertThat(register(a, "fragile-cafe", "").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void onlyTheCallerSeesAndChangesTheirOwnProfile() throws Exception {
        cafe("private-cafe");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        register(a, "private-cafe", "");
        mvc.perform(get("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.customerToken(b)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CUSTOMER_PROFILE_NOT_FOUND"));
        mvc.perform(get("/api/v1/customers/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.staffToken(a, UUID.randomUUID())))
                .andExpect(status().isForbidden());
        // Business-user search exists from Phase 3, but never for a customer token.
        mvc.perform(get("/api/v1/customers").header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.customerToken(a)))
                .andExpect(status().isForbidden());
    }

    @Test
    void profileUpdatesFollowMergeRulesAndTheMobileNumberIsReadOnly() throws Exception {
        cafe("patch-cafe");
        UUID a = UUID.randomUUID();
        register(a, "patch-cafe", "");
        String token = "Bearer " + Stubs.customerToken(a);
        mvc.perform(patch("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"rahul@example.com\",\"dateOfBirth\":\"1995-04-02\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value("rahul@example.com"))
                .andExpect(jsonPath("$.fullName").value("Rahul Sharma"));
        mvc.perform(patch("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").isEmpty()).andExpect(jsonPath("$.dateOfBirth").value("1995-04-02"));
        mvc.perform(patch("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mobileNumber\":\"+910000000000\"}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/customers/me").header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void marketingConsentChangesAreRecorded() throws Exception {
        cafe("consent-cafe");
        UUID a = UUID.randomUUID();
        register(a, "consent-cafe", "");
        String token = "Bearer " + Stubs.customerToken(a);
        mvc.perform(get("/api/v1/customers/me/preferences").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(jsonPath("$.marketingConsent").value(false));
        mvc.perform(put("/api/v1/customers/me/preferences").header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"marketingConsent\":true}")).andExpect(status().isOk()).andExpect(jsonPath("$.marketingConsent").value(true));
        assertThat(jdbc.queryForObject("select count(*) from consent_records where customer_id = ? and consent_type = 'MARKETING'",
                Integer.class, a)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from consent_records where customer_id = ? and consent_type = 'TERMS'",
                Integer.class, a)).isEqualTo(1);
    }

    private MvcResult register(UUID customerId, String slug, String extra) throws Exception {
        return mvc.perform(post("/api/v1/customers/register").header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.customerToken(customerId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{" + extra + "\"joinSlug\":\"" + slug + "\",\"fullName\":\"Rahul Sharma\",\"email\":null,\"dateOfBirth\":null,"
                        + "\"termsAccepted\":true,\"termsVersion\":\"2026-11\",\"marketingConsent\":false}")).andReturn();
    }

    private static UUID cafe(String slug) {
        return Stubs.BUSINESSES.computeIfAbsent(slug, s -> UUID.randomUUID());
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private ConsumerRecord<String, String> awaitEvent(String aggregateId) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(Set.of("growloop.customer.events.v1"));
            long deadline = System.currentTimeMillis() + 20_000;
            List<String> seen = new ArrayList<>();
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    seen.add(record.value());
                    if (record.value().contains("\"aggregateId\":\"" + aggregateId + "\"")) {
                        return record;
                    }
                }
            }
            throw new AssertionError("CustomerRegistered for " + aggregateId + " not published; saw " + seen.size() + " records");
        }
    }

}
