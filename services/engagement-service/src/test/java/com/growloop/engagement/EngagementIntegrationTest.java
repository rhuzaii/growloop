package com.growloop.engagement;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.growloop.engagement.service.EventConsumer;
import com.growloop.engagement.service.Jobs;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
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
 * Shared real PostgreSQL + Kafka, one Spring context, a stub JWKS and a fake Loyalty bonus API. Scheduled jobs are slowed
 * down so tests run them explicitly. Every test uses its own random businesses and customers.
 */
@SpringBootTest(properties = {
        "growloop.kafka.consumer.max-retries=2",
        "growloop.kafka.consumer.initial-backoff=100ms",
        "growloop.kafka.consumer.max-backoff=200ms",
        "growloop.outbox.relay-delay=100ms",
        "growloop.engagement.jobs-delay=1h",
        "growloop.engagement.reconciliation-cron=-",
        "growloop.engagement.service-client-secret=test-secret"
})
@AutoConfigureMockMvc
abstract class EngagementIntegrationTest {

    static final String CUSTOMER_TOPIC = "growloop.customer.events.v1";
    static final String PURCHASE_TOPIC = EventConsumer.PURCHASE_TOPIC;
    static final String LOYALTY_TOPIC = EventConsumer.LOYALTY_TOPIC;
    static final String ENGAGEMENT_TOPIC = "growloop.engagement.events.v1";
    static final FakeLoyalty LOYALTY = FakeLoyalty.INSTANCE;

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("engagement_db");

    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    static {
        postgres.start();
        kafka.start();
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            List<NewTopic> topics = new ArrayList<>();
            for (String t : List.of(CUSTOMER_TOPIC, PURCHASE_TOPIC, LOYALTY_TOPIC)) {
                topics.add(new NewTopic(t, 1, (short) 1));
                topics.add(new NewTopic(t + ".dlt", 1, (short) 1));
            }
            admin.createTopics(topics).all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void dependencies(DynamicPropertyRegistry registry) {
        registry.add("growloop.engagement.issuer", () -> Tokens.ISSUER);
        registry.add("growloop.engagement.jwks-uri", Tokens::jwksUri);
        registry.add("growloop.engagement.loyalty-uri", LOYALTY::uri);
        registry.add("growloop.engagement.identity-token-uri", () -> LOYALTY.uri() + "/internal/v1/oauth/token");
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
    protected EventConsumer consumer;
    @Autowired
    protected Jobs jobs;

    @BeforeEach
    void resetFake() {
        LOYALTY.reset();
    }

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
        Cafe cafe = new Cafe(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        LOYALTY.programs.put(cafe.businessId(), "STAMPS");
        return cafe;
    }

    protected UUID customerOf(Cafe cafe) {
        UUID customerId = UUID.randomUUID();
        jdbc.update("insert into customer_business_links (customer_id, business_id, status, membership_version, updated_at) values (?, ?, 'ACTIVE', 1, now())",
                customerId, cafe.businessId());
        return customerId;
    }

    // ---------------------------------------------------------------- configuration

    protected static String mission(String type, String goals, String participation, String outcome, String extra) {
        return "{\"name\":\"Three visits\",\"description\":\"Visit us three times\",\"category\":\"Visits\",\"type\":\"" + type + "\",\"goals\":" + goals
                + ",\"minimumPurchaseAmount\":\"100.00\",\"startsAt\":\"" + Instant.now().minus(Duration.ofDays(60)) + "\",\"endsAt\":null,"
                + "\"participation\":\"" + participation + "\",\"maxParticipants\":null,\"outcome\":" + outcome + extra + "}";
    }

    protected static String visits(int n, String participation) {
        return mission("VISIT_COUNT", "[{\"metric\":\"VISIT_COUNT\",\"target\":" + n + ",\"withinDays\":null}]", participation,
                "{\"kind\":\"NONE\",\"amount\":null}", "");
    }

    protected String with(String body, String overrides) {
        var node = (tools.jackson.databind.node.ObjectNode) json.readTree(body);
        node.setAll((tools.jackson.databind.node.ObjectNode) json.readTree(overrides));
        return json.writeValueAsString(node);
    }

    protected UUID activeMission(Cafe cafe, String body) throws Exception {
        MvcResult r = call("POST", cafe.owner(), "/api/v1/engagement/missions", body);
        if (r.getResponse().getStatus() != 201) {
            throw new AssertionError(r.getResponse().getContentAsString());
        }
        UUID id = UUID.fromString(body(r).get("missionId").asString());
        MvcResult a = call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/activate", null);
        if (a.getResponse().getStatus() != 200) {
            throw new AssertionError(a.getResponse().getContentAsString());
        }
        return id;
    }

    protected UUID activeBadge(Cafe cafe, String name, String metric, int threshold) throws Exception {
        MvcResult r = call("POST", cafe.owner(), "/api/v1/engagement/badges",
                "{\"name\":\"" + name + "\",\"description\":null,\"category\":null,\"icon\":\"STAR\",\"condition\":{\"metric\":\"" + metric
                        + "\",\"threshold\":" + threshold + "}}");
        if (r.getResponse().getStatus() != 201) {
            throw new AssertionError(r.getResponse().getContentAsString());
        }
        UUID id = UUID.fromString(body(r).get("badgeId").asString());
        call("POST", cafe.owner(), "/api/v1/engagement/badges/" + id + "/activate", null);
        return id;
    }

    // ---------------------------------------------------------------- events

    protected static String envelope(UUID eventId, String type, String producer, UUID aggregateId, UUID businessId, String payload) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + type + "\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"" + producer + "\",\"aggregateType\":\"Purchase\",\"aggregateId\":\"" + aggregateId + "\",\"businessId\":\""
                + businessId + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":" + payload + "}";
    }

    protected static String purchaseCreated(UUID eventId, UUID purchaseId, UUID customerId, UUID businessId, String amount, Instant purchasedAt) {
        return envelope(eventId, "PurchaseCreated", "purchase-service", purchaseId, businessId, "{\"purchaseId\":\"" + purchaseId + "\",\"customerId\":\""
                + customerId + "\",\"businessId\":\"" + businessId + "\",\"amount\":\"" + amount + "\",\"currency\":\"INR\",\"status\":\"COMPLETED\","
                + "\"purchasedAt\":\"" + purchasedAt + "\",\"recordedBy\":\"" + UUID.randomUUID() + "\"}");
    }

    protected static String purchaseCancelled(UUID purchaseId, UUID customerId, UUID businessId) {
        return envelope(UUID.randomUUID(), "PurchaseCancelled", "purchase-service", purchaseId, businessId, "{\"purchaseId\":\"" + purchaseId
                + "\",\"customerId\":\"" + customerId + "\",\"businessId\":\"" + businessId + "\",\"reasonCode\":\"ENTERED_IN_ERROR\",\"cancelledAt\":\""
                + Instant.now() + "\",\"cancelledBy\":\"" + UUID.randomUUID() + "\"}");
    }

    protected static String loyaltyEvent(String type, UUID ledgerEntryId, UUID purchaseId, UUID customerId, UUID businessId, long delta) {
        String entry = "LoyaltyAwarded".equals(type) ? "EARN" : "REVERSAL";
        return envelope(UUID.randomUUID(), type, "loyalty-service", UUID.randomUUID(), businessId, "{\"ledgerEntryId\":\"" + ledgerEntryId
                + "\",\"accountId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + customerId + "\",\"businessId\":\"" + businessId
                + "\",\"programId\":\"" + UUID.randomUUID() + "\",\"programVersionId\":\"" + UUID.randomUUID() + "\",\"loyaltyType\":\"POINTS\","
                + "\"entryType\":\"" + entry + "\",\"delta\":" + delta + ",\"balanceAfter\":" + delta + ",\"accountSequence\":1,\"sourceType\":\"PURCHASE\","
                + "\"sourceId\":\"" + purchaseId + "\",\"postedAt\":\"" + Instant.now() + "\"}");
    }

    /** Delivers a purchase made at {@code at} through the real consumer; returns the purchaseId. */
    protected UUID purchaseAt(Cafe cafe, UUID customer, String amount, Instant at) {
        UUID purchaseId = UUID.randomUUID();
        deliverPurchase(customer, purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), amount, at));
        return purchaseId;
    }

    protected UUID purchase(Cafe cafe, UUID customer) {
        return purchaseAt(cafe, customer, "150.00", Instant.now().minusSeconds(60));
    }

    protected void deliverPurchase(UUID customer, String event) {
        consumer.onPurchaseEvent(new ConsumerRecord<>(PURCHASE_TOPIC, 0, 0, customer.toString(), event));
    }

    protected void deliverLoyalty(UUID customer, String event) {
        consumer.onLoyaltyEvent(new ConsumerRecord<>(LOYALTY_TOPIC, 0, 0, customer.toString(), event));
    }

    /** Midnight-relative instants: {@code daysAgo} days before today in Asia/Kolkata, at 12:00 IST. */
    protected static Instant istNoon(int daysAgo) {
        return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(daysAgo).atTime(12, 0)
                .atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
    }

    // ---------------------------------------------------------------- HTTP and assertions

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

    protected JsonNode body(MvcResult result) throws Exception {
        String s = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return s.isEmpty() ? json.createObjectNode() : json.readTree(s);
    }

    protected String code(MvcResult r) throws Exception {
        return r.getResponse().getStatus() + " " + body(r).path("code").asString();
    }

    protected long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    protected JsonNode myMission(UUID customer, UUID missionId) throws Exception {
        return body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/missions/" + missionId, null));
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

    /** Reads the customer's records until one has {@code eventType} (or 20 s pass). */
    protected List<ConsumerRecord<String, String>> recordsUntil(String topic, String key, String eventType) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "test-reader-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            c.subscribe(Set.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline && found.stream().noneMatch(r -> r.value().contains("\"eventType\":\"" + eventType + "\""))) {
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

    protected static <T> List<T> runAll(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : pool.invokeAll(calls)) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdown();
        }
    }
}
