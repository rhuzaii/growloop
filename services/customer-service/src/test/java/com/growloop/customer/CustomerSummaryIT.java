package com.growloop.customer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Customer summary projection (ADR-011 §4, Phase 4 L3) from real purchase and loyalty events. */
@SpringBootTest(properties = {"growloop.customer.service-client-secret=test", "growloop.outbox.relay-enabled=false",
        "growloop.kafka.consumer.max-retries=1", "growloop.kafka.consumer.initial-backoff=100ms"})
@AutoConfigureMockMvc
@Testcontainers
class CustomerSummaryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("customer_db");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    @BeforeAll
    static void topics() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("growloop.purchase.events.v1", 1, (short) 1), new NewTopic("growloop.purchase.events.v1.dlt", 1, (short) 1),
                    new NewTopic("growloop.loyalty.events.v1", 1, (short) 1), new NewTopic("growloop.loyalty.events.v1.dlt", 1, (short) 1))).all().get();
        }
    }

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
    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void purchasesAndLoyaltyEventsFillTheSearchSummary() throws Exception {
        UUID business = UUID.randomUUID();
        UUID customer = member(business);
        UUID p1 = UUID.randomUUID();
        Instant t1 = Instant.parse("2026-11-28T10:00:00Z");
        Instant t2 = Instant.parse("2026-11-28T11:00:00Z");
        String created1 = purchaseCreated(UUID.randomUUID(), p1, customer, business, t1);
        send("growloop.purchase.events.v1", customer, created1);
        send("growloop.purchase.events.v1", customer, created1); // duplicate delivery
        send("growloop.purchase.events.v1", customer, purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, business, t2));
        send("growloop.purchase.events.v1", customer, purchaseCancelled(p1, customer, business));
        send("growloop.loyalty.events.v1", customer, loyalty(customer, business, 2, 7));
        send("growloop.loyalty.events.v1", customer, loyalty(customer, business, 1, 3)); // stale sequence is ignored
        String marker = loyalty(customer, business, 3, 9);
        send("growloop.loyalty.events.v1", customer, marker);
        waitFor(() -> jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Integer.class,
                UUID.fromString(json.readTree(marker).get("eventId").asString())) == 1);

        JsonNode c = json.readTree(mvc.perform(MockMvcRequestBuilders.get("/api/v1/customers/" + customer)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.staffToken(UUID.randomUUID(), business, "OWNER")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(c.get("totalPurchases").asInt()).isEqualTo(1);
        assertThat(c.get("lastPurchaseAt").asString()).isEqualTo("2026-11-28T11:00:00Z");
        assertThat(c.get("loyaltyType").asString()).isEqualTo("STAMPS");
        assertThat(c.get("loyaltyBalance").asInt()).isEqualTo(9);
        JsonNode staffView = json.readTree(mvc.perform(MockMvcRequestBuilders.get("/api/v1/customers?q=Summary")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + Stubs.staffToken(UUID.randomUUID(), business, "STAFF")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(staffView.get("items").get(0).get("loyaltyBalance").asInt()).isEqualTo(9);
    }

    @Test
    void aTenantMismatchIsAPoisonMessage() throws Exception {
        UUID business = UUID.randomUUID();
        UUID customer = member(business);
        UUID eventId = UUID.randomUUID();
        String bad = purchaseCreated(eventId, UUID.randomUUID(), customer, business, Instant.now())
                .replaceFirst("\"businessId\":\"" + business + "\"", "\"businessId\":\"" + UUID.randomUUID() + "\"");
        send("growloop.purchase.events.v1", customer, bad);
        String good = purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, business, Instant.now());
        send("growloop.purchase.events.v1", customer, good);
        waitFor(() -> jdbc.queryForObject("select count(*) from customer_business_summaries where customer_id = ?", Integer.class, customer) == 1);
        assertThat(jdbc.queryForObject("select total_purchases from customer_business_summaries where customer_id = ?", Integer.class, customer))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Integer.class, eventId)).isZero();
    }

    private UUID member(UUID business) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into customers (id, full_name, mobile_number, created_at, updated_at) values (?, 'Summary Person', '+919800011122', ?, ?)",
                id, now, now);
        jdbc.update("insert into customer_memberships (id, customer_id, business_id, status, membership_version, joined_at, updated_at) values (?, ?, ?, 'ACTIVE', 1, ?, ?)",
                UUID.randomUUID(), id, business, now, now);
        return id;
    }

    private void send(String topic, UUID key, String value) throws Exception {
        kafkaTemplate.send(topic, key.toString(), value).get();
    }

    private static String envelope(UUID eventId, String type, String producer, String aggregateType, UUID business, String payload) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + type + "\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now() + "\",\"producer\":\""
                + producer + "\",\"aggregateType\":\"" + aggregateType + "\",\"aggregateId\":\"" + UUID.randomUUID() + "\",\"businessId\":\"" + business
                + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":" + payload + "}";
    }

    private static String purchaseCreated(UUID eventId, UUID purchaseId, UUID customer, UUID business, Instant at) {
        return envelope(eventId, "PurchaseCreated", "purchase-service", "Purchase", business, "{\"purchaseId\":\"" + purchaseId + "\",\"customerId\":\""
                + customer + "\",\"businessId\":\"" + business + "\",\"amount\":\"100.00\",\"currency\":\"INR\",\"status\":\"COMPLETED\",\"purchasedAt\":\""
                + at + "\",\"recordedBy\":\"" + UUID.randomUUID() + "\"}");
    }

    private static String purchaseCancelled(UUID purchaseId, UUID customer, UUID business) {
        return envelope(UUID.randomUUID(), "PurchaseCancelled", "purchase-service", "Purchase", business, "{\"purchaseId\":\"" + purchaseId
                + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"reasonCode\":\"DUPLICATE\",\"cancelledAt\":\"" + Instant.now()
                + "\",\"cancelledBy\":\"" + UUID.randomUUID() + "\"}");
    }

    private static String loyalty(UUID customer, UUID business, long sequence, long balanceAfter) {
        return envelope(UUID.randomUUID(), "LoyaltyAwarded", "loyalty-service", "LoyaltyAccount", business, "{\"ledgerEntryId\":\"" + UUID.randomUUID()
                + "\",\"accountId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"programId\":\""
                + UUID.randomUUID() + "\",\"programVersionId\":\"" + UUID.randomUUID() + "\",\"loyaltyType\":\"STAMPS\",\"entryType\":\"EARN\",\"delta\":1,"
                + "\"balanceAfter\":" + balanceAfter + ",\"accountSequence\":" + sequence + ",\"sourceType\":\"PURCHASE\",\"sourceId\":\"" + UUID.randomUUID()
                + "\",\"postedAt\":\"" + Instant.now() + "\"}");
    }

    private static void waitFor(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!Boolean.TRUE.equals(condition.call())) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 20 s");
            }
            Thread.sleep(100);
        }
    }
}
