package com.growloop.loyalty.service;

import com.growloop.loyalty.api.Dtos.Account;
import com.growloop.loyalty.api.Dtos.AccountPage;
import com.growloop.loyalty.api.Dtos.AdjustmentRequest;
import com.growloop.loyalty.api.Dtos.CustomerAccount;
import com.growloop.loyalty.api.Dtos.Last30Days;
import com.growloop.loyalty.api.Dtos.LedgerEntry;
import com.growloop.loyalty.api.Dtos.LedgerPage;
import com.growloop.loyalty.api.Dtos.LoyaltySummary;
import com.growloop.loyalty.api.Dtos.MyLedgerEntry;
import com.growloop.loyalty.api.Dtos.MyLedgerPage;
import com.growloop.loyalty.api.Dtos.MyLoyalty;
import com.growloop.loyalty.api.Dtos.Progress;
import com.growloop.loyalty.api.Dtos.SummaryProgram;
import com.growloop.loyalty.domain.EarningRules;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Account, ledger and summary reads, and manual adjustments (ADR-010 §6). Every query is scoped to one business. */
@Service
public class AccountService {

    public static final String ADJUSTMENT_ROUTE = "POST /api/v1/loyalty/adjustments";
    private static final Map<String, String> ACCOUNT_SORTS = Map.of(
            "lastActivityAt,desc", "last_activity_at desc nulls last, id",
            "balance,desc", "balance desc, id",
            "balance,asc", "balance asc, id");
    private static final Map<String, String> LEDGER_SORTS = Map.of("createdAt,desc", "created_at desc, account_sequence desc, id",
            "createdAt,asc", "created_at asc, account_sequence asc, id");

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final Access access;
    private final ProgramService programs;
    private final LedgerService ledger;
    private final IdempotencyService idempotency;
    private final AuditLog audit;
    private final JsonMapper json;

