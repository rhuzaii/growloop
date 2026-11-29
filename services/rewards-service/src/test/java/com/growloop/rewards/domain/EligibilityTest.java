package com.growloop.rewards.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class EligibilityTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    private static Eligibility.Rule rule(String status, Integer perCustomer, Integer total, Instant from, Instant to) {
        return new Eligibility.Rule(status, "STAMPS", 5, perCustomer, total, from, to);
    }

    @Test
    void unlockOnlyOnAnUpwardCrossingOfTheConfiguredRequirement() {
        assertThat(Eligibility.crossedUpwards(4, 5, 5)).isTrue();
        assertThat(Eligibility.crossedUpwards(3, 7, 5)).isTrue();
        assertThat(Eligibility.crossedUpwards(5, 6, 5)).isFalse(); // already above
        assertThat(Eligibility.crossedUpwards(6, 4, 5)).isFalse(); // downwards
        assertThat(Eligibility.crossedUpwards(3, 4, 5)).isFalse(); // not enough
        assertThat(Eligibility.crossedUpwards(-1, 100, 100)).isTrue(); // from a negative balance
    }

    @Test
    void availabilityNeedsActiveAndInsideTheWindow() {
        assertThat(Eligibility.available(rule("ACTIVE", null, null, null, null), NOW)).isTrue();
        assertThat(Eligibility.available(rule("INACTIVE", null, null, null, null), NOW)).isFalse();
        assertThat(Eligibility.available(rule("DRAFT", null, null, null, null), NOW)).isFalse();
        assertThat(Eligibility.available(rule("ACTIVE", null, null, NOW.plusSeconds(1), null), NOW)).isFalse();
        assertThat(Eligibility.available(rule("ACTIVE", null, null, NOW, null), NOW)).isTrue(); // validFrom inclusive
        assertThat(Eligibility.available(rule("ACTIVE", null, null, null, NOW), NOW)).isFalse(); // expiresAt exclusive
        assertThat(Eligibility.available(rule("ACTIVE", null, null, null, NOW.plusSeconds(1)), NOW)).isTrue();
    }

    @Test
    void limitsAreOptionalAndInclusive() {
        assertThat(Eligibility.customerLimitReached(rule("ACTIVE", null, null, null, null), 1000)).isFalse();
        assertThat(Eligibility.customerLimitReached(rule("ACTIVE", 2, null, null, null), 1)).isFalse();
        assertThat(Eligibility.customerLimitReached(rule("ACTIVE", 2, null, null, null), 2)).isTrue();
        assertThat(Eligibility.totalLimitReached(rule("ACTIVE", null, 3, null, null), 3)).isTrue();
        assertThat(Eligibility.totalLimitReached(rule("ACTIVE", null, 3, null, null), 2)).isFalse();
    }

    @Test
    void hintOrderIsOpenRedemptionThenLimitsThenBalance() {
        Eligibility.Rule r = rule("ACTIVE", 1, null, null, null);
        assertThat(Eligibility.hint(r, 10, true, 1, 1)).isEqualTo("REDEMPTION_OPEN");
        assertThat(Eligibility.hint(r, 10, false, 1, 1)).isEqualTo("LIMIT_REACHED");
        assertThat(Eligibility.hint(r, 5, false, 0, 0)).isEqualTo("ELIGIBLE");
        assertThat(Eligibility.hint(r, 4, false, 0, 0)).isEqualTo("NEEDS_MORE_BALANCE");
    }
}
