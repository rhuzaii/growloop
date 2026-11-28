package com.growloop.gateway;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.WebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Gateway errors as Problem Details: unknown routes 404, unreachable/slow services 503 (retryable), others 500. */
@Component
@Order(-2)
class ProblemDetailsErrorHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsErrorHandler.class);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (isUnavailable(ex)) {
            log.warn("Downstream unavailable for {}: {}", exchange.getRequest().getPath(), ex.toString());
            return GatewayProblems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Service unavailable",
                    "The service is temporarily unavailable. Retry shortly.", true, 2L);
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode status = rse.getStatusCode();
            if (status.value() == 404) {
                return GatewayProblems.write(exchange, HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "No such resource.", false, null);
            }
            if (status.is5xxServerError() && (status.value() == 503 || status.value() == 504)) {
                return GatewayProblems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Service unavailable",
                        "The service is temporarily unavailable. Retry shortly.", true, 2L);
            }
            HttpStatus resolved = HttpStatus.resolve(status.value());
            if (resolved != null && status.is4xxClientError()) {
                return GatewayProblems.write(exchange, resolved, "HTTP_" + status.value(), resolved.getReasonPhrase(),
                        "The request could not be processed.", false, null);
            }
        }
        log.error("Gateway error for {}", exchange.getRequest().getPath(), ex);
        return GatewayProblems.write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Internal error",
                "An unexpected error occurred.", false, null);
    }

    private static boolean isUnavailable(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof TimeoutException
                    || t.getClass().getName().contains("ConnectTimeoutException")
                    || t.getClass().getName().contains("AbstractChannel$AnnotatedConnectException")) {
                return true;
            }
        }
        return false;
    }
}
