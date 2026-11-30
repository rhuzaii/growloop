package com.growloop.customer.erasure;

import com.growloop.customer.config.ErasureMessagingConfig;
import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.platform.web.CorrelationId;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Collects the participants' CustomerErasureCompleted confirmations (ADR-012). The inbox row, the confirmation and the
 * completion check commit together. A request completes exactly once, when every required participant has confirmed.
 * Unknown requests, a customer that does not match the request, and services that are not required are poison messages.
 * Uses its own consumer group so it never shares partitions with the summary consumer (group customer-service-v1).
 */
@Component
class ErasureConfirmationConsumer {

    static final String GROUP = "customer-service-erasure-v1";
    private static final Logger log = LoggerFactory.getLogger(ErasureConfirmationConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;

    ErasureConfirmationConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = ErasureMessagingConfig.PRIVACY_TOPIC, groupId = GROUP)
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put(CorrelationId.MDC_KEY, event.correlationId().toString());
        try {
            if (!"CustomerErasureCompleted".equals(event.eventType())) {
                inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED");
                return;
            }
            if (event.eventVersion() != 1) {
                throw new PoisonMessageException("Unsupported CustomerErasureCompleted version " + event.eventVersion());
            }
            JsonNode p = event.payload();
            UUID requestId = uuid(p, "erasureRequestId");
            UUID customerId = uuid(p, "customerId");
            String service = p.path("service").asString("");
            if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
                log.info("Duplicate confirmation {} skipped", event.eventId());
                return;
            }
            Map<String, Object> request = jdbc.queryForList(
                    "select customer_id, status, required_participants from erasure_requests where id = ? for update", requestId).stream()
                    .findFirst().orElseThrow(() -> new PoisonMessageException("Unknown erasure request " + requestId));
            if (!customerId.equals(request.get("customer_id"))) {
                throw new PoisonMessageException("Customer does not match the erasure request");
            }
            Set<String> required = required(request.get("required_participants"));
            if (!required.contains(service)) {
                throw new PoisonMessageException("Service " + service + " is not a participant of this erasure request");
            }
            jdbc.update("insert into erasure_confirmations (erasure_request_id, service, confirmed_at) values (?, ?, ?) on conflict do nothing",
                    requestId, service, Timestamp.from(Instant.now()));
            List<String> confirmed = jdbc.queryForList("select service from erasure_confirmations where erasure_request_id = ?", String.class,
                    requestId);
            if ("REQUESTED".equals(request.get("status")) && new HashSet<>(confirmed).containsAll(required)) {
                jdbc.update("update erasure_requests set status = 'COMPLETED', completed_at = ? where id = ? and status = 'REQUESTED'",
                        Timestamp.from(Instant.now()), requestId);
                jdbc.update("insert into audit_log (id, occurred_at, actor_type, actor_id, action, target_type, target_id, correlation_id) "
                        + "values (?, ?, 'SYSTEM', 'customer-service', 'CUSTOMER_ERASURE_COMPLETED', 'ERASURE_REQUEST', ?, ?)", UUID.randomUUID(),
                        Timestamp.from(Instant.now()), requestId.toString(), CorrelationId.current().orElse(null));
                log.info("Erasure request {} completed", requestId);
            }
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    private static Set<String> required(Object column) {
        try {
            return new HashSet<>(Arrays.asList((String[]) ((Array) column).getArray()));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID uuid(JsonNode p, String field) {
        try {
            return UUID.fromString(p.get(field).asString());
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }
}
