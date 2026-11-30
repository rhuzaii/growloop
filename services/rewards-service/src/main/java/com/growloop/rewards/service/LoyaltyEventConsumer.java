package com.growloop.rewards.service;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.EventEnvelope;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.platform.web.CorrelationId;
import com.growloop.rewards.config.MessagingConfig;
import com.growloop.rewards.domain.Eligibility;
import com.growloop.rewards.service.RewardService.RewardRow;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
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
 * Consumer of growloop.loyalty.events.v1 (group rewards-service-v1; contracts/rewards/README.md §1, ADR-007). In one
 * transaction: inbox, balance projection (applied strictly in accountSequence order; a gap is transient), one unlock +
 * RewardUnlocked + notification per reward whose requiredBalance was crossed upwards, and lapses of unused unlocks whose
 * requirement is no longer met. The offset is committed after the transaction.
 */
@Component
public class LoyaltyEventConsumer {

    public static final String TOPIC = "growloop.loyalty.events.v1";
    static final Set<String> TYPES = Set.of("LoyaltyAwarded", "LoyaltyReversed", "LoyaltyAdjusted", "LoyaltyRedeemed", "LoyaltyBonusAwarded");
    private static final Map<String, String> ENTRY_TYPES = Map.of("LoyaltyAwarded", "EARN", "LoyaltyReversed", "REVERSAL", "LoyaltyAdjusted",
            "ADJUSTMENT", "LoyaltyRedeemed", "REDEEM", "LoyaltyBonusAwarded", "BONUS");
    private static final Logger log = LoggerFactory.getLogger(LoyaltyEventConsumer.class);

    private final EnvelopeParser parser;
    private final InboxStore inbox;
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final NotificationService notifications;
    private final RewardsMetrics metrics;

    LoyaltyEventConsumer(EnvelopeParser parser, InboxStore inbox, JdbcTemplate jdbc, OutboxWriter outbox, NotificationService notifications,
            RewardsMetrics metrics) {
        this.parser = parser;
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.notifications = notifications;
        this.metrics = metrics;
    }

    record Change(UUID ledgerEntryId, UUID accountId, UUID customerId, UUID businessId, String loyaltyType, long balanceAfter, long sequence) {
    }

