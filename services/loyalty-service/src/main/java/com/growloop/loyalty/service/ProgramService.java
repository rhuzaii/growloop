package com.growloop.loyalty.service;

import com.growloop.loyalty.api.Dtos.EarningRuleDto;
import com.growloop.loyalty.api.Dtos.PreviewRequest;
import com.growloop.loyalty.api.Dtos.PreviewResponse;
import com.growloop.loyalty.api.Dtos.PreviewResult;
import com.growloop.loyalty.api.Dtos.Program;
import com.growloop.loyalty.api.Dtos.ProgramDetail;
import com.growloop.loyalty.api.Dtos.ProgramRequest;
import com.growloop.loyalty.api.Dtos.ProgramVersion;
import com.growloop.loyalty.api.Dtos.PublicProgram;
import com.growloop.loyalty.api.Dtos.StatusChange;
import com.growloop.loyalty.domain.EarningRule;
import com.growloop.loyalty.domain.EarningRules;
import com.growloop.loyalty.domain.LoyaltyType;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loyalty programs with immutable versions (ADR-010 §3; Phase 4 L8). A DRAFT's single version is edited in place;
 * once a program has been activated every change is a new version effective immediately, and the previous version is
 * closed with effective_to. The status history records which program was ACTIVE at any instant.
 */
@Service
public class ProgramService {

    private static final String VERSION_COLUMNS = """
            id, version_number, name, description, rule_kind, minimum_purchase_amount, amount_step, points_per_step, reward_threshold,
            terms_and_conditions, starts_at, ends_at, effective_from, effective_to, created_by, created_at""";

    private final JdbcTemplate jdbc;
    private final Access access;
    private final AuditLog audit;

