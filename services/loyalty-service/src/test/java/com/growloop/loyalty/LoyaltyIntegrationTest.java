package com.growloop.loyalty;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.growloop.loyalty.service.PurchaseEventConsumer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared real PostgreSQL + Kafka, one Spring context for all Loyalty ITs, a stub JWKS and helpers. Every test uses its
 * own random business and customer IDs, so tests never see each other's data.
 */
@SpringBootTest(properties = {
        "growloop.kafka.consumer.max-retries=2",
        "growloop.kafka.consumer.initial-backoff=100ms",
        "growloop.kafka.consumer.max-backoff=200ms",
        "growloop.outbox.relay-delay=100ms",
        "growloop.loyalty.reconciliation-cron=-"
})
@AutoConfigureMockMvc
abstract class LoyaltyIntegrationTest {

    static final String CUSTOMER_TOPIC = "growloop.customer.events.v1";
    static final String PURCHASE_TOPIC = PurchaseEventConsumer.TOPIC;
    static final String LOYALTY_TOPIC = "growloop.loyalty.events.v1";
    static final String STAMP_RULE = "{\"kind\":\"ONE_STAMP_PER_ELIGIBLE_PURCHASE\",\"minimumPurchaseAmount\":\"%s\",\"currency\":\"INR\"}";
    static final String POINTS_RULE = "{\"kind\":\"POINTS_PER_AMOUNT_SPENT\",\"amountStep\":\"%s\",\"pointsPerStep\":%d,\"minimumPurchaseAmount\":\"%s\",\"currency\":\"INR\"}";

    /** Not a ServiceConnection: the service connects as a NON-superuser role, as in production (see below). */
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("loyalty_db");

    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    static {
        postgres.start();
        kafka.start();
        // Like infra/docker/postgres/init: a login role without superuser rights that owns its database. Superusers bypass
        // privilege checks, so only this makes the append-only ledger (REVOKE UPDATE, DELETE) testable.
        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement st = c.createStatement()) {
            st.execute("create role loyalty_svc login password 'loyalty-test-pw' nosuperuser nocreatedb nocreaterole noreplication");
            st.execute("create database loyalty_app owner loyalty_svc encoding 'UTF8' template template0");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        // Topics owned by other services; created here for the tests.
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(CUSTOMER_TOPIC, 1, (short) 1), new NewTopic(CUSTOMER_TOPIC + ".dlt", 1, (short) 1),
                    new NewTopic(PURCHASE_TOPIC, 1, (short) 1), new NewTopic(PURCHASE_TOPIC + ".dlt", 1, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl().replace("/loyalty_db", "/loyalty_app"));
        registry.add("spring.datasource.username", () -> "loyalty_svc");
        registry.add("spring.datasource.password", () -> "loyalty-test-pw");
        registry.add("growloop.loyalty.issuer", () -> Tokens.ISSUER);
        registry.add("growloop.loyalty.jwks-uri", Tokens::jwksUri);
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    protected PurchaseEventConsumer consumer;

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

    protected UUID customerOf(Cafe cafe) {
        UUID customerId = UUID.randomUUID();
        link(customerId, cafe.businessId());
        return customerId;
    }

    protected void link(UUID customerId, UUID businessId) {
        jdbc.update("insert into customer_business_links (customer_id, business_id, status, membership_version, updated_at) values (?, ?, 'ACTIVE', 1, now())",
                customerId, businessId);
    }

    protected static String program(String name, String type, String rule, int threshold) {
        return "{\"name\":\"" + name + "\",\"description\":null,\"type\":\"" + type + "\",\"earningRule\":" + rule + ",\"rewardThreshold\":" + threshold
                + ",\"termsAndConditions\":null,\"startsAt\":null,\"endsAt\":null}";
    }

    protected static String stampProgram(String minimum, int threshold) {
        return program("Coffee Club", "STAMPS", STAMP_RULE.formatted(minimum), threshold);
    }

    protected static String pointsProgram(String step, int perStep, String minimum) {
        return program("Bean Points", "POINTS", POINTS_RULE.formatted(step, perStep, minimum), 100);
    }

    protected MvcResult call(String method, String token, String path, String body) throws Exception {
        var builder = switch (method) {
            case "POST" -> post(path);
            case "PUT" -> put(path);
            default -> get(path);
        };
        builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andReturn();
    }

    protected MvcResult adjust(String token, UUID customerId, int delta, String reason) throws Exception {
        return mvc.perform(post("/api/v1/loyalty/adjustments").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"customerId\":\"" + customerId + "\",\"delta\":" + delta + ",\"reason\":\"" + reason + "\"}")).andReturn();
    }

