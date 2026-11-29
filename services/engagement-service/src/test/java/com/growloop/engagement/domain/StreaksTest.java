package com.growloop.engagement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.engagement.domain.Activity.Purchase;
import com.growloop.engagement.domain.Streaks.State;
import com.growloop.engagement.domain.Streaks.Status;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The worked examples of contracts/engagement/README.md §3 (E8), in Asia/Kolkata. */
class StreaksTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static LocalDate d(int day) {
        return LocalDate.of(2026, 12, day);
    }

    private static TreeSet<LocalDate> days(int... days) {
        TreeSet<LocalDate> set = new TreeSet<>();
        for (int day : days) {
            set.add(d(day));
        }
        return set;
    }

    private static Purchase at(String isoUtc) {
        return new Purchase(UUID.randomUUID(), Instant.parse(isoUtc), new BigDecimal("150.00"));
    }

    @Test
    void severalPurchasesOnOneLocalDayAreOneVisit() {
        // 1 Dec 09:00 and 18:00 IST
        TreeSet<LocalDate> visits = Goals.days(List.of(at("2026-12-01T03:30:00Z"), at("2026-12-01T12:30:00Z")), IST);
        assertThat(visits).containsExactly(d(1));
        assertThat(Streaks.evaluate(visits, 0, d(1))).isEqualTo(new State(1, 1, d(1), d(1), Status.ACTIVE, new Streaks.Run(d(1), d(1), 1)));
    }

    @Test
    void consecutiveDaysBuildTheStreakAndTodayWithoutAVisitKeepsItAlive() {
        assertThat(Streaks.evaluate(days(1, 2, 3), 0, d(3)).current()).isEqualTo(3);
        State nextDay = Streaks.evaluate(days(1, 2, 3), 0, d(4));
        assertThat(nextDay.current()).isEqualTo(3);
        assertThat(nextDay.status()).isEqualTo(Status.ACTIVE);
    }

    @Test
    void aMissedDayBreaksAStrictStreakButLongestIsKept() {
        State broken = Streaks.evaluate(days(1, 2, 3), 0, d(5));
        assertThat(broken.current()).isZero();
        assertThat(broken.status()).isEqualTo(Status.BROKEN);
        assertThat(broken.longestRun()).isEqualTo(3);
        assertThat(broken.lastVisit()).isEqualTo(d(3));
    }

    @Test
    void justAfterMidnightCountsForTheBusinessLocalDayNotUtc() {
        // 6 Dec 00:10 IST is 5 Dec 18:40 UTC.
        Purchase p = at("2026-12-05T18:40:00Z");
        assertThat(p.day(IST)).isEqualTo(d(6));
        assertThat(p.day(ZoneId.of("UTC"))).isEqualTo(d(5));
        TreeSet<LocalDate> visits = days(1, 2, 3);
        visits.add(p.day(IST));
        State s = Streaks.evaluate(visits, 0, d(6));
        assertThat(s.current()).isEqualTo(1);
        assertThat(s.longestRun()).isEqualTo(3);
    }

    @Test
    void aLateEventFillsItsOwnDay() {
        State s = Streaks.evaluate(days(1, 2, 3, 4, 6), 0, d(6));
        assertThat(s.current()).isEqualTo(1);
        assertThat(s.longestRun()).isEqualTo(4);
    }

    @Test
    void aCancellationRecomputesTheRuns() {
        assertThat(Streaks.runs(days(1, 3, 4, 6), 0)).extracting(Streaks.Run::length).containsExactly(1, 2, 1);
    }

    @Test
    void allowedGapDaysKeepsTheStreakAcrossMissedDays() {
        State s = Streaks.evaluate(days(1, 3, 5), 1, d(7));
        assertThat(s.current()).isEqualTo(3);
        assertThat(s.status()).isEqualTo(Status.ACTIVE);
        assertThat(Streaks.evaluate(days(1, 3, 5), 1, d(8)).status()).isEqualTo(Status.BROKEN);
    }

    @Test
    void noVisitsMeansNoStreakAndMilestonesAreOrdered() {
        assertThat(Streaks.evaluate(new TreeSet<>(), 0, d(1)).status()).isEqualTo(Status.NONE);
        assertThat(Streaks.nextMilestone(List.of(14, 3, 7), 3)).isEqualTo(7);
        assertThat(Streaks.nextMilestone(List.of(3, 7), 7)).isNull();
    }
}
