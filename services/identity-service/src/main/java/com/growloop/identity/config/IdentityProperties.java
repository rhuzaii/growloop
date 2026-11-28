package com.growloop.identity.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Identity configuration (ADR-003, ADR-005). Secrets come from the environment only. */
@ConfigurationProperties("growloop.identity")
public record IdentityProperties(
        String issuer,
        Duration accessTokenTtl,
        Duration serviceTokenTtl,
        Keys keys,
        List<String> allowedOrigins,
        Otp otp,
        Sessions sessions,
        String hmacKey,
        Map<String, ServiceClient> serviceClients) {

    public record Keys(String privateKeyPath, String keyId) {
    }

    public record Otp(String sender, String devCode, Duration ttl, int maxAttempts, Duration resendCooldown,
            int maxRequestsPerHour) {
    }

    public record Sessions(Duration staffIdle, Duration staffAbsolute, Duration customerIdle, Duration customerAbsolute) {
    }

    public record ServiceClient(String secretSha256, List<String> scopes) {
    }
}
