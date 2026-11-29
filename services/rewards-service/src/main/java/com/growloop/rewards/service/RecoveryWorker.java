package com.growloop.rewards.service;

import com.growloop.rewards.config.RewardsProperties;
import com.growloop.rewards.service.LoyaltyClient.Result;
import com.growloop.rewards.service.RedemptionStore.Actor;
import com.growloop.rewards.service.RedemptionStore.Row;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recovery worker and expiry job (ADR-008; contracts/rewards/README.md §5). Safe to run repeatedly and concurrently:
 * <ul>
 *   <li>rows are leased with {@code FOR UPDATE SKIP LOCKED} (next_attempt_at moved forward), so two workers never handle
 *       the same redemption at the same time;</li>
 *   <li>before retrying anything it reads the hold's state in Loyalty, so a lost response is never repeated blindly;</li>
 *   <li>every Loyalty call is idempotent on holdId, and every state change is conditional (status, version).</li>
 * </ul>
 * A timeout is never treated as a failure: the row keeps its state and is retried with backoff (5 s × 2ⁿ, jittered,
 * capped at 5 min). Every attempt is stored in recovery_attempts.
 */
@Component
public class RecoveryWorker {

    private static final Logger log = LoggerFactory.getLogger(RecoveryWorker.class);
    private static final Duration LEASE = Duration.ofSeconds(60);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final RedemptionStore store;
    private final LoyaltyClient loyalty;
    private final RewardsMetrics metrics;
    private final RewardsProperties properties;

    RecoveryWorker(JdbcTemplate jdbc, TransactionTemplate tx, RedemptionStore store, LoyaltyClient loyalty, RewardsMetrics metrics,
            RewardsProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.store = store;
        this.loyalty = loyalty;
        this.metrics = metrics;
        this.properties = properties;
    }

    /** One pass: lease due rows, process each, refresh gauges. Returns the number processed. */
    public int runOnce() {
        List<UUID> due = tx.execute(s -> jdbc.queryForList("""
                update redemptions set next_attempt_at = now() + make_interval(secs => ?)
                where id in (select id from redemptions where status in ('RESERVING', 'REDEEMING', 'RELEASING') and next_attempt_at <= now()
                             order by next_attempt_at limit 20 for update skip locked)
                returning id""", UUID.class, (double) LEASE.toSeconds()));
        for (UUID id : due) {
            try {
                process(id);
            } catch (RuntimeException e) {
                log.error("Recovery failed redemptionId={} error={}", id, e.getClass().getSimpleName());
                record(id, "?", "ERROR", e.getClass().getSimpleName());
                backoff(id);
            }
        }
        refreshGauges();
        return due.size();
    }

    @Scheduled(fixedDelayString = "${growloop.rewards.recovery.delay:2s}", initialDelayString = "${growloop.rewards.recovery.delay:2s}")
    void scheduled() {
        runOnce();
    }

    /** Resolves one redemption as far as Loyalty's current answers allow. */
    public void process(UUID id) {
        Row r = store.find(id).orElseThrow();
        switch (r.status()) {
            case "RESERVING" -> reserving(r);
            case "REDEEMING" -> redeeming(r);
            case "RELEASING" -> releasing(r);
            default -> {
                // already resolved by another path
            }
        }
    }

