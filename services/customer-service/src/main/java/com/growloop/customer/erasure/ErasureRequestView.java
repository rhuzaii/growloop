package com.growloop.customer.erasure;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** contracts/customer/openapi.yaml ErasureRequest. */
public record ErasureRequestView(UUID erasureRequestId, String status, Instant requestedAt, @Nullable Instant completedAt) {
}
