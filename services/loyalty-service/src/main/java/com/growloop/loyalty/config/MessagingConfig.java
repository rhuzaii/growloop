package com.growloop.loyalty.config;

import com.growloop.platform.messaging.OutboxRelay;
import com.growloop.platform.messaging.OutboxWriter;
import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** loyalty-service owns growloop.loyalty.events.v1 and its DLT (14-day retention, key = customerId). */
@Configuration(proxyBeanMethods = false)
public class MessagingConfig {

    public static final String TOPIC = "growloop.loyalty.events.v1";
    private static final String RETENTION_14_DAYS = String.valueOf(Duration.ofDays(14).toMillis());

    @Bean
    NewTopic loyaltyEventsTopic(Environment env) {
        return topic(env, TOPIC);
    }

    @Bean
    NewTopic loyaltyEventsDlt(Environment env) {
        return topic(env, TOPIC + ".dlt");
    }

    private static NewTopic topic(Environment env, String name) {
        return TopicBuilder.name(name).partitions(env.getProperty("growloop.kafka.partitions", Integer.class, 1))
                .replicas(env.getProperty("growloop.kafka.replicas", Integer.class, 1))
                .configs(Map.of("retention.ms", RETENTION_14_DAYS)).build();
    }

    @Bean
    OutboxWriter outboxWriter(JdbcTemplate jdbc, JsonMapper json) {
        return new OutboxWriter(jdbc, json, "loyalty-service");
    }

    @Bean
    OutboxRelay outboxRelay(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka, JsonMapper json) {
        return new OutboxRelay(jdbc, tx, kafka, json);
    }

    @Bean
    @ConditionalOnProperty(name = "growloop.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
    OutboxScheduler outboxScheduler(OutboxRelay relay, JdbcTemplate jdbc) {
        return new OutboxScheduler(relay, jdbc);
    }

    static class OutboxScheduler {
        private final OutboxRelay relay;
        private final JdbcTemplate jdbc;

        OutboxScheduler(OutboxRelay relay, JdbcTemplate jdbc) {
            this.relay = relay;
            this.jdbc = jdbc;
        }

        @Scheduled(fixedDelayString = "${growloop.outbox.relay-delay:500ms}")
        void publish() {
            while (relay.publishBatch(50) == 50) {
                // keep draining while full batches are published
            }
        }

        @Scheduled(fixedDelayString = "PT1H")
        void purge() {
            relay.purgePublished(Duration.ofDays(7));
            jdbc.update("delete from idempotency_records where expires_at < now()");
        }
    }
}
