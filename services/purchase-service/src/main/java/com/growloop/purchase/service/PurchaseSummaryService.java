package com.growloop.purchase.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.purchase.api.Dtos.PurchaseSummary;
import com.growloop.purchase.api.Dtos.PurchaseSummaryWindow;
import com.growloop.purchase.config.PurchaseProperties;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Basic dashboard counts (ADR-011 §8, contracts/purchase/openapi.yaml {@code getPurchaseSummary}). Windows are business
 * calendar days in {@code growloop.purchase.business-time-zone} and always include today. Only COMPLETED purchases are
 * counted and summed; CANCELLED ones are reported separately, in the window of their original {@code purchasedAt}.
 * OWNER and MANAGER see the whole business; STAFF see only what they recorded, and only today.
 */
@Service
public class PurchaseSummaryService {

    private static final Set<String> BUSINESS_ROLES = Set.of("OWNER", "MANAGER", "STAFF");

    private final NamedParameterJdbcTemplate named;
    private final PurchaseProperties properties;

    PurchaseSummaryService(JdbcTemplate jdbc, PurchaseProperties properties) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public PurchaseSummary summary(GrowLoopPrincipal principal) {
        if (!principal.isStaff() || principal.businessId() == null || !principal.hasRole(BUSINESS_ROLES)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "You do not have permission to perform this action.");
        }
        UUID businessId = principal.businessId();
        boolean limited = "STAFF".equals(principal.role());
        ZoneId zone = properties.businessTimeZone();
        SummaryWindows w = SummaryWindows.of(LocalDate.now(zone), zone);

        MapSqlParameterSource params = new MapSqlParameterSource("businessId", businessId)
                .addValue("end", Timestamp.from(w.end()))
                .addValue("from0", Timestamp.from(w.todayStart()))
                .addValue("from7", Timestamp.from(w.start7()))
                .addValue("from30", Timestamp.from(w.start30()))
                .addValue("lowest", Timestamp.from(limited ? w.todayStart() : w.start30()))
                .addValue("onlyRecordedBy", limited)
                .addValue("staffId", principal.subjectId());

        Map<String, Object> r = named.queryForMap("""
                select
                  count(*) filter (where status = 'COMPLETED' and purchased_at >= :from0) as c0,
                  coalesce(sum(amount) filter (where status = 'COMPLETED' and purchased_at >= :from0), 0) as t0,
                  count(*) filter (where status = 'CANCELLED' and purchased_at >= :from0) as x0,
                  count(*) filter (where status = 'COMPLETED' and purchased_at >= :from7) as c7,
                  coalesce(sum(amount) filter (where status = 'COMPLETED' and purchased_at >= :from7), 0) as t7,
                  count(*) filter (where status = 'CANCELLED' and purchased_at >= :from7) as x7,
                  count(*) filter (where status = 'COMPLETED') as c30,
                  coalesce(sum(amount) filter (where status = 'COMPLETED'), 0) as t30,
                  count(*) filter (where status = 'CANCELLED') as x30
                from purchases
                where business_id = :businessId and purchased_at >= :lowest and purchased_at < :end
                  and (not :onlyRecordedBy or recorded_by = :staffId)""", params);
        PurchaseSummaryWindow day = window(r, "0");
        return limited ? new PurchaseSummary("LIMITED", zone.getId(), day, null, null)
                : new PurchaseSummary("FULL", zone.getId(), day, window(r, "7"), window(r, "30"));
    }

    private static PurchaseSummaryWindow window(Map<String, Object> r, String suffix) {
        return new PurchaseSummaryWindow(((Number) r.get("c" + suffix)).longValue(), money(r.get("t" + suffix)), ((Number) r.get("x" + suffix)).longValue());
    }

    private static String money(Object value) {
        return ((BigDecimal) value).setScale(2).toPlainString();
    }
}
