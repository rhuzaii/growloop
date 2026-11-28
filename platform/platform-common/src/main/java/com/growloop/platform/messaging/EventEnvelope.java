package com.growloop.platform.messaging;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Technical event envelope ({@code contracts/shared/event-envelope.schema.json}). Payloads are owned by producers. */
public record EventEnvelope(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        String producer,
        String aggregateType,
        UUID aggregateId,
        @Nullable UUID businessId,
        UUID correlationId,
        @Nullable UUID causationId,
        JsonNode payload) {
}
