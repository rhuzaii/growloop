package com.growloop.identity.api;

import com.growloop.identity.api.Dtos.ActivationCodeRequest;
import com.growloop.identity.api.Dtos.ActivationCodeResponse;
import com.growloop.identity.api.Dtos.BusinessLabelRequest;
import com.growloop.identity.api.Dtos.CustomerContact;
import com.growloop.identity.api.Dtos.Grant;
import com.growloop.identity.api.Dtos.GrantUpdateRequest;
import com.growloop.identity.api.Dtos.OwnerActivationRequest;
import com.growloop.identity.api.Dtos.OwnerActivationResponse;
import com.growloop.identity.api.Dtos.ServiceTokenResponse;
import com.growloop.identity.api.Dtos.StaffProvisioningRequest;
import com.growloop.identity.api.Dtos.StaffProvisioningResponse;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.identity.service.OwnerRegistrationService;
import com.growloop.identity.service.ServiceClientService;
import com.growloop.identity.service.StaffService;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service endpoints (service tokens + scopes enforced by SecurityConfig). Never routed by the Gateway. */
@RestController
@RequestMapping("/internal/v1")
class InternalController {

    private final ServiceClientService clients;
    private final OwnerRegistrationService registrations;
    private final StaffService staff;
    private final IdentityRepository identities;

    InternalController(ServiceClientService clients, OwnerRegistrationService registrations, StaffService staff,
            IdentityRepository identities) {
        this.clients = clients;
        this.registrations = registrations;
        this.staff = staff;
        this.identities = identities;
    }

    @PostMapping(path = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<ServiceTokenResponse> token(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
            @RequestParam(name = "grant_type", required = false) String grantType,
            @RequestParam(name = "audience", required = false) String audience,
            @RequestParam(name = "scope", required = false) String scope) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(clients.issue(auth, grantType, audience, scope));
    }

    @PostMapping("/owner-activations")
    OwnerActivationResponse activateOwner(@Valid @RequestBody OwnerActivationRequest request) {
        return registrations.activate(request, caller());
    }

    @PostMapping("/staff-provisionings")
    StaffProvisioningResponse provision(@Valid @RequestBody StaffProvisioningRequest request) {
        return staff.provision(request, caller());
    }

    @PostMapping("/staff/{userId}/activation-codes")
    ResponseEntity<ActivationCodeResponse> activationCode(@PathVariable UUID userId,
            @Valid @RequestBody ActivationCodeRequest request) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(staff.issueActivationCode(userId, request.businessId(), caller()));
    }

    @GetMapping("/grants")
    List<Grant> grants(@RequestParam UUID businessId) {
        return staff.grantsOf(businessId);
    }

    @PutMapping("/grants/{userId}/{businessId}")
    Grant updateGrant(@PathVariable UUID userId, @PathVariable UUID businessId, @Valid @RequestBody GrantUpdateRequest request) {
        return staff.updateGrant(userId, businessId, request, caller());
    }

    @PutMapping("/business-labels/{businessId}")
    ResponseEntity<Void> relabel(@PathVariable UUID businessId, @Valid @RequestBody BusinessLabelRequest request) {
        staff.relabel(businessId, request, caller());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/customer-identities/{customerId}/contact")
    CustomerContact contact(@PathVariable UUID customerId) {
        IdentityEntity identity = identities.findById(customerId)
                .filter(i -> IdentityEntity.CUSTOMER.equals(i.getPrincipalType()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Customer identity not found."));
        if ("ERASED".equals(identity.getStatus())) {
            throw new ApiException(HttpStatus.GONE, "CUSTOMER_IDENTITY_ERASED", "Erased", "The customer identity was erased.");
        }
        return new CustomerContact(identity.getId(), identity.getMobileNumber(), identity.getMobileVerifiedAt(), identity.getStatus());
    }

    private static String caller() {
        return GrowLoopPrincipal.require().subject();
    }
}
