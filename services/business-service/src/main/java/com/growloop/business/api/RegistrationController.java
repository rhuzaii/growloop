package com.growloop.business.api;

import com.growloop.business.api.Dtos.PublicBusiness;
import com.growloop.business.api.Dtos.RegisterBusinessRequest;
import com.growloop.business.api.Dtos.RegistrationStatus;
import com.growloop.business.service.BusinessProfileService;
import com.growloop.business.service.RegistrationService;
import com.growloop.business.service.RegistrationService.Result;
import com.growloop.platform.web.ApiException;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public registration workflow and public lookup (contracts/business/openapi.yaml). */
@RestController
@RequestMapping("/api/v1/businesses")
class RegistrationController {

    private final RegistrationService registrations;
    private final BusinessProfileService profiles;

    RegistrationController(RegistrationService registrations, BusinessProfileService profiles) {
        this.registrations = registrations;
        this.profiles = profiles;
    }

    @PostMapping("/register")
    ResponseEntity<RegistrationStatus> register(@RequestHeader(name = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody RegisterBusinessRequest request) {
        Result result = registrations.register(key, request);
        if (result.httpStatus() >= 400) {
            String code = result.status().failureCode();
            throw new ApiException(HttpStatus.valueOf(result.httpStatus()), code, "Registration failed",
                    "EMAIL_ALREADY_REGISTERED".equals(code) ? "An account with this email already exists."
                            : "The registration ticket is invalid, expired or already used. Start again.");
        }
        return ResponseEntity.status(result.httpStatus()).body(result.status());
    }

    @GetMapping("/registrations/{registrationId}")
    RegistrationStatus status(@PathVariable UUID registrationId) {
        return registrations.status(registrationId);
    }

    @GetMapping("/public/{joinSlug}")
    PublicBusiness publicBusiness(@PathVariable String joinSlug) {
        return profiles.publicBySlug(joinSlug);
    }
}
