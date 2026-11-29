package com.growloop.engagement.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Who may act on which business or customer. The business is only ever the token's business_id; a customer only ever
 * the token's sub; customer links come only from Engagement's own projection (ADR-006).
 */
@Component
public class Access {

    private static final Set<String> MANAGERS = Set.of("OWNER", "MANAGER");
    private static final Set<String> BUSINESS_USERS = Set.of("OWNER", "MANAGER", "STAFF");

    private final JdbcTemplate jdbc;

    Access(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID manager(GrowLoopPrincipal principal) {
        return business(principal, MANAGERS);
    }

    public UUID businessUser(GrowLoopPrincipal principal) {
        return business(principal, BUSINESS_USERS);
    }

    private static UUID business(GrowLoopPrincipal principal, Set<String> roles) {
        if (!principal.isStaff() || principal.businessId() == null || !principal.hasRole(roles)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "You do not have permission to perform this action.");
        }
        return principal.businessId();
    }

    /** ADR-006: a business may only see customers linked to it; absence is the retryable pending answer, never a 404. */
    public void requireLinked(UUID customerId, UUID businessId) {
        Boolean linked = jdbc.queryForObject(
                "select exists (select 1 from customer_business_links where customer_id = ? and business_id = ?)", Boolean.class, customerId, businessId);
        if (!Boolean.TRUE.equals(linked)) {
            throw linkPending();
        }
    }

    /** ADR-006 café selection for customer endpoints: checked against the caller's own ACTIVE links. */
    public UUID customerBusiness(GrowLoopPrincipal principal, @Nullable UUID selected) {
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        List<UUID> links = jdbc.queryForList(
                "select business_id from customer_business_links where customer_id = ? and status = 'ACTIVE' order by business_id", UUID.class,
                principal.subjectId());
        if (selected != null) {
            if (!links.contains(selected)) {
                throw linkPending();
            }
            return selected;
        }
        if (links.size() == 1) {
            return links.getFirst();
        }
        if (links.isEmpty()) {
            throw linkPending();
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_CONTEXT_REQUIRED", "Café selection required",
                "You belong to several cafés; choose one with the businessId parameter.");
    }

    public static ApiException linkPending() {
        return new ApiException(HttpStatus.CONFLICT, "CUSTOMER_LINK_PENDING", "Customer link pending",
                "The customer is not yet available in this café. Retry shortly.", true);
    }
}
