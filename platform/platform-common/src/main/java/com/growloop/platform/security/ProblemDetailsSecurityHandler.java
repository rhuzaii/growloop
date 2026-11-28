package com.growloop.platform.security;

import com.growloop.platform.web.CorrelationId;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Writes 401/403 responses produced by Spring Security as GrowLoop Problem Details
 * ({@code contracts/shared/problem-details.schema.json}), without revealing why a token was rejected.
 */
public class ProblemDetailsSecurityHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        write(response, request, 401, "UNAUTHENTICATED", "Authentication required",
                "A valid access token is required.");
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex)
            throws IOException {
        write(response, request, 403, "ACCESS_DENIED", "Access denied", "You are not allowed to perform this operation.");
    }

    public static void write(HttpServletResponse response, HttpServletRequest request, int status, String code,
            String title, String detail) throws IOException {
        String correlationId = CorrelationId.current().orElseGet(() -> CorrelationId.resolve(null));
        String body = "{\"type\":\"https://growloop.example/problems/" + code.toLowerCase().replace('_', '-') + "\","
                + "\"title\":" + json(title) + ",\"status\":" + status + ",\"detail\":" + json(detail)
                + ",\"instance\":" + json(request.getRequestURI()) + ",\"code\":" + json(code)
                + ",\"correlationId\":" + json(correlationId) + ",\"retryable\":false}";
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(body);
    }

    private static String json(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