    private void reserving(Row r) {
        if (r.createdAt().isBefore(Instant.now().minus(properties.reservingGiveUp()))) {
            // Give up: release first (tombstones an unknown hold), then FAILED.
            boolean started = Boolean.TRUE.equals(tx.execute(s -> store.lock(r.id()).filter(x -> "RESERVING".equals(x.status()))
                    .map(x -> store.startRelease(x, "FAILED", Actor.SYSTEM, null, "RESERVATION_TIMEOUT")).orElse(false)));
            record(r.id(), "RESERVING", "GIVE_UP", started ? "RELEASING" : "SKIPPED");
            if (started) {
                releasing(store.find(r.id()).orElseThrow());
            }
            return;
        }
        Result hold = loyalty.getHold(r.id());
        if (!hold.isOk()) {
            record(r.id(), "RESERVING", "GET_HOLD", "UNKNOWN");
            backoff(r.id());
            return;
        }
        switch (hold.status()) {
            case "HELD" -> issue(r, "RECOVERY_HOLD_FOUND");
            case "NONE" -> {
                Result created = loyalty.createHold(r.id(), r.customerId(), r.businessId(), r.loyaltyType(), r.amount());
                if (created.isOk()) {
                    issue(r, "RECOVERY_HOLD_CREATED");
                } else if (created.isRejected()) {
                    tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> "RESERVING".equals(x.status()))
                            .ifPresent(x -> store.fail(x, created.code(), Actor.SYSTEM, null)));
                    record(r.id(), "RESERVING", "CREATE_HOLD", "REJECTED_" + created.code());
                } else {
                    record(r.id(), "RESERVING", "CREATE_HOLD", "UNKNOWN");
                    backoff(r.id());
                }
            }
            case "RELEASED" -> {
                tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> "RESERVING".equals(x.status()))
                        .ifPresent(x -> store.fail(x, "HOLD_RELEASED", Actor.SYSTEM, null)));
                record(r.id(), "RESERVING", "GET_HOLD", "RELEASED");
            }
            default -> review(r, "RESERVING", "HOLD_" + hold.status());
        }
    }

    private void issue(Row r, String reason) {
        tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> "RESERVING".equals(x.status()))
                .ifPresent(x -> store.issue(x, false, Actor.SYSTEM, null, reason)));
        record(r.id(), "RESERVING", "ISSUE", reason);
    }

    private void redeeming(Row r) {
        if (r.createdAt().isBefore(Instant.now().minus(properties.alertAge())) && r.attempts() > 0) {
            metrics.alert("REDEEMING_STUCK");
            log.error("REDEMPTION_STUCK redemptionId={} status=REDEEMING attempts={}", r.id(), r.attempts());
        }
        Result hold = loyalty.getHold(r.id());
        if (!hold.isOk()) {
            record(r.id(), "REDEEMING", "GET_HOLD", "UNKNOWN");
            backoff(r.id());
            return;
        }
        switch (hold.status()) {
            case "CONSUMED" -> finishRedeem(r, hold, "RECOVERY_DEBIT_FOUND"); // the earlier response was lost: no second debit
            case "HELD" -> {
                Result consumed = loyalty.consume(r.id());
                if (consumed.isOk()) {
                    finishRedeem(r, consumed, "RECOVERY_DEBIT_CONFIRMED");
                } else if (consumed.isRejected()) {
                    review(r, "REDEEMING", "CONSUME_" + consumed.code());
                } else {
                    record(r.id(), "REDEEMING", "CONSUME", "UNKNOWN");
                    backoff(r.id());
                }
            }
            default -> review(r, "REDEEMING", "HOLD_" + hold.status());
        }
    }

    private void finishRedeem(Row r, Result hold, String reason) {
        JsonPath body = new JsonPath(hold);
        UUID ledgerEntryId = UUID.fromString(body.ledgerEntryId());
        tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> "REDEEMING".equals(x.status()))
                .ifPresent(x -> store.finishRedeem(x, ledgerEntryId, Actor.SYSTEM, reason)));
        record(r.id(), "REDEEMING", "FINISH", reason);
    }

    private void releasing(Row r) {
        Result released = loyalty.release(r.id());
        if (released.isOk()) {
            tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> "RELEASING".equals(x.status())).ifPresent(store::finishRelease));
            record(r.id(), "RELEASING", "RELEASE", "RELEASED");
        } else if (released.isRejected()) {
            review(r, "RELEASING", "RELEASE_" + released.code());
        } else {
            if (r.createdAt().isBefore(Instant.now().minus(properties.alertAge())) && r.attempts() > 0) {
                metrics.alert("RELEASING_STUCK");
                log.error("REDEMPTION_STUCK redemptionId={} status=RELEASING attempts={}", r.id(), r.attempts());
            }
            record(r.id(), "RELEASING", "RELEASE", "UNKNOWN");
            backoff(r.id());
        }
    }

    private void review(Row r, String status, String reason) {
        tx.executeWithoutResult(s -> store.lock(r.id()).filter(x -> status.equals(x.status())).ifPresent(x -> store.needsReview(x, reason)));
        record(r.id(), status, "REVIEW", reason);
    }

    private void backoff(UUID id) {
        Integer attempts = jdbc.queryForObject("update redemptions set attempts = attempts + 1 where id = ? returning attempts", Integer.class, id);
        int n = attempts == null ? 1 : attempts;
        long seconds = Math.min(300, 5L << Math.min(n - 1, 6));
        double jittered = seconds * (0.8 + ThreadLocalRandom.current().nextDouble() * 0.4);
        jdbc.update("update redemptions set next_attempt_at = now() + make_interval(secs => ?) where id = ? and status in ('RESERVING', 'REDEEMING', 'RELEASING')",
                jittered, id);
    }

    private void record(UUID id, String status, String action, String result) {
        jdbc.update("insert into recovery_attempts (id, redemption_id, status, action, result, at) values (?, ?, ?, ?, ?, now())", UUID.randomUUID(),
                id, status, action, result.length() > 60 ? result.substring(0, 60) : result);
        metrics.recovery(action, result.startsWith("REJECTED") ? "REJECTED" : result);
        log.info("Recovery redemptionId={} status={} action={} result={}", id, status, action, result);
    }

    // ------------------------------------------------------------------ expiry job

    /** ISSUED past expiresAt → RELEASING (target EXPIRED); unused wallet entries of expired rewards → EXPIRED. */
    @Scheduled(fixedDelayString = "${growloop.rewards.expiry.delay:30s}", initialDelayString = "${growloop.rewards.expiry.delay:30s}")
    public int expire() {
        List<UUID> expired = jdbc.queryForList("select id from redemptions where status = 'ISSUED' and expires_at <= now() limit 200", UUID.class);
        int moved = 0;
        for (UUID id : expired) {
            Boolean started = tx.execute(s -> store.lock(id).filter(x -> "ISSUED".equals(x.status()))
                    .map(x -> store.startRelease(x, "EXPIRED", Actor.SYSTEM, null, "CODE_EXPIRED")).orElse(false));
            if (Boolean.TRUE.equals(started)) {
                moved++;
            }
        }
        jdbc.update("""
                update reward_unlocks u set status = 'EXPIRED', resolved_at = now()
                from rewards r join reward_versions v on v.id = r.current_version_id
                where u.reward_id = r.id and u.status = 'AVAILABLE' and v.expires_at is not null and v.expires_at <= now()""");
        return moved;
    }

    private void refreshGauges() {
        for (String status : RewardsMetrics.OPEN_STATES) {
            Map<String, Object> m = jdbc.queryForMap("""
                    select count(*) as n, coalesce(extract(epoch from now() - min(created_at)), 0) as age from redemptions where status = ?""", status);
            metrics.setOpen(status, ((Number) m.get("n")).longValue(), ((Number) m.get("age")).longValue());
        }
    }

    /** Reads ledgerEntryId from a hold, or from a HoldStatusView ({@code hold.ledgerEntryId}). */
    private record JsonPath(Result result) {
        String ledgerEntryId() {
            var body = result.body();
            if (body == null) {
                throw new IllegalStateException("empty hold response");
            }
            String direct = body.path("ledgerEntryId").asString("");
            return direct.isEmpty() ? body.path("hold").path("ledgerEntryId").asString() : direct;
        }
    }
}
