package com.growloop.customer.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Business-user views of a customer (contracts/customer/openapi.yaml, ADR-011 §3). FULL (OWNER/MANAGER) and LIMITED
 * (STAFF) are separate projections: the limited one never carries the full number, email or date of birth.
 * The summary fields stay null until the Phase 4 summary projection (Phase 3 D3).
 */
public final class DirectoryDtos {

    private DirectoryDtos() {
    }

    /** GET /customers/summary: ACTIVE memberships of the business and how many joined in the last 7 and 30 calendar days. */
    public record CustomerSummary(String timeZone, long totalCustomers, long newLast7Days, long newLast30Days) {
    }

    public sealed interface BusinessCustomer permits Full, Limited {
        UUID customerId();
    }

    public record Full(String view, UUID customerId, String fullName, String mobileNumber, String email, LocalDate dateOfBirth,
            Instant registeredAt, String membershipStatus, boolean marketingConsent, Integer totalPurchases, Instant lastPurchaseAt,
            String loyaltyType, Long loyaltyBalance) implements BusinessCustomer {
    }

    public record Limited(String view, UUID customerId, String fullName, String mobileNumberMasked, Instant registeredAt,
            Integer totalPurchases, Instant lastPurchaseAt, String loyaltyType, Long loyaltyBalance) implements BusinessCustomer {
    }

    public record BusinessCustomerPage(List<BusinessCustomer> items, int page, int size, long totalElements, int totalPages) {
    }
}
