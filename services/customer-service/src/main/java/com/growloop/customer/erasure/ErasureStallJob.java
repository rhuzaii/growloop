package com.growloop.customer.erasure;

import com.growloop.customer.config.CustomerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Raises one alert per erasure request that is still unconfirmed after the stall age (ADR-012: 7 days): a WARN log line and
 * the counter {@code growloop.customer.erasure.stalled}. Operators resolve it; nothing is retried or completed here.
 */
@Component
public class ErasureStallJob {

    private static final Logger log = LoggerFactory.getLogger(ErasureStallJob.class);

    private final JdbcTemplate jdbc;
    private final CustomerProperties properties;
    private final Counter stalled;

    ErasureStallJob(JdbcTemplate jdbc, CustomerProperties properties, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.stalled = Counter.builder("growloop.customer.erasure.stalled").description("Erasure requests unconfirmed past the stall age")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${growloop.customer.erasure-stall-check-delay:1h}")
    public void run() {
        check(Instant.now());
    }

    /** Returns the IDs alerted by this run. */
    @Transactional
    public List<UUID> check(Instant now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select id, customer_id, required_participants, requested_at from erasure_requests
                where status = 'REQUESTED' and stall_alerted_at is null and requested_at < ? order by requested_at for update skip locked""",
                Timestamp.from(now.minus(properties.erasureStallAfter())));
        List<UUID> alerted = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            UUID id = (UUID) r.get("id");
            List<String> missing = new ArrayList<>(required(r.get("required_participants")));
            missing.removeAll(jdbc.queryForList("select service from erasure_confirmations where erasure_request_id = ?", String.class, id));
            log.warn("Erasure request {} for customer {} is unconfirmed since {}; missing participants: {}", id, r.get("customer_id"),
                    ((Timestamp) r.get("requested_at")).toInstant(), missing);
            stalled.increment();
            jdbc.update("update erasure_requests set stall_alerted_at = ? where id = ?", Timestamp.from(now), id);
            alerted.add(id);
        }
        return alerted;
    }

    private static List<String> required(Object column) {
        try {
            return Arrays.asList((String[]) ((Array) column).getArray());
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
