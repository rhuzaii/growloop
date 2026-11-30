package com.growloop.loyalty;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Loyalty in the customer erasure workflow (ADR-012): confirm only; the ledger is never touched and the balance still reconciles. */
class ErasureParticipantIT extends LoyaltyIntegrationTest {

    private static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";

    @Test
    void anErasureRequestIsConfirmedOnceAndTheLedgerIsUntouched() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "100.00");
        purchase(cafe, customer, "100.00");
        assertThat(adjust(cafe.owner(), customer, 1, "Welcome stamp").getResponse().getStatus()).isEqualTo(201);
        long entriesBefore = count("select count(*) from loyalty_ledger where customer_id = ?", customer);
        long balanceBefore = balance(cafe.businessId(), customer);
        assertThat(entriesBefore).isEqualTo(3);
        assertThat(balanceBefore).isEqualTo(3);

        UUID requestId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = erasureRequested(eventId, requestId, customer);
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get(); // duplicate delivery
        List<ConsumerRecord<String, String>> sent = recordsWithKey(PRIVACY_TOPIC, customer.toString(), 1);
        assertThat(sent).hasSize(1);
        JsonNode envelope = json.readTree(sent.getFirst().value());
        assertThat(envelope.get("eventType").asString()).isEqualTo("CustomerErasureCompleted");
        assertThat(envelope.get("producer").asString()).isEqualTo("loyalty-service");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(requestId.toString());
        assertThat(envelope.get("businessId").isNull()).isTrue();
        assertThat(envelope.get("causationId").asString()).isEqualTo(eventId.toString());
        assertThat(envelope.get("payload").get("service").asString()).isEqualTo("loyalty-service");
        assertThat(envelope.get("payload").get("customerId").asString()).isEqualTo(customer.toString());
        assertThat(envelope.get("payload").get("erasureRequestId").asString()).isEqualTo(requestId.toString());

        Thread.sleep(500);
        assertThat(count("select count(*) from outbox_events where event_type = 'CustomerErasureCompleted' and aggregate_id = ?", requestId)).isEqualTo(1);
        // The ledger and the balance are exactly as before, and the balance is still the sum of the ledger.
        assertThat(count("select count(*) from loyalty_ledger where customer_id = ?", customer)).isEqualTo(entriesBefore);
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(balanceBefore);
        assertThat(count("""
                select count(*) from loyalty_accounts a where a.customer_id = ? and a.balance =
                    (select coalesce(sum(l.delta), 0) from loyalty_ledger l where l.account_id = a.id)""", customer)).isEqualTo(1);
    }

    @Test
    void anErasedMembershipEndsTheCustomersAccessButTheBusinessKeepsTheLedger() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "100.00");
        assertThat(call("GET", Tokens.customer(customer), "/api/v1/loyalty/me", null).getResponse().getStatus()).isEqualTo(200);

        UUID erased = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), statusChanged(erased, customer, cafe.businessId(), 2, "ERASED")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", erased) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");

        assertThat(call("GET", Tokens.customer(customer), "/api/v1/loyalty/me", null).getResponse().getStatus()).isEqualTo(409);
        JsonNode account = body(call("GET", cafe.owner(), "/api/v1/loyalty/accounts/" + customer, null));
        assertThat(account.get("balance").asInt()).isEqualTo(1);
        assertThat(account.get("recentEntries")).hasSize(1);

        // A delayed older event cannot bring the customer back.
        UUID late = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), statusChanged(late, customer, cafe.businessId(), 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
    }

    @Test
    void anInvalidErasureRequestGoesToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        String bad = erasureRequested(UUID.randomUUID(), UUID.randomUUID(), customer).replace("\"customerId\":\"" + customer + "\"", "\"customerId\":\"nope\"");
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), bad).get();
        UUID after = UUID.randomUUID();
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), erasureRequested(after, UUID.randomUUID(), customer)).get();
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
