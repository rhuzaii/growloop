package com.growloop.identity.service;

/** OTP delivery provider (ADR-003). The production SMS adapter is chosen before Phase 8 (OI-3). */
public interface OtpSender {

    /** Produces the code to send. */
    String generateCode();

    /** Delivers the code. Implementations must never log the code or the full number. */
    void send(String mobileNumber, String code);
}
