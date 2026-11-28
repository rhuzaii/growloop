package com.growloop.identity.service;

import com.growloop.platform.web.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotency for internal operations keyed by the caller's operationId (ADR-002 §4): a repeat with the same request
 * returns the stored response; a different request under the same id is rejected with IDEMPOTENCY_MISMATCH.
 */
@Component
public class InternalOperations {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public InternalOperations(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Must run inside the caller's transaction so the stored response commits with the change. */
    public <T> T once(UUID operationId, String kind, Object request, Class<T> responseType, Supplier<T> action) {
        String fingerprint = Secrets.sha256Hex(kind + ":" + json.writeValueAsString(request));
        Optional<String[]> existing = find(operationId);
        if (existing.isPresent()) {
            if (!existing.get()[0].equals(fingerprint)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_MISMATCH", "Operation id reused",
                        "This operationId was already used with different parameters.");
            }
            return json.readValue(existing.get()[1], responseType);
        }
        T response = action.get();
        jdbc.update("insert into internal_operations (operation_id, kind, request_fingerprint, response, created_at) "
                + "values (?, ?, ?, cast(? as jsonb), ?)", operationId, kind, fingerprint, json.writeValueAsString(response),
                Timestamp.from(Instant.now()));
        return response;
    }

    private Optional<String[]> find(UUID operationId) {
        List<String[]> rows = jdbc.query("select request_fingerprint, response::text from internal_operations where operation_id = ?",
                (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, operationId);
        return rows.stream().findFirst();
    }
}
