package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Customer-link projection (ADR-006, Phase 2 Q1) against real Kafka and PostgreSQL: applies CustomerRegistered,
 * skips duplicate deliveries, ignores stale versions and dead-letters poison messages. Also checks the service
 * still starts healthy and denies its (not yet implemented) API.
 */
@SpringBootTest(properties = {"growloop.kafka.consumer.max-retries=1", "growloop.kafka.consumer.initial-backoff=100ms"})
@AutoConfigureMockMvc
@Testcontainers
class CustomerLinkProjectionIT {

    static final String TOPIC = "growloop.customer.events.v1";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("purchase_db");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    @BeforeAll
    static void topics() throws Exception {
        try (AdminClient admin = AdminClient.create(java.util.Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1), new NewTopic(TOPIC + ".dlt", 1, (short) 1))).all().get();
        }
    }

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MockMvc mvc;

    @Test
    void appliesCustomerRegisteredOnceAndSkipsDuplicates() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        String event = envelope(eventId, customer, business, business, 1, "ACTIVE");
        kafkaTemplate.send(TOPIC, customer.toString(), event).get();
        kafkaTemplate.send(TOPIC, customer.toString(), event).get(); // duplicate delivery
        waitFor(() -> count("select count(*) from customer_business_links where customer_id = ?", customer) == 1);
        Thread.sleep(500);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("select count(*) from customer_business_links where customer_id = ?", customer)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ? and business_id = ?",
                String.class, customer, business)).isEqualTo("ACTIVE");
    }

    @Test
    void staleVersionsNeverOverwriteNewerState() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), envelope(UUID.randomUUID(), customer, business, business, 2, "SUSPENDED")).get();
        UUID late = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), envelope(late, customer, business, business, 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer))
                .isEqualTo("SUSPENDED");
    }

    @Test
    void poisonMessagesGoToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        String mismatch = envelope(UUID.randomUUID(), customer, UUID.randomUUID(), business, 1, "ACTIVE");
        kafkaTemplate.send(TOPIC, customer.toString(), "not json").get();
        kafkaTemplate.send(TOPIC, customer.toString(), mismatch).get();
        UUID after = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), envelope(after, customer, business, business, 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", after) == 1);

        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-reader-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(Set.of(TOPIC + ".dlt"));
            List<String> dead = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 15_000;
            while (dead.size() < 2 && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    dead.add(r.value());
                }
            }
            assertThat(dead).contains("not json", mismatch);
        }
    }

    @Test
    void serviceIsHealthyAndItsApiIsDeniedUntilItsPhase() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/api/v1/anything")).andExpect(status().isUnauthorized());
    }

    private int count(String sql, UUID id) {
        Integer n = jdbc.queryForObject(sql, Integer.class, id);
        return n == null ? 0 : n;
    }

    private static String envelope(UUID eventId, UUID customer, UUID envelopeBusiness, UUID payloadBusiness, int version, String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerRegistered\",\"eventVersion\":1,"
                + "\"occurredAt\":\"" + Instant.now() + "\",\"producer\":\"customer-service\",\"aggregateType\":\"CustomerMembership\","
                + "\"aggregateId\":\"" + UUID.randomUUID() + "\",\"businessId\":\"" + envelopeBusiness + "\","
                + "\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{"
                + "\"membershipId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + payloadBusiness
                + "\",\"membershipStatus\":\"" + status + "\",\"membershipVersion\":" + version + ",\"joinedAt\":\"" + Instant.now() + "\"}}";
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 20 s");
            }
            Thread.sleep(100);
        }
    }
}
