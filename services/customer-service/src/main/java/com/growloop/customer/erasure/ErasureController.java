package com.growloop.customer.erasure;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Account erasure requests (ADR-012, contracts/customer/openapi.yaml). The customer is always the token's sub. */
@RestController
class ErasureController {

    private final ErasureService erasure;

    ErasureController(ErasureService erasure) {
        this.erasure = erasure;
    }

    @PostMapping("/api/v1/customers/me/erasure-requests")
    ResponseEntity<ErasureRequestView> request(@Valid @RequestBody ErasureRequestBody body) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(erasure.request());
    }

    @GetMapping("/api/v1/customers/me/erasure-requests/{erasureRequestId}")
    ErasureRequestView get(@PathVariable UUID erasureRequestId) {
        return erasure.get(erasureRequestId);
    }
}
