package com.growloop.identity.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class StartupGuardsTest {

    private static IdentityProperties props(String sender, String devCode, String hmacKey) {
        return new IdentityProperties("http://identity.test", Duration.ofMinutes(15), Duration.ofMinutes(5),
                new IdentityProperties.Keys("", "k1"), List.of("http://localhost:5173"),
                new IdentityProperties.Otp(sender, devCode, Duration.ofMinutes(5), 5, Duration.ofSeconds(30), 5),
                new IdentityProperties.Sessions(Duration.ofHours(12), Duration.ofDays(7), Duration.ofDays(30), Duration.ofDays(90)),
                hmacKey, Map.of());
    }

    @Test
    void devOtpSenderIsForbiddenInProd() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> new StartupGuards(props("dev-fixed-code", "123456", "x".repeat(40)), prod).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("forbidden in the prod profile");
    }

    @Test
    void devOtpSenderNeedsASixDigitCodeAndAHmacKeyIsRequired() {
        MockEnvironment dev = new MockEnvironment();
        assertThatThrownBy(() -> new StartupGuards(props("dev-fixed-code", "", "x".repeat(40)), dev).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new StartupGuards(props("dev-fixed-code", "123456", "short"), dev).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> new StartupGuards(props("dev-fixed-code", "123456", "x".repeat(40)), dev).afterPropertiesSet())
                .doesNotThrowAnyException();
    }
}
