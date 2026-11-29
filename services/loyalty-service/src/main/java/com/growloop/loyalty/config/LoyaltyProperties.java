package com.growloop.loyalty.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("growloop.loyalty")
public record LoyaltyProperties(String issuer, String jwksUri, @DefaultValue("24h") Duration idempotencyTtl) {

    public LoyaltyProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("growloop.loyalty.issuer (JWT_ISSUER) is required");
        }
    }
}
