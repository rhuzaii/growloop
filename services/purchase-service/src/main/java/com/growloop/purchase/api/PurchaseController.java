package com.growloop.purchase.api;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.purchase.api.Dtos.CancelPurchaseRequest;
import com.growloop.purchase.api.Dtos.CreatePurchaseRequest;
import com.growloop.purchase.api.Dtos.CustomerPurchasePage;
import com.growloop.purchase.api.Dtos.Purchase;
import com.growloop.purchase.api.Dtos.PurchasePage;
import com.growloop.purchase.api.Dtos.PurchaseSummary;
import com.growloop.purchase.service.IdempotencyService.Outcome;
import com.growloop.purchase.service.PurchaseService;
import com.growloop.purchase.service.PurchaseService.ListQuery;
import com.growloop.purchase.service.PurchaseSummaryService;
import com.growloop.purchase.service.PurchaseStatus;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** contracts/purchase/openapi.yaml. Roles are enforced in SecurityConfig and again in PurchaseService. */
@RestController
class PurchaseController {

    private static final Set<String> SORTS = Set.of("purchasedAt,desc", "purchasedAt,asc", "amount,desc", "amount,asc");

    private final PurchaseService purchases;
    private final PurchaseSummaryService summaries;

    PurchaseController(PurchaseService purchases, PurchaseSummaryService summaries) {
        this.purchases = purchases;
        this.summaries = summaries;
    }

    @PostMapping("/api/v1/purchases")
    ResponseEntity<Object> create(@Valid @RequestBody CreatePurchaseRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        Outcome outcome = purchases.create(GrowLoopPrincipal.require(), request, idempotencyKey);
        return respond(outcome, URI.create("/api/v1/purchases/" + outcome.body().path("purchaseId").asString()));
    }

    @GetMapping("/api/v1/purchases")
    PurchasePage list(@RequestParam(required = false) UUID customerId, @RequestParam(required = false) PurchaseStatus status,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "purchasedAt,desc") String sort) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw invalid("'from' must be before 'to'.");
        }
        return purchases.list(GrowLoopPrincipal.require(), new ListQuery(customerId, status, from, to, page(page), size(size), sort(sort)));
    }

    @GetMapping("/api/v1/purchases/summary")
    PurchaseSummary summary() {
        return summaries.summary(GrowLoopPrincipal.require());
    }

    @GetMapping("/api/v1/purchases/{purchaseId}")
    Purchase get(@PathVariable UUID purchaseId) {
        return purchases.get(GrowLoopPrincipal.require(), purchaseId);
    }

    @PostMapping("/api/v1/purchases/{purchaseId}/cancel")
    ResponseEntity<Object> cancel(@PathVariable UUID purchaseId, @Valid @RequestBody CancelPurchaseRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return respond(purchases.cancel(GrowLoopPrincipal.require(), purchaseId, request, idempotencyKey), null);
    }

    @GetMapping("/api/v1/customers/me/purchases")
    CustomerPurchasePage mine(@RequestParam(required = false) UUID businessId, @RequestParam(required = false) PurchaseStatus status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return purchases.customerHistory(GrowLoopPrincipal.require(), businessId, status, page(page), size(size));
    }

    private static ResponseEntity<Object> respond(Outcome outcome, URI location) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(outcome.status());
        if (location != null && outcome.status() == 201) {
            builder.location(location);
        }
        if (outcome.replayed()) {
            builder.header("Idempotent-Replayed", "true");
        }
        return builder.body(outcome.body());
    }

    private static int page(int page) {
        if (page < 0) {
            throw invalid("page must be 0 or greater.");
        }
        return page;
    }

    private static int size(int size) {
        if (size < 1 || size > 100) {
            throw invalid("size must be between 1 and 100.");
        }
        return size;
    }

    private static String sort(String sort) {
        if (!SORTS.contains(sort)) {
            throw invalid("sort must be one of " + String.join(", ", SORTS) + ".");
        }
        return sort;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", detail);
    }
}
