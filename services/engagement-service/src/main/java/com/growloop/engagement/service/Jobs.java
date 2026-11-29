package com.growloop.engagement.service;

import com.growloop.engagement.config.EngagementProperties;
import com.growloop.engagement.service.LoyaltyClient.Result;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background work (contracts/engagement/README.md §6, E6, E11):
 * <ul>
 *   <li>outcomes: PENDING bonuses are posted to Loyalty (idempotent on the completionId); an unknown answer reads the
 *       bonus state before retrying with backoff; a definitive rejection is FAILED and audited;</li>
 *   <li>end job: missions and challenges end 24 hours after endsAt (grace for late events);</li>
 *   <li>re-evaluation requests (settings change, resume): every known customer of the business is re-evaluated;</li>
 *   <li>reconciliation: derived progress and current streaks are recomputed from facts; corrections are counted and
 *       audited by the evaluator's normal path; completions and achievements are never removed.</li>
 * </ul>
 * Every unit of work locks its rows ({@code FOR UPDATE SKIP LOCKED} or the customer row), so concurrent runs are safe.
 */
@Component
public class Jobs {

    private static final Logger log = LoggerFactory.getLogger(Jobs.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final LoyaltyClient loyalty;
    private final Evaluator evaluator;
    private final AuditLog audit;
    private final EngagementMetrics metrics;
    private final EngagementProperties properties;

    Jobs(JdbcTemplate jdbc, TransactionTemplate tx, LoyaltyClient loyalty, Evaluator evaluator, AuditLog audit, EngagementMetrics metrics,
            EngagementProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.loyalty = loyalty;
        this.evaluator = evaluator;
        this.audit = audit;
        this.metrics = metrics;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${growloop.engagement.jobs-delay:5s}", initialDelayString = "${growloop.engagement.jobs-delay:5s}")
    void scheduled() {
        grantOutcomes();
        endExpired();
        processReevaluations();
    }

    @Scheduled(cron = "${growloop.engagement.reconciliation-cron:0 15 * * * *}")
    void hourly() {
        reconcile();
    }

    @EventListener(ApplicationReadyEvent.class)
    void atStartup() {
        reconcile();
    }

    // ------------------------------------------------------------------ outcomes (E11)

    public int grantOutcomes() {
        List<UUID> due = tx.execute(s -> jdbc.queryForList("""
                update outcomes set next_attempt_at = now() + interval '60 seconds'
                where completion_id in (select completion_id from outcomes where status = 'PENDING' and next_attempt_at <= now()
                                        order by next_attempt_at limit 20 for update skip locked)
                returning completion_id""", UUID.class));
        for (UUID id : due) {
            Map<String, Object> o = jdbc.queryForMap("select * from outcomes where completion_id = ?", id);
            if (!"PENDING".equals(o.get("status"))) {
                continue;
            }
            Result r = ((Number) o.get("attempts")).intValue() > 0 ? loyalty.getBonus(id) : null;
            if (r != null && r.isOk() && "POSTED".equals(r.status())) {
                granted(id, r.body().path("bonus").path("ledgerEntryId").asString());
                continue;
            }
            Result posted = loyalty.postBonus(id, (UUID) o.get("customer_id"), (UUID) o.get("business_id"), (String) o.get("loyalty_type"),
                    ((Number) o.get("amount")).longValue(), (String) o.get("reason"));
            if (posted.isOk() && posted.body() != null) {
                granted(id, posted.body().path("ledgerEntryId").asString());
            } else if (posted.isRejected()) {
                jdbc.update("update outcomes set status = 'FAILED', failure_code = ?, resolved_at = now(), attempts = attempts + 1 where completion_id = ? and status = 'PENDING'",
                        posted.code(), id);
                audit.system((UUID) o.get("business_id"), "ENGAGEMENT_OUTCOME_FAILED", "Completion", id.toString(), posted.code());
                metrics.outcome("FAILED");
                log.error("ENGAGEMENT_OUTCOME_FAILED completionId={} code={}", id, posted.code());
            } else {
                Integer attempts = jdbc.queryForObject("update outcomes set attempts = attempts + 1 where completion_id = ? returning attempts", Integer.class, id);
                long seconds = Math.min(300, 5L << Math.min((attempts == null ? 1 : attempts) - 1, 6));
                jdbc.update("update outcomes set next_attempt_at = now() + make_interval(secs => ?) where completion_id = ? and status = 'PENDING'",
                        seconds * (0.8 + ThreadLocalRandom.current().nextDouble() * 0.4), id);
                metrics.outcome("UNKNOWN");
            }
        }
        return due.size();
    }

    private void granted(UUID completionId, String ledgerEntryId) {
        int updated = jdbc.update("""
                update outcomes set status = 'GRANTED', ledger_entry_id = ?, resolved_at = now(), attempts = attempts + 1
                where completion_id = ? and status = 'PENDING'""", UUID.fromString(ledgerEntryId), completionId);
        if (updated == 1) {
            metrics.outcome("GRANTED");
            log.info("Engagement bonus granted completionId={} ledgerEntryId={}", completionId, ledgerEntryId);
        }
    }

    // ------------------------------------------------------------------ end job (E6)

    public int endExpired() {
        Timestamp cutoff = Timestamp.from(Instant.now().minus(properties.endGrace()));
        List<Map<String, Object>> ended = jdbc.queryForList("""
                update missions set status = 'ENDED', etag_version = etag_version + 1, updated_at = now()
                where status in ('ACTIVE', 'PAUSED') and ends_at is not null and ends_at < ? returning id, business_id""", cutoff);
        List<Map<String, Object>> endedChallenges = jdbc.queryForList("""
                update challenges set status = 'ENDED', etag_version = etag_version + 1, updated_at = now()
                where status = 'ACTIVE' and ends_at is not null and ends_at < ? returning id, business_id""", cutoff);
        for (Map<String, Object> m : ended) {
            audit.system((UUID) m.get("business_id"), "MISSION_ENDED", "Mission", m.get("id").toString(), "end date plus grace period passed");
        }
        for (Map<String, Object> c : endedChallenges) {
            audit.system((UUID) c.get("business_id"), "CHALLENGE_ENDED", "Challenge", c.get("id").toString(), "end date plus grace period passed");
        }
        return ended.size() + endedChallenges.size();
    }

    // ------------------------------------------------------------------ re-evaluation and reconciliation

    public int processReevaluations() {
        List<Map<String, Object>> requests = jdbc.queryForList("select business_id, source_type, requested_at from reevaluation_requests order by requested_at limit 5");
        int customers = 0;
        for (Map<String, Object> r : requests) {
            UUID businessId = (UUID) r.get("business_id");
            customers += reevaluateBusiness(businessId, (String) r.get("source_type"));
            jdbc.update("delete from reevaluation_requests where business_id = ? and requested_at = ?", businessId, r.get("requested_at"));
        }
        return customers;
    }

    /** Recomputes every known customer of every business; returns how many customer evaluations changed something. */
    public int reconcile() {
        int changed = 0;
        for (UUID businessId : jdbc.queryForList("select distinct business_id from visit_purchases", UUID.class)) {
            changed += reevaluateBusiness(businessId, "RECONCILIATION");
        }
        if (changed > 0) {
            metrics.reconciliationCorrections(changed);
            log.warn("ENGAGEMENT_RECONCILED customersCorrected={}", changed);
        } else {
            log.info("Engagement reconciliation: derived progress and streaks match the facts");
        }
        return changed;
    }

    private int reevaluateBusiness(UUID businessId, String sourceType) {
        int changed = 0;
        for (UUID customerId : jdbc.queryForList("""
                select distinct customer_id from visit_purchases where business_id = ?
                union select customer_id from mission_participations where business_id = ?""", UUID.class, businessId, businessId)) {
            Evaluator.Result r = tx.execute(s -> evaluator.evaluate(customerId, businessId, sourceType, null));
            if (r != null && !"NO_CHANGE".equals(r.outcome())) {
                changed++;
                if ("RECONCILIATION".equals(sourceType)) {
                    audit.system(businessId, "ENGAGEMENT_RECONCILED", "Customer", customerId.toString(), r.outcome());
                }
            }
        }
        return changed;
    }
}
