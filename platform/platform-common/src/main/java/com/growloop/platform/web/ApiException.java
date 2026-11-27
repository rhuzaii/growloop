package com.growloop.platform.web;

import org.springframework.http.HttpStatus;

/**
 * Exception that maps to a GrowLoop Problem Details response (04 §3).
 * {@code code} is the stable UPPER_SNAKE_CASE error code documented per endpoint.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String title;
    private final boolean retryable;

    public ApiException(HttpStatus status, String code, String title, String detail, boolean retryable) {
        super(detail);
        if (code == null || !code.matches("^[A-Z][A-Z0-9_]*$")) {
            throw new IllegalArgumentException("code must be UPPER_SNAKE_CASE");
        }
        this.status = status;
        this.code = code;
        this.title = title;
        this.retryable = retryable;
    }

    public ApiException(HttpStatus status, String code, String title, String detail) {
        this(status, code, title, detail, false);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public String getTitle() {
        return title;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
