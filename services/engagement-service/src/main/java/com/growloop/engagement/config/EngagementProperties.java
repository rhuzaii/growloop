package com.growloop.engagement.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Engagement settings; the service client secret comes only from the environment and is never logged. */
@ConfigurationProperties("growloop.engagement")
public record EngagementProperties(
        String issuer,
        String jwksUri,
        String loyaltyUri,
        String identityTokenUri,
        @DefaultValue("engagement-service") String serviceClientId,
        String serviceClientSecret,
        @DefaultValue("24h") Duration endGrace) {

    public EngagementProperties {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("growloop.engagement.issuer (JWT_ISSUER) is required");
        }
    }
}
