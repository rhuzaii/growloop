package com.growloop.engagement.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Trusted activity facts (ADR-015 G7, E2). A purchase's calendar day is its {@code purchasedAt} in the business time zone,
 * never the server zone or the event's arrival time.
 */
public final class Activity {

    private Activity() {
    }

    /** A non-cancelled purchase. */
    public record Purchase(UUID purchaseId, Instant purchasedAt, BigDecimal amount) {
        public LocalDate day(ZoneId zone) {
            return purchasedAt.atZone(zone).toLocalDate();
        }
    }

    /** A loyalty ledger change caused by a purchase (EARN positive, REVERSAL negative). */
    public record Earning(UUID ledgerEntryId, UUID purchaseId, long delta) {
    }

    public static LocalDate localDay(Instant instant, ZoneId zone) {
        return instant.atZone(zone).toLocalDate();
    }
}