    ProgramService(JdbcTemplate jdbc, Access access, AuditLog audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    /** A program row (internal). */
    public record ProgramRow(UUID id, UUID businessId, LoyaltyType type, String status, boolean everActivated, UUID currentVersionId,
            int versionCount, long etagVersion, Instant createdAt, Instant updatedAt) {
    }

    /** A version's rule and metadata (internal). */
    public record VersionRow(UUID id, int number, String name, @Nullable String description, EarningRule rule, int rewardThreshold,
            @Nullable String terms, @Nullable Instant startsAt, @Nullable Instant endsAt, @Nullable Instant effectiveFrom,
            @Nullable Instant effectiveTo, UUID createdBy, Instant createdAt) {
    }

    // ------------------------------------------------------------------ management (OWNER, MANAGER)

    @Transactional
    public ProgramDetail create(GrowLoopPrincipal principal, ProgramRequest request) {
        UUID businessId = access.manager(principal);
        EarningRule rule = validate(request);
        UUID programId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Timestamp now = now();
        jdbc.update("""
                insert into loyalty_programs (id, business_id, type, status, ever_activated, current_version_id, version_count, etag_version, created_at, updated_at)
                values (?, ?, ?, 'DRAFT', false, null, 1, 1, ?, ?)""", programId, businessId, request.type(), now, now);
        insertVersion(versionId, programId, 1, request, rule, null, principal.subjectId(), now);
        jdbc.update("update loyalty_programs set current_version_id = ? where id = ?", versionId, programId);
        history(programId, "DRAFT", principal.subjectId(), now);
        audit.staff(principal, businessId, "PROGRAM_CREATED", "LoyaltyProgram", programId, null);
        return detail(lockOwned(businessId, programId, false));
    }

    @Transactional
    public ProgramDetail update(GrowLoopPrincipal principal, UUID programId, ProgramRequest request, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match required",
                    "Send the program's ETag in If-Match.");
        }
        ProgramRow program = lockOwned(businessId, programId, true);
        if (!etag(program).equals(ifMatch.trim())) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Program changed",
                    "The program was changed by someone else. Reload it and try again.");
        }
        EarningRule rule = validate(request);
        if (program.everActivated() && !program.type().name().equals(request.type())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PROGRAM_TYPE_LOCKED", "Type cannot change",
                    "The loyalty type cannot change after the program has been activated.");
        }
        Timestamp now = now();
        if ("DRAFT".equals(program.status())) {
            jdbc.update("""
                    update program_versions set name = ?, description = ?, rule_kind = ?, minimum_purchase_amount = ?, amount_step = ?,
                        points_per_step = ?, reward_threshold = ?, terms_and_conditions = ?, starts_at = ?, ends_at = ?, created_by = ?
                    where id = ? and effective_from is null""",
                    request.name().strip(), blankToNull(request.description()), rule.kind().name(), rule.minimumPurchaseAmount(),
                    rule.amountStep(), rule.pointsPerStep(), request.rewardThreshold(), blankToNull(request.termsAndConditions()),
                    ts(request.startsAt()), ts(request.endsAt()), principal.subjectId(), program.currentVersionId());
            jdbc.update("update loyalty_programs set type = ?, etag_version = etag_version + 1, updated_at = ? where id = ?",
                    request.type(), now, programId);
            audit.staff(principal, businessId, "PROGRAM_DRAFT_EDITED", "LoyaltyProgram", programId, null);
        } else {
            // A new immutable version, effective now; the previous one is closed and never changed again.
            UUID versionId = UUID.randomUUID();
            int number = program.versionCount() + 1;
            jdbc.update("update program_versions set effective_to = ? where id = ? and effective_to is null", now, program.currentVersionId());
            insertVersion(versionId, programId, number, request, rule, now, principal.subjectId(), now);
            jdbc.update("""
                    update loyalty_programs set current_version_id = ?, version_count = ?, etag_version = etag_version + 1, updated_at = ?
                    where id = ?""", versionId, number, now, programId);
            audit.staff(principal, businessId, "PROGRAM_VERSIONED", "LoyaltyProgram", programId, "version " + number);
        }
        return detail(lockOwned(businessId, programId, false));
    }

    @Transactional
    public ProgramDetail activate(GrowLoopPrincipal principal, UUID programId) {
        UUID businessId = access.manager(principal);
        // Serialize activations of one business so the one-ACTIVE / one-ever-activated rules cannot race.
        jdbc.queryForList("select id from loyalty_programs where business_id = ? for update", UUID.class, businessId);
        ProgramRow program = lockOwned(businessId, programId, true);
        if ("ACTIVE".equals(program.status())) {
            return detail(program);
        }
        Boolean otherActivated = jdbc.queryForObject(
                "select exists (select 1 from loyalty_programs where business_id = ? and id <> ? and ever_activated)", Boolean.class,
                businessId, programId);
        if (Boolean.TRUE.equals(otherActivated)) {
            Boolean otherActive = jdbc.queryForObject(
                    "select exists (select 1 from loyalty_programs where business_id = ? and id <> ? and status = 'ACTIVE')", Boolean.class,
                    businessId, programId);
            if (Boolean.TRUE.equals(otherActive)) {
                throw new ApiException(HttpStatus.CONFLICT, "ACTIVE_PROGRAM_EXISTS", "Another program is active",
                        "Deactivate the active program first.");
            }
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PROGRAM_REPLACEMENT_NOT_SUPPORTED", "Program replacement not supported",
                    "In this version a café can activate only one loyalty program. Reactivate the existing program instead.");
        }
        VersionRow current = version(program.currentVersionId());
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (current.endsAt() != null && !current.endsAt().isAfter(now)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PROGRAM_INVALID", "Program cannot be activated",
                    "The program's end date is in the past. Edit the program first.");
        }
        Timestamp nowTs = Timestamp.from(now);
        if (!program.everActivated()) {
            jdbc.update("update program_versions set effective_from = ? where id = ? and effective_from is null", nowTs, current.id());
        }
        jdbc.update("""
                update loyalty_programs set status = 'ACTIVE', ever_activated = true, etag_version = etag_version + 1, updated_at = ?
                where id = ?""", nowTs, programId);
        history(programId, "ACTIVE", principal.subjectId(), nowTs);
        audit.staff(principal, businessId, "PROGRAM_ACTIVATED", "LoyaltyProgram", programId, null);
        return detail(lockOwned(businessId, programId, false));
    }

    @Transactional
    public ProgramDetail deactivate(GrowLoopPrincipal principal, UUID programId) {
        UUID businessId = access.manager(principal);
        ProgramRow program = lockOwned(businessId, programId, true);
        if ("DRAFT".equals(program.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "PROGRAM_NOT_ACTIVATED", "Program not activated", "A draft program cannot be deactivated.");
        }
        if ("INACTIVE".equals(program.status())) {
            return detail(program);
        }
        Timestamp now = now();
        jdbc.update("update loyalty_programs set status = 'INACTIVE', etag_version = etag_version + 1, updated_at = ? where id = ?", now, programId);
        history(programId, "INACTIVE", principal.subjectId(), now);
        audit.staff(principal, businessId, "PROGRAM_DEACTIVATED", "LoyaltyProgram", programId, null);
        return detail(lockOwned(businessId, programId, false));
    }

    @Transactional
    public void delete(GrowLoopPrincipal principal, UUID programId) {
        UUID businessId = access.manager(principal);
        ProgramRow program = lockOwned(businessId, programId, true);
        if (!"DRAFT".equals(program.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "PROGRAM_NOT_DRAFT", "Program is not a draft", "Only draft programs can be deleted.");
        }
        jdbc.update("update loyalty_programs set current_version_id = null where id = ?", programId);
        jdbc.update("delete from program_status_history where program_id = ?", programId);
        jdbc.update("delete from program_versions where program_id = ?", programId);
        jdbc.update("delete from loyalty_programs where id = ?", programId);
        audit.staff(principal, businessId, "PROGRAM_DRAFT_DELETED", "LoyaltyProgram", programId, null);
    }

    @Transactional(readOnly = true)
    public List<Program> list(GrowLoopPrincipal principal) {
        UUID businessId = access.manager(principal);
        return jdbc.query("select * from loyalty_programs where business_id = ? order by created_at desc", ProgramService::programRow, businessId)
                .stream().map(p -> new Program(p.id(), p.businessId(), p.type().name(), p.status(), p.everActivated(), etag(p),
                        dto(version(p.currentVersionId())), p.versionCount(), p.createdAt(), p.updatedAt())).toList();
    }

    @Transactional(readOnly = true)
    public ProgramDetail get(GrowLoopPrincipal principal, UUID programId) {
        return detail(lockOwned(access.manager(principal), programId, false));
    }

    public PreviewResponse preview(GrowLoopPrincipal principal, PreviewRequest request) {
        access.manager(principal);
        EarningRule rule = rule(request.type(), request.earningRule());
        return new PreviewResponse(request.type(), request.amounts().stream().map(a -> {
            EarningRules.Result r = EarningRules.evaluate(rule, new BigDecimal(a));
            return new PreviewResult(a, r.outcome().name(), r.award());
        }).toList());
    }

    /** The ACTIVE program of a business, public view; for staff (token business) and customers (selected business). */
    @Transactional(readOnly = true)
    public PublicProgram active(UUID businessId) {
        ProgramRow p = jdbc.query("select * from loyalty_programs where business_id = ? and status = 'ACTIVE'", ProgramService::programRow, businessId)
                .stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NO_ACTIVE_PROGRAM", "No active program",
                        "This café has no active loyalty program."));
        VersionRow v = version(p.currentVersionId());
        return new PublicProgram(p.id(), p.businessId(), v.name(), v.description(), p.type().name(), ruleDto(v.rule()), v.rewardThreshold(),
                v.terms(), v.startsAt(), v.endsAt());
    }

    // ------------------------------------------------------------------ used by the purchase consumer and accounts

    /** The business's program that has ever been activated (the MVP allows one), if any. */
    public Optional<ProgramRow> activatedProgram(UUID businessId) {
        return jdbc.query("select * from loyalty_programs where business_id = ? and ever_activated", ProgramService::programRow, businessId)
                .stream().findFirst();
    }

    /** What applied at {@code at}: the program, if it was ACTIVE then, and the version effective then (ADR-010 §2). */
    public record InForce(ProgramRow program, VersionRow version) {
    }

    public Optional<InForce> inForceAt(UUID businessId, Instant at) {
        Optional<ProgramRow> program = activatedProgram(businessId);
        if (program.isEmpty()) {
            return Optional.empty();
        }
        Timestamp t = Timestamp.from(at);
        List<String> status = jdbc.queryForList("""
                select status from program_status_history where program_id = ? and changed_at <= ? order by changed_at desc, id desc limit 1""",
                String.class, program.get().id(), t);
        if (status.isEmpty() || !"ACTIVE".equals(status.getFirst())) {
            return Optional.empty();
        }
        List<VersionRow> versions = jdbc.query("select " + VERSION_COLUMNS
                + " from program_versions where program_id = ? and effective_from <= ? and (effective_to is null or effective_to > ?)",
                ProgramService::versionRow, program.get().id(), t, t);
        return versions.isEmpty() ? Optional.empty() : Optional.of(new InForce(program.get(), versions.getFirst()));
    }

    public VersionRow version(UUID versionId) {
        return jdbc.queryForObject("select " + VERSION_COLUMNS + " from program_versions where id = ?", ProgramService::versionRow, versionId);
    }

    public static EarningRuleDto ruleDto(EarningRule rule) {
        return new EarningRuleDto(rule.kind().name(), fmt(rule.minimumPurchaseAmount()), rule.amountStep() == null ? null : fmt(rule.amountStep()),
                rule.pointsPerStep(), "INR");
    }

    // ------------------------------------------------------------------ helpers

    private EarningRule validate(ProgramRequest request) {
        EarningRule rule = rule(request.type(), request.earningRule());
        if (request.startsAt() != null && request.endsAt() != null && !request.endsAt().isAfter(request.startsAt())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PROGRAM_WINDOW", "Invalid program dates",
                    "The end date must be after the start date.");
        }
        return rule;
    }

    /** Converts and checks a rule: INR only (ADR-010 §1) and the rule kind must match the program type. */
    static EarningRule rule(String type, EarningRuleDto dto) {
        if (!"INR".equals(dto.currency())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNSUPPORTED_CURRENCY", "Unsupported currency", "Only INR is supported.");
        }
        EarningRule.Kind kind = EarningRule.Kind.valueOf(dto.kind());
        if (!kind.type().name().equals(type)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "RULE_TYPE_MISMATCH", "Rule does not match type",
                    "A " + type + " program needs the " + (type.equals("STAMPS") ? "ONE_STAMP_PER_ELIGIBLE_PURCHASE" : "POINTS_PER_AMOUNT_SPENT")
                            + " rule.");
        }
        return new EarningRule(kind, new BigDecimal(dto.minimumPurchaseAmount()), dto.amountStep() == null ? null : new BigDecimal(dto.amountStep()),
                dto.pointsPerStep());
    }

    private void insertVersion(UUID versionId, UUID programId, int number, ProgramRequest r, EarningRule rule, @Nullable Timestamp effectiveFrom,
            UUID createdBy, Timestamp now) {
        jdbc.update("insert into program_versions (" + VERSION_COLUMNS + ", program_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, null, ?, ?, ?)",
                versionId, number, r.name().strip(), blankToNull(r.description()), rule.kind().name(), rule.minimumPurchaseAmount(), rule.amountStep(),
                rule.pointsPerStep(), r.rewardThreshold(), blankToNull(r.termsAndConditions()), ts(r.startsAt()), ts(r.endsAt()), effectiveFrom,
                createdBy, now, programId);
    }

    private void history(UUID programId, String status, UUID actor, Timestamp at) {
        jdbc.update("insert into program_status_history (id, program_id, status, changed_at, changed_by) values (?, ?, ?, ?, ?)",
                UUID.randomUUID(), programId, status, at, actor);
    }

    private ProgramRow lockOwned(UUID businessId, UUID programId, boolean lock) {
        return jdbc.query("select * from loyalty_programs where id = ? and business_id = ?" + (lock ? " for update" : ""), ProgramService::programRow,
                programId, businessId).stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROGRAM_NOT_FOUND",
                "Program not found", "No such loyalty program in this café."));
    }

    public ProgramDetail detail(ProgramRow p) {
        List<ProgramVersion> versions = jdbc.query("select " + VERSION_COLUMNS + " from program_versions where program_id = ? order by version_number desc",
                ProgramService::versionRow, p.id()).stream().map(ProgramService::dto).toList();
        List<StatusChange> history = jdbc.query("select status, changed_at, changed_by from program_status_history where program_id = ? order by changed_at, id",
                (rs, i) -> new StatusChange(rs.getString(1), rs.getTimestamp(2).toInstant(), rs.getObject(3, UUID.class)), p.id());
        return new ProgramDetail(p.id(), p.businessId(), p.type().name(), p.status(), p.everActivated(), etag(p), versions.getFirst(), p.versionCount(),
                p.createdAt(), p.updatedAt(), versions, history);
    }

    public static String etag(ProgramRow p) {
        return "\"" + p.etagVersion() + "\"";
    }

    private static ProgramVersion dto(VersionRow v) {
        return new ProgramVersion(v.id(), v.number(), v.name(), v.description(), ruleDto(v.rule()), v.rewardThreshold(), v.terms(), v.startsAt(),
                v.endsAt(), v.effectiveFrom(), v.effectiveTo(), v.createdBy(), v.createdAt());
    }

    static ProgramRow programRow(ResultSet rs, int i) throws SQLException {
        return new ProgramRow(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), LoyaltyType.valueOf(rs.getString("type")),
                rs.getString("status"), rs.getBoolean("ever_activated"), rs.getObject("current_version_id", UUID.class), rs.getInt("version_count"),
                rs.getLong("etag_version"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    static VersionRow versionRow(ResultSet rs, int i) throws SQLException {
        Integer pps = (Integer) rs.getObject("points_per_step");
        EarningRule rule = new EarningRule(EarningRule.Kind.valueOf(rs.getString("rule_kind")), rs.getBigDecimal("minimum_purchase_amount"),
                rs.getBigDecimal("amount_step"), pps);
        return new VersionRow(rs.getObject("id", UUID.class), rs.getInt("version_number"), rs.getString("name"), rs.getString("description"), rule,
                rs.getInt("reward_threshold"), rs.getString("terms_and_conditions"), instant(rs, "starts_at"), instant(rs, "ends_at"),
                instant(rs, "effective_from"), instant(rs, "effective_to"), rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant());
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Timestamp now() {
        return Timestamp.from(Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static String fmt(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }
}
