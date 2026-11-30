package com.growloop.purchase.api;

import com.growloop.purchase.service.PurchaseRules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * DTOs of contracts/purchase/openapi.yaml. Requests carry no businessId, staff ID or timestamp: those come from the
 * token and the server clock. Unknown JSON fields are rejected (spring.jackson FAIL_ON_UNKNOWN_PROPERTIES).
 */
public final class Dtos {

    private Dtos() {
    }

    public record PurchaseItemRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull @Min(1) @Max(1000) Integer quantity,
            @NotNull @Pattern(regexp = PurchaseRules.MONEY_INPUT, message = "must be a non-negative amount with at most two decimal places")
            String unitPrice) {
    }

    public record CreatePurchaseRequest(
            @NotNull UUID customerId,
            @NotBlank String currency,
            @NotNull @Pattern(regexp = PurchaseRules.MONEY_INPUT, message = "must be an amount with at most two decimal places")
            String amount,
            @Size(min = 1, max = 500) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") String description,
            @Size(min = 1, max = 50) List<@Valid @NotNull PurchaseItemRequest> items) {

        @AssertTrue(message = "must be greater than zero")
        boolean isAmount() {
            return amount == null || !amount.matches(PurchaseRules.MONEY_INPUT) || PurchaseRules.parse(amount).signum() > 0;
        }

        /** ADR-010 §1 / Phase 3 D9: at least one of items or description. Reported on "description". */
        @AssertTrue(message = "description or items is required")
        boolean isDescription() {
            return description != null || (items != null && !items.isEmpty());
        }
    }

    public record CancelPurchaseRequest(
            @NotNull @Pattern(regexp = "ENTERED_IN_ERROR|CUSTOMER_RETURNED|DUPLICATE|OTHER", message = "must be one of ENTERED_IN_ERROR, CUSTOMER_RETURNED, DUPLICATE, OTHER")
            String reasonCode,
            @Size(min = 5, max = 500) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") String note) {

        /** ADR-010 §5: a note of 5–500 characters is required for OTHER. */
        @AssertTrue(message = "is required when reasonCode is OTHER")
        boolean isNote() {
            return !"OTHER".equals(reasonCode) || note != null;
        }
    }

    public record PurchaseItem(String name, int quantity, String unitPrice, String lineTotal) {
    }

    public record Purchase(UUID purchaseId, UUID customerId, UUID businessId, String amount, String currency, String description,
            List<PurchaseItem> items, String status, Instant purchasedAt, UUID recordedBy, Instant cancelledAt, UUID cancelledBy,
            String cancelReasonCode, String cancelNote) {
    }

    public record PurchasePage(List<Purchase> items, int page, int size, long totalElements, int totalPages) {
    }

    /** The customer's view: no staff IDs and no cancellation notes. */
    public record CustomerPurchase(UUID purchaseId, Instant purchasedAt, String description, List<PurchaseItem> items, String amount,
            String currency, String status, Instant cancelledAt) {
    }

    /** One window of GET /purchases/summary: COMPLETED count and value, and the CANCELLED count (money as a two-decimal string). */
    public record PurchaseSummaryWindow(long count, String total, long cancelled) {
    }

    /** {@code view} is FULL or LIMITED; the 7- and 30-day windows are null in the LIMITED (STAFF) view. */
    public record PurchaseSummary(String view, String timeZone, PurchaseSummaryWindow today, PurchaseSummaryWindow last7Days,
            PurchaseSummaryWindow last30Days) {
    }

    public record CustomerPurchasePage(UUID businessId, List<CustomerPurchase> items, int page, int size, long totalElements,
            int totalPages) {
    }
}
