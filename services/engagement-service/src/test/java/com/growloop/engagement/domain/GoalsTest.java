package com.growloop.engagement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.engagement.domain.Activity.Earning;
import com.growloop.engagement.domain.Activity.Purchase;
import com.growloop.engagement.domain.Goals.Goal;
import com.growloop.engagement.domain.Goals.GoalProgress;
import com.growloop.engagement.domain.Goals.Metric;
import com.growloop.engagement.domain.Goals.Scope;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GoalsTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Scope DECEMBER = new Scope(Instant.parse("2026-11-30T18:30:00Z"), Instant.parse("2026-12-31T18:30:00Z"),
            new BigDecimal("100.00"), IST);

    private static Purchase p(String isoUtc, String amount) {
        return new Purchase(UUID.randomUUID(), Instant.parse(isoUtc), new BigDecimal(amount));
    }

    @Test
    void visitsCountDistinctLocalDaysAtOrAboveTheMinimumInsideTheWindow() {
        List<Purchase> ps = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-01T10:00:00Z", "150.00"), // same day
                p("2026-12-02T04:00:00Z", "99.99"), // below minimum
                p("2026-12-03T04:00:00Z", "100.00"), // minimum is inclusive
                p("2026-11-30T17:00:00Z", "500.00")); // 30 Nov 22:30 IST: before the window
        List<GoalProgress> progress = Goals.evaluate(List.of(new Goal(Metric.VISIT_COUNT, 3, null)), DECEMBER, ps, List.of());
        assertThat(progress.getFirst().current()).isEqualTo(2);
        assertThat(Goals.complete(progress)).isFalse();
        assertThat(Goals.percent(progress)).isEqualTo(66);
    }

    @Test
    void progressIsCappedAndCompletesExactlyAtTheTarget() {
        List<Purchase> ps = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-02T04:00:00Z", "150.00"), p("2026-12-03T04:00:00Z", "150.00"),
                p("2026-12-04T04:00:00Z", "150.00"));
        List<GoalProgress> progress = Goals.evaluate(List.of(new Goal(Metric.VISIT_COUNT, 3, null)), DECEMBER, ps, List.of());
        assertThat(progress.getFirst().current()).isEqualTo(3);
        assertThat(Goals.complete(progress)).isTrue();
        assertThat(Goals.percent(progress)).isEqualTo(100);
    }

    @Test
    void purchasesWithinARollingWindow() {
        List<Purchase> ps = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-09T04:00:00Z", "150.00"), p("2026-12-15T04:00:00Z", "150.00"));
        Goal twoInAWeek = new Goal(Metric.PURCHASE_COUNT, 2, 7);
        assertThat(Goals.evaluate(List.of(twoInAWeek), DECEMBER, ps, List.of()).getFirst().current()).isEqualTo(2); // 9 and 15 Dec
        List<Purchase> spread = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-08T04:00:00Z", "150.00"));
        assertThat(Goals.evaluate(List.of(twoInAWeek), DECEMBER, spread, List.of()).getFirst().current()).isEqualTo(1); // 7 days apart
        assertThat(Goals.evaluate(List.of(new Goal(Metric.PURCHASE_COUNT, 5, null)), DECEMBER, spread, List.of()).getFirst().current()).isEqualTo(2);
    }

    @Test
    void consecutiveDaysUseTheLongestRunInsideTheWindow() {
        List<Purchase> ps = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-02T04:00:00Z", "150.00"), p("2026-12-04T04:00:00Z", "150.00"),
                p("2026-12-05T04:00:00Z", "150.00"), p("2026-12-06T04:00:00Z", "150.00"));
        assertThat(Goals.evaluate(List.of(new Goal(Metric.CONSECUTIVE_VISIT_DAYS, 3, null)), DECEMBER, ps, List.of()).getFirst().met()).isTrue();
    }

    @Test
    void loyaltyEarnedCountsOnlyPurchasesThatCountNetOfReversals() {
        Purchase a = p("2026-12-01T04:00:00Z", "250.00");
        Purchase b = p("2026-12-02T04:00:00Z", "350.00");
        Purchase before = p("2026-11-20T04:00:00Z", "999.00");
        List<Earning> earnings = List.of(new Earning(UUID.randomUUID(), a.purchaseId(), 20), new Earning(UUID.randomUUID(), b.purchaseId(), 30),
                new Earning(UUID.randomUUID(), b.purchaseId(), -30), new Earning(UUID.randomUUID(), before.purchaseId(), 90));
        assertThat(Goals.evaluate(List.of(new Goal(Metric.LOYALTY_EARNED, 50, null)), DECEMBER, List.of(a, b, before), earnings).getFirst().current())
                .isEqualTo(20);
    }

    @Test
    void combinationNeedsEveryGoal() {
        List<Goal> goals = List.of(new Goal(Metric.VISIT_COUNT, 2, null), new Goal(Metric.PURCHASE_COUNT, 3, null));
        List<Purchase> twoVisitsThreePurchases = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-01T05:00:00Z", "150.00"),
                p("2026-12-02T04:00:00Z", "150.00"));
        assertThat(Goals.complete(Goals.evaluate(goals, DECEMBER, twoVisitsThreePurchases, List.of()))).isTrue();
        assertThat(Goals.complete(Goals.evaluate(goals, DECEMBER, twoVisitsThreePurchases.subList(0, 2), List.of()))).isFalse();
    }

    @Test
    void aJoinTimeStartsTheCount() {
        Scope fromJoin = new Scope(Instant.parse("2026-12-02T00:00:00Z"), DECEMBER.until(), DECEMBER.minimumAmount(), IST);
        List<Purchase> ps = List.of(p("2026-12-01T04:00:00Z", "150.00"), p("2026-12-03T04:00:00Z", "150.00"));
        assertThat(Goals.evaluate(List.of(new Goal(Metric.VISIT_COUNT, 3, null)), fromJoin, ps, List.of()).getFirst().current()).isEqualTo(1);
    }
}
