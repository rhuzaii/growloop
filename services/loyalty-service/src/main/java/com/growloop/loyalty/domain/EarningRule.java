package com.growloop.loyalty.domain;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * An earning rule of one program version (ADR-010 §2). Only the values configured by the business are used; nothing
 * about ratios is hardcoded.
 */
public record EarningRule(Kind kind, BigDecimal minimumPurchaseAmount, @Nullable BigDecimal amountStep, @Nullable Integer pointsPerStep) {

    public enum Kind {
        ONE_STAMP_PER_ELIGIBLE_PURCHASE(LoyaltyType.STAMPS),
        POINTS_PER_AMOUNT_SPENT(LoyaltyType.POINTS);

        private final LoyaltyType type;

        Kind(LoyaltyType type) {
            this.type = type;
        }

        public LoyaltyType type() {
            return type;
        }
    }
}
