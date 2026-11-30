package com.growloop.rewards.customerlink;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.rewards.service.RedemptionStore;
import com.growloop.rewards.service.RedemptionStore.Actor;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * Consumes growloop.customer.events.v1 (one listener per topic and group):
 * <ul>
 *   <li>{@code CustomerRegistered} and {@code CustomerMembershipStatusChanged} maintain the local customer-business link
 *       projection (ADR-006); an ERASED link blocks new redemptions (ADR-012);</li>
 *   <li>{@code CustomerErasureRequested} (ADR-012): the customer's in-app notifications are deleted and every open
 *       {@code ISSUED} redemption starts its release (ISSUED to RELEASING, target CANCELLED), exactly like a customer cancel;
 *       the recovery worker then releases the Loyalty hold (ADR-008). Redemptions, wallet entries and their history are kept
 *       with the pseudonymous customer ID. Then Rewards confirms through the outbox.</li>
 * </ul>
 * The inbox row and the change commit together, so redelivered events are skipped. Invalid envelopes, unknown event
 * versions and tenant mismatches are poison messages (dead-letter topic, no retries).
 */
@Component
class CustomerLinkConsumer {

    static final String TOPIC = "growloop.customer.events.v1";
    static final String GROUP = "rewards-service-v1";
    static final String SERVICE = "rewards-service";
    static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";
    private static final Logger log = LoggerFactory.getLogger(CustomerLinkConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final RedemptionStore redemptions;

    CustomerLinkConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc, OutboxWriter outbox, RedemptionStore redemptions) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.redemptions = redemptions;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP)
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put("correlationId", event.correlationId().toString());
        try {
            switch (event.eventType()) {
                case "CustomerRegistered", "CustomerMembershipStatusChanged" -> applyMembership(event);
                case "CustomerErasureRequested" -> eraseAndConfirm(event);
                default -> inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED");
            }
        } finally {
            MDC.remove("correlationId");
        }
    }

    private void applyMembership(EventEnvelope event) {
        if (event.eventVersion() != 1) {
            throw new PoisonMessageException("Unsupported " + event.eventType() + " version " + event.eventVersion());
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
    }

    private void eraseAndConfirm(EventEnvelope event) {
        if (event.eventVersion() != 1) {
            throw new PoisonMessageException("Unsupported CustomerErasureRequested version " + event.eventVersion());
        }
        UUID requestId = uuid(event.payload(), "erasureRequestId");
        UUID customerId = uuid(event.payload(), "customerId");
        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            log.info("Duplicate event {} skipped", event.eventId());
            return;
        }
        int deleted = jdbc.update("delete from customer_reward_notifications where customer_id = ?", customerId);
        List<UUID> open = jdbc.queryForList("select id from redemptions where customer_id = ? and status = 'ISSUED'", UUID.class, customerId);
        int released = 0;
        for (UUID id : open) {
            // Re-read under a lock: a redemption that left ISSUED in the meantime is not touched.
            var row = redemptions.lock(id);
            if (row.isPresent() && "ISSUED".equals(row.get().status())
                    && redemptions.startRelease(row.get(), "CANCELLED", Actor.SYSTEM, null, "CUSTOMER_ERASED")) {
                released++;
            }
        }
        Map<String, Object> confirmation = new LinkedHashMap<>();
        confirmation.put("erasureRequestId", requestId);
        confirmation.put("customerId", customerId);
        confirmation.put("service", SERVICE);
        confirmation.put("completedAt", Instant.now().toString());
        outbox.append(PRIVACY_TOPIC, customerId.toString(), "CustomerErasureCompleted", 1, "ErasureRequest", requestId, null, event.eventId(),
                confirmation);
        log.info("Erasure request {}: {} notifications deleted, {} open redemptions released", requestId, deleted, released);
    }

    private static UUID uuid(JsonNode payload, String field) {
        try {
            return UUID.fromString(payload.get(field).asString());
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }
}
