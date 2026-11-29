package com.growloop.loyalty.service;

import com.growloop.loyalty.api.Dtos.LedgerEntry;
import com.growloop.loyalty.domain.LoyaltyType;
import com.growloop.loyalty.service.ProgramService.ProgramRow;
import com.growloop.platform.web.ApiException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mission and challenge bonuses (ADR-015 G12; contracts/loyalty/README.md §6). Idempotent on bonusId: the account row is
 * locked before the existing-entry check, so two requests for one bonus serialize, and the ledger allows one BONUS entry
 * per bonusId. The entry and LoyaltyBonusAwarded are written in one transaction by {@link LedgerService}.
 */
@Service
public class BonusService {

    private static final Logger log = LoggerFactory.getLogger(BonusService.class);

    private final LedgerService ledger;
    private final ProgramService programs;
    private final LoyaltyMetrics metrics;

    BonusService(LedgerService ledger, ProgramService programs, LoyaltyMetrics metrics) {
        this.ledger = ledger;
        this.programs = programs;
        this.metrics = metrics;
    }

    public record Bonus(LedgerEntry entry, UUID businessId, boolean created) {
    }

    public record BonusRequest(UUID bonusId, UUID customerId, UUID businessId, LoyaltyType type, long amount, String reason) {
    }

    @Transactional
    public Bonus post(BonusRequest r) {
        Optional<Bonus> existing = find(r.bonusId());
        if (existing.isPresent()) {
            return replay(existing.get(), r);
        }
        ProgramRow program = programs.activatedProgram(r.businessId()).orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                "NO_LOYALTY_PROGRAM", "No loyalty program", "The business has never activated a loyalty program."));
        if (program.type() != r.type()) {
            metrics.bonus("LOYALTY_TYPE_MISMATCH");
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LOYALTY_TYPE_MISMATCH", "Loyalty type mismatch",
                    "The business's loyalty program uses " + program.type() + ".");
        }
        ledger.lockAccount(r.businessId(), r.customerId(), program.id(), program.type());
        existing = find(r.bonusId());
        if (existing.isPresent()) {
            return replay(existing.get(), r);
        }
        LedgerEntry entry = ledger.post(new LedgerService.Posting(r.businessId(), r.customerId(), program.id(), program.currentVersionId(), r.type(),
                "BONUS", r.amount(), "ENGAGEMENT", r.bonusId(), r.reason(), null, null, null));
        metrics.bonus("POSTED");
        log.info("Bonus posted bonusId={} ledgerEntryId={} amount={}", r.bonusId(), entry.entryId(), r.amount());
        return new Bonus(entry, r.businessId(), true);
    }

    @Transactional(readOnly = true)
    public Optional<Bonus> find(UUID bonusId) {
        List<LedgerEntry> entries = ledger.entries("entry_type = 'BONUS' and source_id = ?", bonusId);
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        LedgerEntry e = entries.getFirst();
        return Optional.of(new Bonus(e, ledger.businessOf(e.accountId()), false));
    }

    private Bonus replay(Bonus b, BonusRequest r) {
        LedgerEntry e = b.entry();
        if (!e.customerId().equals(r.customerId()) || !b.businessId().equals(r.businessId()) || !e.loyaltyType().equals(r.type().name())
                || e.delta() != r.amount()) {
            metrics.bonus("IDEMPOTENCY_MISMATCH");
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_MISMATCH", "Bonus parameters differ",
                    "A bonus with this bonusId already exists with different parameters.");
        }
        metrics.bonus("REPLAYED");
        return b;
    }
}
