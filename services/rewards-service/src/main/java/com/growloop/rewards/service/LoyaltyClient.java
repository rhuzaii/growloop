package com.growloop.rewards.service;

import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.CorrelationId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rewards → Loyalty internal hold API (ADR-008; contracts/loyalty/openapi.yaml tag "internal"). Every result is one of:
 * {@code OK}; {@code REJECTED} with Loyalty's definitive error code (4xx except 401/403/429); or {@code UNKNOWN} (timeout,
 * connection error, 5xx, auth failure). An unknown outcome is never treated as a failure: callers keep the redemption in
 * its state and recovery reads the hold before acting. Each call is retried once inline (all calls are idempotent).
 */
public class LoyaltyClient {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyClient.class);

    public enum Kind { OK, REJECTED, UNKNOWN }

    public record Result(Kind kind, @Nullable JsonNode body, @Nullable String code) {
        static Result ok(JsonNode body) {
            return new Result(Kind.OK, body, null);
        }

        public boolean isOk() {
            return kind == Kind.OK;
        }

        public boolean isRejected() {
            return kind == Kind.REJECTED;
        }

        public String status() {
            return body == null ? "" : body.path("status").asString("");
        }
    }

    private final RestClient rest;
    private final ServiceTokenProvider holdsToken;
    private final ServiceTokenProvider programsToken;
    private final JsonMapper json;

    public LoyaltyClient(RestClient rest, ServiceTokenProvider holdsToken, ServiceTokenProvider programsToken, JsonMapper json) {
        this.rest = rest;
        this.holdsToken = holdsToken;
        this.programsToken = programsToken;
        this.json = json;
    }

    public Result createHold(UUID holdId, UUID customerId, UUID businessId, String loyaltyType, long amount) {
        Map<String, Object> body = Map.of("holdId", holdId.toString(), "customerId", customerId.toString(), "businessId", businessId.toString(),
                "loyaltyType", loyaltyType, "amount", amount);
        return call("create", holdId, () -> rest.post().uri("/internal/v1/loyalty/holds").body(body), holdsToken);
    }

    public Result getHold(UUID holdId) {
        return call("get", holdId, () -> rest.get().uri("/internal/v1/loyalty/holds/{id}", holdId), holdsToken);
    }

    public Result consume(UUID holdId) {
        return call("consume", holdId, () -> rest.post().uri("/internal/v1/loyalty/holds/{id}/consume", holdId), holdsToken);
    }

    public Result release(UUID holdId) {
        return call("release", holdId, () -> rest.post().uri("/internal/v1/loyalty/holds/{id}/release", holdId), holdsToken);
    }

    /** The activated program's loyalty type, if any; empty when the business has none. Throws when Loyalty is unreachable. */
    public Optional<String> activatedProgramType(UUID businessId) {
        Result r = call("program", businessId,
                () -> rest.get().uri(b -> b.path("/internal/v1/loyalty/programs/activated").queryParam("businessId", businessId).build()),
                programsToken);
        if (r.isOk() && r.body() != null) {
            return Optional.of(r.body().path("loyaltyType").asString());
        }
        if (r.isRejected() && "NO_LOYALTY_PROGRAM".equals(r.code())) {
            return Optional.empty();
        }
        throw new LoyaltyUnavailableException();
    }

    public static class LoyaltyUnavailableException extends RuntimeException {
        LoyaltyUnavailableException() {
            super("Loyalty Service could not be reached");
        }
    }

    private interface Request {
        RestClient.RequestHeadersSpec<?> spec();
    }

    private Result call(String action, UUID id, Request request, ServiceTokenProvider token) {
        Result result = attempt(request, token);
        if (result.kind() == Kind.UNKNOWN) {
            result = attempt(request, token);
        }
        log.info("Loyalty call action={} id={} result={} code={}", action, id, result.kind(), result.code());
        return result;
    }

    private Result attempt(Request request, ServiceTokenProvider token) {
        try {
            RestClient.RequestHeadersSpec<?> spec = request.spec().header("Authorization", "Bearer " + token.token());
            CorrelationId.current().ifPresent(c -> spec.header("X-Correlation-Id", c));
            String body = spec.retrieve().body(String.class);
            return Result.ok(body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body));
        } catch (HttpStatusCodeException e) {
            HttpStatusCode status = e.getStatusCode();
            if (status.value() == 401) {
                token.invalidate();
            }
            if (status.is4xxClientError() && status.value() != 401 && status.value() != 403 && status.value() != 429) {
                String code = codeOf(e.getResponseBodyAsString());
                return new Result(Kind.REJECTED, null, code);
            }
            return new Result(Kind.UNKNOWN, null, "HTTP_" + status.value());
        } catch (RuntimeException e) {
            // Timeouts, refused connections, token endpoint failures: the outcome is unknown.
            return new Result(Kind.UNKNOWN, null, e.getClass().getSimpleName());
        }
    }

    private String codeOf(String body) {
        try {
            return json.readTree(body).path("code").asString("UNKNOWN_ERROR");
        } catch (RuntimeException e) {
            return "UNKNOWN_ERROR";
        }
    }
}
