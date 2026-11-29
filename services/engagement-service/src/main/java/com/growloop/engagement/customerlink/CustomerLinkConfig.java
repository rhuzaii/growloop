package com.growloop.engagement.customerlink;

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
import org.springframework.kafka.listener.RetryListener;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.LoggerFactory;
import com.growloop.engagement.service.EngagementMetrics;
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
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, EngagementMetrics metrics,
            @Value("${growloop.kafka.consumer.max-retries:10}") int maxRetries,
            @Value("${growloop.kafka.consumer.initial-backoff:1s}") Duration initial,
            @Value("${growloop.kafka.consumer.max-backoff:60s}") Duration max) {
        DefaultErrorHandler handler = KafkaErrorHandling.deadLetterErrorHandler(template, maxRetries, initial, max);
        // Failed-event visibility: a counter and an ERROR log for every dead-lettered record (no payload is logged).
        handler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                LoggerFactory.getLogger(CustomerLinkConfig.class).warn("Event delivery failed topic={} offset={} attempt={} error={}",
                        record.topic(), record.offset(), deliveryAttempt, ex.getClass().getSimpleName());
            }

            @Override
            public void recovered(ConsumerRecord<?, ?> record, Exception ex) {
                metrics.deadLetter(record.topic());
                LoggerFactory.getLogger(CustomerLinkConfig.class).error("Event dead-lettered topic={} partition={} offset={} error={}",
                        record.topic(), record.partition(), record.offset(), ex.getClass().getSimpleName());
            }
        });
        return handler;
    }
}
