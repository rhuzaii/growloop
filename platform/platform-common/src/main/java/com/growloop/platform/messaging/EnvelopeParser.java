package com.growloop.platform.messaging;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Strict envelope parsing: anything malformed is a {@link PoisonMessageException} (never retried). */
public class EnvelopeParser {

    private final JsonMapper jsonMapper;

    public EnvelopeParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public EventEnvelope parse(String json) {
        JsonNode root;
        try {
            root = jsonMapper.readTree(json);
        } catch (JacksonException e) {
            throw new PoisonMessageException("Event is not valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new PoisonMessageException("Event is not a JSON object");
        }
        try {
            JsonNode payload = root.get("payload");
            if (payload == null || !payload.isObject()) {
                throw new PoisonMessageException("Envelope payload must be an object");
            }
            String occurredAt = text(root, "occurredAt");
            if (!occurredAt.endsWith("Z")) {
                throw new PoisonMessageException("occurredAt must be UTC");
            }
            return new EventEnvelope(
                    uuid(root, "eventId"), text(root, "eventType"), root.path("eventVersion").asInt(0),
                    Instant.parse(occurredAt), text(root, "producer"), text(root, "aggregateType"),
                    uuid(root, "aggregateId"), nullableUuid(root, "businessId"), uuid(root, "correlationId"),
                    nullableUuid(root, "causationId"), payload);
        } catch (PoisonMessageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PoisonMessageException("Invalid envelope: " + e.getMessage(), e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new PoisonMessageException("Envelope field '" + field + "' is required");
        }
        return value.asString();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static @Nullable UUID nullableUuid(JsonNode node, String field) {
        if (!node.has(field)) {
            throw new PoisonMessageException("Envelope field '" + field + "' is required (may be null)");
        }
        JsonNode value = node.get(field);
        return value.isNull() ? null : UUID.fromString(value.asString());
    }
}
