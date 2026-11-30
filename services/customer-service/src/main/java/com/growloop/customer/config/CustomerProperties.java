package com.growloop.customer.config;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("growloop.customer")
public record CustomerProperties(
        String issuer,
        String jwksUri,
        String identityInternalUri,
        String identityTokenUri,
        String serviceClientId,
        String serviceClientSecret,
        String businessPublicUri,
        String termsVersion,
        @DefaultValue("Asia/Kolkata") ZoneId businessTimeZone,
        @DefaultValue("10m") Duration reauthWindow,
        @DefaultValue("7d") Duration erasureStallAfter) {
}
