package com.growloop.customer.erasure;

import com.growloop.customer.config.CustomerProperties;
import com.growloop.customer.config.MessagingConfig;
import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.security.GrowLoopClaims;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.platform.web.CorrelationId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Account erasure, coordinator side (ADR-012). In ONE transaction the request row, the anonymization of this service's
 * own personal data, the ERASED memberships and the outbox events (CustomerMembershipStatusChanged,
 * CustomerErasureRequested) are written, so either all of it happened or none. Ledger, purchase and redemption rows
 * belong to other services and keep only the pseudonymous customer ID.
 */
@Service
public class ErasureService {

    /** Participants that must confirm (ADR-012, ADR-015). Customer itself is erased synchronously in the request transaction. */
    public static final List<String> REQUIRED_PARTICIPANTS = List.of("identity-service", "purchase-service", "loyalty-service",
            "rewards-service", "engagement-service");
    static final String DELETED_NAME = "Deleted customer";

    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final CustomerProperties properties;

    ErasureService(JdbcTemplate jdbc, OutboxWriter outbox, CustomerProperties properties) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.properties = properties;
    }

    /** Repeating the request returns the existing one and sends nothing again. */
    @Transactional
    public ErasureRequestView request() {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        UUID customerId = principal.subjectId();
        // Serialises concurrent requests of the same customer; also the "does the customer exist" check.
        List<UUID> locked = jdbc.queryForList("select id from customers where id = ? for update", UUID.class, customerId);
        if (locked.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_PROFILE_NOT_FOUND", "Profile not found", "There is no profile to erase.");
        }
        List<ErasureRequestView> existing = jdbc.query(
                "select id, status, requested_at, completed_at from erasure_requests where customer_id = ?", ErasureService::view, customerId);
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }
        requireRecentAuthentication();

        Instant now = Instant.now();
        UUID requestId = UUID.randomUUID();
        jdbc.update("insert into erasure_requests (id, customer_id, status, required_participants, requested_at) values (?, ?, 'REQUESTED', ?, ?)",
                requestId, customerId, REQUIRED_PARTICIPANTS.toArray(String[]::new), Timestamp.from(now));

        // Memberships first: ERASED blocks new purchases and redemptions through every service's customer-link projection.
        List<Map<String, Object>> memberships = jdbc.queryForList(
                "select id, business_id, membership_version from customer_memberships where customer_id = ? and status <> 'ERASED' for update",
                customerId);
        for (Map<String, Object> m : memberships) {
            UUID membershipId = (UUID) m.get("id");
            UUID businessId = (UUID) m.get("business_id");
            int version = ((Number) m.get("membership_version")).intValue() + 1;
            jdbc.update("update customer_memberships set status = 'ERASED', membership_version = ?, updated_at = ? where id = ?", version,
                    Timestamp.from(now), membershipId);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("membershipId", membershipId);
            payload.put("customerId", customerId);
            payload.put("businessId", businessId);
            payload.put("membershipStatus", "ERASED");
            payload.put("membershipVersion", version);
            payload.put("changedAt", now.toString());
            outbox.append(MessagingConfig.TOPIC, customerId.toString(), "CustomerMembershipStatusChanged", 1, "CustomerMembership", membershipId,
                    businessId, null, payload);
        }
        Map<String, Object> requested = new LinkedHashMap<>();
        requested.put("erasureRequestId", requestId);
        requested.put("customerId", customerId);
        requested.put("requestedAt", now.toString());
        outbox.append(MessagingConfig.TOPIC, customerId.toString(), "CustomerErasureRequested", 1, "ErasureRequest", requestId, null, null, requested);

        // Personal data held here. Consent history stays (it has no contact data); preferences are deleted.
        jdbc.update("""
                update customers set full_name = ?, mobile_number = null, email = null, date_of_birth = null, updated_at = ?, version = version + 1
                where id = ?""", DELETED_NAME, Timestamp.from(now), customerId);
        jdbc.update("delete from communication_preferences where customer_id = ?", customerId);
        audit("CUSTOMER", customerId.toString(), "CUSTOMER_ERASURE_REQUESTED", requestId);
        return new ErasureRequestView(requestId, "REQUESTED", now, null);
    }

    @Transactional(readOnly = true)
    public ErasureRequestView get(UUID erasureRequestId) {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        return jdbc.query("select id, status, requested_at, completed_at from erasure_requests where id = ? and customer_id = ?",
                ErasureService::view, erasureRequestId, principal.subjectId()).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ERASURE_REQUEST_NOT_FOUND", "Request not found",
                        "No such erasure request."));
    }

    /** ADR-012: the access token's auth_time must be within the re-authentication window (default 10 minutes). */
    private void requireRecentAuthentication() {
        Instant authTime = null;
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
            Object claim = token.getToken().getClaim(GrowLoopClaims.AUTH_TIME);
            if (claim instanceof Instant instant) {
                authTime = instant;
            } else if (claim instanceof Number seconds) {
                authTime = Instant.ofEpochSecond(seconds.longValue());
            }
        }
        if (authTime == null || authTime.isBefore(Instant.now().minus(properties.reauthWindow()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "REAUTHENTICATION_REQUIRED", "Sign in again",
                    "Confirm your identity again before erasing your account.");
        }
    }

    void audit(String actorType, String actorId, String action, UUID target) {
        jdbc.update("insert into audit_log (id, occurred_at, actor_type, actor_id, action, target_type, target_id, correlation_id) "
                + "values (?, ?, ?, ?, ?, 'ERASURE_REQUEST', ?, ?)", UUID.randomUUID(), Timestamp.from(Instant.now()), actorType, actorId, action,
                target.toString(), CorrelationId.current().orElse(null));
    }

    private static ErasureRequestView view(ResultSet rs, int row) throws SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        return new ErasureRequestView(rs.getObject("id", UUID.class), rs.getString("status"), rs.getTimestamp("requested_at").toInstant(),
                completed == null ? null : completed.toInstant());
    }
}
