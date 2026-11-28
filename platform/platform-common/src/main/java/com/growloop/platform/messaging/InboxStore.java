package com.growloop.platform.messaging;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Consumer-side idempotency (05 §4): one row per processed eventId in the service's {@code processed_events} table. */
public class InboxStore {

    private final JdbcTemplate jdbc;
    private final String consumer;

    public InboxStore(JdbcTemplate jdbc, String consumer) {
        this.jdbc = jdbc;
        this.consumer = consumer;
    }

    /**
     * Records the event as processed within the caller's transaction. Returns {@code false} when it was already
     * processed (duplicate delivery): the caller must then skip all side effects.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markProcessed(UUID eventId, String eventType, String outcome) {
        return jdbc.update("""
                insert into processed_events (event_id, event_type, consumer, processed_at, outcome)
                values (?, ?, ?, now(), ?) on conflict (event_id) do nothing
                """, eventId, eventType, consumer, outcome) == 1;
    }
}
