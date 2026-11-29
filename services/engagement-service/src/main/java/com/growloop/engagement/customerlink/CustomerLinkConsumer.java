package com.growloop.engagement.customerlink;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.PoisonMessageException;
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
 * Maintains the local customer-business link projection from growloop.customer.events.v1 (ADR-006).
 * Inbox row and projection change commit together, so redelivered events are skipped. Invalid envelopes, unknown
 * event versions and tenant mismatches are poison messages (dead-letter topic, no retries).
 */
@Component
class CustomerLinkConsumer {

    static final String TOPIC = "growloop.customer.events.v1";
    static final String GROUP = "engagement-service-v1";
    private static final Logger log = LoggerFactory.getLogger(CustomerLinkConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;

    CustomerLinkConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP)
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put("correlationId", event.correlationId().toString());
        try {
            if (!"CustomerRegistered".equals(event.eventType())) {
                // Other customer events (Phase 6) are not handled yet; record them so replays stay cheap.
                inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED");
                return;
            }
            if (event.eventVersion() != 1) {
                throw new PoisonMessageException("Unsupported CustomerRegistered version " + event.eventVersion());
            }
            JsonNode p = event.payload();
            UUID customerId = uuid(p, "customerId");
            UUID businessId = uuid(p, "businessId");
            if (event.businessId() == null || !event.businessId().equals(businessId)) {
                throw new PoisonMessageException("Envelope businessId does not match payload businessId");
            }
            int version = p.path("membershipVersion").asInt(0);
            String status = p.path("membershipStatus").asString("");
            if (version < 1 || !status.matches("ACTIVE|SUSPENDED|LEFT|ERASED")) {
                throw new PoisonMessageException("Invalid membership version or status");
            }
            if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
                log.info("Duplicate event {} skipped", event.eventId());
                return;
            }
            jdbc.update("""
                    insert into customer_business_links (customer_id, business_id, status, membership_version, updated_at)
                    values (?, ?, ?, ?, now())
                    on conflict (customer_id, business_id) do update
                        set status = excluded.status, membership_version = excluded.membership_version, updated_at = now()
                        where customer_business_links.membership_version < excluded.membership_version
                    """, customerId, businessId, status, version);
        } finally {
            MDC.remove("correlationId");
        }
    }

    private static UUID uuid(JsonNode payload, String field) {
        try {
            return UUID.fromString(payload.get(field).asString());
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }
}
