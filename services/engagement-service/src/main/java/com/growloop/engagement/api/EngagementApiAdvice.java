package com.growloop.engagement.api;

import com.growloop.platform.web.ApiException;
import com.growloop.platform.web.CorrelationId;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import jakarta.validation.ConstraintViolationException;

/**
 * Engagement-specific additions to the shared Problem Details handler (runs first):
 * {@code Retry-After} on retryable 409s (ADR-006: 2 s for CUSTOMER_LINK_PENDING), and VALIDATION_ERROR for unreadable
 * bodies, unknown fields (a client-supplied businessId, for example) and malformed query values.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class EngagementApiAdvice {

    private static final Map<String, String> RETRY_AFTER = Map.of("CUSTOMER_LINK_PENDING", "2", "IDEMPOTENCY_KEY_IN_PROGRESS", "1",
            "VERIFICATION_RATE_LIMITED", "300", "SERVICE_UNAVAILABLE", "5");

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> api(ApiException e, HttpServletRequest request) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.getStatus());
        String retryAfter = RETRY_AFTER.get(e.getCode());
        if (retryAfter != null) {
            builder.header("Retry-After", retryAfter);
        }
        return builder.body(problem(e.getStatus(), e.getCode(), e.getTitle(), e.getMessage(), e.isRetryable(), request));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> invalidParameter(Exception e, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                "One or more request parameters are invalid.", false, request));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> unreadable(Exception e, HttpServletRequest request) {
        String detail = e instanceof MethodArgumentTypeMismatchException m
                ? "Parameter '" + m.getName() + "' has an invalid value."
                : "The request body is malformed or contains fields that are not allowed.";
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", detail, false, request));
    }

    private static ProblemDetail problem(HttpStatus status, String code, String title, String detail, boolean retryable,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setType(URI.create("https://growloop.example/problems/" + code.toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("code", code);
        problem.setProperty("correlationId", CorrelationId.current().orElseGet(() -> CorrelationId.resolve(null)));
        problem.setProperty("retryable", retryable);
        return problem;
    }
}
