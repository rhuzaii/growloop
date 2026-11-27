package com.growloop.platform.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Renders every MVC error as GrowLoop Problem Details
 * ({@code contracts/shared/problem-details.schema.json}): RFC 9457 fields plus {@code code}, {@code correlationId},
 * {@code retryable} and {@code fieldErrors}. Never leaks stack traces, SQL or internal messages.
 */
@RestControllerAdvice
public class ProblemDetailsExceptionHandler extends ResponseEntityExceptionHandler {

    static final String TYPE_PREFIX = "https://growloop.example/problems/";
    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsExceptionHandler.class);

    private static final Map<Integer, String> DEFAULT_CODES = Map.ofEntries(
            Map.entry(400, "BAD_REQUEST"),
            Map.entry(401, "UNAUTHENTICATED"),
            Map.entry(403, "ACCESS_DENIED"),
            Map.entry(404, "NOT_FOUND"),
            Map.entry(405, "METHOD_NOT_ALLOWED"),
            Map.entry(406, "NOT_ACCEPTABLE"),
            Map.entry(409, "CONFLICT"),
            Map.entry(413, "PAYLOAD_TOO_LARGE"),
            Map.entry(415, "UNSUPPORTED_MEDIA_TYPE"),
            Map.entry(422, "UNPROCESSABLE_CONTENT"),
            Map.entry(429, "RATE_LIMITED"),
            Map.entry(500, "INTERNAL_ERROR"),
            Map.entry(503, "SERVICE_UNAVAILABLE"));

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApiException(ApiException ex, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        problem.setTitle(ex.getTitle());
        decorate(problem, ex.getCode(), ex.isRetryable(), request.getRequestURI());
        return ResponseEntity.status(ex.getStatus()).body(problem);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.");
        problem.setTitle("Internal error");
        decorate(problem, "INTERNAL_ERROR", false, request.getRequestURI());
        return ResponseEntity.internalServerError().body(problem);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "One or more fields are invalid.");
        problem.setTitle("Validation failed");
        List<Map<String, String>> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(ProblemDetailsExceptionHandler::toFieldError)
                .toList();
        problem.setProperty("fieldErrors", fieldErrors);
        decorate(problem, "VALIDATION_ERROR", false, requestPath(request));
        return ResponseEntity.status(status).headers(headers).body(problem);
    }

    /** Decorates the Problem Details produced for standard Spring MVC exceptions (404, 405, 415, unreadable body...). */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem
                && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
            decorate(problem, defaultCode(statusCode.value()), false, requestPath(request));
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    static void decorate(ProblemDetail problem, String code, boolean retryable, @Nullable String path) {
        problem.setType(URI.create(TYPE_PREFIX + code.toLowerCase(Locale.ROOT).replace('_', '-')));
        if (problem.getInstance() == null && path != null) {
            problem.setInstance(URI.create(path));
        }
        problem.setProperty("code", code);
        problem.setProperty("correlationId", CorrelationId.current().orElseGet(() -> CorrelationId.resolve(null)));
        problem.setProperty("retryable", retryable);
    }

    static String defaultCode(int status) {
        return DEFAULT_CODES.getOrDefault(status, "HTTP_" + status);
    }

    private static Map<String, String> toFieldError(FieldError error) {
        String message = error.getDefaultMessage() != null ? error.getDefaultMessage() : "is invalid";
        return Map.of("field", error.getField(), "message", message);
    }

    private static @Nullable String requestPath(WebRequest request) {
        if (request instanceof NativeWebRequest nativeRequest) {
            HttpServletRequest servletRequest = nativeRequest.getNativeRequest(HttpServletRequest.class);
            return servletRequest != null ? servletRequest.getRequestURI() : null;
        }
        return null;
    }
}
