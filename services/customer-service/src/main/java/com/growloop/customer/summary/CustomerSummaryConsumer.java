package com.growloop.customer.summary;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.platform.web.CorrelationId;
import java.sql.Timestamp;
import java.time.Instant;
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
 * Customer summary projection (ADR-011 §4; Phase 4 L3) from growloop.purchase.events.v1 and growloop.loyalty.events.v1
 * (group customer-service-v1). Inbox + projection update in one transaction; loyalty balances are applied only when the
 * event's accountSequence is newer than the stored one, so replays and reordering never move the balance backwards.
 */
@Component
class CustomerSummaryConsumer {

    static final String PURCHASE_TOPIC = "growloop.purchase.events.v1";
    static final String LOYALTY_TOPIC = "growloop.loyalty.events.v1";
    static final String GROUP = "customer-service-v1";
    private static final Logger log = LoggerFactory.getLogger(CustomerSummaryConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;

    CustomerSummaryConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = {PURCHASE_TOPIC, LOYALTY_TOPIC}, groupId = GROUP)
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put(CorrelationId.MDC_KEY, event.correlationId().toString());
        try {
            if (event.eventVersion() != 1) {
                throw new PoisonMessageException("Unsupported " + event.eventType() + " version " + event.eventVersion());
            }
            JsonNode p = event.payload();
            String type = event.eventType();
            boolean handled = type.equals("PurchaseCreated") || type.equals("PurchaseCancelled") || type.startsWith("Loyalty");
            if (!handled) {
                inbox.markProcessed(event.eventId(), type, "IGNORED");
                return;
            }
            UUID customerId = uuid(p, "customerId");
            UUID businessId = uuid(p, "businessId");
            if (event.businessId() == null || !event.businessId().equals(businessId)) {
                throw new PoisonMessageException("Envelope businessId does not match payload businessId");
            }
            if (!inbox.markProcessed(event.eventId(), type, "APPLIED")) {
                return;
            }
            jdbc.update("""
                    insert into customer_business_summaries (customer_id, business_id, updated_at) values (?, ?, now())
                    on conflict (customer_id, business_id) do nothing""", customerId, businessId);
            switch (type) {
                case "PurchaseCreated" -> jdbc.update("""
                        update customer_business_summaries set total_purchases = total_purchases + 1,
                            last_purchase_at = greatest(coalesce(last_purchase_at, ?), ?), updated_at = now()
                        where customer_id = ? and business_id = ?""", ts(p, "purchasedAt"), ts(p, "purchasedAt"), customerId, businessId);
                case "PurchaseCancelled" -> jdbc.update("""
                        update customer_business_summaries set total_purchases = greatest(total_purchases - 1, 0), updated_at = now()
                        where customer_id = ? and business_id = ?""", customerId, businessId);
                default -> {
                    long sequence = p.path("accountSequence").asLong(0);
                    String loyaltyType = p.path("loyaltyType").asString("");
                    if (sequence < 1 || !p.path("balanceAfter").isIntegralNumber() || !loyaltyType.matches("STAMPS|POINTS")) {
                        throw new PoisonMessageException("Invalid loyalty event payload");
                    }
                    jdbc.update("""
                            update customer_business_summaries set loyalty_type = ?, loyalty_balance = ?, loyalty_sequence = ?, updated_at = now()
                            where customer_id = ? and business_id = ? and loyalty_sequence < ?""",
                            loyaltyType, p.get("balanceAfter").asLong(), sequence, customerId, businessId, sequence);
                }
            }
            log.info("Customer summary updated eventId={} eventType={}", event.eventId(), type);
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    private static UUID uuid(JsonNode p, String field) {
        try {
            return UUID.fromString(p.get(field).asString());
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }

    private static Timestamp ts(JsonNode p, String field) {
        try {
            String value = p.get(field).asString();
            if (!value.endsWith("Z")) {
                throw new PoisonMessageException(field + " must be UTC");
            }
            return Timestamp.from(Instant.parse(value));
        } catch (PoisonMessageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or invalid", e);
        }
    }
}
