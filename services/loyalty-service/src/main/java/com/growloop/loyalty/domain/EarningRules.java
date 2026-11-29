package com.growloop.loyalty.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The only award calculation in GrowLoop (ADR-010 §2), used by the purchase consumer and by the preview endpoint.
 * <ul>
 *   <li>Eligible when {@code amount ≥ minimumPurchaseAmount} (inclusive).</li>
 *   <li>STAMPS: one stamp per eligible purchase.</li>
 *   <li>POINTS: {@code floor(amount ÷ amountStep) × pointsPerStep}, truncating (never rounding up).</li>
 *   <li>An award of 0 posts no ledger entry.</li>
 * </ul>
 */
public final class EarningRules {

    private EarningRules() {
    }

    public enum Outcome {
        AWARDED,
        BELOW_MINIMUM,
        NOTHING_TO_AWARD
    }

    public record Result(Outcome outcome, long award) {
    }

    public static Result evaluate(EarningRule rule, BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("purchase amount must be positive");
        }
        if (amount.compareTo(rule.minimumPurchaseAmount()) < 0) {
            return new Result(Outcome.BELOW_MINIMUM, 0);
        }
        long award = switch (rule.kind()) {
            case ONE_STAMP_PER_ELIGIBLE_PURCHASE -> 1;
            case POINTS_PER_AMOUNT_SPENT -> amount.divideToIntegralValue(rule.amountStep()).setScale(0, RoundingMode.UNNECESSARY)
                    .longValueExact() * rule.pointsPerStep();
        };
        return award > 0 ? new Result(Outcome.AWARDED, award) : new Result(Outcome.NOTHING_TO_AWARD, 0);
    }

    /** Progress toward the program's display target (ADR-007; L12). Negative balances show as 0. */
    public record Progress(long current, long target, long remaining, int percent) {
    }

    public static Progress progress(long availableBalance, long target) {
        long current = Math.max(availableBalance, 0);
        long remaining = Math.max(target - current, 0);
        int percent = (int) Math.min(100, (100 * current) / target);
        return new Progress(current, target, remaining, percent);
    }
}
