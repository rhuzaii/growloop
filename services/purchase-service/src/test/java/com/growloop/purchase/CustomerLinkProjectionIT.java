package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Customer-link projection (ADR-006, Phase 2 Q1) against real Kafka and PostgreSQL: applies CustomerRegistered,
 * skips duplicate deliveries, ignores stale versions and dead-letters poison messages.
 */
class CustomerLinkProjectionIT extends PurchaseIntegrationTest {

    static final String TOPIC = CUSTOMER_TOPIC;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void appliesCustomerRegisteredOnceAndSkipsDuplicates() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        String event = customerRegistered(eventId, customer, business, business, 1, "ACTIVE");
        kafkaTemplate.send(TOPIC, customer.toString(), event).get();
        kafkaTemplate.send(TOPIC, customer.toString(), event).get(); // duplicate delivery
        waitFor(() -> count("select count(*) from customer_business_links where customer_id = ?", customer) == 1);
        Thread.sleep(500);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("select count(*) from customer_business_links where customer_id = ?", customer)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ? and business_id = ?",
                String.class, customer, business)).isEqualTo("ACTIVE");
    }

    @Test
    void staleVersionsNeverOverwriteNewerState() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), customerRegistered(UUID.randomUUID(), customer, business, business, 2, "SUSPENDED")).get();
        UUID late = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), customerRegistered(late, customer, business, business, 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer))
                .isEqualTo("SUSPENDED");
    }

    @Test
    void poisonMessagesGoToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        String mismatch = customerRegistered(UUID.randomUUID(), customer, UUID.randomUUID(), business, 1, "ACTIVE");
        kafkaTemplate.send(TOPIC, customer.toString(), "not json").get();
        kafkaTemplate.send(TOPIC, customer.toString(), mismatch).get();
        UUID after = UUID.randomUUID();
        kafkaTemplate.send(TOPIC, customer.toString(), customerRegistered(after, customer, business, business, 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", after) == 1);

        List<String> dead = recordsWithKey(TOPIC + ".dlt", customer.toString(), 2).stream().map(ConsumerRecord::value).toList();
        assertThat(dead).contains("not json", mismatch);
    }

    @Test
    void serviceIsHealthyAndUnknownPathsAreDenied() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/api/v1/anything")).andExpect(status().isUnauthorized());
    }
}
