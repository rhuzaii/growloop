package com.growloop.purchase.customerlink;

import com.growloop.platform.messaging.EnvelopeParser;
import com.growloop.platform.messaging.InboxStore;
import com.growloop.platform.messaging.KafkaErrorHandling;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import tools.jackson.databind.json.JsonMapper;

/** Consumer plumbing (05 §4): inbox, strict envelope parsing, bounded retries then {@code <topic>.dlt}. */
@Configuration(proxyBeanMethods = false)
class CustomerLinkConfig {

    @Bean
    EnvelopeParser envelopeParser(JsonMapper json) {
        return new EnvelopeParser(json);
    }

    @Bean
    InboxStore inboxStore(JdbcTemplate jdbc) {
        return new InboxStore(jdbc, CustomerLinkConsumer.GROUP);
    }

    /** Picked up by Spring Boot's listener container factory. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template,
            @Value("${growloop.kafka.consumer.max-retries:10}") int maxRetries,
            @Value("${growloop.kafka.consumer.initial-backoff:1s}") Duration initial,
            @Value("${growloop.kafka.consumer.max-backoff:60s}") Duration max) {
        return KafkaErrorHandling.deadLetterErrorHandler(template, maxRetries, initial, max);
    }
}