    @KafkaListener(topics = TOPIC, groupId = "rewards-service-v1")
    @Transactional
    public void onEvent(ConsumerRecord<String, String> record) {
        EventEnvelope event = parser.parse(record.value());
        MDC.put(CorrelationId.MDC_KEY, event.correlationId().toString());
        try {
            String outcome;
            if (!TYPES.contains(event.eventType())) {
                outcome = inbox.markProcessed(event.eventId(), event.eventType(), "IGNORED") ? "IGNORED" : "DUPLICATE";
            } else {
                Change change = validate(event, record.key());
                outcome = inbox.markProcessed(event.eventId(), event.eventType(), "APPLIED") ? apply(event, change) : "DUPLICATE";
            }
            metrics.event(event.eventType(), outcome);
            log.info("Processed eventId={} eventType={} outcome={}", event.eventId(), event.eventType(), outcome);
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    private Change validate(EventEnvelope event, String key) {
        if (event.eventVersion() != 1) {
            throw new PoisonMessageException("Unsupported " + event.eventType() + " version " + event.eventVersion());
        }
        JsonNode p = event.payload();
        UUID customerId = uuid(p, "customerId");
        UUID businessId = uuid(p, "businessId");
        if (event.businessId() == null || !event.businessId().equals(businessId)) {
            throw new PoisonMessageException("Envelope businessId does not match payload businessId");
        }
        if (key == null || !key.equals(customerId.toString())) {
            throw new PoisonMessageException("Kafka key must equal payload customerId");
        }
        String loyaltyType = p.path("loyaltyType").asString("");
        if (!loyaltyType.matches("STAMPS|POINTS") || !ENTRY_TYPES.get(event.eventType()).equals(p.path("entryType").asString(""))) {
            throw new PoisonMessageException("Invalid loyaltyType or entryType");
        }
        if (!p.path("balanceAfter").isIntegralNumber() || !p.path("accountSequence").isIntegralNumber() || !p.path("delta").isIntegralNumber()
                || p.get("accountSequence").asLong() < 1 || p.get("delta").asLong() == 0) {
            throw new PoisonMessageException("balanceAfter, delta and accountSequence must be integers");
        }
        try {
            Instant.parse(p.path("postedAt").asString(""));
        } catch (DateTimeParseException e) {
            throw new PoisonMessageException("postedAt must be a UTC timestamp", e);
        }
        uuid(p, "programId");
        uuid(p, "programVersionId");
        uuid(p, "sourceId");
        return new Change(uuid(p, "ledgerEntryId"), uuid(p, "accountId"), customerId, businessId, loyaltyType, p.get("balanceAfter").asLong(),
                p.get("accountSequence").asLong());
    }

    private String apply(EventEnvelope event, Change c) {
        jdbc.update("""
                insert into loyalty_balance_projection (customer_id, business_id, account_id, loyalty_type, balance, account_sequence, updated_at)
                values (?, ?, ?, ?, 0, 0, now()) on conflict (customer_id, business_id) do nothing""", c.customerId(), c.businessId(), c.accountId(),
                c.loyaltyType());
        Map<String, Object> stored = jdbc.queryForMap(
                "select balance, account_sequence from loyalty_balance_projection where customer_id = ? and business_id = ? for update",
                c.customerId(), c.businessId());
        long previousBalance = ((Number) stored.get("balance")).longValue();
        long storedSequence = ((Number) stored.get("account_sequence")).longValue();
        if (c.sequence() <= storedSequence) {
            return "STALE";
        }
        if (c.sequence() > storedSequence + 1) {
            // ADR-007: per-customer order is guaranteed by the key, so the missing entry will arrive; retry until it does.
            throw new TransientEventException("accountSequence gap: stored " + storedSequence + ", received " + c.sequence());
        }
        jdbc.update("""
                update loyalty_balance_projection set balance = ?, account_sequence = ?, account_id = ?, loyalty_type = ?, updated_at = now()
                where customer_id = ? and business_id = ?""", c.balanceAfter(), c.sequence(), c.accountId(), c.loyaltyType(), c.customerId(),
                c.businessId());

        // ADR-012: the balance projection above stays in sequence, but an erased customer unlocks nothing (the event is still acknowledged).
        Boolean erased = jdbc.queryForObject(
                "select exists (select 1 from customer_business_links where customer_id = ? and business_id = ? and status = 'ERASED')", Boolean.class,
                c.customerId(), c.businessId());
        if (Boolean.TRUE.equals(erased)) {
            return "SKIPPED_ERASED";
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        List<RewardRow> active = jdbc.query(RewardService.REWARD_SELECT + " where r.business_id = ? and r.status = 'ACTIVE' and r.loyalty_type = ?",
                RewardService::rewardRow, c.businessId(), c.loyaltyType());
        int unlocked = 0;
        for (RewardRow reward : active) {
            Eligibility.Rule rule = reward.version().rule(reward.status());
            if (!Eligibility.available(rule, now) || !Eligibility.crossedUpwards(previousBalance, c.balanceAfter(), rule.requiredBalance())) {
                continue;
            }
            if (Eligibility.customerLimitReached(rule, countFor(reward.id(), c.customerId()))) {
                continue;
            }
            if (unlock(event, c, reward, now)) {
                unlocked++;
            }
        }
        int lapsed = jdbc.update("""
                update reward_unlocks u set status = 'LAPSED', resolved_at = now()
                from rewards r join reward_versions v on v.id = r.current_version_id
                where u.reward_id = r.id and u.customer_id = ? and u.business_id = ? and u.status = 'AVAILABLE' and v.required_balance > ?""",
                c.customerId(), c.businessId(), c.balanceAfter());
        return unlocked > 0 ? "UNLOCKED_" + unlocked : lapsed > 0 ? "LAPSED_" + lapsed : "APPLIED";
    }

    private boolean unlock(EventEnvelope event, Change c, RewardRow reward, Instant now) {
        UUID unlockId = UUID.randomUUID();
        int inserted = jdbc.update("""
                insert into reward_unlocks (id, customer_id, business_id, reward_id, reward_version_id, account_sequence, balance_at_unlock,
                    triggering_ledger_entry_id, status, unlocked_at)
                select ?, ?, ?, ?, ?, ?, ?, ?, 'AVAILABLE', ?
                where not exists (select 1 from reward_unlocks where customer_id = ? and reward_id = ? and status in ('AVAILABLE', 'IN_REDEMPTION'))
                on conflict do nothing""", unlockId, c.customerId(), c.businessId(), reward.id(), reward.version().id(), c.sequence(),
                c.balanceAfter(), c.ledgerEntryId(), Timestamp.from(now), c.customerId(), reward.id());
        if (inserted == 0) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("unlockId", unlockId.toString());
        payload.put("customerId", c.customerId().toString());
        payload.put("businessId", c.businessId().toString());
        payload.put("rewardId", reward.id().toString());
        payload.put("rewardVersionId", reward.version().id().toString());
        payload.put("loyaltyType", c.loyaltyType());
        payload.put("requiredBalance", reward.version().requiredBalance());
        payload.put("balanceAtUnlock", c.balanceAfter());
        payload.put("triggeringLedgerEntryId", c.ledgerEntryId().toString());
        payload.put("accountSequence", c.sequence());
        payload.put("unlockedAt", now.toString());
        outbox.append(MessagingConfig.TOPIC, c.customerId().toString(), "RewardUnlocked", 1, "Reward", reward.id(), c.businessId(), event.eventId(),
                payload);
        notifications.create(c.customerId(), c.businessId(), "REWARD_UNLOCKED", reward.id(), null);
        metrics.unlock();
        log.info("Reward unlocked unlockId={} rewardId={} accountSequence={}", unlockId, reward.id(), c.sequence());
        return true;
    }

    private long countFor(UUID rewardId, UUID customerId) {
        Long n = jdbc.queryForObject("select count(*) from redemptions where reward_id = ? and customer_id = ? and status in " + RewardService.COUNTED,
                Long.class, rewardId, customerId);
        return n == null ? 0 : n;
    }

    private static UUID uuid(JsonNode p, String field) {
        try {
            return UUID.fromString(p.path(field).asString(""));
        } catch (IllegalArgumentException e) {
            throw new PoisonMessageException("Payload field " + field + " is missing or not a UUID", e);
        }
    }
}
