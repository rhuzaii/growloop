package com.growloop.identity.api;

import com.growloop.identity.api.Dtos.OtpRequest;
import com.growloop.identity.api.Dtos.OtpRequestResponse;
import com.growloop.identity.api.Dtos.OtpVerifyRequest;
import com.growloop.identity.api.Dtos.TokenResponse;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.service.OtpService;
import com.growloop.identity.service.SessionService;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Customer mobile OTP authentication (ADR-003). */
@RestController
@RequestMapping("/api/v1/auth/customer/otp")
class CustomerAuthController {

    private final OtpService otp;
    private final SessionService sessions;

    CustomerAuthController(OtpService otp, SessionService sessions) {
        this.otp = otp;
        this.sessions = sessions;
    }

    @PostMapping("/request")
    ResponseEntity<OtpRequestResponse> request(@Valid @RequestBody OtpRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(otp.request(request.mobileNumber()));
    }

    @PostMapping("/verify")
    ResponseEntity<TokenResponse> verify(@Valid @RequestBody OtpVerifyRequest request) {
        IdentityEntity customer = otp.verify(request.otpRequestId(), request.mobileNumber(), request.otp());
        return SessionCookies.withSession(sessions.startCustomerSession(customer, Instant.now()));
    }
}
