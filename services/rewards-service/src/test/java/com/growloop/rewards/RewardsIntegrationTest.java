package com.growloop.rewards;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.growloop.rewards.service.LoyaltyEventConsumer;
import com.growloop.rewards.service.RecoveryWorker;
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
import java.util.concurrent.ConcurrentHashMap;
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
 * Shared real PostgreSQL + Kafka, one Spring context for all Rewards ITs, a stub JWKS and a fake Loyalty hold API. The
 * scheduled recovery and expiry jobs are slowed down so tests run them explicitly. Every test uses its own random IDs.
 */
@SpringBootTest(properties = {
        "growloop.kafka.consumer.max-retries=2",
        "growloop.kafka.consumer.initial-backoff=100ms",
        "growloop.kafka.consumer.max-backoff=200ms",
        "growloop.outbox.relay-delay=100ms",
        "growloop.rewards.recovery.delay=1h",
        "growloop.rewards.expiry.delay=1h",
        "growloop.rewards.code-pepper=test-pepper-0123456789abcdef0123456789",
        "growloop.rewards.service-client-secret=test-secret"
})
@AutoConfigureMockMvc
abstract class RewardsIntegrationTest {

    static final String CUSTOMER_TOPIC = "growloop.customer.events.v1";
    static final String LOYALTY_TOPIC = LoyaltyEventConsumer.TOPIC;
    static final String REWARD_TOPIC = "growloop.reward.events.v1";
    static final FakeLoyalty LOYALTY = FakeLoyalty.INSTANCE;

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("rewards_db");

    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    static {
        postgres.start();
        kafka.start();
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(CUSTOMER_TOPIC, 1, (short) 1), new NewTopic(CUSTOMER_TOPIC + ".dlt", 1, (short) 1),
                    new NewTopic(LOYALTY_TOPIC, 1, (short) 1), new NewTopic(LOYALTY_TOPIC + ".dlt", 1, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void dependencies(DynamicPropertyRegistry registry) {
        registry.add("growloop.rewards.issuer", () -> Tokens.ISSUER);
        registry.add("growloop.rewards.jwks-uri", Tokens::jwksUri);
        registry.add("growloop.rewards.loyalty-uri", LOYALTY::uri);
        registry.add("growloop.rewards.identity-token-uri", () -> LOYALTY.uri() + "/internal/v1/oauth/token");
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
    protected LoyaltyEventConsumer consumer;
    @Autowired
    protected RecoveryWorker recovery;

    private static final Map<String, Long> SEQUENCES = new ConcurrentHashMap<>();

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

    /** A café whose activated loyalty program has {@code type}. */
    protected static Cafe cafe(String type) {
        Cafe cafe = new Cafe(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        LOYALTY.programs.put(cafe.businessId(), type);
        return cafe;
    }

    protected UUID customerOf(Cafe cafe) {
        UUID customerId = UUID.randomUUID();
        jdbc.update("insert into customer_business_links (customer_id, business_id, status, membership_version, updated_at) values (?, ?, 'ACTIVE', 1, now())",
                customerId, cafe.businessId());
        return customerId;
    }

    // ---------------------------------------------------------------- catalogue

    protected static String reward(String name, String loyaltyType, int required, String extra) {
        return "{\"name\":\"" + name + "\",\"description\":\"A treat\",\"category\":null,\"rewardType\":\"FREE_ITEM\",\"discountPercent\":null,"
                + "\"discountAmount\":null,\"loyaltyType\":\"" + loyaltyType + "\",\"requiredBalance\":" + required + ",\"perCustomerLimit\":null,"
                + "\"totalLimit\":null,\"validFrom\":null,\"expiresAt\":null,\"redemptionInstructions\":\"Show the code\"" + extra + "}";
    }

    /** Merges {@code overrides} (a JSON object) into a reward body. */
    protected String with(String body, String overrides) {
        var node = (tools.jackson.databind.node.ObjectNode) json.readTree(body);
        node.setAll((tools.jackson.databind.node.ObjectNode) json.readTree(overrides));
        return json.writeValueAsString(node);
    }

    protected UUID createReward(Cafe cafe, String body) throws Exception {
        MvcResult r = call("POST", cafe.owner(), "/api/v1/rewards", body);
        if (r.getResponse().getStatus() != 201) {
            throw new AssertionError(r.getResponse().getContentAsString());
        }
        return UUID.fromString(body(r).get("rewardId").asString());
    }

    protected UUID activeReward(Cafe cafe, String body) throws Exception {
        UUID id = createReward(cafe, body);
        MvcResult r = call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null);
        if (r.getResponse().getStatus() != 200) {
            throw new AssertionError(r.getResponse().getContentAsString());
        }
        return id;
    }

    // ---------------------------------------------------------------- loyalty events

    /** Delivers the next loyalty event for (customer, café), moving the posted balance to {@code balanceAfter}. */
    protected UUID balanceEvent(Cafe cafe, UUID customer, String type, String loyaltyType, long balanceAfter) {
        String k = customer + ":" + cafe.businessId();
        long previous = LOYALTY.balance(customer, cafe.businessId());
        long sequence = SEQUENCES.merge(k, 1L, Long::sum);
        LOYALTY.balance(customer, cafe.businessId(), balanceAfter);
        UUID eventId = UUID.randomUUID();
        deliver(customer, loyaltyEvent(eventId, type, customer, cafe.businessId(), loyaltyType, balanceAfter - previous, balanceAfter, sequence));
        return eventId;
    }

    protected void earn(Cafe cafe, UUID customer, String loyaltyType, long balanceAfter) {
        balanceEvent(cafe, customer, "LoyaltyAwarded", loyaltyType, balanceAfter);
    }

    protected static String loyaltyEvent(UUID eventId, String type, UUID customer, UUID business, String loyaltyType, long delta, long balanceAfter,
            long sequence) {
        String entry = switch (type) {
            case "LoyaltyAwarded" -> "EARN";
            case "LoyaltyReversed" -> "REVERSAL";
            case "LoyaltyAdjusted" -> "ADJUSTMENT";
            case "LoyaltyBonusAwarded" -> "BONUS";
            default -> "REDEEM";
        };
        String source = switch (entry) {
            case "EARN", "REVERSAL" -> "PURCHASE";
            case "ADJUSTMENT" -> "ADJUSTMENT";
            case "BONUS" -> "ENGAGEMENT";
            default -> "REDEMPTION_HOLD";
        };
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + type + "\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"loyalty-service\",\"aggregateType\":\"LoyaltyAccount\",\"aggregateId\":\"" + UUID.randomUUID()
                + "\",\"businessId\":\"" + business + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{"
                + "\"ledgerEntryId\":\"" + UUID.randomUUID() + "\",\"accountId\":\"" + UUID.nameUUIDFromBytes((customer + ":" + business).getBytes())
                + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"programId\":\"" + UUID.randomUUID()
                + "\",\"programVersionId\":\"" + UUID.randomUUID() + "\",\"loyaltyType\":\"" + loyaltyType + "\",\"entryType\":\"" + entry
                + "\",\"delta\":" + (delta == 0 ? 1 : delta) + ",\"balanceAfter\":" + balanceAfter + ",\"accountSequence\":" + sequence
                + ",\"sourceType\":\"" + source + "\",\"sourceId\":\"" + UUID.randomUUID() + "\",\"postedAt\":\"" + Instant.now() + "\"}}";
    }

    /** Processes an event synchronously through the real consumer (same code path as the Kafka listener). */
    protected void deliver(UUID customerId, String event) {
        consumer.onEvent(new ConsumerRecord<>(LOYALTY_TOPIC, 0, 0, customerId.toString(), event));
    }

    // ---------------------------------------------------------------- redemption

    protected MvcResult request(UUID customer, UUID rewardId, String key) throws Exception {
        return mvc.perform(post("/api/v1/rewards/" + rewardId + "/redemptions").header(HttpHeaders.AUTHORIZATION, "Bearer " + Tokens.customer(customer))
                .header("Idempotency-Key", key)).andReturn();
    }

    protected MvcResult request(UUID customer, UUID rewardId) throws Exception {
        return request(customer, rewardId, key());
    }

    protected MvcResult verify(String staffToken, String code) throws Exception {
        return call("POST", staffToken, "/api/v1/rewards/redemptions/verify", "{\"code\":\"" + code + "\"}");
    }

    protected MvcResult redeem(String staffToken, UUID redemptionId, String proof, String key) throws Exception {
        return mvc.perform(post("/api/v1/rewards/redemptions/" + redemptionId + "/redeem").header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"verificationToken\":\"" + proof + "\"}")).andReturn();
    }

    protected static String key() {
        return UUID.randomUUID().toString();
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

    protected String stateOf(UUID redemptionId) {
        return jdbc.queryForObject("select status from redemptions where id = ?", String.class, redemptionId);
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
