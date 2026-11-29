package com.growloop.customer.service;

import com.growloop.customer.api.DirectoryDtos.BusinessCustomer;
import com.growloop.customer.api.DirectoryDtos.BusinessCustomerPage;
import com.growloop.customer.api.DirectoryDtos.Full;
import com.growloop.customer.api.DirectoryDtos.Limited;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customers of the token's business, for business users (ADR-011 §3). Only customers with a membership in that
 * business are ever visible; the business never comes from the request.
 */
@Service
public class CustomerDirectoryService {

    public static final int MIN_STAFF_SEARCH = 3;
    private static final Set<String> FULL_ROLES = Set.of("OWNER", "MANAGER");
    private static final Set<String> ROLES = Set.of("OWNER", "MANAGER", "STAFF");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "SUSPENDED", "LEFT", "ERASED");
    private static final Map<String, String> SORTS = Map.of(
            "registeredAt,desc", "m.joined_at desc, c.id",
            "registeredAt,asc", "m.joined_at asc, c.id",
            "fullName,asc", "lower(c.full_name) asc, c.id",
            "fullName,desc", "lower(c.full_name) desc, c.id");
    private static final String SELECT = """
            select c.id, c.full_name, c.mobile_number, c.email, c.date_of_birth, m.joined_at, m.status,
                   coalesce(p.marketing_consent, false) as marketing_consent,
                   s.total_purchases, s.last_purchase_at, s.loyalty_type, s.loyalty_balance
            from customer_memberships m
            join customers c on c.id = m.customer_id
            left join communication_preferences p on p.customer_id = c.id
            left join customer_business_summaries s on s.customer_id = m.customer_id and s.business_id = m.business_id
            """;

    private final NamedParameterJdbcTemplate named;

    CustomerDirectoryService(JdbcTemplate jdbc) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    public record Query(@Nullable String q, List<UUID> ids, @Nullable String status, int page, int size, String sort) {
    }

    @Transactional(readOnly = true)
    public BusinessCustomerPage search(GrowLoopPrincipal principal, Query query) {
        UUID businessId = businessOf(principal);
        boolean full = principal.hasRole(FULL_ROLES);
        String q = query.q() == null ? null : query.q().strip();
        if (!full && query.ids().isEmpty() && (q == null || q.length() < MIN_STAFF_SEARCH)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SEARCH_TERM_TOO_SHORT", "Search term too short",
                    "Search by name, phone number or customer ID with at least " + MIN_STAFF_SEARCH + " characters.");
        }
        if (!SORTS.containsKey(query.sort())) {
            throw invalid("sort must be one of " + String.join(", ", SORTS.keySet()) + ".");
        }
        String status = query.status() == null || !full ? "ACTIVE" : query.status();
        if (!STATUSES.contains(status)) {
            throw invalid("status must be one of " + String.join(", ", STATUSES) + ".");
        }
        StringBuilder where = new StringBuilder("m.business_id = :businessId and m.status = :status");
        MapSqlParameterSource params = new MapSqlParameterSource("businessId", businessId).addValue("status", status);
        if (!query.ids().isEmpty()) {
            where.append(" and c.id in (:ids)");
            params.addValue("ids", query.ids());
        }
        if (q != null && !q.isEmpty()) {
            where.append(" and (lower(c.full_name) like :name escape '\\'");
            params.addValue("name", "%" + likeEscape(q.toLowerCase()) + "%");
            String digits = q.replaceAll("[^0-9]", "");
            if (digits.length() >= MIN_STAFF_SEARCH) {
                where.append(" or c.mobile_number like :digits");
                params.addValue("digits", "%" + digits + "%");
            }
            UUID id = uuidOrNull(q);
            if (id != null) {
                where.append(" or c.id = :id");
                params.addValue("id", id);
            }
            where.append(")");
        }
        long total = named.queryForObject("select count(*) from customer_memberships m join customers c on c.id = m.customer_id where " + where,
                params, Long.class);
        List<BusinessCustomer> items = total == 0 ? List.of() : named.query(SELECT + " where " + where + " order by "
                + SORTS.get(query.sort()) + " limit :limit offset :offset",
                params.addValue("limit", query.size()).addValue("offset", (long) query.page() * query.size()),
                (rs, i) -> view(rs, full));
        return new BusinessCustomerPage(items, query.page(), query.size(), total, (int) ((total + query.size() - 1) / query.size()));
    }

    @Transactional(readOnly = true)
    public BusinessCustomer get(GrowLoopPrincipal principal, UUID customerId) {
        UUID businessId = businessOf(principal);
        boolean full = principal.hasRole(FULL_ROLES);
        String statusFilter = full ? "" : " and m.status = 'ACTIVE'";
        List<BusinessCustomer> rows = named.query(SELECT + " where m.business_id = :businessId and c.id = :customerId" + statusFilter,
                new MapSqlParameterSource("businessId", businessId).addValue("customerId", customerId), (rs, i) -> view(rs, full));
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found", "No such customer in this café.");
        }
        return rows.getFirst();
    }

    /** Masks all but the last four digits (ADR-011 §3 limited view). */
    public static String mask(String mobileNumber) {
        int keep = Math.min(4, mobileNumber.length());
        return "*".repeat(mobileNumber.length() - keep) + mobileNumber.substring(mobileNumber.length() - keep);
    }

    private static BusinessCustomer view(ResultSet rs, boolean full) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String mobile = rs.getString("mobile_number");
        // Summary projection (Phase 4 L3); null until the first purchase or loyalty event for this membership.
        Integer totalPurchases = (Integer) rs.getObject("total_purchases");
        java.sql.Timestamp lastPurchase = rs.getTimestamp("last_purchase_at");
        java.time.Instant lastPurchaseAt = lastPurchase == null ? null : lastPurchase.toInstant();
        String loyaltyType = rs.getString("loyalty_type");
        Long loyaltyBalance = (Long) rs.getObject("loyalty_balance");
        if (!full) {
            return new Limited("LIMITED", id, rs.getString("full_name"), mask(mobile), rs.getTimestamp("joined_at").toInstant(),
                    totalPurchases, lastPurchaseAt, loyaltyType, loyaltyBalance);
        }
        Date dob = rs.getDate("date_of_birth");
        return new Full("FULL", id, rs.getString("full_name"), mobile, rs.getString("email"), dob == null ? null : dob.toLocalDate(),
                rs.getTimestamp("joined_at").toInstant(), rs.getString("status"), rs.getBoolean("marketing_consent"), totalPurchases, lastPurchaseAt,
                loyaltyType, loyaltyBalance);
    }

    private static UUID businessOf(GrowLoopPrincipal principal) {
        if (!principal.isStaff() || principal.businessId() == null || !principal.hasRole(ROLES)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied",
                    "You do not have permission to perform this action.");
        }
        return principal.businessId();
    }

    private static String likeEscape(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static @Nullable UUID uuidOrNull(String value) {
        try {
            return value.length() == 36 ? UUID.fromString(value) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", detail);
    }
}
