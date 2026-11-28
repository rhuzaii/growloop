package com.growloop.purchase.service;

import com.growloop.platform.messaging.OutboxWriter;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.platform.web.CorrelationId;
import com.growloop.purchase.api.Dtos.CancelPurchaseRequest;
import com.growloop.purchase.api.Dtos.CreatePurchaseRequest;
import com.growloop.purchase.api.Dtos.CustomerPurchase;
import com.growloop.purchase.api.Dtos.CustomerPurchasePage;
import com.growloop.purchase.api.Dtos.Purchase;
import com.growloop.purchase.api.Dtos.PurchaseItem;
import com.growloop.purchase.api.Dtos.PurchasePage;
import com.growloop.purchase.config.MessagingConfig;
import com.growloop.purchase.config.PurchaseProperties;
import com.growloop.purchase.service.IdempotencyService.Outcome;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Purchase use cases of contracts/purchase/openapi.yaml. Every query is scoped by the business of the token (staff)
 * or by {@code sub} (customer); nothing in the request can widen that scope. Customer validation uses only the local
 * customer-link projection (ADR-006); Customer Service is never called and its database never read.
 */
@Service
public class PurchaseService {

    public static final String CREATE_ROUTE = "POST /api/v1/purchases";
    public static final String CANCEL_ROUTE = "POST /api/v1/purchases/{purchaseId}/cancel";
    private static final Set<String> CANCEL_ROLES = Set.of("OWNER", "MANAGER");
    private static final Set<String> BUSINESS_ROLES = Set.of("OWNER", "MANAGER", "STAFF");
    private static final Map<String, String> SORTS = Map.of(
            "purchasedAt,desc", "purchased_at desc, id desc",
            "purchasedAt,asc", "purchased_at asc, id asc",
            "amount,desc", "amount desc, purchased_at desc, id desc",
            "amount,asc", "amount asc, purchased_at desc, id desc");
    private static final String COLUMNS = """
            id, business_id, customer_id, amount, currency, description, status, purchased_at, recorded_by,
            cancelled_at, cancelled_by, cancel_reason_code, cancel_note""";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final IdempotencyService idempotency;
    private final OutboxWriter outbox;
    private final PurchaseProperties properties;
    private final JsonMapper json;

