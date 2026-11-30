package com.growloop.purchase.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * The calendar windows of the summary (ADR-011 §8): business calendar days that all end after today, so today is within the
 * last 7 days, which is within the last 30 days. Every start is the first instant of a local day (never "now minus 24 h"),
 * so the windows stay correct across daylight-saving changes.
 *
 * @param todayStart first instant of today
 * @param end        first instant of tomorrow (exclusive upper bound of every window)
 * @param start7     first instant of the day 6 days before today
 * @param start30    first instant of the day 29 days before today
 */
record SummaryWindows(Instant todayStart, Instant end, Instant start7, Instant start30) {

    static SummaryWindows of(LocalDate today, ZoneId zone) {
        return new SummaryWindows(today.atStartOfDay(zone).toInstant(), today.plusDays(1).atStartOfDay(zone).toInstant(),
                today.minusDays(6).atStartOfDay(zone).toInstant(), today.minusDays(29).atStartOfDay(zone).toInstant());
    }
}
