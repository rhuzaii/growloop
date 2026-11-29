package com.growloop.engagement.service;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.platform.web.CorrelationId;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
 * Consumer of trusted Purchase and Loyalty events (group engagement-service-v1; contracts/engagement/README.md §1). In one
 * transaction per event: validation, inbox, the fact (keyed by its source ID, so duplicates cannot add another), and the
 * customer's re-evaluation. Poison → DLT; a missing customer link is transient (retried, then DLT).
 */
@Component
public class EventConsumer {

    public static final String PURCHASE_TOPIC = "growloop.purchase.events.v1";
    public static final String LOYALTY_TOPIC = "growloop.loyalty.events.v1";
    private static final String MONEY = "^(0|[1-9][0-9]{0,9})\\.[0-9]{2}$";
    private static final Logger log = LoggerFactory.getLogger(EventConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;
    private final Evaluator evaluator;
    private final AuditLog audit;
    private final EngagementMetrics metrics;

    EventConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc, Evaluator evaluator, AuditLog audit, EngagementMetrics metrics) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.evaluator = evaluator;
        this.audit = audit;
        this.metrics = metrics;
    }

    @KafkaListener(topics = PURCHASE_TOPIC, groupId = "engagement-service-v1")
    @Transactional
    public void onPurchaseEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        handle(event, () -> switch (event.eventType()) {
            case "PurchaseCreated" -> created(event, record.key());
            case "PurchaseCancelled" -> cancelled(event, record.key());
            default -> inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED") ? "IGNORED" : "DUPLICATE";
        });
    }

    @KafkaListener(topics = LOYALTY_TOPIC, groupId = "engagement-service-v1")
    @Transactional
    public void onLoyaltyEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        handle(event, () -> {
            boolean counted = ("LoyaltyAwarded".equals(event.eventType()) || "LoyaltyReversed".equals(event.eventType()))
                    && "PURCHASE".equals(event.payload().path("sourceType").asString(""));
            return counted ? earning(event, record.key())
                    : inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED") ? "IGNORED" : "DUPLICATE";
        });
    }

    private interface Action {
        String run();
    }

    private void handle(EventEnvelope event, Action action) {
        MDC.put(CorrelationId.MDC_KEY, event.correlationId().toString());
        try {
            String outcome = action.run();
            metrics.event(event.eventType(), outcome.startsWith("COMPLETED") || outcome.startsWith("BADGES") ? "APPLIED" : outcome);
            log.info("Processed eventId={} eventType={} aggregateId={} outcome={}", event.eventId(), event.eventType(), event.aggregateId(), outcome);
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    private String created(EventEnvelope event, String key) {
        version(event);
        JsonNode p = event.payload();
        UUID purchaseId = uuid(p, "purchaseId");
        UUID customerId = uuid(p, "customerId");
        UUID businessId = tenant(event, p, key, customerId);
        String amount = p.path("amount").asString("");
        if (!amount.matches(MONEY) || new BigDecimal(amount).signum() <= 0 || !"INR".equals(p.path("currency").asString(""))
                || !"COMPLETED".equals(p.path("status").asString(""))) {
            throw new PoisonMessageException("amount, currency or status invalid");
        }
        Instant purchasedAt = utc(p, "purchasedAt");
        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            return "DUPLICATE";
        }
        requireLink(customerId, businessId);
        jdbc.update("""
                insert into visit_purchases (purchase_id, customer_id, business_id, purchased_at, amount, known, recorded_at)
                values (?, ?, ?, ?, ?, true, now())
                on conflict (purchase_id) do update set purchased_at = excluded.purchased_at, amount = excluded.amount, known = true
                where visit_purchases.known = false""", purchaseId, customerId, businessId, Timestamp.from(purchasedAt), new BigDecimal(amount));
        sameOwner(purchaseId, customerId, businessId);
        return evaluator.evaluate(customerId, businessId, "PURCHASE", purchaseId).outcome();
    }

    private String cancelled(EventEnvelope event, String key) {
        version(event);
        JsonNode p = event.payload();
        UUID purchaseId = uuid(p, "purchaseId");
        UUID customerId = uuid(p, "customerId");
        UUID businessId = tenant(event, p, key, customerId);
        Instant cancelledAt = utc(p, "cancelledAt");
        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            return "DUPLICATE";
        }
        requireLink(customerId, businessId);
        // A cancellation that arrives first leaves a tombstone, so the purchase never counts (E7).
        jdbc.update("""
                insert into visit_purchases (purchase_id, customer_id, business_id, known, cancelled, cancelled_at, recorded_at)
                values (?, ?, ?, false, true, ?, now())
                on conflict (purchase_id) do update set cancelled = true, cancelled_at = coalesce(visit_purchases.cancelled_at, excluded.cancelled_at)""",
                purchaseId, customerId, businessId, Timestamp.from(cancelledAt));
        sameOwner(purchaseId, customerId, businessId);
        auditCompletedWithCancelledSource(purchaseId, customerId, businessId);
        return evaluator.evaluate(customerId, businessId, "PURCHASE_CANCELLATION", purchaseId).outcome();
    }

    private String earning(EventEnvelope event, String key) {
        version(event);
        JsonNode p = event.payload();
        UUID ledgerEntryId = uuid(p, "ledgerEntryId");
        UUID customerId = uuid(p, "customerId");
        UUID businessId = tenant(event, p, key, customerId);
        UUID purchaseId = uuid(p, "sourceId");
        if (!p.path("delta").isIntegralNumber() || p.get("delta").asLong() == 0) {
            throw new PoisonMessageException("delta must be a non-zero integer");
        }
        Instant postedAt = utc(p, "postedAt");
        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            return "DUPLICATE";
        }
        requireLink(customerId, businessId);
        int inserted = jdbc.update("""
                insert into loyalty_earnings (ledger_entry_id, purchase_id, customer_id, business_id, delta, posted_at)
                values (?, ?, ?, ?, ?, ?) on conflict (ledger_entry_id) do nothing""", ledgerEntryId, purchaseId, customerId, businessId,
                p.get("delta").asLong(), Timestamp.from(postedAt));
        if (inserted == 0) {
            return "DUPLICATE";
        }
        return evaluator.evaluate(customerId, businessId, "LOYALTY_LEDGER", ledgerEntryId).outcome();
    }

    /** E7: completions whose window contained the cancelled purchase are audited (never revoked). */
    private void auditCompletedWithCancelledSource(UUID purchaseId, UUID customerId, UUID businessId) {
        List<Map<String, Object>> affected = jdbc.queryForList("""
                select mp.completion_id, m.id as mission_id from visit_purchases v
                join mission_participations mp on mp.customer_id = v.customer_id and mp.business_id = v.business_id and mp.status = 'COMPLETED'
                join missions m on m.id = mp.mission_id
                where v.purchase_id = ? and v.known and v.purchased_at >= greatest(m.starts_at, coalesce(mp.joined_at, m.starts_at))
                  and (m.ends_at is null or v.purchased_at < m.ends_at) and v.purchased_at <= mp.completed_at""", purchaseId);
        for (Map<String, Object> row : affected) {
            audit.system(businessId, "ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION", "MissionCompletion", String.valueOf(row.get("completion_id")),
                    "purchase " + purchaseId + " of customer " + customerId + " cancelled after mission " + row.get("mission_id") + " completed");
        }
    }

    private void requireLink(UUID customerId, UUID businessId) {
        Boolean linked = jdbc.queryForObject("select exists (select 1 from customer_business_links where customer_id = ? and business_id = ?)",
                Boolean.class, customerId, businessId);
        if (!Boolean.TRUE.equals(linked)) {
            throw new TransientEventException("customer link not projected yet");
        }
    }

    private void sameOwner(UUID purchaseId, UUID customerId, UUID businessId) {
        Boolean same = jdbc.queryForObject("select customer_id = ? and business_id = ? from visit_purchases where purchase_id = ?", Boolean.class,
                customerId, businessId, purchaseId);
        if (!Boolean.TRUE.equals(same)) {
            throw new PoisonMessageException("purchase belongs to another customer or business");
        }
    }

    private static void version(EventEnvelope event) {
        if (event.eventVersion() != 1) {
            throw new PoisonMessageException("Unsupported " + event.eventType() + " version " + event.eventVersion());
        }
    }

    private static UUID tenant(EventEnvelope event, JsonNode p, String key, UUID customerId) {
        UUID businessId = uuid(p, "businessId");
        if (event.businessId() == null || !event.businessId().equals(businessId)) {
            throw new PoisonMessageException("Envelope businessId does not match payload businessId");
        }
        if (key == null || !key.equals(customerId.toString())) {
            throw new PoisonMessageException("Kafka key must equal payload customerId");
        }
        return businessId;
    }

    private static Instant utc(JsonNode p, String field) {
        String text = p.path(field).asString("");
        if (!text.endsWith("Z")) {
            throw new PoisonMessageException(field + " must be a UTC timestamp");
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw new PoisonMessageException(field + " must be a UTC timestamp", e);
        }
    }

    private static UUID uuid(JsonNode p, String field) {
        try {
            return UUID.fromString(p.path(field).asString(""));
        } catch (IllegalArgumentException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }
}
