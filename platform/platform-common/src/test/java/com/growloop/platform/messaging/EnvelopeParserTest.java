package com.growloop.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EnvelopeParserTest {

    private final EnvelopeParser parser = new EnvelopeParser(JsonMapper.builder().build());

    private static final String VALID = """
            {"eventId":"e7f80912-a3b4-4c5d-8e6f-708192a3b4c5","eventType":"CustomerRegistered","eventVersion":1,
             "occurredAt":"2026-11-28T10:02:00Z","producer":"customer-service","aggregateType":"CustomerMembership",
             "aggregateId":"c5d6e7f8-0912-4a3b-8c4d-5e6f70819203","businessId":"1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f",
             "correlationId":"3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10","causationId":null,"payload":{"a":1}}
            """;

    @Test
    void parsesValidEnvelope() {
        EventEnvelope e = parser.parse(VALID);
        assertThat(e.eventType()).isEqualTo("CustomerRegistered");
        assertThat(e.causationId()).isNull();
        assertThat(e.payload().get("a").asInt()).isEqualTo(1);
    }

    @Test
    void malformedMessagesArePoison() {
        assertThatThrownBy(() -> parser.parse("not json")).isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> parser.parse(VALID.replace("\"eventId\":\"e7f80912-a3b4-4c5d-8e6f-708192a3b4c5\",", "")))
                .isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> parser.parse(VALID.replace("10:02:00Z", "10:02:00+05:30")))
                .isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> parser.parse(VALID.replace("\"businessId\":\"1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f\",", "")))
                .isInstanceOf(PoisonMessageException.class);
    }
}
