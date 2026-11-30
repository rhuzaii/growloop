package com.growloop.customer.service;

import com.growloop.customer.api.DirectoryDtos.CustomerSummary;
import com.growloop.customer.config.CustomerProperties;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Basic dashboard counts (ADR-011 §8, contracts/customer/openapi.yaml {@code getCustomerSummary}). Built only from this
 * service's own memberships of the token's business. OWNER and MANAGER only. "New" means an ACTIVE membership whose
 * {@code joined_at} is in the window: business calendar days in {@code growloop.customer.business-time-zone}, including today.
 */
@Service
public class BusinessSummaryService {

    private static final Set<String> ROLES = Set.of("OWNER", "MANAGER");

    private final NamedParameterJdbcTemplate named;
    private final CustomerProperties properties;

    BusinessSummaryService(JdbcTemplate jdbc, CustomerProperties properties) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public CustomerSummary summary(GrowLoopPrincipal principal) {
        if (!principal.isStaff() || principal.businessId() == null || !principal.hasRole(ROLES)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "You do not have permission to perform this action.");
        }
        ZoneId zone = properties.businessTimeZone();
        SummaryWindows w = SummaryWindows.of(LocalDate.now(zone), zone);
        Map<String, Object> r = named.queryForMap("""
                select count(*) as total,
                       count(*) filter (where joined_at >= :from7 and joined_at < :end) as new7,
                       count(*) filter (where joined_at >= :from30 and joined_at < :end) as new30
                from customer_memberships
                where business_id = :businessId and status = 'ACTIVE'""",
                new MapSqlParameterSource("businessId", principal.businessId())
                        .addValue("from7", Timestamp.from(w.start7())).addValue("from30", Timestamp.from(w.start30()))
                        .addValue("end", Timestamp.from(w.end())));
        return new CustomerSummary(zone.getId(), ((Number) r.get("total")).longValue(), ((Number) r.get("new7")).longValue(),
                ((Number) r.get("new30")).longValue());
    }
}
