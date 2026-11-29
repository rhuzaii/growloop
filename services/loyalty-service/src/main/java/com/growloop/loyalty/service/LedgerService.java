package com.growloop.loyalty.service;

import com.growloop.loyalty.api.Dtos.LedgerEntry;
import com.growloop.loyalty.config.MessagingConfig;
import com.growloop.loyalty.domain.LoyaltyType;
import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.web.CorrelationId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only writer of balances (ADR-010 §4). Posting an entry locks the account row, appends the ledger row with the next
 * account sequence, updates balance and last_sequence, and writes the matching Loyalty* event to the outbox, all in the
 * caller's transaction. There is no other way to change a balance.
 */
@Service
public class LedgerService {

    public static final String COLUMNS = """
            id, account_id, customer_id, program_id, program_version_id, loyalty_type, entry_type, delta, balance_after, account_sequence,
            source_type, source_id, reason, actor_id, created_at""";
    private static final Map<String, String> EVENT_TYPES = Map.of("EARN", "LoyaltyAwarded", "REVERSAL", "LoyaltyReversed",
            "ADJUSTMENT", "LoyaltyAdjusted", "REDEEM", "LoyaltyRedeemed", "BONUS",
            "LoyaltyBonusAwarded");

    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;

    LedgerService(JdbcTemplate jdbc, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    public record AccountRow(UUID id, UUID businessId, UUID customerId, UUID programId, LoyaltyType type, long balance, long heldTotal,
            long lastSequence, @Nullable Instant lastActivityAt) {
    }

    public record Posting(UUID businessId, UUID customerId, UUID programId, UUID programVersionId, LoyaltyType type, String entryType, long delta,
            String sourceType, UUID sourceId, @Nullable String reason, @Nullable UUID actorId, @Nullable UUID eventId, @Nullable UUID causationId) {
    }

    /**
     * Locks the account, creating it on first use. Concurrent creators race on the unique (business, customer, program)
     * key: the loser's insert does nothing and both then lock the same row.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AccountRow lockAccount(UUID businessId, UUID customerId, UUID programId, LoyaltyType type) {
        jdbc.update("""
                insert into loyalty_accounts (id, business_id, customer_id, program_id, loyalty_type, created_at, updated_at)
                values (?, ?, ?, ?, ?, now(), now()) on conflict (business_id, customer_id, program_id) do nothing""",
                UUID.randomUUID(), businessId, customerId, programId, type.name());
        return jdbc.queryForObject("select * from loyalty_accounts where business_id = ? and customer_id = ? and program_id = ? for update",
                LedgerService::account, businessId, customerId, programId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LedgerEntry post(Posting p) {
        AccountRow account = lockAccount(p.businessId(), p.customerId(), p.programId(), p.type());
        long sequence = account.lastSequence() + 1;
        long balanceAfter = account.balance() + p.delta();
        UUID entryId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        jdbc.update("insert into loyalty_ledger (" + COLUMNS + ", business_id, event_id, correlation_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                entryId, account.id(), p.customerId(), p.programId(), p.programVersionId(), p.type().name(), p.entryType(), p.delta(), balanceAfter,
                sequence, p.sourceType(), p.sourceId(), p.reason(), p.actorId(), Timestamp.from(now), p.businessId(), p.eventId(),
                CorrelationId.current().orElse(null));
        int updated = jdbc.update("""
                update loyalty_accounts set balance = ?, last_sequence = ?, last_activity_at = ?, updated_at = ?
                where id = ? and last_sequence = ?""", balanceAfter, sequence, Timestamp.from(now), Timestamp.from(now), account.id(),
                account.lastSequence());
        if (updated != 1) {
            throw new IllegalStateException("loyalty account changed concurrently despite the row lock");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ledgerEntryId", entryId.toString());
        payload.put("accountId", account.id().toString());
        payload.put("customerId", p.customerId().toString());
        payload.put("businessId", p.businessId().toString());
        payload.put("programId", p.programId().toString());
        payload.put("programVersionId", p.programVersionId().toString());
        payload.put("loyaltyType", p.type().name());
        payload.put("entryType", p.entryType());
        payload.put("delta", p.delta());
        payload.put("balanceAfter", balanceAfter);
        payload.put("accountSequence", sequence);
        payload.put("sourceType", p.sourceType());
        payload.put("sourceId", p.sourceId().toString());
        payload.put("postedAt", now.toString());
        outbox.append(MessagingConfig.TOPIC, p.customerId().toString(), EVENT_TYPES.get(p.entryType()), 1, "LoyaltyAccount", account.id(),
                p.businessId(), p.causationId(), payload);
        return new LedgerEntry(entryId, account.id(), p.customerId(), p.programId(), p.programVersionId(), p.type().name(), p.entryType(), p.delta(),
                balanceAfter, sequence, p.sourceType(), p.sourceId(), p.reason(), p.actorId(), now);
    }

    public UUID businessOf(UUID accountId) {
        return jdbc.queryForObject("select business_id from loyalty_accounts where id = ?", UUID.class, accountId);
    }

    public List<LedgerEntry> entries(String where, Object... args) {
        return jdbc.query("select " + COLUMNS + " from loyalty_ledger where " + where, LedgerService::entry, args);
    }

    static AccountRow account(ResultSet rs, int i) throws SQLException {
        Timestamp last = rs.getTimestamp("last_activity_at");
        return new AccountRow(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("program_id", UUID.class), LoyaltyType.valueOf(rs.getString("loyalty_type")), rs.getLong("balance"),
                rs.getLong("held_total"), rs.getLong("last_sequence"), last == null ? null : last.toInstant());
    }

    static LedgerEntry entry(ResultSet rs, int i) throws SQLException {
        return new LedgerEntry(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("program_id", UUID.class), rs.getObject("program_version_id", UUID.class), rs.getString("loyalty_type"),
                rs.getString("entry_type"), rs.getLong("delta"), rs.getLong("balance_after"), rs.getLong("account_sequence"), rs.getString("source_type"),
                rs.getObject("source_id", UUID.class), rs.getString("reason"), rs.getObject("actor_id", UUID.class), rs.getTimestamp("created_at").toInstant());
    }
}
