package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Purchase in the customer erasure workflow (ADR-012): ERASED blocks new purchases; the data stays; one confirmation per request. */
class ErasureParticipantIT extends PurchaseIntegrationTest {

    private static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void anErasedMembershipBlocksNewPurchasesAndAnOlderEventCannotReactivateIt() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        assertThat(createPurchase(cafe.staff(), key(), purchaseBody(customer, "10.00")).getResponse().getStatus()).isEqualTo(201);

        UUID erased = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), statusChanged(erased, customer, cafe.businessId(), 2, "ERASED")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", erased) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
        MvcResult blocked = createPurchase(cafe.staff(), key(), purchaseBody(customer, "10.00"));
        assertThat(blocked.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(blocked).get("code").asString()).isEqualTo("CUSTOMER_MEMBERSHIP_NOT_ACTIVE");

        // A delayed older event must not bring the customer back.
        UUID late = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), statusChanged(late, customer, cafe.businessId(), 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
    }

    @Test
    void anErasureRequestIsConfirmedOnceThroughTheOutboxAndTheRecordsStay() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID purchase = recordPurchase(cafe, customer, "42.50");
        UUID requestId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = erasureRequested(eventId, requestId, customer);

        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get(); // duplicate delivery
        List<ConsumerRecord<String, String>> sent = recordsWithKey(PRIVACY_TOPIC, customer.toString(), 1);
        assertThat(sent).hasSize(1);
        JsonNode envelope = json.readTree(sent.getFirst().value());
        assertThat(envelope.get("eventType").asString()).isEqualTo("CustomerErasureCompleted");
        assertThat(envelope.get("producer").asString()).isEqualTo("purchase-service");
        assertThat(envelope.get("aggregateType").asString()).isEqualTo("ErasureRequest");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(requestId.toString());
        assertThat(envelope.get("businessId").isNull()).isTrue();
        assertThat(envelope.get("causationId").asString()).isEqualTo(eventId.toString());
        JsonNode payload = envelope.get("payload");
        assertThat(payload.get("erasureRequestId").asString()).isEqualTo(requestId.toString());
        assertThat(payload.get("customerId").asString()).isEqualTo(customer.toString());
        assertThat(payload.get("service").asString()).isEqualTo("purchase-service");
        assertThat(payload.get("completedAt").asString()).endsWith("Z");

        Thread.sleep(500);
        assertThat(count("select count(*) from outbox_events where event_type = 'CustomerErasureCompleted' and aggregate_id = ?", requestId)).isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
        // Purchase records are never changed or deleted (they hold no personal data).
        assertThat(count("select count(*) from purchases where id = ? and status = 'COMPLETED' and amount = 42.50", purchase)).isEqualTo(1);
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(1);
    }

    @Test
    void anInvalidErasureRequestGoesToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        String noCustomer = erasureRequested(UUID.randomUUID(), UUID.randomUUID(), customer).replace("\"customerId\":\"" + customer + "\"", "\"customerId\":\"nope\"");
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), noCustomer).get();
        UUID after = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), erasureRequested(after, UUID.randomUUID(), customer)).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", after) == 1);

        assertThat(recordsWithKey(CUSTOMER_TOPIC + ".dlt", customer.toString(), 1)).extracting(ConsumerRecord::value).contains(noCustomer);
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
