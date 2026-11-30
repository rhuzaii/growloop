package com.growloop.rewards.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** DTOs of contracts/rewards/openapi.yaml. Requests never carry a businessId or a status; unknown fields are rejected. */
public final class Dtos {

    public static final String MONEY = "^\\d{1,6}\\.\\d{2}$";

    private Dtos() {
    }

    // ------------------------------------------------------------------ catalogue

    public record RewardRequest(
            @NotBlank @Size(min = 2, max = 80) String name,
            @Nullable @Size(max = 500) String description,
            @Nullable @Size(max = 40) String category,
            @NotNull @Pattern(regexp = "FREE_ITEM|FREE_ADD_ON|PERCENT_DISCOUNT|FIXED_DISCOUNT",
                    message = "must be FREE_ITEM, FREE_ADD_ON, PERCENT_DISCOUNT or FIXED_DISCOUNT") String rewardType,
            @Nullable @Min(1) @Max(100) Integer discountPercent,
            @Nullable @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String discountAmount,
            @NotNull @Pattern(regexp = "STAMPS|POINTS", message = "must be STAMPS or POINTS") String loyaltyType,
            @NotNull @Min(1) @Max(100000) Integer requiredBalance,
            @Nullable @Min(1) @Max(1000) Integer perCustomerLimit,
            @Nullable @Min(1) @Max(1000000) Integer totalLimit,
            @Nullable Instant validFrom,
            @Nullable Instant expiresAt,
            @Nullable @Size(max = 500) String redemptionInstructions) {

        @JsonIgnore
        @AssertTrue(message = "discountPercent is required for PERCENT_DISCOUNT and not allowed otherwise")
        public boolean isDiscountPercentConsistent() {
            return "PERCENT_DISCOUNT".equals(rewardType) == (discountPercent != null);
        }

        @JsonIgnore
        @AssertTrue(message = "discountAmount (greater than 0.00) is required for FIXED_DISCOUNT and not allowed otherwise")
        public boolean isDiscountAmountConsistent() {
            if (!"FIXED_DISCOUNT".equals(rewardType)) {
                return discountAmount == null;
            }
            return discountAmount != null && discountAmount.matches(MONEY) && new BigDecimal(discountAmount).signum() > 0;
        }

        @JsonIgnore
        @AssertTrue(message = "validFrom must be before expiresAt")
        public boolean isWindowValid() {
            return validFrom == null || expiresAt == null || validFrom.isBefore(expiresAt);
        }

        @JsonIgnore
        @AssertTrue(message = "totalLimit must not be lower than perCustomerLimit")
        public boolean isLimitsConsistent() {
            return perCustomerLimit == null || totalLimit == null || totalLimit >= perCustomerLimit;
        }
    }

    public record Reward(UUID rewardId, UUID businessId, String status, boolean everActivated, UUID rewardVersionId, int versionNumber,
            int versionCount, long redeemedCount, String etag, Instant createdAt, Instant updatedAt, String name, @Nullable String description,
            @Nullable String category, String rewardType, @Nullable Integer discountPercent, @Nullable String discountAmount, String loyaltyType,
            int requiredBalance, @Nullable Integer perCustomerLimit, @Nullable Integer totalLimit, @Nullable Instant validFrom,
            @Nullable Instant expiresAt, @Nullable String redemptionInstructions) {
    }

    public record RewardVersion(UUID rewardVersionId, int versionNumber, @Nullable Instant effectiveFrom, @Nullable Instant effectiveTo,
            UUID createdBy, Instant createdAt, String name, @Nullable String description, @Nullable String category, String rewardType,
            @Nullable Integer discountPercent, @Nullable String discountAmount, String loyaltyType, int requiredBalance,
            @Nullable Integer perCustomerLimit, @Nullable Integer totalLimit, @Nullable Instant validFrom, @Nullable Instant expiresAt,
            @Nullable String redemptionInstructions) {
    }

