package com.growloop.rewards.config;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Rewards settings. The code pepper (ADR-009) and the service client secret come only from the environment and are never
 * logged; the service refuses to start without them.
 */
@ConfigurationProperties("growloop.rewards")
public record RewardsProperties(
        String issuer,
        String jwksUri,
        @DefaultValue("24h") Duration idempotencyTtl,
        String codePepper,
        String loyaltyUri,
        String identityTokenUri,
        @DefaultValue("rewards-service") String serviceClientId,
        String serviceClientSecret,
        @DefaultValue("15m") Duration codeTtl,
        @DefaultValue("2m") Duration proofTtl,
        @DefaultValue("20") int verifyFailureLimit,
        @DefaultValue("5m") Duration verifyFailureWindow,
        @DefaultValue("5m") Duration verifyLockout,
        @DefaultValue("15m") Duration reservingGiveUp,
        @DefaultValue("15m") Duration alertAge,
        @DefaultValue("Asia/Kolkata") ZoneId businessTimeZone) {

    public RewardsProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("growloop.rewards.issuer (JWT_ISSUER) is required");
        }
        if (codePepper == null || codePepper.length() < 32) {
            throw new IllegalStateException("growloop.rewards.code-pepper (REDEMPTION_CODE_PEPPER) is required: at least 32 characters");
        }
    }
}
