package com.growloop.customer.config;

import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.HttpClients;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Customer → Identity (contact lookup, OI-1) and Customer → Business (public slug lookup). 1 s / 2–3 s timeouts. */
@Configuration(proxyBeanMethods = false)
public class ClientsConfig {

    @Bean
    RestClient identityRestClient() {
        return HttpClients.restClient(RestClient.builder(), Duration.ofSeconds(1), Duration.ofSeconds(3));
    }

    @Bean
    RestClient businessRestClient() {
        return HttpClients.restClient(RestClient.builder(), Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    @Bean
    ServiceTokenProvider identityServiceToken(RestClient identityRestClient, CustomerProperties properties) {
        return new ServiceTokenProvider(identityRestClient, properties.identityTokenUri(), properties.serviceClientId(),
                properties.serviceClientSecret(), "identity-service", "identity.customer-contact");
    }
}
