package com.growloop.rewards.service;

import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.rewards.api.Dtos.BusinessRedemption;
import com.growloop.rewards.api.Dtos.HistoryEntry;
import com.growloop.rewards.api.Dtos.Redemption;
import com.growloop.rewards.config.MessagingConfig;
import com.growloop.rewards.config.RewardsProperties;
import com.growloop.rewards.domain.RedemptionCodes;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only writer of redemption state (ADR-008 state machine). Every change is a conditional update on (status, version)
 * plus an append-only redemption_transitions row in the same transaction; a change that lost a race returns false and
 * writes nothing. Codes are stored only as their HMAC (ADR-009) and never logged.
 */
@Component
public class RedemptionStore {

    private static final Logger log = LoggerFactory.getLogger(RedemptionStore.class);

    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final NotificationService notifications;
    private final AuditLog audit;
    private final RewardsMetrics metrics;
    private final RewardService rewards;
    private final RewardsProperties properties;
    private final SecureRandom random = new SecureRandom();

    RedemptionStore(JdbcTemplate jdbc, OutboxWriter outbox, NotificationService notifications, AuditLog audit, RewardsMetrics metrics,
            RewardService rewards, RewardsProperties properties) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.notifications = notifications;
        this.audit = audit;
        this.metrics = metrics;
        this.rewards = rewards;
        this.properties = properties;
    }

    public record Row(UUID id, UUID businessId, UUID customerId, UUID rewardId, UUID rewardVersionId, String loyaltyType, int amount, String status,
            @Nullable String releaseTarget, boolean hasCode, @Nullable UUID unlockId, long version, Instant createdAt, @Nullable Instant issuedAt,
            @Nullable Instant expiresAt, @Nullable Instant redeemedAt, @Nullable Instant closedAt, @Nullable UUID redeemedBy,
            @Nullable UUID ledgerEntryId, @Nullable String failureCode, int attempts) {
    }

    public enum Actor { CUSTOMER, STAFF, SYSTEM }

    // ------------------------------------------------------------------ reads

    public Optional<Row> find(UUID id) {
        return jdbc.query("select * from redemptions where id = ?", RedemptionStore::row, id).stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Row> lock(UUID id) {
        return jdbc.query("select * from redemptions where id = ? for update", RedemptionStore::row, id).stream().findFirst();
    }

    public Redemption customerView(Row r) {
        return new Redemption(r.id(), r.businessId(), rewards.version(r.rewardVersionId()).summary(r.rewardId()), r.status(), r.amount(),
                r.createdAt(), r.issuedAt(), r.expiresAt(), r.redeemedAt(), r.closedAt(), r.failureCode());
    }

    public BusinessRedemption businessView(Row r, boolean withHistory) {
        List<HistoryEntry> history = withHistory ? jdbc.query("""
                select from_status, to_status, actor_type, actor_id, reason, at from redemption_transitions where redemption_id = ? order by at, id""",
                (rs, i) -> new HistoryEntry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getTimestamp(6).toInstant()), r.id()) : List.of();
        return new BusinessRedemption(r.id(), r.businessId(), rewards.version(r.rewardVersionId()).summary(r.rewardId()), r.status(), r.amount(),
                r.createdAt(), r.issuedAt(), r.expiresAt(), r.redeemedAt(), r.closedAt(), r.failureCode(), r.customerId(), r.redeemedBy(),
                r.ledgerEntryId(), history);
    }

    // ------------------------------------------------------------------ transitions

    /** Inserts a RESERVING redemption (the database allows one open redemption per customer and reward). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertReserving(UUID id, UUID businessId, UUID customerId, UUID rewardId, UUID versionId, String loyaltyType, int amount) {
        Instant now = now();
        jdbc.update("""
                insert into redemptions (id, business_id, customer_id, reward_id, reward_version_id, loyalty_type, amount, status, created_at,
                    next_attempt_at)
                values (?, ?, ?, ?, ?, ?, ?, 'RESERVING', ?, ?)""", id, businessId, customerId, rewardId, versionId, loyaltyType, amount, ts(now),
                ts(now.plusSeconds(30)));
        transition(id, null, "RESERVING", Actor.CUSTOMER, customerId, "REQUESTED");
    }

    /**
     * RESERVING → ISSUED after Loyalty confirmed the hold. With {@code withCode} a new code is generated and returned (plain
     * text, for this response only); without it (recovery) the customer gets one from the re-issue endpoint.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> issue(Row r, boolean withCode, Actor actor, @Nullable UUID actorId, String reason) {
        Instant now = now();
        String code = withCode ? freshCode(r.businessId()) : null;
        int updated = jdbc.update("""
                update redemptions set status = 'ISSUED', issued_at = ?, expires_at = ?, code_lookup = ?, next_attempt_at = null,
                    version = version + 1
                where id = ? and status = 'RESERVING' and version = ?""", ts(now), ts(now.plus(properties.codeTtl())),
                code == null ? null : RedemptionCodes.lookup(properties.codePepper(), r.businessId(), code), r.id(), r.version());
        if (updated != 1) {
            return Optional.empty();
        }
        transition(r.id(), "RESERVING", "ISSUED", actor, actorId, reason);
        int linked = jdbc.update("""
                update reward_unlocks set status = 'IN_REDEMPTION', redemption_id = ?
                where id = (select id from reward_unlocks where customer_id = ? and reward_id = ? and status = 'AVAILABLE' order by unlocked_at limit 1)""",
                r.id(), r.customerId(), r.rewardId());
        if (linked == 1) {
            jdbc.update("update redemptions set unlock_id = (select id from reward_unlocks where redemption_id = ?) where id = ?", r.id(), r.id());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("redemptionId", r.id().toString());
        payload.put("customerId", r.customerId().toString());
        payload.put("businessId", r.businessId().toString());
        payload.put("rewardId", r.rewardId().toString());
        payload.put("rewardVersionId", r.rewardVersionId().toString());
        payload.put("loyaltyType", r.loyaltyType());
        payload.put("requiredBalance", r.amount());
        payload.put("issuedAt", now.toString());
        payload.put("expiresAt", now.plus(properties.codeTtl()).toString());
        outbox.append(MessagingConfig.TOPIC, r.customerId().toString(), "RewardRedemptionRequested", 1, "Redemption", r.id(), r.businessId(), null,
                payload);
        audit.write(actor.name(), actorId, r.businessId(), "REDEMPTION_ISSUED", "Redemption", r.id().toString(), null);
        return Optional.of(code == null ? "" : code);
    }

    /** A new code for an ISSUED redemption; the previous code and any unconsumed verification proofs stop working. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String reissueCode(Row r) {
        String code = freshCode(r.businessId());
        jdbc.update("update redemptions set code_lookup = ?, version = version + 1 where id = ? and status = 'ISSUED'",
                RedemptionCodes.lookup(properties.codePepper(), r.businessId(), code), r.id());
        supersedeProofs(r.id());
        audit.write("CUSTOMER", r.customerId(), r.businessId(), "REDEMPTION_CODE_REISSUED", "Redemption", r.id().toString(), null);
        return code;
    }

    /** RESERVING → FAILED (definitive Loyalty rejection, nothing held). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean fail(Row r, String failureCode, Actor actor, @Nullable UUID actorId) {
        int updated = jdbc.update("""
                update redemptions set status = 'FAILED', failure_code = ?, closed_at = now(), next_attempt_at = null, version = version + 1
                where id = ? and status = 'RESERVING' and version = ?""", failureCode, r.id(), r.version());
        if (updated == 1) {
            transition(r.id(), "RESERVING", "FAILED", actor, actorId, failureCode);
            audit.write(actor.name(), actorId, r.businessId(), "REDEMPTION_FAILED", "Redemption", r.id().toString(), failureCode);
        }
        return updated == 1;
    }

    /** ISSUED or RESERVING → RELEASING; recovery releases the hold and then closes it as {@code target}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean startRelease(Row r, String target, Actor actor, @Nullable UUID actorId, String reason) {
        int updated = jdbc.update("""
                update redemptions set status = 'RELEASING', release_target = ?, next_attempt_at = now(), version = version + 1
                where id = ? and status = ? and version = ?""", target, r.id(), r.status(), r.version());
        if (updated == 1) {
            transition(r.id(), r.status(), "RELEASING", actor, actorId, reason);
            supersedeProofs(r.id());
        }
        return updated == 1;
    }

    /** RELEASING → EXPIRED | CANCELLED | FAILED once Loyalty confirmed the release; the linked wallet entry is freed. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finishRelease(Row r) {
        String target = r.releaseTarget() == null ? "CANCELLED" : r.releaseTarget();
        int updated = jdbc.update("""
                update redemptions set status = ?, closed_at = now(), next_attempt_at = null, version = version + 1,
                    failure_code = case when ? = 'FAILED' then coalesce(failure_code, 'RESERVATION_TIMEOUT') else failure_code end
                where id = ? and status = 'RELEASING' and version = ?""", target, target, r.id(), r.version());
        if (updated != 1) {
            return false;
        }
        transition(r.id(), "RELEASING", target, Actor.SYSTEM, null, "HOLD_RELEASED");
        freeUnlock(r);
        if ("EXPIRED".equals(target)) {
            notifications.create(r.customerId(), r.businessId(), "REDEMPTION_EXPIRED", r.rewardId(), r.id());
        }
        audit.write("SYSTEM", null, r.businessId(), "REDEMPTION_" + target, "Redemption", r.id().toString(), null);
        metrics.redemption(target);
        return true;
    }

    /** ISSUED → REDEEMING, consuming the staff member's proof, in the caller's transaction (ADR-009 step 2). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean startRedeem(Row r, UUID proofId, UUID staffId) {
        int proof = jdbc.update("update redemption_verifications set consumed_at = now() where id = ? and consumed_at is null and superseded_at is null",
                proofId);
        if (proof != 1) {
            return false;
        }
        int updated = jdbc.update("""
                update redemptions set status = 'REDEEMING', redeemed_by = ?, next_attempt_at = ?, version = version + 1
                where id = ? and status = 'ISSUED' and expires_at > now() and version = ?""", staffId, ts(now().plusSeconds(30)), r.id(), r.version());
        if (updated != 1) {
            return false;
        }
        transition(r.id(), "ISSUED", "REDEEMING", Actor.STAFF, staffId, "STAFF_CONFIRMED");
        audit.write("STAFF", staffId, r.businessId(), "REDEMPTION_REDEEMING", "Redemption", r.id().toString(), null);
        return true;
    }

    /** REDEEMING → REDEEMED: only called after Loyalty confirmed the permanent debit (ADR-008). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finishRedeem(Row r, UUID ledgerEntryId, Actor actor, String reason) {
        Instant now = now();
        int updated = jdbc.update("""
                update redemptions set status = 'REDEEMED', ledger_entry_id = ?, redeemed_at = ?, next_attempt_at = null, version = version + 1
                where id = ? and status = 'REDEEMING' and version = ?""", ledgerEntryId, ts(now), r.id(), r.version());
        if (updated != 1) {
            return false;
        }
        transition(r.id(), "REDEEMING", "REDEEMED", actor, actor == Actor.STAFF ? r.redeemedBy() : null, reason);
        jdbc.update("update reward_unlocks set status = 'REDEEMED', resolved_at = now() where redemption_id = ?", r.id());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("redemptionId", r.id().toString());
        payload.put("rewardId", r.rewardId().toString());
        payload.put("rewardVersionId", r.rewardVersionId().toString());
        payload.put("customerId", r.customerId().toString());
        payload.put("businessId", r.businessId().toString());
        payload.put("redeemedBy", String.valueOf(r.redeemedBy()));
        payload.put("ledgerEntryId", ledgerEntryId.toString());
        payload.put("loyaltyType", r.loyaltyType());
        payload.put("amount", r.amount());
        payload.put("redeemedAt", now.toString());
        outbox.append(MessagingConfig.TOPIC, r.customerId().toString(), "RewardRedeemed", 1, "Redemption", r.id(), r.businessId(), null, payload);
        notifications.create(r.customerId(), r.businessId(), "REWARD_REDEEMED", r.rewardId(), r.id());
        audit.write(actor.name(), actor == Actor.STAFF ? r.redeemedBy() : null, r.businessId(), "REDEMPTION_REDEEMED", "Redemption",
                r.id().toString(), null);
        metrics.redemption("REDEEMED");
        return true;
    }

    /** Any open state → NEEDS_REVIEW (should be unreachable; operator action required). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean needsReview(Row r, String reason) {
        int updated = jdbc.update("""
                update redemptions set status = 'NEEDS_REVIEW', failure_code = ?, next_attempt_at = null, version = version + 1
                where id = ? and status = ? and version = ?""", reason, r.id(), r.status(), r.version());
        if (updated == 1) {
            transition(r.id(), r.status(), "NEEDS_REVIEW", Actor.SYSTEM, null, reason);
            audit.write("SYSTEM", null, r.businessId(), "REDEMPTION_NEEDS_REVIEW", "Redemption", r.id().toString(), reason);
            metrics.alert("NEEDS_REVIEW");
            log.error("REDEMPTION_NEEDS_REVIEW redemptionId={} from={} reason={}", r.id(), r.status(), reason);
        }
        return updated == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void supersedeProofs(UUID redemptionId) {
        jdbc.update("update redemption_verifications set superseded_at = now() where redemption_id = ? and consumed_at is null and superseded_at is null",
                redemptionId);
    }

    // ------------------------------------------------------------------ helpers

    private void freeUnlock(Row r) {
        // Back to AVAILABLE, unless the reward has expired or been archived, or the balance no longer meets the requirement.
        jdbc.update("""
                update reward_unlocks u set redemption_id = null, resolved_at = case when x.next_status = 'AVAILABLE' then null else now() end,
                    status = x.next_status
                from (select case
                        when r.status = 'ARCHIVED' or (v.expires_at is not null and v.expires_at <= now()) then 'EXPIRED'
                        when coalesce(p.balance, 0) < v.required_balance then 'LAPSED'
                        else 'AVAILABLE' end as next_status
                      from rewards r join reward_versions v on v.id = r.current_version_id
                      left join loyalty_balance_projection p on p.customer_id = ? and p.business_id = r.business_id
                      where r.id = ?) x
                where u.redemption_id = ? and u.status = 'IN_REDEMPTION'""", r.customerId(), r.rewardId(), r.id());
    }

    private String freshCode(UUID businessId) {
        for (int i = 0; i < 5; i++) {
            String code = RedemptionCodes.generate(random);
            Boolean taken = jdbc.queryForObject("select exists (select 1 from redemptions where business_id = ? and code_lookup = ?)", Boolean.class,
                    businessId, RedemptionCodes.lookup(properties.codePepper(), businessId, code));
            if (!Boolean.TRUE.equals(taken)) {
                return code;
            }
        }
        throw new IllegalStateException("could not generate a unique redemption code");
    }

    void transition(UUID id, @Nullable String from, String to, Actor actor, @Nullable UUID actorId, @Nullable String reason) {
        jdbc.update("""
                insert into redemption_transitions (id, redemption_id, from_status, to_status, actor_type, actor_id, reason, at)
                values (?, ?, ?, ?, ?, ?, ?, clock_timestamp())""", UUID.randomUUID(), id, from, to, actor.name(), actorId, reason);
        metrics.redemption(to);
        log.info("Redemption transition redemptionId={} from={} to={} actor={} reason={}", id, from, to, actor, reason);
    }

    static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    static Row row(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("reward_id", UUID.class), rs.getObject("reward_version_id", UUID.class), rs.getString("loyalty_type"), rs.getInt("amount"),
                rs.getString("status"), rs.getString("release_target"), rs.getString("code_lookup") != null, rs.getObject("unlock_id", UUID.class),
                rs.getLong("version"), rs.getTimestamp("created_at").toInstant(), RewardService.instant(rs.getTimestamp("issued_at")),
                RewardService.instant(rs.getTimestamp("expires_at")), RewardService.instant(rs.getTimestamp("redeemed_at")),
                RewardService.instant(rs.getTimestamp("closed_at")), rs.getObject("redeemed_by", UUID.class), rs.getObject("ledger_entry_id", UUID.class),
                rs.getString("failure_code"), rs.getInt("attempts"));
    }
}
