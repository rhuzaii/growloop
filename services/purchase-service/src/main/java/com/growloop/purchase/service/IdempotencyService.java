package com.growloop.purchase.service;

import com.growloop.platform.web.ApiException;
import com.growloop.purchase.config.PurchaseProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Idempotency-Key handling of ADR-011 §1. One database transaction holds: a transaction-scoped advisory lock on
 * (scope, key), the lookup, the domain change and the stored result, so
 * <ul>
 *   <li>a second request with the same key while the first runs gets {@code 409 IDEMPOTENCY_KEY_IN_PROGRESS};</li>
 *   <li>after it commits, the same key and body replays the stored response; a different body is {@code 422};</li>
 *   <li>the primary key (scope, key) is the last line of defence against concurrent duplicates.</li>
 * </ul>
 * Retryable failures (for example {@code CUSTOMER_LINK_PENDING}) roll back and store nothing. Non-retryable 4xx
 * outcomes are stored; actions must therefore raise them <b>before</b> writing anything.
 */
@Service
public class IdempotencyService {

    public static final String KEY_FORMAT = "^[A-Za-z0-9_-]{16,64}$";

    /** A response to send: fresh or replayed. */
    public record Outcome(int status, JsonNode body, boolean replayed) {
    }

    private record Stored(String fingerprint, int status, String body) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final PurchaseProperties properties;

    IdempotencyService(JdbcTemplate jdbc, TransactionTemplate tx, JsonMapper json, PurchaseProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
        this.properties = properties;
    }

    public static void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key required",
                    "This operation requires an Idempotency-Key header.");
        }
        if (!key.matches(KEY_FORMAT)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                    "Idempotency-Key must be 16-64 characters from A-Z, a-z, 0-9, '-' and '_'.");
        }
    }

    /** SHA-256 (hex) of the canonical request: the serialized body plus the path parameters. */
    public String fingerprint(Object body, String... pathParameters) {
        String canonical = json.writeValueAsString(body) + "|" + String.join("|", pathParameters);
        return sha256Hex(canonical);
    }

    /**
     * Runs {@code action} at most once per (scope, key). {@code action} returns the HTTP status and body to store.
     */
    public Outcome execute(String scope, String key, String fingerprint, Supplier<Outcome> action) {
        Object result = tx.execute(status -> {
            Boolean locked = jdbc.queryForObject("select pg_try_advisory_xact_lock(?)", Boolean.class, lockId(scope, key));
            if (!Boolean.TRUE.equals(locked)) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_IN_PROGRESS", "Request in progress",
                        "A request with this Idempotency-Key is still being processed. Retry shortly.", true);
            }
            List<Stored> existing = jdbc.query("""
                    select request_fingerprint, response_status, response_body::text as body from idempotency_records
                    where scope = ? and idem_key = ? and expires_at > now()
                    """, (rs, i) -> new Stored(rs.getString(1), rs.getInt(2), rs.getString(3)), scope, key);
            if (!existing.isEmpty()) {
                Stored stored = existing.getFirst();
                if (!stored.fingerprint().equals(fingerprint)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", "Idempotency key reused",
                            "This Idempotency-Key was already used with a different request.");
                }
                return new Outcome(stored.status(), json.readTree(stored.body()), true);
            }
            jdbc.update("delete from idempotency_records where scope = ? and idem_key = ?", scope, key); // an expired record
            Outcome outcome;
            try {
                outcome = action.get();
            } catch (ApiException e) {
                if (e.isRetryable() || e.getStatus().is5xxServerError()) {
                    throw e;
                }
                store(scope, key, fingerprint, e.getStatus().value(), problemSnapshot(e));
                return e; // committed with the stored record, then rethrown below
            }
            store(scope, key, fingerprint, outcome.status(), outcome.body());
            return outcome;
        });
        if (result instanceof ApiException e) {
            throw e;
        }
        Outcome outcome = (Outcome) result;
        if (outcome.replayed() && outcome.status() >= 400) {
            throw replayedProblem(outcome);
        }
        return outcome;
    }

    private void store(String scope, String key, String fingerprint, int status, JsonNode body) {
        Instant now = Instant.now();
        jdbc.update("""
                insert into idempotency_records (scope, idem_key, request_fingerprint, response_status, response_body, created_at, expires_at)
                values (?, ?, ?, ?, cast(? as jsonb), ?, ?)
                """, scope, key, fingerprint, status, json.writeValueAsString(body), Timestamp.from(now),
                Timestamp.from(now.plus(properties.idempotencyTtl())));
    }

    private ObjectNode problemSnapshot(ApiException e) {
        ObjectNode node = json.createObjectNode();
        node.put("code", e.getCode());
        node.put("title", e.getTitle());
        node.put("detail", e.getMessage());
        return node;
    }

    private static ApiException replayedProblem(Outcome outcome) {
        JsonNode body = outcome.body();
        return new ApiException(HttpStatus.valueOf(outcome.status()), body.path("code").asString("CONFLICT"),
                body.path("title").asString("Request failed"), body.path("detail").asString(""));
    }

    static long lockId(String scope, String key) {
        byte[] digest = sha256(scope + "\n" + key);
        return ByteBuffer.wrap(digest, 0, Long.BYTES).getLong();
    }

    private static String sha256Hex(String value) {
        return HexFormat.of().formatHex(sha256(value));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
