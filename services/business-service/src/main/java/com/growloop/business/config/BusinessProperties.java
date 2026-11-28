package com.growloop.business.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("growloop.business")
public record BusinessProperties(
        String issuer,
        String jwksUri,
        String identityInternalUri,
        String identityTokenUri,
        String serviceClientId,
        String serviceClientSecret,
        String ticketEncryptionKey,
        String customerPortalBaseUrl,
        Duration workerDelay,
        int maxAttempts,
        Duration maxPendingAge) {
}
