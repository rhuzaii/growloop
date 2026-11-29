package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.growloop.platform.messaging.PoisonMessageException;
import com.growloop.rewards.service.TransientEventException;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Loyalty events → projection → one unlock per reward crossed (ADR-007, R4, ADR-013). */
class UnlockIT extends RewardsIntegrationTest {

    private long unlocks(UUID customer, UUID reward) {
        return count("select count(*) from reward_unlocks where customer_id = ? and reward_id = ?", customer, reward);
    }

    private String unlockStatus(UUID customer, UUID reward) {
        return jdbc.queryForObject("select status from reward_unlocks where customer_id = ? and reward_id = ? order by unlocked_at desc limit 1",
                String.class, customer, reward);
    }

    @Test
    void oneBalanceChangeCrossingTwoRewardsUnlocksEachOnceWithItsOwnEvent() throws Exception {
        Cafe cafe = cafe("POINTS");
        UUID brownie = activeReward(cafe, reward("Free Brownie", "POINTS", 80, ""));
        UUID discount = activeReward(cafe, with(reward("₹50 off", "POINTS", 100, ""), "{\"rewardType\":\"FIXED_DISCOUNT\",\"discountAmount\":\"50.00\"}"));
        UUID big = activeReward(cafe, reward("Free Breakfast", "POINTS", 500, ""));
        UUID customer = customerOf(cafe);

        earn(cafe, customer, "POINTS", 50);
        assertThat(count("select count(*) from reward_unlocks where customer_id = ?", customer)).isZero();
        earn(cafe, customer, "POINTS", 120); // crosses 80 and 100, not 500

        assertThat(unlocks(customer, brownie)).isEqualTo(1);
        assertThat(unlocks(customer, discount)).isEqualTo(1);
        assertThat(unlocks(customer, big)).isZero();
        assertThat(count("select count(*) from customer_reward_notifications where customer_id = ? and type = 'REWARD_UNLOCKED'", customer)).isEqualTo(2);

        List<ConsumerRecord<String, String>> events = recordsWithKey(REWARD_TOPIC, customer.toString(), 2);
        assertThat(events).hasSize(2);
        List<String> rewardIds = events.stream().map(e -> json.readTree(e.value())).peek(e -> {
            assertThat(e.get("eventType").asString()).isEqualTo("RewardUnlocked");
            assertThat(e.get("producer").asString()).isEqualTo("rewards-service");
            JsonNode p = e.get("payload");
            assertThat(p.get("balanceAtUnlock").asLong()).isEqualTo(120);
            assertThat(p.get("accountSequence").asLong()).isEqualTo(2);
            assertThat(p.has("code")).isFalse();
        }).map(e -> e.get("payload").get("rewardId").asString()).toList();
        assertThat(rewardIds).containsExactlyInAnyOrder(brownie.toString(), discount.toString());

        // Wallet shows both, newest first, AVAILABLE.
        JsonNode wallet = body(call("GET", Tokens.customer(customer), "/api/v1/rewards/me/unlocks", null));
        assertThat(wallet.get("totalElements").asLong()).isEqualTo(2);
        assertThat(wallet.get("items").get(0).get("status").asString()).isEqualTo("AVAILABLE");
        JsonNode notes = body(call("GET", Tokens.customer(customer), "/api/v1/rewards/me/notifications", null));
        assertThat(notes.get("unreadCount").asLong()).isEqualTo(2);
    }

