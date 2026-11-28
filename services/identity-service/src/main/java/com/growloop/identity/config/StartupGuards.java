package com.growloop.identity.config;

import java.util.Arrays;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Refuses unsafe configuration at startup (ADR-003: the development OTP adapter must never run in prod). */
@Component
class StartupGuards implements InitializingBean {

    private final IdentityProperties properties;
    private final Environment environment;

    StartupGuards(IdentityProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        boolean prod = Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (prod && "dev-fixed-code".equals(properties.otp().sender())) {
            throw new IllegalStateException("The dev-fixed-code OTP sender is forbidden in the prod profile");
        }
        if ("dev-fixed-code".equals(properties.otp().sender())
                && (properties.otp().devCode() == null || !properties.otp().devCode().matches("^[0-9]{6}$"))) {
            throw new IllegalStateException("GROWLOOP_DEV_OTP must be a 6-digit code when OTP_SENDER=dev-fixed-code");
        }
        if (properties.hmacKey() == null || properties.hmacKey().length() < 32) {
            throw new IllegalStateException("IDENTITY_HMAC_KEY must be set (at least 32 characters)");
        }
        if (properties.issuer() == null || properties.issuer().isBlank()) {
            throw new IllegalStateException("JWT_ISSUER must be set");
        }
    }
}
