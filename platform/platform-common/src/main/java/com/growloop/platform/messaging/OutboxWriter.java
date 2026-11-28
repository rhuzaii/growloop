package com.growloop.platform.messaging;

import com.growloop.platform.web.CorrelationId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends an event to the service's {@code outbox_events} table INSIDE the caller's transaction (05 §4, ADR-006):
 * the event exists if and only if the domain change committed. {@link OutboxRelay} publishes it afterwards.
 */
public class OutboxWriter {

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;
    private final String producer;

    public OutboxWriter(JdbcTemplate jdbc, JsonMapper jsonMapper, String producer) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
        this.producer = producer;
    }

    /** Returns the eventId. Must be called within an existing transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String topic, String partitionKey, String eventType, int eventVersion, String aggregateType,
            UUID aggregateId, @Nullable UUID businessId, @Nullable UUID causationId, Object payload) {
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.fromString(CorrelationId.current().orElseGet(() -> CorrelationId.resolve(null)));
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                insert into outbox_events (id, topic, partition_key, event_type, event_version, producer, aggregate_type,
                    aggregate_id, business_id, correlation_id, causation_id, occurred_at, payload, status, attempts, next_attempt_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), 'PENDING', 0, ?)
                """,
                eventId, topic, partitionKey, eventType, eventVersion, producer, aggregateType, aggregateId, businessId,
                correlationId, causationId, now, jsonMapper.writeValueAsString(payload), now);
        return eventId;
    }
}
