package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.growloop.platform.messaging.OutboxRelay;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** PurchaseCreated / PurchaseCancelled v1 through the outbox to real Kafka (05 §1, §3, §4). */
class PurchaseEventsIT extends PurchaseIntegrationTest {

    @Autowired
    OutboxRelay relay;

    @Test
    void createdAndCancelledEventsArePublishedInOrderWithTheContractShape() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String correlationId = UUID.randomUUID().toString();
        String created = mvc.perform(post("/api/v1/purchases").header(HttpHeaders.AUTHORIZATION, "Bearer " + cafe.staff())
                        .header("Idempotency-Key", key()).header("X-Correlation-Id", correlationId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + customer + "\",\"currency\":\"INR\",\"amount\":\"250.00\",\"description\":\"Secret latte order\","
                                + "\"items\":[{\"name\":\"Hazelnut latte\",\"quantity\":1,\"unitPrice\":\"250.00\"}]}"))
                .andReturn().getResponse().getContentAsString();
        UUID purchaseId = UUID.fromString(json.readTree(created).get("purchaseId").asString());
        cancel(cafe.manager(), purchaseId, key(), "{\"reasonCode\":\"OTHER\",\"note\":\"Private cancellation note\"}");

        List<ConsumerRecord<String, String>> records = recordsWithKey(PURCHASE_TOPIC, customer.toString(), 2);
        assertThat(records).hasSize(2);
        JsonNode first = json.readTree(records.get(0).value());
        JsonNode second = json.readTree(records.get(1).value());
        assertThat(first.get("eventType").asString()).isEqualTo("PurchaseCreated");
        assertThat(second.get("eventType").asString()).isEqualTo("PurchaseCancelled");

        for (JsonNode e : List.of(first, second)) {
            assertThat(e.propertyNames()).containsExactlyInAnyOrder("eventId", "eventType", "eventVersion", "occurredAt", "producer",
                    "aggregateType", "aggregateId", "businessId", "correlationId", "causationId", "payload");
            assertThat(e.get("eventVersion").asInt()).isEqualTo(1);
            assertThat(e.get("producer").asString()).isEqualTo("purchase-service");
            assertThat(e.get("aggregateType").asString()).isEqualTo("Purchase");
            assertThat(e.get("aggregateId").asString()).isEqualTo(purchaseId.toString());
            assertThat(e.get("businessId").asString()).isEqualTo(cafe.businessId().toString());
            assertThat(e.get("payload").get("businessId").asString()).isEqualTo(cafe.businessId().toString());
            assertThat(e.get("occurredAt").asString()).endsWith("Z");
            UUID.fromString(e.get("eventId").asString());
        }
        assertThat(first.get("correlationId").asString()).isEqualTo(correlationId);

        JsonNode createdPayload = first.get("payload");
        assertThat(createdPayload.propertyNames()).containsExactlyInAnyOrder("purchaseId", "customerId", "businessId", "amount", "currency",
                "status", "purchasedAt", "recordedBy");
        assertThat(createdPayload.get("amount").asString()).isEqualTo("250.00");
        assertThat(createdPayload.get("currency").asString()).isEqualTo("INR");
        assertThat(createdPayload.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(createdPayload.get("customerId").asString()).isEqualTo(customer.toString());
        assertThat(createdPayload.get("recordedBy").asString()).isEqualTo(cafe.staffId().toString());
        assertThat(createdPayload.get("purchasedAt").asString()).matches(".*T.*Z");

        JsonNode cancelledPayload = second.get("payload");
        assertThat(cancelledPayload.propertyNames()).containsExactlyInAnyOrder("purchaseId", "customerId", "businessId", "reasonCode",
                "cancelledAt", "cancelledBy");
        assertThat(cancelledPayload.get("reasonCode").asString()).isEqualTo("OTHER");
        assertThat(cancelledPayload.get("cancelledBy").asString()).isEqualTo(cafe.managerId().toString());

        // No descriptions, item names or free-text notes leave the service (05 §1).
        for (ConsumerRecord<String, String> r : records) {
            assertThat(r.value()).doesNotContain("Secret latte", "Hazelnut", "Private cancellation", "eligibleForLoyalty");
        }
        waitFor(() -> count("select count(*) from outbox_events where aggregate_id = ? and status = 'PUBLISHED'", purchaseId) == 2);
    }

    @Test
    void aFailedPublishIsRetriedWithBackoffAndBecomesFailedAfterTheLastAttempt() throws Exception {
        UUID retrying = UUID.randomUUID();
        UUID exhausted = UUID.randomUUID();
        // Larger than Kafka's maximum request size, so every send fails.
        String hugePayload = "{\"blob\":\"" + "x".repeat(1_200_000) + "\"}";
        insertOutbox(retrying, hugePayload, 0);
        insertOutbox(exhausted, hugePayload, OutboxRelay.MAX_ATTEMPTS - 1);
        try {
            waitFor(() -> count("select count(*) from outbox_events where id = ? and attempts = 1 and status = 'PENDING' and next_attempt_at > now()",
                    retrying) == 1 && count("select count(*) from outbox_events where id = ? and status = 'FAILED'", exhausted) == 1);
            assertThat(jdbc.queryForObject("select last_error from outbox_events where id = ?", String.class, retrying)).isNotBlank();
        } finally {
            jdbc.update("update outbox_events set status = 'FAILED' where id = ?", retrying); // keep it out of other tests' way
        }
        // Records are never dropped.
        assertThat(count("select count(*) from outbox_events where id in (?, ?)", retrying, exhausted)).isEqualTo(2);
    }

    private void insertOutbox(UUID id, String payload, int attempts) {
        jdbc.update("""
                insert into outbox_events (id, topic, partition_key, event_type, event_version, producer, aggregate_type, aggregate_id,
                    business_id, correlation_id, occurred_at, payload, status, attempts, next_attempt_at)
                values (?, ?, ?, 'PurchaseCreated', 1, 'purchase-service', 'Purchase', ?, ?, ?, now(), cast(? as jsonb), 'PENDING', ?, now())
                """, id, PURCHASE_TOPIC, UUID.randomUUID().toString(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), payload, attempts);
    }
}
