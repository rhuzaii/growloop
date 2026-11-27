package com.growloop.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Phase 1 foundation: the gateway starts with Redis, exposes probes and rejects everything else. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers
class ApiGatewayApplicationIT {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> redis =
            new GenericContainer<>(System.getProperty("growloop.redis.image", "redis:8.12.0-alpine")).withExposedPorts(6379);

    @Autowired
    WebTestClient client;

    @Test
    void readinessIncludesRedis() {
        client.get().uri("/actuator/health/readiness").exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Correlation-Id")
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.components.redis.status").isEqualTo("UP");
    }

    @Test
    void internalAndUnroutedPathsAreRejected() {
        client.get().uri("/internal/v1/anything").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/anything").exchange().expectStatus().isUnauthorized();
    }
}
