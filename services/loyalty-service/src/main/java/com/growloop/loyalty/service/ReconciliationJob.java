package com.growloop.loyalty.service;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ledger/balance consistency check (ADR-010 §4; contracts/loyalty/README.md §4). It only REPORTS: it never edits ledger
 * rows or balances. Corrections are compensating ADJUSTMENT entries posted by an OWNER or MANAGER.
 */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final JdbcTemplate jdbc;
    private final LoyaltyMetrics metrics;
    private final AuditLog audit;

    ReconciliationJob(JdbcTemplate jdbc, LoyaltyMetrics metrics, AuditLog audit) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.audit = audit;
    }

    public record Mismatch(UUID accountId, UUID businessId, long balance, long ledgerSum, long lastSequence, long maxSequence, long entries) {
    }

    @EventListener(ApplicationReadyEvent.class)
    public void atStartup() {
        run();
    }

    @Scheduled(cron = "${growloop.loyalty.reconciliation-cron:0 0 * * * *}")
    @Transactional
    public List<Mismatch> run() {
        List<Mismatch> mismatches = jdbc.query("""
                select a.id, a.business_id, a.balance, coalesce(l.total, 0) as total, a.last_sequence, coalesce(l.max_seq, 0) as max_seq,
                       coalesce(l.n, 0) as n
                from loyalty_accounts a
                left join (select account_id, sum(delta) as total, max(account_sequence) as max_seq, count(*) as n
                           from loyalty_ledger group by account_id) l on l.account_id = a.id
                where a.balance <> coalesce(l.total, 0) or a.last_sequence <> coalesce(l.max_seq, 0) or coalesce(l.n, 0) <> coalesce(l.max_seq, 0)""",
                (rs, i) -> new Mismatch(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getLong(7)));
        for (Mismatch m : mismatches) {
            log.error("RECONCILIATION_MISMATCH accountId={} balance={} ledgerSum={} lastSequence={} maxSequence={} entries={}", m.accountId(),
                    m.balance(), m.ledgerSum(), m.lastSequence(), m.maxSequence(), m.entries());
            audit.system(m.businessId(), "RECONCILIATION_MISMATCH", "LoyaltyAccount", m.accountId().toString(),
                    "balance " + m.balance() + " vs ledger " + m.ledgerSum());
        }
        // Phase 5 (ADR-008): held_total must equal the open holds; holds HELD for more than 24 hours are alerted, never released.
        List<Mismatch> heldMismatches = jdbc.query("""
                select a.id, a.business_id, a.held_total, coalesce(h.total, 0) from loyalty_accounts a
                left join (select account_id, sum(amount) as total from loyalty_holds where status = 'HELD' group by account_id) h
                       on h.account_id = a.id
                where a.held_total <> coalesce(h.total, 0)""",
                (rs, i) -> new Mismatch(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getLong(4), 0, 0, 0));
        for (Mismatch m : heldMismatches) {
            log.error("RECONCILIATION_MISMATCH accountId={} heldTotal={} openHolds={}", m.accountId(), m.balance(), m.ledgerSum());
            audit.system(m.businessId(), "RECONCILIATION_MISMATCH", "LoyaltyAccount", m.accountId().toString(),
                    "held_total " + m.balance() + " vs open holds " + m.ledgerSum());
        }
        List<UUID> stale = jdbc.queryForList("select hold_id from loyalty_holds where status = 'HELD' and created_at < now() - interval '24 hours'",
                UUID.class);
        if (!stale.isEmpty()) {
            log.error("STALE_HOLDS count={} holdIds={}", stale.size(), stale.subList(0, Math.min(20, stale.size())));
            metrics.staleHolds(stale.size());
        }
        // V4: ledger entries must reference an existing program version (the foreign key was replaced by this check).
        List<Mismatch> orphans = jdbc.query("""
                select l.account_id, l.business_id, count(*) from loyalty_ledger l
                where not exists (select 1 from program_versions v where v.id = l.program_version_id)
                group by l.account_id, l.business_id""",
                (rs, i) -> new Mismatch(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), 0, 0, 0, 0, rs.getLong(3)));
        for (Mismatch m : orphans) {
            log.error("RECONCILIATION_MISMATCH accountId={} entriesWithoutProgramVersion={}", m.accountId(), m.entries());
            audit.system(m.businessId(), "RECONCILIATION_MISMATCH", "LoyaltyAccount", m.accountId().toString(),
                    m.entries() + " ledger entries reference a missing program version");
        }
        int total = mismatches.size() + heldMismatches.size() + orphans.size();
        if (total > 0) {
            metrics.reconciliationMismatches(total);
        } else {
            log.info("Loyalty reconciliation: all accounts match their ledger and open holds");
        }
        List<Mismatch> all = new java.util.ArrayList<>(mismatches);
        all.addAll(heldMismatches);
        all.addAll(orphans);
        return all;
    }
}
