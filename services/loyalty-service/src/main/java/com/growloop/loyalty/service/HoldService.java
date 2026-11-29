package com.growloop.loyalty.service;

import com.growloop.loyalty.api.Dtos.LedgerEntry;
import com.growloop.loyalty.domain.LoyaltyType;
import com.growloop.loyalty.service.ProgramService.ProgramRow;
import com.growloop.platform.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Redemption holds (ADR-008; contracts/loyalty/README.md §5). Every call is idempotent on holdId (= the Rewards
 * redemptionId) and runs in one transaction with the account row locked, so concurrent holds can never over-commit the
 * available balance and a hold is consumed at most once. Loyalty never releases or expires holds by itself.
 */
@Service
public class HoldService {

    private static final Logger log = LoggerFactory.getLogger(HoldService.class);

    private final JdbcTemplate jdbc;
    private final LedgerService ledger;
    private final ProgramService programs;
    private final LoyaltyMetrics metrics;

    HoldService(JdbcTemplate jdbc, LedgerService ledger, ProgramService programs, LoyaltyMetrics metrics) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.programs = programs;
        this.metrics = metrics;
    }

    public record HoldRow(UUID holdId, @Nullable UUID accountId, @Nullable UUID businessId, @Nullable UUID customerId,
            @Nullable LoyaltyType type, @Nullable Long amount, String status, boolean tombstone, @Nullable UUID ledgerEntryId,
            Instant createdAt, @Nullable Instant resolvedAt) {
    }

    /** A hold with the account's available balance right after the call. */
    public record HoldResult(HoldRow hold, long availableBalanceAfter, boolean created) {
    }

    public record CreateHold(UUID holdId, UUID customerId, UUID businessId, LoyaltyType type, long amount) {
    }

    @Transactional
    public HoldResult create(CreateHold request) {
        Optional<HoldRow> existing = find(request.holdId(), false);
        if (existing.isPresent()) {
            return replay(existing.get(), request);
        }
        ProgramRow program = programs.activatedProgram(request.businessId())
                .orElseThrow(() -> accountNotFound());
        if (program.type() != request.type()) {
            metrics.hold("create", "LOYALTY_TYPE_MISMATCH");
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LOYALTY_TYPE_MISMATCH", "Loyalty type mismatch",
                    "The business's loyalty program uses " + program.type() + ".");
        }
        List<LedgerService.AccountRow> accounts = jdbc.query(
                "select * from loyalty_accounts where business_id = ? and customer_id = ? and program_id = ? for update", LedgerService::account,
                request.businessId(), request.customerId(), program.id());
        if (accounts.isEmpty()) {
            throw accountNotFound();
        }
        LedgerService.AccountRow account = accounts.getFirst();
        // Re-check under the account lock: a concurrent create for the same holdId and customer is serialized here.
        existing = find(request.holdId(), false);
        if (existing.isPresent()) {
            return replay(existing.get(), request);
        }
        long available = account.balance() - account.heldTotal();
        if (available < request.amount()) {
            metrics.hold("create", "INSUFFICIENT_AVAILABLE_BALANCE");
            throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_AVAILABLE_BALANCE", "Not enough balance",
                    "The available balance (" + available + ") is lower than " + request.amount() + ".");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        int inserted = jdbc.update("""
                insert into loyalty_holds (hold_id, account_id, business_id, customer_id, loyalty_type, amount, status, created_at)
                values (?, ?, ?, ?, ?, ?, 'HELD', ?) on conflict (hold_id) do nothing""", request.holdId(), account.id(), request.businessId(),
                request.customerId(), request.type().name(), request.amount(), Timestamp.from(now));
        if (inserted == 0) {
            // Another customer's create or a release tombstone with this holdId committed first.
            return replay(find(request.holdId(), false).orElseThrow(), request);
        }
        jdbc.update("update loyalty_accounts set held_total = held_total + ?, updated_at = now() where id = ?", request.amount(), account.id());
        metrics.hold("create", "HELD");
        log.info("Hold created holdId={} accountId={} amount={}", request.holdId(), account.id(), request.amount());
        return new HoldResult(find(request.holdId(), false).orElseThrow(), available - request.amount(), true);
    }

    @Transactional(readOnly = true)
    public Optional<HoldResult> get(UUID holdId) {
        return find(holdId, false).map(h -> new HoldResult(h, available(h), false));
    }

    @Transactional
    public HoldResult consume(UUID holdId) {
        HoldRow hold = find(holdId, true).orElseThrow(() -> {
            metrics.hold("consume", "HOLD_NOT_FOUND");
            return new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "Hold not found", "No hold exists with this holdId.");
        });
        switch (hold.status()) {
            case "CONSUMED" -> {
                metrics.hold("consume", "REPLAYED");
                return new HoldResult(hold, available(hold), false);
            }
            case "RELEASED" -> {
                metrics.hold("consume", "HOLD_RELEASED");
                throw released();
            }
            default -> {
            }
        }
        ProgramRow program = jdbc.query("select * from loyalty_programs where id = (select program_id from loyalty_accounts where id = ?)",
                ProgramService::programRow, hold.accountId()).getFirst();
        LedgerEntry entry = ledger.post(new LedgerService.Posting(hold.businessId(), hold.customerId(), program.id(), program.currentVersionId(),
                hold.type(), "REDEEM", -hold.amount(), "REDEMPTION_HOLD", holdId, null, null, null, null));
        jdbc.update("update loyalty_accounts set held_total = held_total - ? where id = ?", hold.amount(), hold.accountId());
        jdbc.update("update loyalty_holds set status = 'CONSUMED', ledger_entry_id = ?, resolved_at = ? where hold_id = ?", entry.entryId(),
                Timestamp.from(entry.createdAt()), holdId);
        metrics.hold("consume", "CONSUMED");
        log.info("Hold consumed holdId={} ledgerEntryId={} amount={}", holdId, entry.entryId(), hold.amount());
        HoldRow consumed = find(holdId, false).orElseThrow();
        return new HoldResult(consumed, available(consumed), false);
    }

    @Transactional
    public HoldResult release(UUID holdId) {
        Optional<HoldRow> found = find(holdId, true);
        if (found.isEmpty()) {
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            int inserted = jdbc.update("""
                    insert into loyalty_holds (hold_id, status, tombstone, created_at, resolved_at) values (?, 'RELEASED', true, ?, ?)
                    on conflict (hold_id) do nothing""", holdId, Timestamp.from(now), Timestamp.from(now));
            if (inserted == 1) {
                metrics.hold("release", "TOMBSTONE");
                log.info("Hold release tombstone recorded holdId={}", holdId);
                return new HoldResult(find(holdId, false).orElseThrow(), 0, true);
            }
            found = find(holdId, true);
        }
        HoldRow hold = found.orElseThrow();
        switch (hold.status()) {
            case "RELEASED" -> {
                metrics.hold("release", "REPLAYED");
                return new HoldResult(hold, available(hold), false);
            }
            case "CONSUMED" -> {
                metrics.hold("release", "HOLD_CONSUMED");
                throw new ApiException(HttpStatus.CONFLICT, "HOLD_CONSUMED", "Hold already consumed",
                        "This hold was consumed by a redemption and cannot be released.");
            }
            default -> {
            }
        }
        jdbc.queryForList("select id from loyalty_accounts where id = ? for update", UUID.class, hold.accountId());
        jdbc.update("update loyalty_accounts set held_total = held_total - ?, updated_at = now() where id = ?", hold.amount(), hold.accountId());
        jdbc.update("update loyalty_holds set status = 'RELEASED', resolved_at = now() where hold_id = ?", holdId);
        metrics.hold("release", "RELEASED");
        log.info("Hold released holdId={} amount={}", holdId, hold.amount());
        HoldRow released = find(holdId, false).orElseThrow();
        return new HoldResult(released, available(released), false);
    }

    // ------------------------------------------------------------------ helpers

    private HoldResult replay(HoldRow hold, CreateHold request) {
        if (hold.tombstone() || "RELEASED".equals(hold.status())) {
            metrics.hold("create", "HOLD_RELEASED");
            throw released();
        }
        if (!request.customerId().equals(hold.customerId()) || !request.businessId().equals(hold.businessId()) || request.type() != hold.type()
                || hold.amount() == null || request.amount() != hold.amount()) {
            metrics.hold("create", "IDEMPOTENCY_MISMATCH");
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_MISMATCH", "Hold parameters differ",
                    "A hold with this holdId already exists with different parameters.");
        }
        metrics.hold("create", "REPLAYED");
        return new HoldResult(hold, available(hold), false);
    }

    private long available(HoldRow hold) {
        if (hold.accountId() == null) {
            return 0;
        }
        Long value = jdbc.queryForObject("select balance - held_total from loyalty_accounts where id = ?", Long.class, hold.accountId());
        return value == null ? 0 : value;
    }

    private Optional<HoldRow> find(UUID holdId, boolean lock) {
        return jdbc.query("select * from loyalty_holds where hold_id = ?" + (lock ? " for update" : ""), HoldService::row, holdId).stream()
                .findFirst();
    }

    private static ApiException accountNotFound() {
        return new ApiException(HttpStatus.CONFLICT, "LOYALTY_ACCOUNT_NOT_FOUND", "No loyalty account",
                "The customer has no loyalty account at this business.");
    }

    private static ApiException released() {
        return new ApiException(HttpStatus.CONFLICT, "HOLD_RELEASED", "Hold released", "This hold was released and cannot be used.");
    }

    static HoldRow row(ResultSet rs, int i) throws SQLException {
        String type = rs.getString("loyalty_type");
        long amount = rs.getLong("amount");
        boolean amountNull = rs.wasNull();
        Timestamp resolved = rs.getTimestamp("resolved_at");
        return new HoldRow(rs.getObject("hold_id", UUID.class), rs.getObject("account_id", UUID.class), rs.getObject("business_id", UUID.class),
                rs.getObject("customer_id", UUID.class), type == null ? null : LoyaltyType.valueOf(type), amountNull ? null : amount,
                rs.getString("status"), rs.getBoolean("tombstone"), rs.getObject("ledger_entry_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), resolved == null ? null : resolved.toInstant());
    }
}
