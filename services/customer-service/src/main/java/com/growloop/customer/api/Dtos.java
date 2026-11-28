package com.growloop.customer.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** DTOs of contracts/customer/openapi.yaml. There is deliberately no mobileNumber in any request. */
public final class Dtos {

    private Dtos() {
    }

    public record RegisterCustomerRequest(
            @NotBlank @Pattern(regexp = "^[a-z0-9](?:[a-z0-9-]{1,58}[a-z0-9])$") String joinSlug,
            @NotBlank @Size(max = 120) String fullName,
            @Email @Size(max = 254) String email,
            @Past LocalDate dateOfBirth,
            @NotNull Boolean termsAccepted,
            @NotBlank @Size(max = 20) String termsVersion,
            @NotNull Boolean marketingConsent) {
    }

    public record CustomerRegistration(UUID customerId, UUID businessId, String fullName, String membershipStatus) {
    }

    public record Membership(UUID businessId, String membershipStatus, Instant joinedAt) {
    }

    public record CustomerProfile(UUID customerId, String fullName, String mobileNumber, String email, LocalDate dateOfBirth,
            Instant registeredAt, List<Membership> memberships) {
    }

    public record Preferences(boolean marketingConsent, Instant updatedAt) {
    }

    public record UpdatePreferencesRequest(@NotNull Boolean marketingConsent) {
    }
}
