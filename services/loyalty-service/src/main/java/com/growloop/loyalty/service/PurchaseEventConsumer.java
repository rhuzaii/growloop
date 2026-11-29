package com.growloop.loyalty.service;

import com.growloop.loyalty.domain.EarningRules;
import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.platform.web.CorrelationId;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * Consumes growloop.purchase.events.v1 (contracts/loyalty/README.md §1). Inbox row, outcome, ledger entry, balance and
 * outbox event commit in ONE transaction; the Kafka offset is committed only after it. Duplicates are skipped by the
 * inbox, and the ledger's unique indexes make a second EARN or REVERSAL for a purchase impossible anyway.
 */
@Component
public class PurchaseEventConsumer {

    public static final String TOPIC = "growloop.purchase.events.v1";
    public static final String GROUP = "loyalty-service-v1";
    private static final Logger log = LoggerFactory.getLogger(PurchaseEventConsumer.class);
    private static final String MONEY = "^(0|[1-9][0-9]{0,9})\\.[0-9]{2}$";
    private static final Set<String> REASONS = Set.of("ENTERED_IN_ERROR", "CUSTOMER_RETURNED", "DUPLICATE", "OTHER");

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;
    private final ProgramService programs;
    private final LedgerService ledger;
    private final LoyaltyMetrics metrics;

    PurchaseEventConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc, ProgramService programs, LedgerService ledger,
            LoyaltyMetrics metrics) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.programs = programs;
        this.ledger = ledger;
        this.metrics = metrics;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP)
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put(CorrelationId.MDC_KEY, event.correlationId().toString());
        try {
            String outcome = switch (event.eventType()) {
                case "PurchaseCreated" -> created(event, record.key());
                case "PurchaseCancelled" -> cancelled(event, record.key());
                default -> inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED") ? "IGNORED" : "DUPLICATE";
            };
            metrics.event(event.eventType(), outcome);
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
        String amountText = text(p, "amount");
        if (!amountText.matches(MONEY) || new BigDecimal(amountText).signum() <= 0) {
            throw new PoisonMessageException("amount must be a two-decimal string greater than 0");
        }
        if (!"INR".equals(text(p, "currency")) || !"COMPLETED".equals(text(p, "status"))) {
            throw new PoisonMessageException("currency must be INR and status COMPLETED");
        }
        Instant purchasedAt = utc(p, "purchasedAt");
        uuid(p, "recordedBy");

        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            return "DUPLICATE";
        }
        requireLink(customerId, businessId);
        Outcome current = lockOutcome(purchaseId, businessId, customerId, purchasedAt);
        if (current.earnEvaluated()) {
            return "ALREADY_EVALUATED"; // the same purchase under a different eventId (never produced by the outbox)
        }
        if ("CANCELLATION_RECORDED_BEFORE_PURCHASE".equals(current.cancelOutcome())) {
            setOutcome(purchaseId, "CANCELLED_BEFORE_AWARD", null, null, null);
            return "CANCELLED_BEFORE_AWARD";
        }
        Optional<ProgramService.InForce> inForce = programs.inForceAt(businessId, purchasedAt);
        if (inForce.isEmpty()) {
            setOutcome(purchaseId, "NO_ACTIVE_PROGRAM", null, null, null);
            return "NO_ACTIVE_PROGRAM";
        }
        ProgramService.VersionRow version = inForce.get().version();
        if ((version.startsAt() != null && purchasedAt.isBefore(version.startsAt()))
                || (version.endsAt() != null && !purchasedAt.isBefore(version.endsAt()))) {
            setOutcome(purchaseId, "OUTSIDE_PROGRAM_WINDOW", inForce.get().program().id(), version.id(), null);
            return "OUTSIDE_PROGRAM_WINDOW";
        }
        EarningRules.Result result = EarningRules.evaluate(version.rule(), new BigDecimal(amountText));
        if (result.outcome() != EarningRules.Outcome.AWARDED) {
            setOutcome(purchaseId, result.outcome().name(), inForce.get().program().id(), version.id(), null);
            return result.outcome().name();
        }
        UUID entryId = ledger.post(new LedgerService.Posting(businessId, customerId, inForce.get().program().id(), version.id(),
                inForce.get().program().type(), "EARN", result.award(), "PURCHASE", purchaseId, null, null, event.eventId(), event.eventId())).entryId();
        setOutcome(purchaseId, "AWARDED", inForce.get().program().id(), version.id(), entryId);
        return "AWARDED";
    }

    private String cancelled(EventEnvelope event, String key) {
        version(event);
        JsonNode p = event.payload();
        UUID purchaseId = uuid(p, "purchaseId");
        UUID customerId = uuid(p, "customerId");
        UUID businessId = tenant(event, p, key, customerId);
        String reason = text(p, "reasonCode");
        if (!REASONS.contains(reason)) {
            throw new PoisonMessageException("unknown reasonCode");
        }
        utc(p, "cancelledAt");
        uuid(p, "cancelledBy");

        if (!inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED")) {
            return "DUPLICATE";
        }
        requireLink(customerId, businessId);
        Outcome current = lockOutcome(purchaseId, businessId, customerId, null);
        if (current.cancelOutcome() != null) {
            return "ALREADY_CANCELLED";
        }
        if (!current.earnEvaluated()) {
            // Cancellation before the purchase (ADR-010 §5): remember it, so the later PurchaseCreated awards nothing.
            setCancel(purchaseId, "CANCELLATION_RECORDED_BEFORE_PURCHASE", null);
            return "CANCELLATION_RECORDED_BEFORE_PURCHASE";
        }
        if (current.earnEntryId() == null) {
            setCancel(purchaseId, "NO_AWARD_TO_REVERSE", null);
            return "NO_AWARD_TO_REVERSE";
        }
        // Exactly -(EARN.delta), same account and program version; never recalculated (ADR-010 §5).
        Map<String, Object> earn = jdbc.queryForMap("select program_id, program_version_id, loyalty_type, delta from loyalty_ledger where id = ?",
                current.earnEntryId());
        UUID entryId = ledger.post(new LedgerService.Posting(businessId, customerId, (UUID) earn.get("program_id"), (UUID) earn.get("program_version_id"),
                com.growloop.loyalty.domain.LoyaltyType.valueOf((String) earn.get("loyalty_type")), "REVERSAL", -((Number) earn.get("delta")).longValue(),
                "PURCHASE", purchaseId, reason, null, event.eventId(), event.eventId())).entryId();
        setCancel(purchaseId, "REVERSED", entryId);
        return "REVERSED";
    }

    // ---------------------------------------------------------------- outcome rows

    private record Outcome(boolean earnEvaluated, UUID earnEntryId, String cancelOutcome) {
    }

    /** Creates or locks the purchase's outcome row; created and cancelled events for one purchase are serialized on it. */
    private Outcome lockOutcome(UUID purchaseId, UUID businessId, UUID customerId, Instant purchasedAt) {
        jdbc.update("""
                insert into purchase_outcomes (purchase_id, business_id, customer_id, outcome, purchased_at, created_at, updated_at)
                values (?, ?, ?, 'PENDING', ?, now(), now()) on conflict (purchase_id) do nothing""",
                purchaseId, businessId, customerId, purchasedAt == null ? null : Timestamp.from(purchasedAt));
        return jdbc.queryForObject("select outcome, earn_entry_id, cancel_outcome from purchase_outcomes where purchase_id = ? for update",
                (rs, i) -> new Outcome(!"PENDING".equals(rs.getString(1)), rs.getObject(2, UUID.class), rs.getString(3)), purchaseId);
    }

    private void setOutcome(UUID purchaseId, String outcome, UUID programId, UUID versionId, UUID earnEntryId) {
        jdbc.update("""
                update purchase_outcomes set outcome = ?, program_id = ?, program_version_id = ?, earn_entry_id = ?, updated_at = now()
                where purchase_id = ?""", outcome, programId, versionId, earnEntryId, purchaseId);
    }

    private void setCancel(UUID purchaseId, String outcome, UUID reversalEntryId) {
        jdbc.update("update purchase_outcomes set cancel_outcome = ?, reversal_entry_id = ?, updated_at = now() where purchase_id = ?",
                outcome, reversalEntryId, purchaseId);
    }

    private void requireLink(UUID customerId, UUID businessId) {
        Boolean linked = jdbc.queryForObject(
                "select exists (select 1 from customer_business_links where customer_id = ? and business_id = ?)", Boolean.class, customerId, businessId);
        if (!Boolean.TRUE.equals(linked)) {
            throw new TransientEventException("customer link not projected yet"); // ADR-006: transient, retried
        }
    }

    // ---------------------------------------------------------------- validation (poison on failure)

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

    private static String text(JsonNode p, String field) {
        JsonNode v = p.get(field);
        if (v == null || !v.isString() || v.asString().isBlank()) {
            throw new PoisonMessageException("Payload field " + field + " is required");
        }
        return v.asString();
    }

    private static UUID uuid(JsonNode p, String field) {
        try {
            return UUID.fromString(text(p, field));
        } catch (IllegalArgumentException e) {
            throw new PoisonMessageException("Payload field " + field + " is not a UUID", e);
        }
    }

    private static Instant utc(JsonNode p, String field) {
        String value = text(p, field);
        try {
            if (!value.endsWith("Z")) {
                throw new PoisonMessageException("Payload field " + field + " must be UTC");
            }
            return Instant.parse(value);
        } catch (java.time.format.DateTimeParseException e) {
            throw new PoisonMessageException("Payload field " + field + " is not a timestamp", e);
        }
    }

    static List<String> handledTypes() {
        return List.of("PurchaseCreated", "PurchaseCancelled");
    }
}
