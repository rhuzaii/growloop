package com.growloop.customer.summary;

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

/** Consumer plumbing for the summary projection (05 §4): inbox, strict envelopes, bounded retries, then {@code <topic>.dlt}. */
@Configuration(proxyBeanMethods = false)
class SummaryConsumerConfig {

    @Bean
    EnvelopeParser envelopeParser(JsonMapper json) {
        return new EnvelopeParser(json);
    }

    @Bean
    InboxStore inboxStore(JdbcTemplate jdbc) {
        return new InboxStore(jdbc, CustomerSummaryConsumer.GROUP);
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template,
            @Value("${growloop.kafka.consumer.max-retries:10}") int maxRetries,
            @Value("${growloop.kafka.consumer.initial-backoff:1s}") Duration initial,
            @Value("${growloop.kafka.consumer.max-backoff:60s}") Duration max) {
        return KafkaErrorHandling.deadLetterErrorHandler(template, maxRetries, initial, max);
    }
}
