package com.growloop.rewards.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.rewards.api.Dtos.CustomerReward;
import com.growloop.rewards.api.Dtos.EligibilityView;
import com.growloop.rewards.api.Dtos.Page;
import com.growloop.rewards.api.Dtos.Reward;
import com.growloop.rewards.api.Dtos.RewardRequest;
import com.growloop.rewards.api.Dtos.RewardSummary;
import com.growloop.rewards.api.Dtos.RewardVersion;
import com.growloop.rewards.domain.Eligibility;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reward catalogue (contracts/rewards/openapi.yaml tag "catalogue"; R1–R3, R6). Business users act only on the token's
 * business; customers see only ACTIVE, in-window rewards of a café they are linked to. Rewards are never deleted, and a
 * version that has been in force never changes (a database trigger enforces it).
 */
@Service
public class RewardService {

    static final String VERSION_COLUMNS = """
            v.id as v_id, v.version_number, v.name, v.description, v.category, v.reward_type, v.discount_percent, v.discount_amount,
            v.loyalty_type as v_loyalty_type, v.required_balance, v.per_customer_limit, v.total_limit, v.valid_from, v.expires_at,
            v.redemption_instructions, v.effective_from, v.effective_to, v.created_by, v.created_at as v_created_at""";
    static final String REWARD_SELECT = "select r.*, " + VERSION_COLUMNS
            + " from rewards r join reward_versions v on v.id = r.current_version_id";
    static final String COUNTED = "('ISSUED', 'REDEEMING', 'REDEEMED')";

    private final JdbcTemplate jdbc;
    private final Access access;
    private final AuditLog audit;
    private final LoyaltyClient loyalty;

