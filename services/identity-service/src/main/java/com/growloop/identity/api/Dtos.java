package com.growloop.identity.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request/response DTOs of contracts/identity/openapi.yaml. Never JPA entities. */
public final class Dtos {

    private Dtos() {
    }

    public static final String E164 = "^\\+[1-9][0-9]{7,14}$";

    public record Membership(UUID businessId, String businessLabel, String role) {
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn, String csrfToken,
            String principalType, UUID activeBusinessId, String role, boolean requiresBusinessSelection,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Membership> memberships) {
    }

    public record OwnerRegistrationRequest(@NotBlank @Size(max = 120) String ownerName,
            @NotBlank @Email @Size(max = 254) String email, @NotNull @Size(min = 1, max = 256) String password) {
    }

    public record OwnerRegistrationResponse(String registrationTicket, Instant expiresAt) {
    }

    public record LoginRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {
    }

    public record StaffActivationRequest(@NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Pattern(regexp = "^[0-9A-Za-z]{5}-?[0-9A-Za-z]{5}$") String activationCode,
            @NotNull @Size(min = 1, max = 256) String password) {
    }

    public record ActiveBusinessRequest(@NotNull UUID businessId) {
    }

    public record OtpRequest(@NotBlank @Pattern(regexp = E164) String mobileNumber) {
    }

    public record OtpRequestResponse(UUID otpRequestId, Instant expiresAt, Instant resendAvailableAt) {
    }

    public record OtpVerifyRequest(@NotNull UUID otpRequestId, @NotBlank @Pattern(regexp = E164) String mobileNumber,
            @NotBlank @Pattern(regexp = "^[0-9]{6}$") String otp) {
    }

    public record MeResponse(UUID userId, String principalType, UUID activeBusinessId, String role,
            List<Membership> memberships) {
    }

    public record ServiceTokenResponse(@JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType, @JsonProperty("expires_in") long expiresIn, String scope) {
    }

    public record OwnerActivationRequest(@NotNull UUID registrationId, @NotBlank String registrationTicket,
            @NotNull UUID businessId, @NotBlank @Size(max = 120) String businessLabel) {
    }

    public record OwnerActivationResponse(UUID userId, String email, String displayName) {
    }

    public record StaffProvisioningRequest(@NotNull UUID operationId, @NotNull UUID businessId,
            @NotBlank @Size(max = 120) String businessLabel, @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 120) String displayName, @NotBlank @Pattern(regexp = "^(MANAGER|STAFF)$") String role) {
    }

    public record StaffProvisioningResponse(UUID userId, String identityStatus) {
    }

    public record ActivationCodeRequest(@NotNull UUID businessId) {
    }

    public record ActivationCodeResponse(String activationCode, Instant expiresAt) {
    }

    public record Grant(UUID userId, UUID businessId, String role, String status, String identityStatus, long version) {
    }

    public record GrantUpdateRequest(@NotNull UUID operationId, @NotBlank @Pattern(regexp = "^(MANAGER|STAFF)$") String role,
            @NotBlank @Pattern(regexp = "^(ACTIVE|SUSPENDED)$") String status, @NotNull Long expectedVersion) {
    }

    public record BusinessLabelRequest(@NotNull UUID operationId, @NotBlank @Size(max = 120) String label) {
    }

    public record CustomerContact(UUID customerId, String mobileNumber, Instant verifiedAt, String status) {
    }
}
