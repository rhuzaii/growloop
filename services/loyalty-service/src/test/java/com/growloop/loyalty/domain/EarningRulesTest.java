package com.growloop.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** ADR-010 §2: eligibility, stamps, points with floor truncation, and progress. */
class EarningRulesTest {

    private static EarningRule points(String step, int perStep, String minimum) {
        return new EarningRule(EarningRule.Kind.POINTS_PER_AMOUNT_SPENT, new BigDecimal(minimum), new BigDecimal(step), perStep);
    }

    private static EarningRule stamps(String minimum) {
        return new EarningRule(EarningRule.Kind.ONE_STAMP_PER_ELIGIBLE_PURCHASE, new BigDecimal(minimum), null, null);
    }

    @ParameterizedTest(name = "₹{0} with step 100 and 10 per step = {1} points")
    @CsvSource({"250.00,20", "99.99,0", "100.00,10", "199.99,10", "1000000.00,100000", "0.01,0"})
    void pointsAreTruncatedNeverRoundedUp(String amount, long expected) {
        EarningRules.Result r = EarningRules.evaluate(points("100.00", 10, "0.00"), new BigDecimal(amount));
        assertThat(r.award()).isEqualTo(expected);
        assertThat(r.outcome()).isEqualTo(expected > 0 ? EarningRules.Outcome.AWARDED : EarningRules.Outcome.NOTHING_TO_AWARD);
    }

    @Test
    void pointsUseTheConfiguredRatioOnly() {
        assertThat(EarningRules.evaluate(points("50.00", 3, "0.00"), new BigDecimal("175.00")).award()).isEqualTo(9);
        assertThat(EarningRules.evaluate(points("0.01", 1, "0.00"), new BigDecimal("1.23")).award()).isEqualTo(123);
    }

    @Test
    void oneStampPerEligiblePurchaseWhateverTheAmount() {
        assertThat(EarningRules.evaluate(stamps("0.00"), new BigDecimal("1.00")).award()).isEqualTo(1);
        assertThat(EarningRules.evaluate(stamps("0.00"), new BigDecimal("9999.00")).award()).isEqualTo(1);
    }

    @Test
    void theMinimumIsInclusive() {
        assertThat(EarningRules.evaluate(stamps("100.00"), new BigDecimal("100.00")).outcome()).isEqualTo(EarningRules.Outcome.AWARDED);
        EarningRules.Result below = EarningRules.evaluate(stamps("100.00"), new BigDecimal("99.99"));
        assertThat(below.outcome()).isEqualTo(EarningRules.Outcome.BELOW_MINIMUM);
        assertThat(below.award()).isZero();
        assertThat(EarningRules.evaluate(points("100.00", 10, "150.00"), new BigDecimal("149.99")).outcome())
                .isEqualTo(EarningRules.Outcome.BELOW_MINIMUM);
    }

    @Test
    void nonPositiveAmountsAreRejected() {
        assertThatThrownBy(() -> EarningRules.evaluate(stamps("0.00"), BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void progressIsCappedAndNeverNegative() {
        assertThat(EarningRules.progress(3, 5)).isEqualTo(new EarningRules.Progress(3, 5, 2, 60));
        assertThat(EarningRules.progress(7, 5)).isEqualTo(new EarningRules.Progress(7, 5, 0, 100));
        assertThat(EarningRules.progress(-4, 5)).isEqualTo(new EarningRules.Progress(0, 5, 5, 0));
        assertThat(EarningRules.progress(1, 3).percent()).isEqualTo(33);
    }
}
