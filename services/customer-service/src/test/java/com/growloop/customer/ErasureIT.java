package com.growloop.customer;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.customer.erasure.ErasureService;
import com.growloop.customer.erasure.ErasureStallJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Customer erasure, coordinator side (ADR-012): re-authentication, the request transaction, completion and the stall alert. */
@SpringBootTest(properties = {"growloop.customer.service-client-secret=test", "growloop.outbox.relay-delay=100ms",
        "growloop.kafka.consumer.max-retries=1", "growloop.kafka.consumer.initial-backoff=100ms"})
@AutoConfigureMockMvc
@Testcontainers
class ErasureIT {

    private static final String PATH = "/api/v1/customers/me/erasure-requests";
    private static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";
    private static final String CONFIRM = "{\"confirm\":true}";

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
    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    ErasureStallJob stallJob;
    @Autowired
    MeterRegistry meters;

    // ---------------------------------------------------------------- re-authentication and input

    @Test
    void anOldSignInIsRefusedAndNothingChanges() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        for (String token : new String[] {Stubs.customerToken(customer, Instant.now().minus(Duration.ofMinutes(11))),
                Stubs.customerToken(customer, Instant.now().minus(Duration.ofDays(1))), Stubs.customerToken(customer, null)}) {
            MvcResult r = postAs(token, PATH, CONFIRM);
            assertThat(r.getResponse().getStatus()).isEqualTo(403);
            assertThat(body(r).get("code").asString()).isEqualTo("REAUTHENTICATION_REQUIRED");
        }
        assertThat(count("select count(*) from erasure_requests where customer_id = ?", customer)).isZero();
        assertThat(jdbc.queryForObject("select full_name from customers where id = ?", String.class, customer)).isEqualTo("Priya Nair");
        assertThat(count("select count(*) from customer_memberships where customer_id = ? and status = 'ACTIVE'", customer)).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where partition_key = ? and event_type like 'CustomerErasure%'", customer.toString())).isZero();
        // Just inside the window is accepted.
        assertThat(postAs(Stubs.customerToken(customer, Instant.now().minus(Duration.ofMinutes(9))), PATH, CONFIRM).getResponse().getStatus()).isEqualTo(202);
    }

    @Test
    void theRequestMustBeConfirmedAndComeFromACustomer() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        String token = Stubs.customerToken(customer);
        for (String body : new String[] {"{\"confirm\":false}", "{}", "{\"confirm\":\"yes\"}"}) {
            assertThat(postAs(token, PATH, body).getResponse().getStatus()).as(body).isEqualTo(400);
        }
        assertThat(count("select count(*) from erasure_requests where customer_id = ?", customer)).isZero();
        UUID business = UUID.randomUUID();
        assertThat(postAs(Stubs.staffToken(UUID.randomUUID(), business, "OWNER"), PATH, CONFIRM).getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(MockMvcRequestBuilders.post(PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRM)).andReturn().getResponse().getStatus()).isEqualTo(401);
        // A customer with no profile has nothing to erase.
        assertThat(postAs(Stubs.customerToken(UUID.randomUUID()), PATH, CONFIRM).getResponse().getStatus()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- the request

    @Test
    void theRequestAnonymizesAndMarksEveryMembershipErasedAndPublishesTheEvents() throws Exception {
        UUID cafeA = UUID.randomUUID();
        UUID cafeB = UUID.randomUUID();
        UUID customer = customer(cafeA);
        membership(customer, cafeB);
        UUID neighbour = customer(cafeA);

        MvcResult r = postAs(Stubs.customerToken(customer), PATH, CONFIRM);
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        JsonNode view = body(r);
        UUID requestId = UUID.fromString(view.get("erasureRequestId").asString());
        assertThat(view.get("status").asString()).isEqualTo("REQUESTED");
        assertThat(view.get("completedAt").isNull()).isTrue();

        // Personal data is gone; the customer ID and the consent history stay.
        var row = jdbc.queryForMap("select full_name, mobile_number, email, date_of_birth from customers where id = ?", customer);
        assertThat(row.get("full_name")).isEqualTo("Deleted customer");
        assertThat(row.get("mobile_number")).isNull();
        assertThat(row.get("email")).isNull();
        assertThat(row.get("date_of_birth")).isNull();
        assertThat(count("select count(*) from communication_preferences where customer_id = ?", customer)).isZero();
        assertThat(count("select count(*) from consent_records where customer_id = ?", customer)).isEqualTo(2);
        assertThat(count("select count(*) from customer_memberships where customer_id = ? and status = 'ERASED' and membership_version = 2", customer))
                .isEqualTo(2);
        // Another customer is untouched.
        assertThat(jdbc.queryForObject("select full_name from customers where id = ?", String.class, neighbour)).isEqualTo("Priya Nair");
        assertThat(count("select count(*) from customer_memberships where customer_id = ? and status = 'ACTIVE'", neighbour)).isEqualTo(1);

        // Events: one status change per membership and one request, all written in the same transaction, then published.
        assertThat(count("select count(*) from outbox_events where partition_key = ? and event_type = 'CustomerMembershipStatusChanged'",
                customer.toString())).isEqualTo(2);
        List<ConsumerRecord<String, String>> requested = records("growloop.customer.events.v1", "\"eventType\":\"CustomerErasureRequested\"", requestId, 1);
        JsonNode envelope = json.readTree(requested.getFirst().value());
        assertThat(requested.getFirst().key()).isEqualTo(customer.toString());
        assertThat(envelope.get("businessId").isNull()).isTrue();
        assertThat(envelope.get("aggregateType").asString()).isEqualTo("ErasureRequest");
        assertThat(envelope.get("payload").get("customerId").asString()).isEqualTo(customer.toString());
        List<ConsumerRecord<String, String>> changes = records("growloop.customer.events.v1", "\"eventType\":\"CustomerMembershipStatusChanged\"", customer, 2);
        for (ConsumerRecord<String, String> c : changes) {
            JsonNode e = json.readTree(c.value());
            assertThat(e.get("businessId").asString()).isEqualTo(e.get("payload").get("businessId").asString());
            assertThat(e.get("payload").get("membershipStatus").asString()).isEqualTo("ERASED");
            assertThat(e.get("payload").get("membershipVersion").asInt()).isEqualTo(2);
        }
        assertThat(requested.getFirst().value() + changes.getFirst().value()).doesNotContain("Priya", "+9198", "priya@");
        assertThat(count("select count(*) from audit_log where action = 'CUSTOMER_ERASURE_REQUESTED' and target_id = ?", requestId.toString())).isEqualTo(1);
    }

    @Test
    void repeatingTheRequestReturnsTheSameOneAndSendsNothingAgain() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        JsonNode first = body(postAs(Stubs.customerToken(customer), PATH, CONFIRM));
        int events = count("select count(*) from outbox_events where partition_key = ?", customer.toString());
        assertThat(events).isEqualTo(2);

        // Even a late repeat with an old sign-in only reads the existing request.
        MvcResult again = postAs(Stubs.customerToken(customer, Instant.now().minus(Duration.ofHours(2))), PATH, CONFIRM);
        assertThat(again.getResponse().getStatus()).isEqualTo(202);
        assertThat(body(again).get("erasureRequestId").asString()).isEqualTo(first.get("erasureRequestId").asString());
        assertThat(count("select count(*) from erasure_requests where customer_id = ?", customer)).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where partition_key = ?", customer.toString())).isEqualTo(events);
    }

    @Test
    void ownersStillSeeTheErasedCustomerWithoutPersonalDataAndStaffDoNot() throws Exception {
        UUID business = UUID.randomUUID();
        UUID customer = customer(business);
        postAs(Stubs.customerToken(customer), PATH, CONFIRM);

        JsonNode full = body(getAs(Stubs.staffToken(UUID.randomUUID(), business, "OWNER"), "/api/v1/customers/" + customer));
        assertThat(full.get("fullName").asString()).isEqualTo("Deleted customer");
        assertThat(full.get("membershipStatus").asString()).isEqualTo("ERASED");
        assertThat(full.get("mobileNumber").isNull()).isTrue();
        assertThat(full.get("email").isNull()).isTrue();
        // STAFF only ever see ACTIVE memberships, so an erased customer is simply not found for them.
        MvcResult limited = getAs(Stubs.staffToken(UUID.randomUUID(), business, "STAFF"), "/api/v1/customers/" + customer);
        assertThat(limited.getResponse().getStatus()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- completion

    @Test
    void theRequestCompletesOnlyWhenEveryParticipantIncludingIdentityHasConfirmed() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        String token = Stubs.customerToken(customer);
        UUID requestId = UUID.fromString(body(postAs(token, PATH, CONFIRM)).get("erasureRequestId").asString());
        assertThat(ErasureService.REQUIRED_PARTICIPANTS).containsExactlyInAnyOrder("identity-service", "purchase-service", "loyalty-service",
                "rewards-service", "engagement-service");

        for (String service : new String[] {"purchase-service", "loyalty-service", "rewards-service", "engagement-service"}) {
            confirm(requestId, customer, service);
        }
        waitFor(() -> confirmations(requestId) == 4);
        // Everyone but Identity: still running.
        assertThat(body(getAs(token, PATH + "/" + requestId)).get("status").asString()).isEqualTo("REQUESTED");

        // A second confirmation from the same service (a new event) changes nothing.
        confirm(requestId, customer, "purchase-service");
        UUID repeated = confirm(requestId, customer, "loyalty-service");
        waitFor(() -> processed(repeated));
        assertThat(confirmations(requestId)).isEqualTo(4);
        assertThat(status(requestId)).isEqualTo("REQUESTED");

        // Identity is simulated here: Person A's Identity participant publishes the same event.
        UUID identityEvent = confirm(requestId, customer, "identity-service");
        waitFor(() -> "COMPLETED".equals(status(requestId)));
        JsonNode done = body(getAs(token, PATH + "/" + requestId));
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("completedAt").isNull()).isFalse();
        assertThat(count("select count(*) from audit_log where action = 'CUSTOMER_ERASURE_COMPLETED' and target_id = ?", requestId.toString())).isEqualTo(1);

        // Replaying the very same event, or confirming again later, is a no-op.
        Timestamp completedAt = jdbc.queryForObject("select completed_at from erasure_requests where id = ?", Timestamp.class, requestId);
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), confirmation(identityEvent, requestId, customer, "identity-service")).get();
        UUID late = confirm(requestId, customer, "rewards-service");
        waitFor(() -> processed(late));
        assertThat(jdbc.queryForObject("select completed_at from erasure_requests where id = ?", Timestamp.class, requestId)).isEqualTo(completedAt);
        assertThat(confirmations(requestId)).isEqualTo(5);
        assertThat(count("select count(*) from audit_log where action = 'CUSTOMER_ERASURE_COMPLETED' and target_id = ?", requestId.toString())).isEqualTo(1);
    }

    @Test
    void badConfirmationsGoToTheDeadLetterTopicAndChangeNothing() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        UUID requestId = UUID.fromString(body(postAs(Stubs.customerToken(customer), PATH, CONFIRM)).get("erasureRequestId").asString());
        UUID unknownRequest = UUID.randomUUID();
        UUID wrongCustomer = UUID.randomUUID();
        UUID wrongService = UUID.randomUUID();
        UUID garbage = UUID.randomUUID();
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), confirmation(unknownRequest, UUID.randomUUID(), customer, "purchase-service")).get();
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), confirmation(wrongCustomer, requestId, UUID.randomUUID(), "purchase-service")).get();
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), confirmation(wrongService, requestId, customer, "billing-service")).get();
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), "{\"eventId\":\"" + garbage + "\",\"not\":\"an envelope\"}").get();

        for (UUID id : new UUID[] {unknownRequest, wrongCustomer, wrongService}) {
            assertThat(records(PRIVACY_TOPIC + ".dlt", id.toString(), null, 1)).hasSize(1);
        }
        assertThat(records(PRIVACY_TOPIC + ".dlt", garbage.toString(), null, 1)).hasSize(1);
        assertThat(confirmations(requestId)).isZero();
        assertThat(status(requestId)).isEqualTo("REQUESTED");
        // The poison messages were rolled back with their inbox rows, so they are not recorded as processed.
        assertThat(processed(wrongService)).isFalse();
    }

    @Test
    void theTopicsAreCreatedByThisService() throws Exception {
        try (AdminClient admin = AdminClient.create(java.util.Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            assertThat(admin.listTopics().names().get()).contains(PRIVACY_TOPIC, PRIVACY_TOPIC + ".dlt");
        }
    }

    // ---------------------------------------------------------------- ownership

    @Test
    void aCustomerCanOnlyReadTheirOwnRequest() throws Exception {
        UUID customer = customer(UUID.randomUUID());
        UUID other = customer(UUID.randomUUID());
        UUID requestId = UUID.fromString(body(postAs(Stubs.customerToken(customer), PATH, CONFIRM)).get("erasureRequestId").asString());

        assertThat(getAs(Stubs.customerToken(customer), PATH + "/" + requestId).getResponse().getStatus()).isEqualTo(200);
        MvcResult stranger = getAs(Stubs.customerToken(other), PATH + "/" + requestId);
        assertThat(stranger.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(stranger).get("code").asString()).isEqualTo("ERASURE_REQUEST_NOT_FOUND");
        assertThat(getAs(Stubs.customerToken(customer), PATH + "/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs(Stubs.staffToken(UUID.randomUUID(), UUID.randomUUID(), "OWNER"), PATH + "/" + requestId).getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(MockMvcRequestBuilders.get(PATH + "/" + requestId)).andReturn().getResponse().getStatus()).isEqualTo(401);
        // Someone else's request cannot be created or hijacked by sending an id: the customer is always the token's sub.
        assertThat(count("select count(*) from erasure_requests where customer_id = ?", other)).isZero();
    }

    // ---------------------------------------------------------------- the stall alert

    @Test
    void anUnconfirmedRequestRaisesOneAlertAfterSevenDays() throws Exception {
        UUID stalled = customer(UUID.randomUUID());
        UUID recent = customer(UUID.randomUUID());
        UUID completed = customer(UUID.randomUUID());
        UUID stalledId = UUID.fromString(body(postAs(Stubs.customerToken(stalled), PATH, CONFIRM)).get("erasureRequestId").asString());
        UUID recentId = UUID.fromString(body(postAs(Stubs.customerToken(recent), PATH, CONFIRM)).get("erasureRequestId").asString());
        UUID completedId = UUID.fromString(body(postAs(Stubs.customerToken(completed), PATH, CONFIRM)).get("erasureRequestId").asString());
        jdbc.update("update erasure_requests set requested_at = ? where id = ?", Timestamp.from(Instant.now().minus(Duration.ofDays(8))), stalledId);
        jdbc.update("update erasure_requests set requested_at = ? where id = ?", Timestamp.from(Instant.now().minus(Duration.ofDays(6))), recentId);
        jdbc.update("update erasure_requests set requested_at = ?, status = 'COMPLETED', completed_at = now() where id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(9))), completedId);
        double before = meters.get("growloop.customer.erasure.stalled").counter().count();

        List<UUID> alerted = stallJob.check(Instant.now());
        assertThat(alerted).contains(stalledId).doesNotContain(recentId, completedId);
        assertThat(meters.get("growloop.customer.erasure.stalled").counter().count()).isEqualTo(before + alerted.size());
        assertThat(jdbc.queryForObject("select stall_alerted_at from erasure_requests where id = ?", Timestamp.class, stalledId)).isNotNull();
        // One alert per request.
        assertThat(stallJob.check(Instant.now())).doesNotContain(stalledId);
        // The recent one alerts once it is old enough.
        assertThat(stallJob.check(Instant.now().plus(Duration.ofDays(2)))).contains(recentId);
    }

    // ---------------------------------------------------------------- helpers

    private UUID customer(UUID business) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into customers (id, full_name, mobile_number, email, date_of_birth, created_at, updated_at) values (?, 'Priya Nair', ?, 'priya@example.com', date '1995-04-01', ?, ?)",
                id, "+9198" + String.format("%08d", Math.abs(id.getLeastSignificantBits() % 100_000_000L)), now, now);
        membership(id, business);
        jdbc.update("insert into communication_preferences (customer_id, marketing_consent, updated_at) values (?, true, ?)", id, now);
        jdbc.update("insert into consent_records (id, customer_id, business_id, consent_type, granted, terms_version, recorded_at) values (?, ?, ?, 'TERMS', true, '2026-11', ?)",
                UUID.randomUUID(), id, business, now);
        jdbc.update("insert into consent_records (id, customer_id, business_id, consent_type, granted, recorded_at) values (?, ?, ?, 'MARKETING', true, ?)",
                UUID.randomUUID(), id, business, now);
        return id;
    }

    private void membership(UUID customer, UUID business) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into customer_memberships (id, customer_id, business_id, status, membership_version, joined_at, updated_at) values (?, ?, ?, 'ACTIVE', 1, ?, ?)",
                UUID.randomUUID(), customer, business, now, now);
    }

    private UUID confirm(UUID requestId, UUID customer, String service) throws Exception {
        UUID eventId = UUID.randomUUID();
        kafkaTemplate.send(PRIVACY_TOPIC, customer.toString(), confirmation(eventId, requestId, customer, service)).get();
        return eventId;
    }

    private static String confirmation(UUID eventId, UUID requestId, UUID customer, String service) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerErasureCompleted\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"" + service + "\",\"aggregateType\":\"ErasureRequest\",\"aggregateId\":\"" + requestId
                + "\",\"businessId\":null,\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{\"erasureRequestId\":\""
                + requestId + "\",\"customerId\":\"" + customer + "\",\"service\":\"" + service + "\",\"completedAt\":\"" + Instant.now() + "\"}}";
    }

    private int confirmations(UUID requestId) {
        return count("select count(*) from erasure_confirmations where erasure_request_id = ?", requestId);
    }

    private String status(UUID requestId) {
        return jdbc.queryForObject("select status from erasure_requests where id = ?", String.class, requestId);
    }

    private boolean processed(UUID eventId) {
        return count("select count(*) from processed_events where event_id = ?", eventId) > 0;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private MvcResult postAs(String token, String path, String body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private MvcResult getAs(String token, String path) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 20 s");
            }
            Thread.sleep(100);
        }
    }

    /** Reads {@code topic} from the start until {@code expected} records containing {@code marker} (and the id, when given) are found, or 20 s pass. */
    private List<ConsumerRecord<String, String>> records(String topic, String marker, UUID id, int expected) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(Set.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(300))) {
                    if (record.value().contains(marker) && (id == null || record.value().contains(id.toString()))) {
                        found.add(record);
                    }
                }
            }
        }
        return found;
    }
}
