package com.growloop.purchase.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param maxAmount        PURCHASE_MAX_AMOUNT (ADR-010 §1), default 1,000,000.00
 * @param businessTimeZone the calendar used for STAFF "today" (Phase 3 D2)
 * @param idempotencyTtl   retention of Idempotency-Key records (ADR-011 §1)
 */
@ConfigurationProperties("growloop.purchase")
public record PurchaseProperties(
        String issuer,
        String jwksUri,
        @DefaultValue("1000000.00") BigDecimal maxAmount,
        @DefaultValue("Asia/Kolkata") ZoneId businessTimeZone,
        @DefaultValue("24h") Duration idempotencyTtl) {

    public PurchaseProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("growloop.purchase.issuer (JWT_ISSUER) is required");
        }
        if (maxAmount == null || maxAmount.signum() <= 0 || maxAmount.scale() > 2 || maxAmount.compareTo(new BigDecimal("9999999999.99")) > 0) {
            throw new IllegalStateException("growloop.purchase.max-amount (PURCHASE_MAX_AMOUNT) must be > 0 with at most two decimals");
        }
    }
}
