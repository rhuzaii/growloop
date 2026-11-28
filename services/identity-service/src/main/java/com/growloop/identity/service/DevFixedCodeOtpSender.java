package com.growloop.identity.service;

import com.growloop.identity.config.IdentityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * DEVELOPMENT ONLY (ADR-003): sends nothing; the valid code is GROWLOOP_DEV_OTP. Startup fails if this adapter is
 * selected under the prod profile (StartupGuards). The code is never logged.
 */
@Component
@ConditionalOnProperty(name = "growloop.identity.otp.sender", havingValue = "dev-fixed-code")
class DevFixedCodeOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(DevFixedCodeOtpSender.class);
    private final IdentityProperties properties;

    DevFixedCodeOtpSender(IdentityProperties properties) {
        this.properties = properties;
    }

    @Override
    public String generateCode() {
        return properties.otp().devCode();
    }

    @Override
    public void send(String mobileNumber, String code) {
        log.info("DEV OTP adapter: OTP issued for number ending {} (not sent; use GROWLOOP_DEV_OTP)",
                mobileNumber.substring(Math.max(0, mobileNumber.length() - 2)));
    }
}
