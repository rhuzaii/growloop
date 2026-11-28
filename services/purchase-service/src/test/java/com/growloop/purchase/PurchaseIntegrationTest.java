package com.growloop.purchase;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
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
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared real infrastructure (PostgreSQL + Kafka via Testcontainers), one Spring context for every Purchase IT,
 * a stub JWKS, and helpers. Each test uses fresh random business and customer IDs, so tests never see each other's data.
 */
@SpringBootTest(properties = {
        "growloop.kafka.consumer.max-retries=1",
        "growloop.kafka.consumer.initial-backoff=100ms",
        "growloop.outbox.relay-delay=100ms",
        "growloop.purchase.max-amount=1000000.00"
})
@AutoConfigureMockMvc
abstract class PurchaseIntegrationTest {

    static final String CUSTOMER_TOPIC = "growloop.customer.events.v1";
    static final String PURCHASE_TOPIC = "growloop.purchase.events.v1";

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("purchase_db");

    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    static {
        postgres.start();
        kafka.start();
        // The customer topic belongs to customer-service; in these tests it is created here.
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(CUSTOMER_TOPIC, 1, (short) 1), new NewTopic(CUSTOMER_TOPIC + ".dlt", 1, (short) 1)))
                    .all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("growloop.purchase.issuer", () -> Tokens.ISSUER);
        registry.add("growloop.purchase.jwks-uri", Tokens::jwksUri);
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JsonMapper json;

    /** A café with its owner, a manager and a staff member. */
    protected record Cafe(UUID businessId, UUID ownerId, UUID managerId, UUID staffId) {
        String owner() {
            return Tokens.staff(ownerId, businessId, "OWNER");
        }

        String manager() {
            return Tokens.staff(managerId, businessId, "MANAGER");
        }

        String staff() {
            return Tokens.staff(staffId, businessId, "STAFF");
        }
    }

    protected static Cafe cafe() {
        return new Cafe(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    /** Puts an ACTIVE customer link straight into this service's own projection table. */
    protected UUID customerOf(Cafe cafe) {
        UUID customerId = UUID.randomUUID();
        link(customerId, cafe.businessId(), "ACTIVE");
        return customerId;
    }

    protected void link(UUID customerId, UUID businessId, String status) {
        jdbc.update("insert into customer_business_links (customer_id, business_id, status, membership_version, updated_at) values (?, ?, ?, 1, now())",
                customerId, businessId, status);
    }

    protected static String key() {
        return UUID.randomUUID().toString();
    }

    protected static String purchaseBody(UUID customerId, String amount) {
        return "{\"customerId\":\"" + customerId + "\",\"currency\":\"INR\",\"amount\":\"" + amount + "\",\"description\":\"Cappuccino\"}";
    }

    protected MvcResult createPurchase(String token, String idempotencyKey, String body) throws Exception {
        var request = post("/api/v1/purchases").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return mvc.perform(request).andReturn();
    }

    /** Records a purchase and returns its ID (fails the test unless 201). */
    protected UUID recordPurchase(Cafe cafe, UUID customerId, String amount) throws Exception {
        MvcResult r = createPurchase(cafe.staff(), key(), purchaseBody(customerId, amount));
        if (r.getResponse().getStatus() != 201) {
            throw new AssertionError("expected 201, got " + r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        return UUID.fromString(body(r).get("purchaseId").asString());
    }

    protected MvcResult cancel(String token, UUID purchaseId, String idempotencyKey, String body) throws Exception {
        return mvc.perform(post("/api/v1/purchases/" + purchaseId + "/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", idempotencyKey).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    protected MvcResult getAs(String token, String path) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** Moves a purchase's time (test setup only; the API never accepts a client timestamp). */
    protected void setPurchasedAt(UUID purchaseId, Instant at) {
        jdbc.update("update purchases set purchased_at = ? where id = ?", Timestamp.from(at), purchaseId);
    }

    /** Reads every record with the given key from a topic, until {@code expected} are found or 20 s pass. */
    protected List<ConsumerRecord<String, String>> recordsWithKey(String topic, String recordKey, int expected) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "test-reader-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(Set.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(300))) {
                    if (recordKey.equals(r.key())) {
                        found.add(r);
                    }
                }
            }
        }
        return found;
    }

    protected static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 20 s");
            }
            Thread.sleep(100);
        }
    }

    protected static String customerRegistered(UUID eventId, UUID customer, UUID envelopeBusiness, UUID payloadBusiness, int version,
            String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerRegistered\",\"eventVersion\":1,"
                + "\"occurredAt\":\"" + Instant.now() + "\",\"producer\":\"customer-service\",\"aggregateType\":\"CustomerMembership\","
                + "\"aggregateId\":\"" + UUID.randomUUID() + "\",\"businessId\":\"" + envelopeBusiness + "\","
                + "\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{"
                + "\"membershipId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + payloadBusiness
                + "\",\"membershipStatus\":\"" + status + "\",\"membershipVersion\":" + version + ",\"joinedAt\":\"" + Instant.now() + "\"}}";
    }
}
