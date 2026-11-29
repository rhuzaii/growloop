package com.growloop.loyalty.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** DTOs of contracts/loyalty/openapi.yaml. Requests never carry a businessId; unknown fields are rejected. */
public final class Dtos {

    /** Money as the shared contract defines it: exactly two decimals (ADR-010 §1). */
    public static final String MONEY = "^(0|[1-9][0-9]{0,9})\\.[0-9]{2}$";

    private Dtos() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EarningRuleDto(
            @NotNull @Pattern(regexp = "ONE_STAMP_PER_ELIGIBLE_PURCHASE|POINTS_PER_AMOUNT_SPENT", message = "must be ONE_STAMP_PER_ELIGIBLE_PURCHASE or POINTS_PER_AMOUNT_SPENT") String kind,
            @NotNull @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String minimumPurchaseAmount,
            @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String amountStep,
            @Min(1) @Max(10000) Integer pointsPerStep,
            @NotBlank String currency) {

        @AssertTrue(message = "amountStep and pointsPerStep are required for POINTS_PER_AMOUNT_SPENT and not allowed for stamps")
        boolean isPointsFields() {
            boolean points = "POINTS_PER_AMOUNT_SPENT".equals(kind);
            return points ? amountStep != null && pointsPerStep != null : amountStep == null && pointsPerStep == null;
        }

        @AssertTrue(message = "must be greater than 0.00")
        boolean isAmountStep() {
            return amountStep == null || !amountStep.matches(MONEY) || new java.math.BigDecimal(amountStep).signum() > 0;
        }
    }

    public record ProgramRequest(
            @NotBlank @Size(max = 80) String name,
            @Size(max = 500) String description,
            @NotNull @Pattern(regexp = "STAMPS|POINTS", message = "must be STAMPS or POINTS") String type,
            @NotNull @Valid EarningRuleDto earningRule,
            @NotNull @Min(1) @Max(100000) Integer rewardThreshold,
            @Size(max = 5000) String termsAndConditions,
            Instant startsAt,
            Instant endsAt) {
    }

    public record PreviewRequest(
            @NotNull @Pattern(regexp = "STAMPS|POINTS", message = "must be STAMPS or POINTS") String type,
            @NotNull @Valid EarningRuleDto earningRule,
            @NotEmpty @Size(max = 10) List<@NotNull @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String> amounts) {

        @AssertTrue(message = "amounts must be greater than 0.00")
        boolean isAmounts() {
            return amounts == null || amounts.stream().allMatch(a -> a == null || !a.matches(MONEY) || new java.math.BigDecimal(a).signum() > 0);
        }
    }

    public record PreviewResult(String amount, String outcome, long award) {
    }

    public record PreviewResponse(String loyaltyType, List<PreviewResult> results) {
    }

    public record ProgramVersion(UUID programVersionId, int versionNumber, String name, String description, EarningRuleDto earningRule,
            int rewardThreshold, String termsAndConditions, Instant startsAt, Instant endsAt, Instant effectiveFrom, Instant effectiveTo,
            UUID createdBy, Instant createdAt) {
    }

    public record StatusChange(String status, Instant changedAt, UUID changedBy) {
    }

    public record ProgramDetail(UUID programId, UUID businessId, String type, String status, boolean everActivated, String etag,
            ProgramVersion currentVersion, int versionCount, Instant createdAt, Instant updatedAt, List<ProgramVersion> versions,
            List<StatusChange> statusHistory) {
    }

    public record Program(UUID programId, UUID businessId, String type, String status, boolean everActivated, String etag,
            ProgramVersion currentVersion, int versionCount, Instant createdAt, Instant updatedAt) {
    }

    public record PublicProgram(UUID programId, UUID businessId, String name, String description, String type, EarningRuleDto earningRule,
            int rewardThreshold, String termsAndConditions, Instant startsAt, Instant endsAt) {
    }

    public record LedgerEntry(UUID entryId, UUID accountId, UUID customerId, UUID programId, UUID programVersionId, String loyaltyType,
            String entryType, long delta, long balanceAfter, long accountSequence, String sourceType, UUID sourceId, String reason,
            UUID actorId, Instant createdAt) {
    }

    public record LedgerPage(List<LedgerEntry> items, int page, int size, long totalElements, int totalPages) {
    }

    public record MyLedgerEntry(UUID entryId, String entryType, String loyaltyType, long delta, long balanceAfter, String sourceType,
            UUID sourceId, String reason, Instant createdAt) {
    }

    public record MyLedgerPage(UUID businessId, List<MyLedgerEntry> items, int page, int size, long totalElements, int totalPages) {
    }

    public record Account(UUID accountId, UUID customerId, UUID programId, String loyaltyType, long balance, long heldBalance,
            long availableBalance, Instant lastActivityAt) {
    }

    public record AccountPage(List<Account> items, int page, int size, long totalElements, int totalPages) {
    }

    public record CustomerAccount(UUID accountId, UUID customerId, UUID programId, String loyaltyType, long balance, long heldBalance,
            long availableBalance, Instant lastActivityAt, int rewardThreshold, List<LedgerEntry> recentEntries) {
    }

    public record Progress(long current, long target, long remaining, int percent) {
    }

    public record MyLoyalty(UUID businessId, UUID programId, String programName, String programStatus, String loyaltyType, long balance,
            long availableBalance, int rewardThreshold, Progress progress, EarningRuleDto earningRule) {
    }

    public record AdjustmentRequest(
            @NotNull UUID customerId,
            @NotNull @Min(-10000) @Max(10000) Integer delta,
            @NotNull @Size(min = 5, max = 500) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") String reason) {

        @AssertTrue(message = "must not be 0")
        boolean isDelta() {
            return delta == null || delta != 0;
        }
    }

    public record SummaryProgram(UUID programId, String name, String type, String status) {
    }

    public record Last30Days(long awards, long awarded, long reversals, long reversed, long adjustments, long adjusted) {
    }

    public record LoyaltySummary(SummaryProgram program, long accounts, long outstandingBalance, Last30Days last30Days) {
    }
}
