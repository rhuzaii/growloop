package com.growloop.purchase.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class SummaryWindowsTest {

    @Test
    void daysStartAtLocalMidnightInTheBusinessTimeZone() {
        SummaryWindows w = SummaryWindows.of(LocalDate.parse("2026-11-30"), ZoneId.of("Asia/Kolkata"));
        // Kolkata is UTC+05:30, so local midnight is 18:30 UTC of the previous day.
        assertThat(w.todayStart()).isEqualTo(Instant.parse("2026-11-29T18:30:00Z"));
        assertThat(w.end()).isEqualTo(Instant.parse("2026-11-30T18:30:00Z"));
        assertThat(w.start7()).isEqualTo(Instant.parse("2026-11-23T18:30:00Z"));
        assertThat(w.start30()).isEqualTo(Instant.parse("2026-10-31T18:30:00Z"));
    }

    @Test
    void windowsAreNestedAndIncludeToday() {
        SummaryWindows w = SummaryWindows.of(LocalDate.parse("2026-02-10"), ZoneId.of("Asia/Kolkata"));
        assertThat(w.start30()).isBefore(w.start7());
        assertThat(w.start7()).isBefore(w.todayStart());
        assertThat(w.todayStart()).isBefore(w.end());
        assertThat(Duration.between(w.start7(), w.end())).isEqualTo(Duration.ofDays(7));
        assertThat(Duration.between(w.start30(), w.end())).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void aDaylightSavingDayIsNotTwentyFourHours() {
        // New York springs forward on 2026-03-08: that local day has 23 hours, and the windows follow the calendar, not the clock.
        SummaryWindows w = SummaryWindows.of(LocalDate.parse("2026-03-08"), ZoneId.of("America/New_York"));
        assertThat(Duration.between(w.todayStart(), w.end())).isEqualTo(Duration.ofHours(23));
        assertThat(w.todayStart()).isEqualTo(Instant.parse("2026-03-08T05:00:00Z"));
        assertThat(w.start7()).isEqualTo(Instant.parse("2026-03-02T05:00:00Z"));
    }
}