    PurchaseService(JdbcTemplate jdbc, IdempotencyService idempotency, OutboxWriter outbox, PurchaseProperties properties,
            JsonMapper json) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.idempotency = idempotency;
        this.outbox = outbox;
        this.properties = properties;
        this.json = json;
    }

    /** Filters of GET /purchases after request validation. */
    public record ListQuery(@Nullable UUID customerId, @Nullable PurchaseStatus status, @Nullable Instant from,
            @Nullable Instant to, int page, int size, String sort) {
    }

    // ---------------------------------------------------------------- create

    public Outcome create(GrowLoopPrincipal principal, CreatePurchaseRequest request, String idempotencyKey) {
        UUID businessId = businessOf(principal, BUSINESS_ROLES);
        IdempotencyService.requireKey(idempotencyKey);
        String scope = businessId + "|" + CREATE_ROUTE;
        return idempotency.execute(scope, idempotencyKey, idempotency.fingerprint(request),
                () -> insertPurchase(principal.subjectId(), businessId, request));
    }

    private Outcome insertPurchase(UUID staffId, UUID businessId, CreatePurchaseRequest request) {
        List<PurchaseRules.Item> items = request.items() == null ? List.of() : request.items().stream()
                .map(i -> new PurchaseRules.Item(i.name().strip(), i.quantity(), PurchaseRules.parse(i.unitPrice()))).toList();
        BigDecimal amount = PurchaseRules.validate(request.currency(), request.amount(), items, properties.maxAmount());
        requireActiveLink(request.customerId(), businessId);
        // Every check above runs before the first write (IdempotencyService stores non-retryable outcomes).

        UUID purchaseId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String description = request.description() == null ? null : request.description().strip();
        jdbc.update("""
                insert into purchases (id, business_id, customer_id, amount, currency, description, status, purchased_at, recorded_by, created_at)
                values (?, ?, ?, ?, ?, ?, 'COMPLETED', ?, ?, ?)
                """, purchaseId, businessId, request.customerId(), amount, PurchaseRules.CURRENCY, description,
                Timestamp.from(now), staffId, Timestamp.from(now));
        for (int i = 0; i < items.size(); i++) {
            PurchaseRules.Item item = items.get(i);
            jdbc.update("insert into purchase_items (purchase_id, line_no, name, quantity, unit_price, line_total) values (?, ?, ?, ?, ?, ?)",
                    purchaseId, i + 1, item.name(), item.quantity(), item.unitPrice(), item.lineTotal());
        }
        audit(staffId, businessId, "PURCHASE_CREATED", purchaseId, null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("purchaseId", purchaseId.toString());
        payload.put("customerId", request.customerId().toString());
        payload.put("businessId", businessId.toString());
        payload.put("amount", PurchaseRules.format(amount));
        payload.put("currency", PurchaseRules.CURRENCY);
        payload.put("status", PurchaseStatus.COMPLETED.name());
        payload.put("purchasedAt", now.toString());
        payload.put("recordedBy", staffId.toString());
        outbox.append(MessagingConfig.TOPIC, request.customerId().toString(), "PurchaseCreated", 1, "Purchase", purchaseId,
                businessId, null, payload);
        return new Outcome(201, json.valueToTree(load(purchaseId, businessId)), false);
    }

    /**
     * ADR-006 readiness rule: a missing link (just registered, or a customer of another café) is the retryable
     * {@code 409 CUSTOMER_LINK_PENDING}, never a 404, so nothing about other tenants leaks.
     */
    private void requireActiveLink(UUID customerId, UUID businessId) {
        List<String> status = jdbc.queryForList(
                "select status from customer_business_links where customer_id = ? and business_id = ?", String.class, customerId, businessId);
        if (status.isEmpty()) {
            throw linkPending();
        }
        if (!"ACTIVE".equals(status.getFirst())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CUSTOMER_MEMBERSHIP_NOT_ACTIVE", "Customer membership not active",
                    "This customer's membership in this café is not active.");
        }
    }

    // ---------------------------------------------------------------- read

    @Transactional(readOnly = true)
    public PurchasePage list(GrowLoopPrincipal principal, ListQuery query) {
        UUID businessId = businessOf(principal, BUSINESS_ROLES);
        Instant from = query.from();
        Instant to = query.to();
        if ("STAFF".equals(principal.role()) && query.customerId() == null) {
            // ADR-011 §3: STAFF without a customer see only today's purchases (Phase 3 D2: business calendar day).
            LocalDate today = LocalDate.now(properties.businessTimeZone());
            Instant start = today.atStartOfDay(properties.businessTimeZone()).toInstant();
            Instant end = today.plusDays(1).atStartOfDay(properties.businessTimeZone()).toInstant();
            from = from == null || from.isBefore(start) ? start : from;
            to = to == null || to.isAfter(end) ? end : to;
        }
        StringBuilder where = new StringBuilder("business_id = :businessId");
        MapSqlParameterSource params = new MapSqlParameterSource("businessId", businessId);
        if (query.customerId() != null) {
            where.append(" and customer_id = :customerId");
            params.addValue("customerId", query.customerId());
        }
        if (query.status() != null) {
            where.append(" and status = :status");
            params.addValue("status", query.status().name());
        }
        if (from != null) {
            where.append(" and purchased_at >= :from");
            params.addValue("from", Timestamp.from(from));
        }
        if (to != null) {
            where.append(" and purchased_at < :to");
            params.addValue("to", Timestamp.from(to));
        }
        long total = from != null && to != null && !from.isBefore(to) ? 0
                : named.queryForObject("select count(*) from purchases where " + where, params, Long.class);
        List<Purchase> rows = List.of();
        if (total > 0) {
            params.addValue("limit", query.size()).addValue("offset", (long) query.page() * query.size());
            rows = withItems(named.query("select " + COLUMNS + " from purchases where " + where + " order by "
                    + SORTS.get(query.sort()) + " limit :limit offset :offset", params, PurchaseService::row));
        }
        return new PurchasePage(rows, query.page(), query.size(), total, totalPages(total, query.size()));
    }

    @Transactional(readOnly = true)
    public Purchase get(GrowLoopPrincipal principal, UUID purchaseId) {
        if (principal.isCustomer()) {
            List<Purchase> own = jdbc.query("select " + COLUMNS + " from purchases where id = ? and customer_id = ?",
                    PurchaseService::row, purchaseId, principal.subjectId());
            if (own.isEmpty()) {
                throw notFound();
            }
            return withItems(own).getFirst();
        }
        return load(purchaseId, businessOf(principal, BUSINESS_ROLES));
    }

    /** GET /customers/me/purchases: the caller's own purchases at one café (ADR-006 business selection). */
    @Transactional(readOnly = true)
    public CustomerPurchasePage customerHistory(GrowLoopPrincipal principal, @Nullable UUID businessId,
            @Nullable PurchaseStatus status, int page, int size) {
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        UUID customerId = principal.subjectId();
        List<UUID> links = jdbc.queryForList(
                "select business_id from customer_business_links where customer_id = ? and status = 'ACTIVE' order by business_id",
                UUID.class, customerId);
        UUID selected;
        if (businessId != null) {
            if (!links.contains(businessId)) {
                throw linkPending(); // a selection is checked, never trusted (06 §3)
            }
            selected = businessId;
        } else if (links.size() == 1) {
            selected = links.getFirst();
        } else if (links.isEmpty()) {
            throw linkPending();
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_CONTEXT_REQUIRED", "Café selection required",
                    "You belong to several cafés; choose one with the businessId parameter.");
        }
        String filter = status == null ? "" : " and status = '" + status.name() + "'";
        long total = jdbc.queryForObject("select count(*) from purchases where business_id = ? and customer_id = ?" + filter,
                Long.class, selected, customerId);
        List<Purchase> rows = total == 0 ? List.of() : withItems(jdbc.query("select " + COLUMNS
                + " from purchases where business_id = ? and customer_id = ?" + filter
                + " order by purchased_at desc, id desc limit ? offset ?", PurchaseService::row, selected, customerId, size,
                (long) page * size));
        List<CustomerPurchase> items = rows.stream().map(p -> new CustomerPurchase(p.purchaseId(), p.purchasedAt(), p.description(),
                p.items(), p.amount(), p.currency(), p.status(), p.cancelledAt())).toList();
        return new CustomerPurchasePage(selected, items, page, size, total, totalPages(total, size));
    }

    // ---------------------------------------------------------------- cancel

    public Outcome cancel(GrowLoopPrincipal principal, UUID purchaseId, CancelPurchaseRequest request, String idempotencyKey) {
        UUID businessId = businessOf(principal, CANCEL_ROLES); // STAFF: 403 even if the security rule were missing
        IdempotencyService.requireKey(idempotencyKey);
        String scope = businessId + "|" + CANCEL_ROUTE;
        return idempotency.execute(scope, idempotencyKey, idempotency.fingerprint(request, purchaseId.toString()),
                () -> cancelPurchase(principal.subjectId(), businessId, purchaseId, request));
    }

    private Outcome cancelPurchase(UUID actorId, UUID businessId, UUID purchaseId, CancelPurchaseRequest request) {
        // Row lock: concurrent cancellations are serialized; the losers see CANCELLED.
        List<String> status = jdbc.queryForList("select status from purchases where id = ? and business_id = ? for update",
                String.class, purchaseId, businessId);
        if (status.isEmpty()) {
            throw notFound();
        }
        if (!PurchaseStatus.valueOf(status.getFirst()).canCancel()) {
            throw new ApiException(HttpStatus.CONFLICT, "PURCHASE_ALREADY_CANCELLED", "Purchase already cancelled",
                    "This purchase was already cancelled.");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String note = request.note() == null ? null : request.note().strip();
        jdbc.update("""
                update purchases set status = 'CANCELLED', cancelled_at = ?, cancelled_by = ?, cancel_reason_code = ?, cancel_note = ?
                where id = ? and business_id = ? and status = 'COMPLETED'
                """, Timestamp.from(now), actorId, request.reasonCode(), note, purchaseId, businessId);
        Purchase purchase = load(purchaseId, businessId);
        audit(actorId, businessId, "PURCHASE_CANCELLED", purchaseId, request.reasonCode());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("purchaseId", purchaseId.toString());
        payload.put("customerId", purchase.customerId().toString());
        payload.put("businessId", businessId.toString());
        payload.put("reasonCode", request.reasonCode());
        payload.put("cancelledAt", now.toString());
        payload.put("cancelledBy", actorId.toString());
        outbox.append(MessagingConfig.TOPIC, purchase.customerId().toString(), "PurchaseCancelled", 1, "Purchase", purchaseId,
                businessId, null, payload);
        return new Outcome(200, json.valueToTree(purchase), false);
    }

    // ---------------------------------------------------------------- helpers

    /** The token's business; also re-checks the role so authorization never depends on the URL rules alone. */
    private static UUID businessOf(GrowLoopPrincipal principal, Set<String> roles) {
        if (!principal.isStaff() || principal.businessId() == null || !principal.hasRole(roles)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied",
                    "You do not have permission to perform this action.");
        }
        return principal.businessId();
    }

    private Purchase load(UUID purchaseId, UUID businessId) {
        List<Purchase> rows = jdbc.query("select " + COLUMNS + " from purchases where id = ? and business_id = ?",
                PurchaseService::row, purchaseId, businessId);
        if (rows.isEmpty()) {
            throw notFound();
        }
        return withItems(rows).getFirst();
    }

    private List<Purchase> withItems(List<Purchase> purchases) {
        if (purchases.isEmpty()) {
            return purchases;
        }
        Map<UUID, List<PurchaseItem>> items = new LinkedHashMap<>();
        named.query("select purchase_id, name, quantity, unit_price, line_total from purchase_items where purchase_id in (:ids) order by purchase_id, line_no",
                new MapSqlParameterSource("ids", purchases.stream().map(Purchase::purchaseId).toList()),
                rs -> {
                    items.computeIfAbsent(rs.getObject("purchase_id", UUID.class), k -> new ArrayList<>()).add(new PurchaseItem(
                            rs.getString("name"), rs.getInt("quantity"), PurchaseRules.format(rs.getBigDecimal("unit_price")),
                            PurchaseRules.format(rs.getBigDecimal("line_total"))));
                });
        return purchases.stream().map(p -> new Purchase(p.purchaseId(), p.customerId(), p.businessId(), p.amount(), p.currency(),
                p.description(), items.getOrDefault(p.purchaseId(), List.of()), p.status(), p.purchasedAt(), p.recordedBy(),
                p.cancelledAt(), p.cancelledBy(), p.cancelReasonCode(), p.cancelNote())).toList();
    }

    private static Purchase row(ResultSet rs, int i) throws SQLException {
        Timestamp cancelledAt = rs.getTimestamp("cancelled_at");
        return new Purchase(rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("business_id", UUID.class), PurchaseRules.format(rs.getBigDecimal("amount")), rs.getString("currency").trim(),
                rs.getString("description"), List.of(), rs.getString("status"), rs.getTimestamp("purchased_at").toInstant(),
                rs.getObject("recorded_by", UUID.class), cancelledAt == null ? null : cancelledAt.toInstant(),
                rs.getObject("cancelled_by", UUID.class), rs.getString("cancel_reason_code"), rs.getString("cancel_note"));
    }

    private void audit(UUID actorId, UUID businessId, String action, UUID purchaseId, @Nullable String reason) {
        jdbc.update("""
                insert into audit_log (id, occurred_at, actor_type, actor_id, business_id, action, target_type, target_id, reason, correlation_id)
                values (?, now(), 'STAFF', ?, ?, ?, 'Purchase', ?, ?, ?)
                """, UUID.randomUUID(), actorId.toString(), businessId, action, purchaseId.toString(), reason,
                CorrelationId.current().orElse(null));
    }

    private static int totalPages(long total, int size) {
        return (int) ((total + size - 1) / size);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PURCHASE_NOT_FOUND", "Purchase not found", "No such purchase.");
    }

    private static ApiException linkPending() {
        return new ApiException(HttpStatus.CONFLICT, "CUSTOMER_LINK_PENDING", "Customer link pending",
                "The customer is not yet available in this café. Retry shortly.", true);
    }
}
