package com.growloop.identity.service;

import com.growloop.identity.api.Dtos.ServiceTokenResponse;
import com.growloop.identity.config.IdentityProperties;
import com.growloop.identity.config.IdentityProperties.ServiceClient;
import com.growloop.platform.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * OAuth2 client-credentials for services (ADR-005 §8). Client secrets are high-entropy and stored as SHA-256 only.
 * A scope {@code <resource>.<permission>} is valid only for audience {@code <resource>-service}.
 */
@Service
public class ServiceClientService {

    private final IdentityProperties properties;
    private final TokenService tokens;

    public ServiceClientService(IdentityProperties properties, TokenService tokens) {
        this.properties = properties;
        this.tokens = tokens;
    }

    public ServiceTokenResponse issue(@Nullable String authorization, @Nullable String grantType, @Nullable String audience,
            @Nullable String scope) {
        String[] credentials = basic(authorization);
        ServiceClient client = properties.serviceClients() == null ? null : properties.serviceClients().get(credentials[0]);
        if (client == null || client.secretSha256() == null || client.secretSha256().isBlank()
                || !Secrets.constantTimeEquals(Secrets.sha256Hex(credentials[1]), client.secretSha256().toLowerCase())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT", "Invalid client", "Client authentication failed.");
        }
        if (!"client_credentials".equals(grantType) || audience == null || audience.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid request",
                    "grant_type=client_credentials and audience are required.");
        }
        List<String> allowedForAudience = client.scopes().stream().filter(s -> audienceOf(s).equals(audience)).toList();
        List<String> requested = scope == null || scope.isBlank() ? allowedForAudience
                : Arrays.stream(scope.trim().split("\\s+")).distinct().toList();
        if (requested.isEmpty() || !allowedForAudience.containsAll(requested)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SCOPE", "Invalid scope",
                    "The requested scope is not granted to this client for this audience.");
        }
        return new ServiceTokenResponse(tokens.serviceToken(credentials[0], audience, requested), "Bearer",
                properties.serviceTokenTtl().toSeconds(), String.join(" ", requested));
    }

    static String audienceOf(String scope) {
        int dot = scope.indexOf('.');
        return (dot < 0 ? scope : scope.substring(0, dot)) + "-service";
    }

    private static String[] basic(@Nullable String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT", "Invalid client", "Client authentication failed.");
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException();
            }
            return new String[] {decoded.substring(0, colon), decoded.substring(colon + 1)};
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT", "Invalid client", "Client authentication failed.");
        }
    }
}
