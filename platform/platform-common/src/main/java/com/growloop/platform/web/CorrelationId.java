package com.growloop.platform.web;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/** Correlation ID conventions shared by all services (contracts/README.md, "Correlation ID conventions"). */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private CorrelationId() {
    }

    /** Returns the incoming value when it is a valid UUID, otherwise a new random UUID. */
    public static String resolve(String incoming) {
        if (incoming != null) {
            try {
                return UUID.fromString(incoming.trim()).toString();
            } catch (IllegalArgumentException ignored) {
                // invalid client value: replaced, never trusted or logged verbatim
            }
        }
        return UUID.randomUUID().toString();
    }

    /** Correlation ID of the request being handled on this thread, if any. */
    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }
}
