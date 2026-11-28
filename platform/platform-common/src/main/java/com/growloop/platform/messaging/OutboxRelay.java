package com.growloop.platform.messaging;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Publishes PENDING outbox rows in occurrence order (05 §4): sends with acks=all, marks PUBLISHED; failures back off
 * exponentially and become FAILED (alerting) after {@link #MAX_ATTEMPTS}. Rows are never dropped.
 */
public class OutboxRelay {

    public static final int MAX_ATTEMPTS = 10;
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper jsonMapper;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.jsonMapper = jsonMapper;
    }

    private record Row(UUID id, String topic, String partitionKey, String eventType, int eventVersion, String producer,
            String aggregateType, UUID aggregateId, UUID businessId, UUID correlationId, UUID causationId,
            Timestamp occurredAt, String payload, int attempts) {
    }

    /** Publishes up to {@code batchSize} due events; returns how many were published. */
    public int publishBatch(int batchSize) {
        Integer published = tx.execute(status -> {
            List<Row> rows = jdbc.query("""
                    select id, topic, partition_key, event_type, event_version, producer, aggregate_type, aggregate_id,
                           business_id, correlation_id, causation_id, occurred_at, payload::text as payload, attempts
                    from outbox_events
                    where status = 'PENDING' and next_attempt_at <= now()
                    order by occurred_at, id
                    limit ?
                    for update skip locked
                    """,
                    (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("topic"), rs.getString("partition_key"),
                            rs.getString("event_type"), rs.getInt("event_version"), rs.getString("producer"),
                            rs.getString("aggregate_type"), rs.getObject("aggregate_id", UUID.class),
                            rs.getObject("business_id", UUID.class), rs.getObject("correlation_id", UUID.class),
                            rs.getObject("causation_id", UUID.class), rs.getTimestamp("occurred_at"), rs.getString("payload"),
                            rs.getInt("attempts")),
                    batchSize);
            int count = 0;
            for (Row row : rows) {
                MDC.put("correlationId", row.correlationId().toString());
                try {
                    kafka.send(row.topic(), row.partitionKey(), envelope(row)).get(10, TimeUnit.SECONDS);
                    jdbc.update("update outbox_events set status = 'PUBLISHED', published_at = now(), last_error = null where id = ?",
                            row.id());
                    count++;
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    int attempts = row.attempts() + 1;
                    String next = attempts >= MAX_ATTEMPTS ? "FAILED" : "PENDING";
                    Duration backoff = Duration.ofSeconds(Math.min(300, (long) Math.pow(2, attempts)));
                    jdbc.update("update outbox_events set status = ?, attempts = ?, next_attempt_at = ?, last_error = ? where id = ?",
                            next, attempts, Timestamp.from(Instant.now().plus(backoff)), truncate(e.toString()), row.id());
                    log.warn("Outbox publish failed eventId={} eventType={} attempt={} status={}", row.id(), row.eventType(),
                            attempts, next);
                    break; // keep per-key ordering: stop this batch at the first failure
                } finally {
                    MDC.remove("correlationId");
                }
            }
            return count;
        });
        return published == null ? 0 : published;
    }

    /** Deletes published rows older than the retention window (05 §4: 7 days). */
    public int purgePublished(Duration retention) {
        return jdbc.update("delete from outbox_events where status = 'PUBLISHED' and published_at < ?",
                Timestamp.from(Instant.now().minus(retention)));
    }

    private String envelope(Row row) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("eventId", row.id().toString());
        node.put("eventType", row.eventType());
        node.put("eventVersion", row.eventVersion());
        node.put("occurredAt", row.occurredAt().toInstant().toString());
        node.put("producer", row.producer());
        node.put("aggregateType", row.aggregateType());
        node.put("aggregateId", row.aggregateId().toString());
        node.put("businessId", row.businessId() == null ? null : row.businessId().toString());
        node.put("correlationId", row.correlationId().toString());
        node.put("causationId", row.causationId() == null ? null : row.causationId().toString());
        node.set("payload", jsonMapper.readTree(row.payload()));
        return jsonMapper.writeValueAsString(node);
    }

    private static String truncate(String s) {
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}
