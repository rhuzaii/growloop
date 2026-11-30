package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.rewards.service.NotificationService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Rewards in the customer erasure workflow (ADR-012): notifications are deleted, open ISSUED redemptions are cancelled and
 * their Loyalty hold released (ADR-008), history stays, and one confirmation is sent per request.
 */
class ErasureParticipantIT extends RewardsIntegrationTest {

    private static final String PRIVACY_TOPIC = "growloop.privacy.erasure-confirmations.v1";

    @Autowired
    TransactionTemplate tx;
    @Autowired
    NotificationService notifications;

    private void send(UUID customer, String event) throws Exception {
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(), event).get();
    }

    @Test
    void anErasureRequestDeletesNotificationsCancelsTheOpenRedemptionReleasesTheHoldAndConfirmsOnce() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        UUID bystander = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 6);
        earn(cafe, bystander, "STAMPS", 6);
        MvcResult issuedResult = request(customer, reward);
        assertThat(issuedResult.getResponse().getStatus()).isEqualTo(201);
        UUID redemption = UUID.fromString(body(issuedResult).get("redemptionId").asString());
        assertThat(LOYALTY.held(customer, cafe.businessId())).isEqualTo(5);
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", customer)).isPositive();
        long bystanderNotifications = count("select count(*) from customer_reward_notifications where customer_id = ?", bystander);
        assertThat(bystanderNotifications).isPositive();

        UUID requestId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = erasureRequested(eventId, requestId, customer);
        send(customer, event);
        send(customer, event); // duplicate delivery
        List<ConsumerRecord<String, String>> sent = recordsWithKey(PRIVACY_TOPIC, customer.toString(), 1);
        assertThat(sent).hasSize(1);
        JsonNode envelope = json.readTree(sent.getFirst().value());
        assertThat(envelope.get("producer").asString()).isEqualTo("rewards-service");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(requestId.toString());
        assertThat(envelope.get("businessId").isNull()).isTrue();
        assertThat(envelope.get("payload").get("service").asString()).isEqualTo("rewards-service");
        assertThat(envelope.get("payload").get("customerId").asString()).isEqualTo(customer.toString());

        // Notifications are gone, the redemption is releasing, and the recovery worker releases the Loyalty hold.
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", customer)).isZero();
        assertThat(stateOf(redemption)).isEqualTo("RELEASING");
        recovery.runOnce();
        assertThat(stateOf(redemption)).isEqualTo("CANCELLED");
        assertThat(LOYALTY.held(customer, cafe.businessId())).isZero();
        assertThat(count("select count(*) from redemption_transitions where redemption_id = ? and reason = 'CUSTOMER_ERASED' and to_status = 'RELEASING'",
                redemption)).isEqualTo(1);
        // The redemption and its history are kept; the code can no longer be redeemed; another customer is untouched.
        assertThat(count("select count(*) from redemptions where id = ?", redemption)).isEqualTo(1);
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", bystander)).isEqualTo(bystanderNotifications);

        Thread.sleep(500);
        assertThat(count("select count(*) from outbox_events where event_type = 'CustomerErasureCompleted' and aggregate_id = ?", requestId)).isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
    }

    @Test
    void redemptionsThatAreNotIssuedAreLeftAlone() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 6);
        UUID redemption = UUID.fromString(body(request(customer, reward)).get("redemptionId").asString());
        // Staff confirmed: the redemption is mid-way to REDEEMED and must finish, not be cancelled.
        jdbc.update("update redemptions set status = 'REDEEMING' where id = ?", redemption);

        UUID eventId = UUID.randomUUID();
        send(customer, erasureRequested(eventId, UUID.randomUUID(), customer));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", eventId) == 1);
        assertThat(stateOf(redemption)).isEqualTo("REDEEMING");
    }

    @Test
    void anErasedMembershipBlocksNewRedemptionsAndAnOlderEventCannotReactivateIt() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 6);

        UUID erased = UUID.randomUUID();
        send(customer, statusChanged(erased, customer, cafe.businessId(), 2, "ERASED"));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", erased) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
        MvcResult blocked = request(customer, reward);
        assertThat(blocked.getResponse().getStatus()).isEqualTo(409);

        UUID late = UUID.randomUUID();
        send(customer, statusChanged(late, customer, cafe.businessId(), 1, "ACTIVE"));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);
        assertThat(jdbc.queryForObject("select status from customer_business_links where customer_id = ?", String.class, customer)).isEqualTo("ERASED");
    }

    @Test
    void anInvalidErasureRequestGoesToTheDeadLetterTopicAndConsumptionContinues() throws Exception {
        UUID customer = UUID.randomUUID();
        String bad = erasureRequested(UUID.randomUUID(), UUID.randomUUID(), customer).replace("\"customerId\":\"" + customer + "\"", "\"customerId\":\"nope\"");
        send(customer, bad);
        UUID after = UUID.randomUUID();
        send(customer, erasureRequested(after, UUID.randomUUID(), customer));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", after) == 1);

        assertThat(recordsWithKey(CUSTOMER_TOPIC + ".dlt", customer.toString(), 1)).extracting(ConsumerRecord::value).contains(bad);
    }

    @Test
    void aLateLoyaltyEventAfterErasureUnlocksNothingAndIsAcknowledgedNotDeadLettered() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 1);
        UUID erased = UUID.randomUUID();
        send(customer, statusChanged(erased, customer, cafe.businessId(), 2, "ERASED"));
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", erased) == 1);
        long unlocksBefore = count("select count(*) from outbox_events where event_type = 'RewardUnlocked' and partition_key = ?", customer.toString());

        // A loyalty event that was already in flight arrives through Kafka and would cross the 5-stamp threshold.
        LOYALTY.balance(customer, cafe.businessId(), 6);
        UUID late = UUID.randomUUID();
        kafkaTemplate.send(LOYALTY_TOPIC, customer.toString(),
                loyaltyEvent(late, "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 5, 6, 2)).get();
        waitFor(() -> count("select count(*) from processed_events where event_id = ?", late) == 1);

        // Processed and acknowledged: the balance projection moved on, but nothing was unlocked, announced or notified.
        assertThat(jdbc.queryForObject("select balance from loyalty_balance_projection where customer_id = ?", Long.class, customer)).isEqualTo(6);
        assertThat(count("select count(*) from reward_unlocks where customer_id = ?", customer)).isZero();
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", customer)).isZero();
        assertThat(count("select count(*) from outbox_events where event_type = 'RewardUnlocked' and partition_key = ?", customer.toString()))
                .isEqualTo(unlocksBefore);
        // It was not dead-lettered.
        assertThat(recordsWithKey(LOYALTY_TOPIC + ".dlt", customer.toString(), 1)).isEmpty();
        // And a new redemption is refused.
        assertThat(request(customer, reward).getResponse().getStatus()).isEqualTo(409);
        assertThat(count("select count(*) from redemptions where customer_id = ?", customer)).isZero();
    }

    @Test
    void aNotificationIsNeverCreatedForAnErasedCustomerButStillForOthers() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID active = customerOf(cafe);
        UUID gone = customerOf(cafe);
        jdbc.update("update customer_business_links set status = 'ERASED', membership_version = 2 where customer_id = ?", gone);

        tx.executeWithoutResult(s -> {
            notifications.create(active, cafe.businessId(), "REWARD_REDEEMED", reward, null);
            notifications.create(gone, cafe.businessId(), "REWARD_REDEEMED", reward, null);
        });
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", active)).isEqualTo(1);
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ?", gone)).isZero();
    }

    private static String statusChanged(UUID eventId, UUID customer, UUID business, int version, String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerMembershipStatusChanged\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"customer-service\",\"aggregateType\":\"CustomerMembership\",\"aggregateId\":\"" + UUID.randomUUID()
                + "\",\"businessId\":\"" + business + "\",\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{\"membershipId\":\""
                + UUID.randomUUID() + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"membershipStatus\":\"" + status
                + "\",\"membershipVersion\":" + version + ",\"changedAt\":\"" + Instant.now() + "\"}}";
    }

    private static String erasureRequested(UUID eventId, UUID requestId, UUID customer) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"CustomerErasureRequested\",\"eventVersion\":1,\"occurredAt\":\"" + Instant.now()
                + "\",\"producer\":\"customer-service\",\"aggregateType\":\"ErasureRequest\",\"aggregateId\":\"" + requestId
                + "\",\"businessId\":null,\"correlationId\":\"" + UUID.randomUUID() + "\",\"causationId\":null,\"payload\":{\"erasureRequestId\":\""
                + requestId + "\",\"customerId\":\"" + customer + "\",\"requestedAt\":\"" + Instant.now() + "\"}}";
    }
}
