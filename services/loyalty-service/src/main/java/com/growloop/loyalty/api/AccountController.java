package com.growloop.loyalty.api;

import com.growloop.loyalty.api.Dtos.AccountPage;
import com.growloop.loyalty.api.Dtos.AdjustmentRequest;
import com.growloop.loyalty.api.Dtos.CustomerAccount;
import com.growloop.loyalty.api.Dtos.LedgerPage;
import com.growloop.loyalty.api.Dtos.LoyaltySummary;
import com.growloop.loyalty.api.Dtos.MyLedgerPage;
import com.growloop.loyalty.api.Dtos.MyLoyalty;
import com.growloop.loyalty.service.AccountService;
import com.growloop.loyalty.service.AccountService.LedgerQuery;
import com.growloop.loyalty.service.IdempotencyService;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import jakarta.validation.Valid;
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

/** Accounts, ledger, adjustments and the customer's own loyalty (contracts/loyalty/openapi.yaml). */
@RestController
class AccountController {

    private static final Set<String> ENTRY_TYPES = Set.of("EARN", "REVERSAL", "ADJUSTMENT", "REDEEM");

    private final AccountService accounts;

    AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/api/v1/loyalty/summary")
    LoyaltySummary summary() {
        return accounts.summary(GrowLoopPrincipal.require());
    }

    @GetMapping("/api/v1/loyalty/accounts")
    AccountPage list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "lastActivityAt,desc") String sort) {
        paging(page, size);
        return accounts.accounts(GrowLoopPrincipal.require(), page, size, sort);
    }

    @GetMapping("/api/v1/loyalty/accounts/{customerId}")
    CustomerAccount account(@PathVariable UUID customerId) {
        return accounts.account(GrowLoopPrincipal.require(), customerId);
    }

    @GetMapping("/api/v1/loyalty/accounts/{customerId}/transactions")
    LedgerPage transactions(@PathVariable UUID customerId, @RequestParam(required = false) String entryType,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return accounts.ledger(GrowLoopPrincipal.require(), query(customerId, entryType, from, to, page, size, sort), true);
    }

    @GetMapping("/api/v1/loyalty/ledger")
    LedgerPage ledger(@RequestParam(required = false) UUID customerId, @RequestParam(required = false) String entryType,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return accounts.ledger(GrowLoopPrincipal.require(), query(customerId, entryType, from, to, page, size, sort), false);
    }

    @PostMapping("/api/v1/loyalty/adjustments")
    ResponseEntity<Object> adjust(@Valid @RequestBody AdjustmentRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        IdempotencyService.Outcome outcome = accounts.adjust(GrowLoopPrincipal.require(), request, idempotencyKey);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(outcome.status());
        if (outcome.replayed()) {
            builder.header("Idempotent-Replayed", "true");
        }
        return builder.body(outcome.body());
    }

    @GetMapping("/api/v1/loyalty/me")
    MyLoyalty me(@RequestParam(required = false) UUID businessId) {
        return accounts.me(GrowLoopPrincipal.require(), businessId);
    }

    @GetMapping("/api/v1/loyalty/me/transactions")
    MyLedgerPage myTransactions(@RequestParam(required = false) UUID businessId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        paging(page, size);
        return accounts.myTransactions(GrowLoopPrincipal.require(), businessId, page, size);
    }

    private static LedgerQuery query(UUID customerId, String entryType, Instant from, Instant to, int page, int size, String sort) {
        paging(page, size);
        if (entryType != null && !ENTRY_TYPES.contains(entryType)) {
            throw invalid("entryType must be one of EARN, REVERSAL, ADJUSTMENT, REDEEM.");
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw invalid("'from' must be before 'to'.");
        }
        return new LedgerQuery(customerId, entryType, from, to, page, size, sort);
    }

    private static void paging(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw invalid("page must be ≥ 0 and size between 1 and 100.");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", detail);
    }
}