    /** Creates and activates a program; returns its ID. */
    protected UUID activeProgram(Cafe cafe, String body) throws Exception {
        MvcResult created = call("POST", cafe.owner(), "/api/v1/loyalty/programs", body);
        if (created.getResponse().getStatus() != 201) {
            throw new AssertionError(created.getResponse().getContentAsString());
        }
        UUID id = UUID.fromString(body(created).get("programId").asString());
        MvcResult activated = call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + id + "/activate", null);
        if (activated.getResponse().getStatus() != 200) {
            throw new AssertionError(activated.getResponse().getContentAsString());
        }
        return id;
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    protected long balance(UUID businessId, UUID customerId) {
        List<Long> b = jdbc.queryForList("select balance from loyalty_accounts where business_id = ? and customer_id = ?", Long.class, businessId,
                customerId);
        return b.isEmpty() ? 0 : b.getFirst();
    }

    // ---------------------------------------------------------------- purchase events

    protected static String purchaseCreated(UUID eventId, UUID purchaseId, UUID customerId, UUID businessId, String amount, Instant purchasedAt) {
        return envelope(eventId, "PurchaseCreated", purchaseId, businessId, "{\"purchaseId\":\"" + purchaseId + "\",\"customerId\":\"" + customerId
                + "\",\"businessId\":\"" + businessId + "\",\"amount\":\"" + amount + "\",\"currency\":\"INR\",\"status\":\"COMPLETED\",\"purchasedAt\":\""
                + purchasedAt + "\",\"recordedBy\":\"" + UUID.randomUUID() + "\"}");
    }

    protected static String purchaseCancelled(UUID eventId, UUID purchaseId, UUID customerId, UUID businessId) {
        return envelope(eventId, "PurchaseCancelled", purchaseId, businessId, "{\"purchaseId\":\"" + purchaseId + "\",\"customerId\":\"" + customerId
                + "\",\"businessId\":\"" + businessId + "\",\"reasonCode\":\"ENTERED_IN_ERROR\",\"cancelledAt\":\"" + Instant.now()
                + "\",\"cancelledBy\":\"" + UUID.randomUUID() + "\"}");
    }

    protected static String envelope(UUID eventId, String type, UUID aggregateId, UUID businessId, String payload) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + type + "\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"purchase-service\",\"aggregateType\":\"Purchase\",\"aggregateId\":\"" + aggregateId + "\",\"businessId\":\""
                + businessId + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":" + payload + "}";
    }

    /** Processes an event synchronously through the real consumer (same code path as the Kafka listener). */
    protected void deliver(UUID customerId, String event) {
        consumer.onEvent(new ConsumerRecord<>(PURCHASE_TOPIC, 0, 0, customerId.toString(), event));
    }

    /** A purchase made now, delivered directly; returns the purchaseId. */
    protected UUID purchase(Cafe cafe, UUID customerId, String amount) {
        UUID purchaseId = UUID.randomUUID();
        deliver(customerId, purchaseCreated(UUID.randomUUID(), purchaseId, customerId, cafe.businessId(), amount, Instant.now()));
        return purchaseId;
    }

    protected List<ConsumerRecord<String, String>> recordsWithKey(String topic, String key, int expected) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "test-reader-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            c.subscribe(Set.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : c.poll(Duration.ofMillis(300))) {
                    if (key.equals(r.key())) {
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

    protected static String customerRegistered(UUID eventId, UUID customer, UUID envelopeBusiness, UUID payloadBusiness, int version, String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerRegistered\",\"eventVersion\":1,"
                + "\"occurredAt\":\"" + Instant.now() + "\",\"producer\":\"customer-service\",\"aggregateType\":\"CustomerMembership\","
                + "\"aggregateId\":\"" + UUID.randomUUID() + "\",\"businessId\":\"" + envelopeBusiness + "\","
                + "\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{"
                + "\"membershipId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + payloadBusiness
                + "\",\"membershipStatus\":\"" + status + "\",\"membershipVersion\":" + version + ",\"joinedAt\":\"" + Instant.now() + "\"}}";
    }
}
