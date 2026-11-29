package com.growloop.rewards.service;

import com.growloop.platform.web.ApiException;
import com.growloop.rewards.config.RewardsProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotency-Key records (ADR-011 §1) for operations that span a call to Loyalty and therefore several transactions.
 * The first request claims (scope, key) as PENDING together with the resource it works on (the redemptionId); the final
 * response is stored as COMPLETE. A concurrent duplicate gets {@code 409 IDEMPOTENCY_KEY_IN_PROGRESS}; a different body
 * {@code 422 IDEMPOTENCY_KEY_REUSED}. A PENDING record older than {@link #ABANDONED_AFTER} (the process died mid-request) is
 * handed back as a replay of its resource. Stored responses never contain a redemption code.
 */
@Service
public class IdempotencyStore {

    public static final String KEY_FORMAT = "^[A-Za-z0-9_-]{16,64}$";
    static final Duration ABANDONED_AFTER = Duration.ofSeconds(30);

    /** fresh: run the operation on resourceId. Otherwise replay: status/body are the stored response (null when abandoned). */
    public record Claim(boolean fresh, UUID resourceId, @Nullable Integer status, @Nullable JsonNode body) {
    }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final RewardsProperties properties;

    IdempotencyStore(JdbcTemplate jdbc, JsonMapper json, RewardsProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
    }

    public static void requireKey(@Nullable String key) {
        if (key == null || key.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key required",
                    "This operation requires an Idempotency-Key header.");
        }
        if (!key.matches(KEY_FORMAT)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                    "Idempotency-Key must be 16-64 characters from A-Z, a-z, 0-9, '-' and '_'.");
        }
    }

    public static String fingerprint(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Row(String fingerprint, String state, @Nullable UUID resourceId, @Nullable Integer status, @Nullable String body,
            Instant createdAt) {
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Claim claim(String scope, String key, String fingerprint, UUID newResourceId) {
        Instant now = Instant.now();
        jdbc.update("delete from idempotency_records where scope = ? and idem_key = ? and expires_at <= now()", scope, key);
        int inserted = jdbc.update("""
                insert into idempotency_records (scope, idem_key, request_fingerprint, state, resource_id, created_at, expires_at)
                values (?, ?, ?, 'PENDING', ?, ?, ?) on conflict (scope, idem_key) do nothing""", scope, key, fingerprint, newResourceId,
                Timestamp.from(now), Timestamp.from(now.plus(properties.idempotencyTtl())));
        if (inserted == 1) {
            return new Claim(true, newResourceId, null, null);
        }
        List<Row> rows = jdbc.query("""
                select request_fingerprint, state, resource_id, response_status, response_body::text, created_at from idempotency_records
                where scope = ? and idem_key = ? for update""", (rs, i) -> new Row(rs.getString(1), rs.getString(2),
                rs.getObject(3, UUID.class), (Integer) rs.getObject(4), rs.getString(5), rs.getTimestamp(6).toInstant()), scope, key);
        Row row = rows.getFirst();
        if (!row.fingerprint().equals(fingerprint)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", "Idempotency key reused",
                    "This Idempotency-Key was already used with a different request.");
        }
        UUID resource = row.resourceId() == null ? newResourceId : row.resourceId();
        if ("COMPLETE".equals(row.state())) {
            return new Claim(false, resource, row.status(), row.body() == null ? null : json.readTree(row.body()));
        }
        if (row.createdAt().isAfter(now.minus(ABANDONED_AFTER))) {
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_IN_PROGRESS", "Request in progress",
                    "A request with this Idempotency-Key is still being processed. Retry shortly.", true);
        }
        return new Claim(false, resource, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(String scope, String key, int status, JsonNode body) {
        jdbc.update("update idempotency_records set state = 'COMPLETE', response_status = ?, response_body = cast(? as jsonb) where scope = ? and idem_key = ?",
                status, json.writeValueAsString(body), scope, key);
    }

    /** Retryable failures store nothing, so the client can retry with the same key. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void abandon(String scope, String key) {
        jdbc.update("delete from idempotency_records where scope = ? and idem_key = ? and state = 'PENDING'", scope, key);
    }

    public JsonNode problem(ApiException e) {
        return json.createObjectNode().put("code", e.getCode()).put("title", e.getTitle()).put("detail", e.getMessage());
    }

    public static ApiException replayedProblem(int status, JsonNode body) {
        return new ApiException(HttpStatus.valueOf(status), body.path("code").asString("CONFLICT"), body.path("title").asString("Request failed"),
                body.path("detail").asString(""));
    }
}
