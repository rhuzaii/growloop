package com.growloop.rewards.config;

import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.HttpClients;
import com.growloop.rewards.service.LoyaltyClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** Rewards → Loyalty (holds, program type) with a client-credentials token from Identity; 1 s connect / 3 s read (ADR-008). */
@Configuration(proxyBeanMethods = false)
class ClientsConfig {

    @Bean
    LoyaltyClient loyaltyClient(RewardsProperties properties, JsonMapper json) {
        RestClient loyalty = HttpClients.restClient(RestClient.builder().baseUrl(properties.loyaltyUri()), Duration.ofSeconds(1),
                Duration.ofSeconds(3));
        RestClient identity = HttpClients.restClient(RestClient.builder(), Duration.ofSeconds(1), Duration.ofSeconds(3));
        ServiceTokenProvider token = new ServiceTokenProvider(identity, properties.identityTokenUri(), properties.serviceClientId(),
                properties.serviceClientSecret(), "loyalty-service", "loyalty.holds loyalty.programs.read");
        return new LoyaltyClient(loyalty, token, token, json);
    }
}
