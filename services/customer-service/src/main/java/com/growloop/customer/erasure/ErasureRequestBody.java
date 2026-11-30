package com.growloop.customer.erasure;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

/** The customer has seen that erasure is irreversible. */
public record ErasureRequestBody(@NotNull @AssertTrue(message = "must be true") Boolean confirm) {
}
