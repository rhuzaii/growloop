package com.growloop.rewards.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The only place reward conditions are evaluated (ADR-007, ADR-009; contracts/rewards/README.md §1). Thresholds and limits
 * always come from the reward's configuration; balances only from the projection (hints) or Loyalty's hold (authority).
 */
public final class Eligibility {

    private Eligibility() {
    }

    /** A reward's configuration as far as eligibility is concerned. */
    public record Rule(String status, String loyaltyType, long requiredBalance, @Nullable Integer perCustomerLimit, @Nullable Integer totalLimit,
            @Nullable Instant validFrom, @Nullable Instant expiresAt) {
    }

    /** ACTIVE and inside its validity window at {@code now}. */
    public static boolean available(Rule rule, Instant now) {
        return "ACTIVE".equals(rule.status()) && inWindow(rule, now);
    }

    public static boolean inWindow(Rule rule, Instant now) {
        return (rule.validFrom() == null || !now.isBefore(rule.validFrom())) && (rule.expiresAt() == null || now.isBefore(rule.expiresAt()));
    }

    /** ADR-007 unlock rule: the balance crossed the requirement upwards with this entry. */
    public static boolean crossedUpwards(long previousBalance, long newBalance, long requiredBalance) {
        return previousBalance < requiredBalance && requiredBalance <= newBalance;
    }

    /** Limits count ISSUED, REDEEMING and REDEEMED redemptions (ADR-009). */
    public static boolean customerLimitReached(Rule rule, long customerCount) {
        return rule.perCustomerLimit() != null && customerCount >= rule.perCustomerLimit();
    }

    public static boolean totalLimitReached(Rule rule, long totalCount) {
        return rule.totalLimit() != null && totalCount >= rule.totalLimit();
    }

    /** The customer-facing hint (R6). Order: an open redemption, then limits, then balance. */
    public static String hint(Rule rule, long projectedBalance, boolean redemptionOpen, long customerCount, long totalCount) {
        if (redemptionOpen) {
            return "REDEMPTION_OPEN";
        }
        if (customerLimitReached(rule, customerCount) || totalLimitReached(rule, totalCount)) {
            return "LIMIT_REACHED";
        }
        return projectedBalance >= rule.requiredBalance() ? "ELIGIBLE" : "NEEDS_MORE_BALANCE";
    }
}
