package com.growloop.engagement;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Engagement in the customer erasure workflow (ADR-012, ADR-015): keep every row, confirm once, and end the customer's access. */
class ErasureParticipantIT extends EngagementIntegrationTest {

    private static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";

    private void send(UUID customer, String event) throws Exception {
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get();
    }

    @Test
    void anErasureRequestIsConfirmedOnceAndEveryRowIsKept() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        purchase(cafe, customer);
        long facts = count("select count(*) from visit_purchases where customer_id = ?", customer);
        long engagement = count("select count(*) from customer_engagement where customer_id = ?", customer);
        assertThat(facts).isEqualTo(2);

        UUID requestId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = erasureRequested(eventId, requestId, customer);
        send(customer, event);
        send(customer, event); // duplicate delivery
        List<ConsumerRecord<String, String>> sent = recordsWithKey(PRIVACY_TOPIC, customer.toString(), 1);
        assertThat(sent).hasSize(1);
        JsonNode envelope = json.readTree(sent.getFirst().value());
        assertThat(envelope.get("eventType").asString()).isEqualTo("CustomerErasureCompleted");
        assertThat(envelope.get("producer").asString()).isEqualTo("engagement-service");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(requestId.toString());
        assertThat(envelope.get("businessId").isNull()).isTrue();
        assertThat(envelope.get("causationId").asString()).isEqualTo(eventId.toString());
        assertThat(envelope.get("payload").get("service").asString()).isEqualTo("engagement-service");
        assertThat(envelope.get("payload").get("customerId").asString()).isEqualTo(customer.toString());

        Thread.sleep(500);
        assertThat(count("select count(*) from outbox_events where event_type = 'CustomerErasureCompleted' and aggregate_id = ?", requestId)).isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("select count(*) from visit_purchases where customer_id = ?", customer)).isEqualTo(facts);
        assertThat(count("select count(*) from customer_engagement where customer_id = ?", customer)).isEqualTo(engagement);
    }

    @Test
    void anErasedMembershipEndsTheCustomersAccessAndAnOlderEventCannotReactivateIt() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        assertThat(call("GET", Tokens.customer(customer), "/api/v1/engagement/me", null).getResponse().getStatus()).isEqualTo(200);

        UUID erased = UUID.randomUUID();
        send(customer, statusChanged(erased, customer, cafe.businessId(), 2, "ERASED"));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", erased) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
        assertThat(call("GET", Tokens.customer(customer), "/api/v1/engagement/me", null).getResponse().getStatus()).isEqualTo(409);

        UUID late = UUID.randomUUID();
        send(customer, statusChanged(late, customer, cafe.businessId(), 1, "ACTIVE"));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
    }

    @Test
    void anInvalidErasureRequestGoesToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        String bad = erasureRequested(UUID.randomUUID(), UUID.randomUUID(), customer).replace("\"customerId\":\"" + customer + "\"", "\"customerId\":\"nope\"");
        send(customer, bad);
        UUID after = UUID.randomUUID();
        send(customer, erasureRequested(after, UUID.randomUUID(), customer));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", after) == 1);

        assertThat(recordsWithKey(CUSTOMER_TOPIC + ".dlt", customer.toString(), 1)).extracting(ConsumerRecord::value).contains(bad);
    }

    private static String statusChanged(UUID eventId, UUID customer, UUID business, int version, String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerMembershipStatusChanged\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"customer-service\",\"aggregateType\":\"CustomerMembership\",\"aggregateId\":\"" + UUID.randomUUID()
                + "\",\"businessId\":\"" + business + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{\"membershipId\":\""
                + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"membershipStatus\":\"" + status
                + "\",\"membershipVersion\":" + version + ",\"changedAt\":\"" + Instant.now() + "\"}}";
    }

    private static String erasureRequested(UUID eventId, UUID requestId, UUID customer) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerErasureRequested\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"customer-service\",\"aggregateType\":\"ErasureRequest\",\"aggregateId\":\"" + requestId
                + "\",\"businessId\":null,\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{\"erasureRequestId\":\""
                + requestId + "\",\"customerId\":\"" + customer + "\",\"requestedAt\":\"" + Instant.now() + "\"}}";
    }
}