    public record EligibilityView(String status, long projectedBalance, long requiredBalance, long remaining, @Nullable UUID openRedemptionId,
            long redeemedByCustomer) {
    }

    public record CustomerReward(UUID rewardId, UUID businessId, UUID rewardVersionId, String name, @Nullable String description,
            @Nullable String category, String rewardType, @Nullable Integer discountPercent, @Nullable String discountAmount, String loyaltyType,
            int requiredBalance, @Nullable Integer perCustomerLimit, @Nullable Instant validFrom, @Nullable Instant expiresAt,
            @Nullable String redemptionInstructions, EligibilityView eligibility) {
    }

    public record Page<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        public static <T> Page<T> of(List<T> items, int page, int size, long total) {
            return new Page<>(items, page, size, total, size == 0 ? 0 : (int) ((total + size - 1) / size));
        }
    }

    // ------------------------------------------------------------------ wallet and redemptions

    public record RewardSummary(UUID rewardId, UUID rewardVersionId, String name, @Nullable String description, String rewardType,
            @Nullable Integer discountPercent, @Nullable String discountAmount, String loyaltyType, int requiredBalance,
            @Nullable String redemptionInstructions) {
    }

    public record Unlock(UUID unlockId, UUID businessId, RewardSummary reward, String status, long balanceAtUnlock, Instant unlockedAt,
            @Nullable UUID redemptionId, @Nullable Instant rewardExpiresAt, @Nullable Instant resolvedAt) {
    }

    public record IssuedRedemption(UUID redemptionId, String status, String code, Instant expiresAt, RewardSummary reward) {
    }

    public record PendingRedemption(UUID redemptionId, String status) {
    }

    public record Redemption(UUID redemptionId, UUID businessId, RewardSummary reward, String status, int amount, Instant createdAt,
            @Nullable Instant issuedAt, @Nullable Instant expiresAt, @Nullable Instant redeemedAt, @Nullable Instant closedAt,
            @Nullable String failureCode) {
    }

    public record HistoryEntry(@Nullable String fromStatus, String toStatus, String actorType, @Nullable UUID actorId, @Nullable String reason,
            Instant at) {
    }

    public record BusinessRedemption(UUID redemptionId, UUID businessId, RewardSummary reward, String status, int amount, Instant createdAt,
            @Nullable Instant issuedAt, @Nullable Instant expiresAt, @Nullable Instant redeemedAt, @Nullable Instant closedAt,
            @Nullable String failureCode, UUID customerId, @Nullable UUID redeemedBy, @Nullable UUID ledgerEntryId, List<HistoryEntry> history) {
    }

    // ------------------------------------------------------------------ verification

    /** Any malformed code (also too short) reaches the service, so it counts toward the rate limit (R9). */
    public record VerifyRequest(@NotNull @Size(max = 16) String code) {
    }

    public record VerifyResponse(UUID redemptionId, UUID customerId, RewardSummary reward, Instant expiresAt, String verificationToken,
            Instant verificationExpiresAt) {
    }

    public record RedeemRequest(@NotNull @Size(min = 40, max = 128) String verificationToken) {
    }

    public record RedeemResponse(UUID redemptionId, String status, @Nullable Instant redeemedAt) {
    }

    // ------------------------------------------------------------------ notifications

    public record Notification(UUID notificationId, UUID businessId, String type, UUID rewardId, String rewardName, @Nullable UUID redemptionId,
            Instant createdAt, @Nullable Instant readAt) {
    }

    /** One window of GET /rewards/summary: redemptions in status REDEEMED. */
    public record RewardsSummaryWindow(long redeemed) {
    }

    /** {@code view} is FULL or LIMITED; the 7- and 30-day windows are null in the LIMITED (STAFF) view. */
    public record RewardsSummary(String view, String timeZone, RewardsSummaryWindow today, @Nullable RewardsSummaryWindow last7Days,
            @Nullable RewardsSummaryWindow last30Days) {
    }

    public record NotificationPage(List<Notification> items, int page, int size, long totalElements, int totalPages, long unreadCount) {
    }
}
