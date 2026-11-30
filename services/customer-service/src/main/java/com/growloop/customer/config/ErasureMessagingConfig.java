package com.growloop.customer.config;

import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.config.TopicBuilder;

/**
 * customer-service owns growloop.privacy.erasure-confirmations.v1 and its DLT (ADR-012). Every participant produces to it
 * through its own outbox; Customer creates it at startup like every other topic, never a participant.
 */
@Configuration(proxyBeanMethods = false)
public class ErasureMessagingConfig {

    public static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";

    @Bean
    NewTopic privacyConfirmationsTopic(Environment env) {
        return topic(env, PRIVACY_TOPIC);
    }

    @Bean
    NewTopic privacyConfirmationsDlt(Environment env) {
        return topic(env, PRIVACY_TOPIC + ".dlt");
    }

    private static NewTopic topic(Environment env, String name) {
        return TopicBuilder.name(name).partitions(env.getProperty("growloop.kafka.partitions", Integer.class, 1))
                .replicas(env.getProperty("growloop.kafka.replicas", Integer.class, 1))
                .configs(Map.of("retention.ms", String.valueOf(Duration.ofDays(14).toMillis()))).build();
    }
}