    @Test
    void duplicateDeliveriesAndStaleEventsNeverUnlockTwice() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        for (int i = 1; i <= 4; i++) {
            earn(cafe, customer, "STAMPS", i);
        }
        UUID eventId = UUID.randomUUID();
        String fifth = loyaltyEvent(eventId, "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 5, 5);
        deliver(customer, fifth);
        deliver(customer, fifth);
        deliver(customer, fifth);
        // The same entry re-published under a new eventId is stale by accountSequence.
        deliver(customer, loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 5, 5));
        assertThat(unlocks(customer, coffee)).isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("select account_sequence from loyalty_balance_projection where customer_id = ?", customer)).isEqualTo(5);
    }

    @Test
    void aSequenceGapIsTransientUntilTheMissingEventArrives() {
        Cafe cafe = cafe("STAMPS");
        UUID customer = customerOf(cafe);
        String third = loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 3, 3);
        assertThrows(TransientEventException.class, () -> deliver(customer, third));
        assertThat(count("select count(*) from loyalty_balance_projection where customer_id = ?", customer)).isZero();
        deliver(customer, loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 1, 1));
        deliver(customer, loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 2, 2));
        deliver(customer, third);
        assertThat(count("select balance from loyalty_balance_projection where customer_id = ?", customer)).isEqualTo(3);
    }

    @Test
    void droppingBelowLapsesAnUnusedUnlockAndALaterCrossingUnlocksAgain() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 5);
        assertThat(unlockStatus(customer, coffee)).isEqualTo("AVAILABLE");
        balanceEvent(cafe, customer, "LoyaltyReversed", "STAMPS", 4);
        assertThat(unlockStatus(customer, coffee)).isEqualTo("LAPSED");
        earn(cafe, customer, "STAMPS", 5);
        assertThat(unlocks(customer, coffee)).isEqualTo(2);
        assertThat(unlockStatus(customer, coffee)).isEqualTo("AVAILABLE");
        assertThat(body(call("GET", Tokens.customer(customer), "/api/v1/rewards/me/unlocks?status=LAPSED", null)).get("totalElements").asLong())
                .isEqualTo(1);
    }

    @Test
    void inactiveOtherTypeOutOfWindowAndLimitReachedRewardsDoNotUnlock() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID inactive = activeReward(cafe, reward("Paused", "STAMPS", 2, ""));
        call("POST", cafe.owner(), "/api/v1/rewards/" + inactive + "/deactivate", null);
        UUID draft = createReward(cafe, reward("Draft", "STAMPS", 2, ""));
        UUID future = activeReward(cafe, with(reward("Future", "STAMPS", 2, ""),
                "{\"validFrom\":\"" + java.time.Instant.now().plusSeconds(3600) + "\"}"));
        UUID limited = activeReward(cafe, with(reward("Once", "STAMPS", 2, ""), "{\"perCustomerLimit\":1}"));
        UUID customer = customerOf(cafe);
        jdbc.update("""
                insert into redemptions (id, business_id, customer_id, reward_id, reward_version_id, loyalty_type, amount, status, created_at,
                    redeemed_at, ledger_entry_id)
                select ?, business_id, ?, id, current_version_id, 'STAMPS', 2, 'REDEEMED', now(), now(), ? from rewards where id = ?""",
                UUID.randomUUID(), customer, UUID.randomUUID(), limited);
        earn(cafe, customer, "STAMPS", 3);
        assertThat(count("select count(*) from reward_unlocks where customer_id = ?", customer)).isZero();
        assertThat(unlocks(customer, inactive) + unlocks(customer, draft) + unlocks(customer, future) + unlocks(customer, limited)).isZero();
    }

    @Test
    void anEngagementBonusIsABalanceChangeLikeAnyOtherAndCanUnlockARewardWithoutAGap() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 3);
        balanceEvent(cafe, customer, "LoyaltyBonusAwarded", "STAMPS", 5); // Phase 6: BONUS entry (sequence 2)
        assertThat(unlocks(customer, coffee)).isEqualTo(1);
        earn(cafe, customer, "STAMPS", 6); // sequence 3 follows without a gap
        assertThat(count("select account_sequence from loyalty_balance_projection where customer_id = ?", customer)).isEqualTo(3);
    }

    @Test
    void rewardsActivatedLaterDoNotUnlockRetroactively() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 6);
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        earn(cafe, customer, "STAMPS", 7); // still above, no upward crossing
        assertThat(unlocks(customer, coffee)).isZero();
        assertThat(body(call("GET", Tokens.customer(customer), "/api/v1/rewards/" + coffee, null)).get("eligibility").get("status").asString())
                .isEqualTo("ELIGIBLE"); // P-20: the catalogue still shows it as eligible
    }

    @Test
    void poisonEventsAreRejected() {
        Cafe cafe = cafe("STAMPS");
        UUID customer = customerOf(cafe);
        String good = loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 1, 1);
        assertThrows(PoisonMessageException.class, () -> consumer.onEvent(new ConsumerRecord<>(LOYALTY_TOPIC, 0, 0, UUID.randomUUID().toString(), good)));
        String wrongEntry = good.replace("\"entryType\":\"EARN\"", "\"entryType\":\"REDEEM\"");
        assertThrows(PoisonMessageException.class, () -> deliver(customer, wrongEntry));
        String fraction = good.replace("\"balanceAfter\":1", "\"balanceAfter\":1.5");
        assertThrows(PoisonMessageException.class, () -> deliver(customer, fraction));
        String tenant = good.replaceFirst("\"businessId\":\"" + cafe.businessId(), "\"businessId\":\"" + UUID.randomUUID());
        assertThrows(PoisonMessageException.class, () -> deliver(customer, tenant));
        assertThat(count("select count(*) from loyalty_balance_projection where customer_id = ?", customer)).isZero();
    }

    @Test
    void eventsFromKafkaAreConsumed() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 1, ""));
        UUID customer = customerOf(cafe);
        kafkaTemplate.send(LOYALTY_TOPIC, customer.toString(),
                loyaltyEvent(UUID.randomUUID(), "LoyaltyAwarded", customer, cafe.businessId(), "STAMPS", 1, 1, 1)).get();
        waitFor(() -> unlocks(customer, coffee) == 1);
    }
}
