package com.growloop.platform.security;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Client-credentials service token for one (audience, scope) pair (ADR-005 §8), cached until 30 s before expiry.
 * The client secret is never logged.
 */
public class ServiceTokenProvider {

    private final RestClient restClient;
    private final String tokenUri;
    private final String basicCredentials;
    private final String audience;
    private final String scope;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile String token;
    private volatile Instant refreshAt = Instant.EPOCH;

    public ServiceTokenProvider(RestClient restClient, String tokenUri, String clientId, String clientSecret, String audience,
            String scope) {
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalStateException("SERVICE_CLIENT_SECRET is required for " + clientId);
        }
        this.restClient = restClient;
        this.tokenUri = tokenUri;
        this.basicCredentials = "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        this.audience = audience;
        this.scope = scope;
    }

    public String token() {
        if (token != null && Instant.now().isBefore(refreshAt)) {
            return token;
        }
        lock.lock();
        try {
            if (token == null || !Instant.now().isBefore(refreshAt)) {
                MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
                form.add("grant_type", "client_credentials");
                form.add("audience", audience);
                form.add("scope", scope);
                JsonNode body = restClient.post().uri(tokenUri)
                        .header(HttpHeaders.AUTHORIZATION, basicCredentials)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form).retrieve().body(JsonNode.class);
                if (body == null || !body.hasNonNull("access_token")) {
                    throw new IllegalStateException("Token endpoint returned no access_token");
                }
                token = body.get("access_token").asString();
                long expiresIn = body.path("expires_in").asLong(300);
                refreshAt = Instant.now().plus(Duration.ofSeconds(Math.max(1, expiresIn - 30)));
            }
            return token;
        } finally {
            lock.unlock();
        }
    }

    /** Forces a new token on next use (e.g. after a 401 from the target). */
    public void invalidate() {
        refreshAt = Instant.EPOCH;
    }
}
