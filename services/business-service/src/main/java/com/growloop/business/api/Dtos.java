package com.growloop.business.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** DTOs of contracts/business/openapi.yaml. */
public final class Dtos {

    private Dtos() {
    }

    public static final String E164 = "^\\+[1-9][0-9]{7,14}$";
    public static final String SLUG = "^[a-z0-9](?:[a-z0-9-]{1,58}[a-z0-9])$";

    public record Address(@NotBlank @Size(max = 200) String line1, @Size(max = 200) String line2,
            @NotBlank @Size(max = 100) String city, @Size(max = 100) String state, @Size(max = 20) String postalCode,
            @NotBlank @Pattern(regexp = "^[A-Z]{2}$") String country) {
    }

    public record RegisterBusinessRequest(@NotBlank String registrationTicket, @NotBlank @Size(min = 2, max = 120) String businessName,
            @Size(max = 500) String description, @Pattern(regexp = E164) String phone, @Valid Address address) {
    }

    public record RegistrationStatus(UUID registrationId, String status, UUID businessId, String failureCode) {
    }

    public record PublicBusiness(UUID businessId, String name, String logoUrl, String joinSlug, String status) {
    }

    public record BusinessProfile(UUID businessId, String businessCode, String name, String description, String phone,
            Address address, String logoUrl, String operatingHours, String joinSlug, String status, long version) {
    }

    public record UpdateBusinessRequest(@NotBlank @Size(min = 2, max = 120) String name, @Size(max = 500) String description,
            @Pattern(regexp = E164) String phone, @Valid Address address,
            @Size(max = 500) @Pattern(regexp = "^https?://.+") String logoUrl, @Size(max = 300) String operatingHours) {
    }

    public record JoinSlugRequest(@NotBlank @Pattern(regexp = SLUG) String joinSlug) {
    }

    public record BusinessStatusRequest(@NotBlank @Pattern(regexp = "^(ACTIVE|INACTIVE)$") String status) {
    }

    public record JoinLink(String joinUrl) {
    }

    public record StaffMember(UUID staffId, UUID userId, String displayName, String email, String role, String status,
            String rolePending, long version) {
    }

    public record StaffPage(List<StaffMember> items, int page, int size, long totalElements, int totalPages) {
    }

    public record AddStaffRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 120) String displayName,
            @NotBlank @Pattern(regexp = "^(MANAGER|STAFF)$") String role) {
    }

    public record ChangeRoleRequest(@NotNull @Pattern(regexp = "^(MANAGER|STAFF)$") String role) {
    }

    public record ActivationCode(String activationCode, String expiresAt) {
    }
}