    AccountService(JdbcTemplate jdbc, Access access, ProgramService programs, LedgerService ledger, IdempotencyService idempotency, AuditLog audit,
            JsonMapper json) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.access = access;
        this.programs = programs;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.audit = audit;
        this.json = json;
    }

    public record LedgerQuery(@Nullable UUID customerId, @Nullable String entryType, @Nullable Instant from, @Nullable Instant to, int page, int size,
            String sort) {
    }

    // ---------------------------------------------------------------- business users

    @Transactional(readOnly = true)
    public CustomerAccount account(GrowLoopPrincipal principal, UUID customerId) {
        UUID businessId = access.businessUser(principal);
        access.requireLinked(customerId, businessId);
        ProgramService.ProgramRow program = programOf(businessId);
        int threshold = programs.version(program.currentVersionId()).rewardThreshold();
        List<LedgerService.AccountRow> rows = jdbc.query("select * from loyalty_accounts where business_id = ? and customer_id = ? and program_id = ?",
                LedgerService::account, businessId, customerId, program.id());
        if (rows.isEmpty()) {
            return new CustomerAccount(null, customerId, program.id(), program.type().name(), 0, 0, 0, null, threshold, List.of());
        }
        LedgerService.AccountRow a = rows.getFirst();
        List<LedgerEntry> recent = ledger.entries("account_id = ? order by account_sequence desc limit 10", a.id());
        return new CustomerAccount(a.id(), customerId, a.programId(), a.type().name(), a.balance(), a.heldTotal(), a.balance() - a.heldTotal(),
                a.lastActivityAt(), threshold, recent);
    }

    @Transactional(readOnly = true)
    public AccountPage accounts(GrowLoopPrincipal principal, int page, int size, String sort) {
        UUID businessId = access.manager(principal);
        String order = ACCOUNT_SORTS.get(sort);
        if (order == null) {
            throw invalid("sort must be one of " + String.join(", ", ACCOUNT_SORTS.keySet()) + ".");
        }
        long total = jdbc.queryForObject("select count(*) from loyalty_accounts where business_id = ?", Long.class, businessId);
        List<Account> items = jdbc.query("select * from loyalty_accounts where business_id = ? order by " + order + " limit ? offset ?",
                LedgerService::account, businessId, size, (long) page * size).stream()
                .map(a -> new Account(a.id(), a.customerId(), a.programId(), a.type().name(), a.balance(), a.heldTotal(), a.balance() - a.heldTotal(),
                        a.lastActivityAt())).toList();
        return new AccountPage(items, page, size, total, pages(total, size));
    }

    @Transactional(readOnly = true)
    public LedgerPage ledger(GrowLoopPrincipal principal, LedgerQuery q, boolean requireCustomerLink) {
        UUID businessId = access.manager(principal);
        if (requireCustomerLink && q.customerId() != null) {
            access.requireLinked(q.customerId(), businessId);
        }
        String order = LEDGER_SORTS.get(q.sort());
        if (order == null) {
            throw invalid("sort must be createdAt,desc or createdAt,asc.");
        }
        StringBuilder where = new StringBuilder("business_id = :businessId");
        MapSqlParameterSource params = new MapSqlParameterSource("businessId", businessId);
        if (q.customerId() != null) {
            where.append(" and customer_id = :customerId");
            params.addValue("customerId", q.customerId());
        }
        if (q.entryType() != null) {
            where.append(" and entry_type = :entryType");
            params.addValue("entryType", q.entryType());
        }
        if (q.from() != null) {
            where.append(" and created_at >= :from");
            params.addValue("from", Timestamp.from(q.from()));
        }
        if (q.to() != null) {
            where.append(" and created_at < :to");
            params.addValue("to", Timestamp.from(q.to()));
        }
        long total = named.queryForObject("select count(*) from loyalty_ledger where " + where, params, Long.class);
        List<LedgerEntry> items = total == 0 ? List.of() : named.query("select " + LedgerService.COLUMNS + " from loyalty_ledger where " + where
                + " order by " + order + " limit :limit offset :offset",
                params.addValue("limit", q.size()).addValue("offset", (long) q.page() * q.size()), LedgerService::entry);
        return new LedgerPage(items, q.page(), q.size(), total, pages(total, q.size()));
    }

    @Transactional(readOnly = true)
    public LoyaltySummary summary(GrowLoopPrincipal principal) {
        UUID businessId = access.manager(principal);
        SummaryProgram program = jdbc.query("""
                select p.id, v.name, p.type, p.status from loyalty_programs p join program_versions v on v.id = p.current_version_id
                where p.business_id = ? order by (p.status = 'ACTIVE') desc, p.ever_activated desc, p.created_at desc limit 1""",
                (rs, i) -> new SummaryProgram(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), businessId)
                .stream().findFirst().orElse(null);
        Map<String, Object> a = jdbc.queryForMap("select count(*) as n, coalesce(sum(balance), 0) as total from loyalty_accounts where business_id = ?",
                businessId);
        Map<String, Object> l = jdbc.queryForMap("""
                select count(*) filter (where entry_type = 'EARN') as awards, coalesce(sum(delta) filter (where entry_type = 'EARN'), 0) as awarded,
                       count(*) filter (where entry_type = 'REVERSAL') as reversals, coalesce(-sum(delta) filter (where entry_type = 'REVERSAL'), 0) as reversed,
                       count(*) filter (where entry_type = 'ADJUSTMENT') as adjustments, coalesce(sum(delta) filter (where entry_type = 'ADJUSTMENT'), 0) as adjusted
                from loyalty_ledger where business_id = ? and created_at >= now() - interval '30 days'""", businessId);
        return new LoyaltySummary(program, num(a, "n"), num(a, "total"), new Last30Days(num(l, "awards"), num(l, "awarded"), num(l, "reversals"),
                num(l, "reversed"), num(l, "adjustments"), num(l, "adjusted")));
    }

    // ---------------------------------------------------------------- adjustments (ADR-010 §6)

    public IdempotencyService.Outcome adjust(GrowLoopPrincipal principal, AdjustmentRequest request, String idempotencyKey) {
        UUID businessId = access.manager(principal);
        IdempotencyService.requireKey(idempotencyKey);
        return idempotency.execute(businessId + "|" + ADJUSTMENT_ROUTE, idempotencyKey, idempotency.fingerprint(request), () -> {
            access.requireLinked(request.customerId(), businessId);
            ProgramService.ProgramRow program = programOf(businessId);
            // Checked before any write (stored non-retryable outcomes must not leave partial changes).
            List<Long> balance = jdbc.queryForList("""
                    select balance - held_total from loyalty_accounts where business_id = ? and customer_id = ? and program_id = ? for update""",
                    Long.class, businessId, request.customerId(), program.id());
            long available = balance.isEmpty() ? 0 : balance.getFirst();
            if (available + request.delta() < 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ADJUSTMENT_WOULD_MAKE_BALANCE_NEGATIVE", "Balance would be negative",
                        "This adjustment would make the available balance negative (available: " + available + ").");
            }
            UUID adjustmentId = UUID.randomUUID();
            LedgerEntry entry = ledger.post(new LedgerService.Posting(businessId, request.customerId(), program.id(), program.currentVersionId(),
                    program.type(), "ADJUSTMENT", request.delta(), "ADJUSTMENT", adjustmentId, request.reason().strip(), principal.subjectId(), null, null));
            audit.staff(principal, businessId, "ADJUSTMENT_POSTED", "LoyaltyAccount", entry.accountId(), request.reason().strip());
            return new IdempotencyService.Outcome(201, json.valueToTree(entry), false);
        });
    }

    // ---------------------------------------------------------------- customers (sub only)

    @Transactional(readOnly = true)
    public MyLoyalty me(GrowLoopPrincipal principal, @Nullable UUID selectedBusiness) {
        UUID businessId = access.customerBusiness(principal, selectedBusiness);
        ProgramService.ProgramRow program = programOf(businessId);
        ProgramService.VersionRow version = programs.version(program.currentVersionId());
        List<LedgerService.AccountRow> rows = jdbc.query("select * from loyalty_accounts where business_id = ? and customer_id = ? and program_id = ?",
                LedgerService::account, businessId, principal.subjectId(), program.id());
        long balance = rows.isEmpty() ? 0 : rows.getFirst().balance();
        long available = rows.isEmpty() ? 0 : balance - rows.getFirst().heldTotal();
        EarningRules.Progress p = EarningRules.progress(available, version.rewardThreshold());
        return new MyLoyalty(businessId, program.id(), version.name(), "ACTIVE".equals(program.status()) ? "ACTIVE" : "INACTIVE", program.type().name(),
                balance, available, version.rewardThreshold(), new Progress(p.current(), p.target(), p.remaining(), p.percent()),
                ProgramService.ruleDto(version.rule()));
    }

    @Transactional(readOnly = true)
    public MyLedgerPage myTransactions(GrowLoopPrincipal principal, @Nullable UUID selectedBusiness, int page, int size) {
        UUID businessId = access.customerBusiness(principal, selectedBusiness);
        UUID customerId = principal.subjectId();
        long total = jdbc.queryForObject("select count(*) from loyalty_ledger where business_id = ? and customer_id = ?", Long.class, businessId, customerId);
        List<MyLedgerEntry> items = ledger.entries("business_id = ? and customer_id = ? order by created_at desc, account_sequence desc limit ? offset ?",
                businessId, customerId, size, (long) page * size).stream()
                .map(e -> new MyLedgerEntry(e.entryId(), e.entryType(), e.loyaltyType(), e.delta(), e.balanceAfter(), e.sourceType(), e.sourceId(),
                        "ADJUSTMENT".equals(e.entryType()) ? e.reason() : null, e.createdAt())).toList();
        return new MyLedgerPage(businessId, items, page, size, total, pages(total, size));
    }

    // ---------------------------------------------------------------- helpers

    private ProgramService.ProgramRow programOf(UUID businessId) {
        return programs.activatedProgram(businessId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NO_LOYALTY_PROGRAM",
                "No loyalty program", "This café has not activated a loyalty program yet."));
    }

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static int pages(long total, int size) {
        return (int) ((total + size - 1) / size);
    }

    static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", detail);
    }
}
