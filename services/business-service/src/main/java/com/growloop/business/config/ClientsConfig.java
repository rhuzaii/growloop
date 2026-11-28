package com.growloop.business.config;

import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.HttpClients;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Outbound calls to Identity's internal API (Business → Identity only; ADR-002). Timeouts: 1 s connect, 3 s read. */
@Configuration(proxyBeanMethods = false)
public class ClientsConfig {

    @Bean
    RestClient identityRestClient() {
        return HttpClients.restClient(RestClient.builder(), Duration.ofSeconds(1), Duration.ofSeconds(3));
    }

    @Bean
    ServiceTokenProvider identityServiceToken(RestClient identityRestClient, BusinessProperties properties) {
        return new ServiceTokenProvider(identityRestClient, properties.identityTokenUri(), properties.serviceClientId(),
                properties.serviceClientSecret(), "identity-service", "identity.provisioning identity.grants");
    }
}
