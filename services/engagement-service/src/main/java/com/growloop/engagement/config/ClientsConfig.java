package com.growloop.engagement.config;

import com.growloop.engagement.service.LoyaltyClient;
import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.HttpClients;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** Engagement → Loyalty (bonuses, program type) with a client-credentials token from Identity; 1 s connect / 3 s read. */
@Configuration(proxyBeanMethods = false)
class ClientsConfig {

    @Bean
    LoyaltyClient loyaltyClient(EngagementProperties properties, JsonMapper json) {
        RestClient loyalty = HttpClients.restClient(RestClient.builder().baseUrl(properties.loyaltyUri()), Duration.ofSeconds(1), Duration.ofSeconds(3));
        RestClient identity = HttpClients.restClient(RestClient.builder(), Duration.ofSeconds(1), Duration.ofSeconds(3));
        ServiceTokenProvider token = new ServiceTokenProvider(identity, properties.identityTokenUri(), properties.serviceClientId(),
                properties.serviceClientSecret(), "loyalty-service", "loyalty.bonuses loyalty.programs.read");
        return new LoyaltyClient(loyalty, token, token, json);
    }
}