    RewardService(JdbcTemplate jdbc, Access access, AuditLog audit, LoyaltyClient loyalty) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.loyalty = loyalty;
    }

    /** The configuration of one version. */
    public record VersionRow(UUID id, int number, String name, @Nullable String description, @Nullable String category, String rewardType,
            @Nullable Integer discountPercent, @Nullable BigDecimal discountAmount, String loyaltyType, int requiredBalance,
            @Nullable Integer perCustomerLimit, @Nullable Integer totalLimit, @Nullable Instant validFrom, @Nullable Instant expiresAt,
            @Nullable String redemptionInstructions, @Nullable Instant effectiveFrom, @Nullable Instant effectiveTo, UUID createdBy,
            Instant createdAt) {

        public Eligibility.Rule rule(String status) {
            return new Eligibility.Rule(status, loyaltyType, requiredBalance, perCustomerLimit, totalLimit, validFrom, expiresAt);
        }

        public RewardSummary summary(UUID rewardId) {
            return new RewardSummary(rewardId, id, name, description, rewardType, discountPercent, money(discountAmount), loyaltyType,
                    requiredBalance, redemptionInstructions);
        }
    }

    public record RewardRow(UUID id, UUID businessId, String status, boolean everActivated, String loyaltyType, int versionCount, long etagVersion,
            Instant createdAt, Instant updatedAt, VersionRow version) {

        public String etag() {
            return "\"" + etagVersion + "\"";
        }
    }

    // ------------------------------------------------------------------ management (OWNER, MANAGER)

    @Transactional
    public Reward create(GrowLoopPrincipal principal, RewardRequest request) {
        UUID businessId = access.manager(principal);
        checkProgramType(businessId, request.loyaltyType(), false);
        UUID rewardId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Instant now = now();
        jdbc.update("""
                insert into rewards (id, business_id, status, loyalty_type, current_version_id, created_at, updated_at)
                values (?, ?, 'DRAFT', ?, ?, ?, ?)""", rewardId, businessId, request.loyaltyType(), versionId, ts(now), ts(now));
        insertVersion(versionId, rewardId, 1, request, null, principal.subjectId(), now);
        audit.staff(principal, businessId, "REWARD_CREATED", "Reward", rewardId, request.name());
        return view(find(businessId, rewardId));
    }

    @Transactional
    public Reward update(GrowLoopPrincipal principal, UUID rewardId, RewardRequest request, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match required",
                    "Send the reward's ETag in If-Match.");
        }
        RewardRow reward = lock(businessId, rewardId);
        if (!reward.etag().equals(ifMatch.trim())) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Reward changed",
                    "The reward was changed by someone else. Reload it and try again.");
        }
        if ("ARCHIVED".equals(reward.status())) {
            throw invalidState("An archived reward cannot be edited.");
        }
        if (reward.everActivated() && !reward.loyaltyType().equals(request.loyaltyType())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "REWARD_TYPE_LOCKED", "Loyalty type locked",
                    "The loyalty type cannot change after the reward has been activated.");
        }
        checkProgramType(businessId, request.loyaltyType(), false);
        Instant now = now();
        if (reward.version().effectiveFrom() == null) {
            // DRAFT (never in force): edited in place, still version 1.
            updateDraftVersion(reward.version().id(), request);
            jdbc.update("update rewards set loyalty_type = ?, etag_version = etag_version + 1, updated_at = ? where id = ?", request.loyaltyType(),
                    ts(now), rewardId);
        } else {
            UUID versionId = UUID.randomUUID();
            jdbc.update("update reward_versions set effective_to = ? where id = ?", ts(now), reward.version().id());
            insertVersion(versionId, rewardId, reward.versionCount() + 1, request, now, principal.subjectId(), now);
            jdbc.update("""
                    update rewards set current_version_id = ?, version_count = version_count + 1, etag_version = etag_version + 1, updated_at = ?
                    where id = ?""", versionId, ts(now), rewardId);
        }
        audit.staff(principal, businessId, "REWARD_CHANGED", "Reward", rewardId, request.name());
        return view(find(businessId, rewardId));
    }

    @Transactional
    public Reward activate(GrowLoopPrincipal principal, UUID rewardId) {
        UUID businessId = access.manager(principal);
        RewardRow reward = lock(businessId, rewardId);
        switch (reward.status()) {
            case "ARCHIVED" -> throw invalidState("An archived reward cannot be activated.");
            case "ACTIVE" -> {
                return view(reward);
            }
            default -> {
            }
        }
        VersionRow v = reward.version();
        Instant now = now();
        if (v.expiresAt() != null && !v.expiresAt().isAfter(now)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "REWARD_CONFIGURATION_INVALID", "Reward cannot be activated",
                    "expiresAt is in the past; set a later expiry first.");
        }
        checkProgramType(businessId, reward.loyaltyType(), true);
        if (v.effectiveFrom() == null) {
            jdbc.update("update reward_versions set effective_from = ? where id = ?", ts(now), v.id());
        }
        jdbc.update("update rewards set status = 'ACTIVE', ever_activated = true, etag_version = etag_version + 1, updated_at = ? where id = ?",
                ts(now), rewardId);
        audit.staff(principal, businessId, "REWARD_ACTIVATED", "Reward", rewardId, null);
        return view(find(businessId, rewardId));
    }

    @Transactional
    public Reward deactivate(GrowLoopPrincipal principal, UUID rewardId) {
        UUID businessId = access.manager(principal);
        RewardRow reward = lock(businessId, rewardId);
        switch (reward.status()) {
            case "INACTIVE" -> {
                return view(reward);
            }
            case "DRAFT", "ARCHIVED" -> throw invalidState("Only an ACTIVE reward can be deactivated.");
            default -> {
            }
        }
        jdbc.update("update rewards set status = 'INACTIVE', etag_version = etag_version + 1, updated_at = now() where id = ?", rewardId);
        audit.staff(principal, businessId, "REWARD_DEACTIVATED", "Reward", rewardId, null);
        return view(find(businessId, rewardId));
    }

    @Transactional
    public Reward archive(GrowLoopPrincipal principal, UUID rewardId) {
        UUID businessId = access.manager(principal);
        RewardRow reward = lock(businessId, rewardId);
        switch (reward.status()) {
            case "ARCHIVED" -> {
                return view(reward);
            }
            case "ACTIVE" -> throw invalidState("Deactivate the reward before archiving it.");
            default -> {
            }
        }
        jdbc.update("update rewards set status = 'ARCHIVED', etag_version = etag_version + 1, updated_at = now() where id = ?", rewardId);
        jdbc.update("update reward_unlocks set status = 'EXPIRED', resolved_at = now() where reward_id = ? and status = 'AVAILABLE'", rewardId);
        audit.staff(principal, businessId, "REWARD_ARCHIVED", "Reward", rewardId, null);
        return view(find(businessId, rewardId));
    }

    @Transactional(readOnly = true)
    public List<RewardVersion> versions(GrowLoopPrincipal principal, UUID rewardId) {
        UUID businessId = access.manager(principal);
        find(businessId, rewardId);
        return jdbc.query("select " + VERSION_COLUMNS + " from reward_versions v where v.reward_id = ? order by v.version_number desc",
                (rs, i) -> versionDto(versionRow(rs)), rewardId);
    }

    // ------------------------------------------------------------------ reads

    @Transactional(readOnly = true)
    public Page<Reward> listForBusiness(GrowLoopPrincipal principal, @Nullable String status, @Nullable String q, int page, int size) {
        UUID businessId = access.businessUser(principal);
        StringBuilder where = new StringBuilder(" where r.business_id = ?");
        List<Object> args = new ArrayList<>(List.of(businessId));
        if (status != null) {
            where.append(" and r.status = ?");
            args.add(status);
        }
        if (q != null && !q.isBlank()) {
            where.append(" and lower(v.name) like ?");
            args.add("%" + q.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        Long total = jdbc.queryForObject("select count(*) from rewards r join reward_versions v on v.id = r.current_version_id" + where, Long.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Reward> items = jdbc.query(REWARD_SELECT + where + " order by r.created_at desc, r.id limit ? offset ?", RewardService::rewardRow,
                pageArgs.toArray()).stream().map(this::view).toList();
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public Reward getForBusiness(GrowLoopPrincipal principal, UUID rewardId) {
        return view(find(access.businessUser(principal), rewardId));
    }

    @Transactional(readOnly = true)
    public Page<CustomerReward> listForCustomer(GrowLoopPrincipal principal, @Nullable UUID selected, int page, int size) {
        UUID businessId = access.customerBusiness(principal, selected);
        Instant now = Instant.now();
        List<RewardRow> visible = jdbc.query(REWARD_SELECT + " where r.business_id = ? and r.status = 'ACTIVE' order by v.required_balance, r.id",
                RewardService::rewardRow, businessId).stream().filter(r -> Eligibility.inWindow(r.version().rule(r.status()), now)).toList();
        List<CustomerReward> items = visible.stream().skip((long) page * size).limit(size)
                .map(r -> customerView(r, principal.subjectId())).toList();
        return Page.of(items, page, size, visible.size());
    }

    @Transactional(readOnly = true)
    public CustomerReward getForCustomer(GrowLoopPrincipal principal, UUID rewardId) {
        Optional<RewardRow> reward = jdbc.query(REWARD_SELECT + " where r.id = ?", RewardService::rewardRow, rewardId).stream().findFirst();
        if (reward.isEmpty() || !Eligibility.available(reward.get().version().rule(reward.get().status()), Instant.now())) {
            throw notFound();
        }
        access.customerBusiness(principal, reward.get().businessId());
        return customerView(reward.get(), principal.subjectId());
    }

    // ------------------------------------------------------------------ shared helpers

    public Reward view(RewardRow r) {
        VersionRow v = r.version();
        return new Reward(r.id(), r.businessId(), r.status(), r.everActivated(), v.id(), v.number(), r.versionCount(), counted(r.id(), null),
                r.etag(), r.createdAt(), r.updatedAt(), v.name(), v.description(), v.category(), v.rewardType(), v.discountPercent(),
                money(v.discountAmount()), v.loyaltyType(), v.requiredBalance(), v.perCustomerLimit(), v.totalLimit(), v.validFrom(), v.expiresAt(),
                v.redemptionInstructions());
    }

    CustomerReward customerView(RewardRow r, UUID customerId) {
        VersionRow v = r.version();
        long projected = projectedAvailable(customerId, r.businessId());
        List<UUID> open = jdbc.queryForList("""
                select id from redemptions where customer_id = ? and reward_id = ? and status in ('RESERVING', 'ISSUED', 'REDEEMING')""", UUID.class,
                customerId, r.id());
        long mine = counted(r.id(), customerId);
        String hint = Eligibility.hint(v.rule(r.status()), projected, !open.isEmpty(), mine, counted(r.id(), null));
        EligibilityView eligibility = new EligibilityView(hint, projected, v.requiredBalance(), Math.max(v.requiredBalance() - projected, 0),
                open.isEmpty() ? null : open.getFirst(), mine);
        return new CustomerReward(r.id(), r.businessId(), v.id(), v.name(), v.description(), v.category(), v.rewardType(), v.discountPercent(),
                money(v.discountAmount()), v.loyaltyType(), v.requiredBalance(), v.perCustomerLimit(), v.validFrom(), v.expiresAt(),
                v.redemptionInstructions(), eligibility);
    }

    /** Non-authoritative (ADR-007): projected posted balance minus this customer's open redemptions at the café. */
    long projectedAvailable(UUID customerId, UUID businessId) {
        List<Long> balance = jdbc.queryForList("select balance from loyalty_balance_projection where customer_id = ? and business_id = ?", Long.class,
                customerId, businessId);
        Long held = jdbc.queryForObject("""
                select coalesce(sum(amount), 0) from redemptions where customer_id = ? and business_id = ?
                and status in ('RESERVING', 'ISSUED', 'REDEEMING')""", Long.class, customerId, businessId);
        return (balance.isEmpty() ? 0 : balance.getFirst()) - (held == null ? 0 : held);
    }

    /** Redemptions counted against limits (ADR-009): ISSUED, REDEEMING, REDEEMED; for one customer when given. */
    long counted(UUID rewardId, @Nullable UUID customerId) {
        Long n = customerId == null
                ? jdbc.queryForObject("select count(*) from redemptions where reward_id = ? and status in " + COUNTED, Long.class, rewardId)
                : jdbc.queryForObject("select count(*) from redemptions where reward_id = ? and customer_id = ? and status in " + COUNTED, Long.class,
                        rewardId, customerId);
        return n == null ? 0 : n;
    }

    public RewardRow find(UUID businessId, UUID rewardId) {
        return jdbc.query(REWARD_SELECT + " where r.id = ? and r.business_id = ?", RewardService::rewardRow, rewardId, businessId).stream()
                .findFirst().orElseThrow(RewardService::notFound);
    }

    /** Locks the reward row (serializes edits, activation and the totalLimit count at request/redeem time). */
    public RewardRow lock(UUID businessId, UUID rewardId) {
        List<UUID> locked = jdbc.queryForList("select id from rewards where id = ? and business_id = ? for update", UUID.class, rewardId, businessId);
        if (locked.isEmpty()) {
            throw notFound();
        }
        return find(businessId, rewardId);
    }

    public Optional<RewardRow> findAny(UUID rewardId) {
        return jdbc.query(REWARD_SELECT + " where r.id = ?", RewardService::rewardRow, rewardId).stream().findFirst();
    }

    public VersionRow version(UUID versionId) {
        return jdbc.queryForObject("select " + VERSION_COLUMNS + " from reward_versions v where v.id = ?", (rs, i) -> versionRow(rs), versionId);
    }

    private void checkProgramType(UUID businessId, String loyaltyType, boolean requireProgram) {
        Optional<String> programType;
        try {
            programType = loyalty.activatedProgramType(businessId);
        } catch (LoyaltyClient.LoyaltyUnavailableException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Loyalty unavailable",
                    "The loyalty program could not be checked. Try again shortly.", true);
        }
        if (programType.isEmpty()) {
            if (requireProgram) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "NO_LOYALTY_PROGRAM", "No loyalty program",
                        "Activate a loyalty program before activating rewards.");
            }
            return;
        }
        if (!programType.get().equals(loyaltyType)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LOYALTY_TYPE_MISMATCH", "Loyalty type mismatch",
                    "Your loyalty program uses " + programType.get() + "; the reward must use the same type.");
        }
    }

    private void insertVersion(UUID versionId, UUID rewardId, int number, RewardRequest r, @Nullable Instant effectiveFrom, UUID createdBy,
            Instant now) {
        jdbc.update("""
                insert into reward_versions (id, reward_id, version_number, name, description, category, reward_type, discount_percent,
                    discount_amount, loyalty_type, required_balance, per_customer_limit, total_limit, valid_from, expires_at,
                    redemption_instructions, effective_from, created_by, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", versionId, rewardId, number, r.name().trim(), blank(r.description()),
                blank(r.category()), r.rewardType(), r.discountPercent(), r.discountAmount() == null ? null : new BigDecimal(r.discountAmount()),
                r.loyaltyType(), r.requiredBalance(), r.perCustomerLimit(), r.totalLimit(), ts(r.validFrom()), ts(r.expiresAt()),
                blank(r.redemptionInstructions()), ts(effectiveFrom), createdBy, ts(now));
    }

    private void updateDraftVersion(UUID versionId, RewardRequest r) {
        jdbc.update("""
                update reward_versions set name = ?, description = ?, category = ?, reward_type = ?, discount_percent = ?, discount_amount = ?,
                    loyalty_type = ?, required_balance = ?, per_customer_limit = ?, total_limit = ?, valid_from = ?, expires_at = ?,
                    redemption_instructions = ?
                where id = ? and effective_from is null""", r.name().trim(), blank(r.description()), blank(r.category()), r.rewardType(),
                r.discountPercent(), r.discountAmount() == null ? null : new BigDecimal(r.discountAmount()), r.loyaltyType(), r.requiredBalance(),
                r.perCustomerLimit(), r.totalLimit(), ts(r.validFrom()), ts(r.expiresAt()), blank(r.redemptionInstructions()), versionId);
    }

    static RewardVersion versionDto(VersionRow v) {
        return new RewardVersion(v.id(), v.number(), v.effectiveFrom(), v.effectiveTo(), v.createdBy(), v.createdAt(), v.name(), v.description(),
                v.category(), v.rewardType(), v.discountPercent(), money(v.discountAmount()), v.loyaltyType(), v.requiredBalance(), v.perCustomerLimit(),
                v.totalLimit(), v.validFrom(), v.expiresAt(), v.redemptionInstructions());
    }

    static RewardRow rewardRow(ResultSet rs, int i) throws SQLException {
        return new RewardRow(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getString("status"),
                rs.getBoolean("ever_activated"), rs.getString("loyalty_type"), rs.getInt("version_count"), rs.getLong("etag_version"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), versionRow(rs));
    }

    static VersionRow versionRow(ResultSet rs) throws SQLException {
        return new VersionRow(rs.getObject("v_id", UUID.class), rs.getInt("version_number"), rs.getString("name"), rs.getString("description"),
                rs.getString("category"), rs.getString("reward_type"), (Integer) rs.getObject("discount_percent"), rs.getBigDecimal("discount_amount"),
                rs.getString("v_loyalty_type"), rs.getInt("required_balance"), (Integer) rs.getObject("per_customer_limit"),
                (Integer) rs.getObject("total_limit"), instant(rs.getTimestamp("valid_from")), instant(rs.getTimestamp("expires_at")),
                rs.getString("redemption_instructions"), instant(rs.getTimestamp("effective_from")), instant(rs.getTimestamp("effective_to")),
                rs.getObject("created_by", UUID.class), rs.getTimestamp("v_created_at").toInstant());
    }

    static @Nullable String money(@Nullable BigDecimal amount) {
        return amount == null ? null : amount.setScale(2).toPlainString();
    }

    static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable String blank(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "REWARD_NOT_FOUND", "Reward not found", "No such reward.");
    }

    private static ApiException invalidState(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "REWARD_INVALID_STATE", "Invalid reward state", detail);
    }
}
