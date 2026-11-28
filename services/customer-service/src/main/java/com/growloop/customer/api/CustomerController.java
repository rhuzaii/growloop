package com.growloop.customer.api;

import com.growloop.customer.api.Dtos.CustomerProfile;
import com.growloop.customer.api.Dtos.CustomerRegistration;
import com.growloop.customer.api.Dtos.Preferences;
import com.growloop.customer.api.Dtos.RegisterCustomerRequest;
import com.growloop.customer.api.Dtos.UpdatePreferencesRequest;
import com.growloop.customer.service.CustomerService;
import com.growloop.customer.service.CustomerService.Registered;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Customer self-service (contracts/customer/openapi.yaml). */
@RestController
@RequestMapping("/api/v1/customers")
class CustomerController {

    private final CustomerService customers;

    CustomerController(CustomerService customers) {
        this.customers = customers;
    }

    @PostMapping("/register")
    ResponseEntity<CustomerRegistration> register(@Valid @RequestBody RegisterCustomerRequest request) {
        Registered result = customers.register(request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.body());
    }

    @GetMapping("/me")
    CustomerProfile me() {
        return customers.me();
    }

    @PatchMapping("/me")
    CustomerProfile update(@RequestBody JsonNode patch) {
        return customers.update(patch);
    }

    @GetMapping("/me/preferences")
    Preferences preferences() {
        return customers.preferences();
    }

    @PutMapping("/me/preferences")
    Preferences updatePreferences(@Valid @RequestBody UpdatePreferencesRequest request) {
        return customers.updatePreferences(request.marketingConsent());
    }
}
