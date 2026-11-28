package com.growloop.customer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("growloop.customer")
public record CustomerProperties(
        String issuer,
        String jwksUri,
        String identityInternalUri,
        String identityTokenUri,
        String serviceClientId,
        String serviceClientSecret,
        String businessPublicUri,
        String termsVersion) {
}
