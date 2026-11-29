package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * ADR-008 failure injection and recovery: Loyalty unavailable during request and redeem, a lost consume response, expiry,
 * cancellation retries, giving up, NEEDS_REVIEW, and concurrent worker runs. A timeout is never treated as a failure.
 */
class RecoveryIT extends RewardsIntegrationTest {

    private record Ready(Cafe cafe, UUID reward, UUID customer) {
    }

    private Ready ready(int stamps) throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", stamps);
        return new Ready(cafe, reward, customer);
    }

    private void due(UUID id) {
        jdbc.update("update redemptions set next_attempt_at = now() - interval '1 second' where id = ?", id);
    }

    private long attempts(UUID id) {
        return count("select count(*) from recovery_attempts where redemption_id = ?", id);
    }

    @Test
    void loyaltyDownDuringRequestStaysReservingThenRecoveryIssues() throws Exception {
        Ready r = ready(5);
        LOYALTY.down = true;
        MvcResult pending = request(r.customer(), r.reward());
        assertThat(pending.getResponse().getStatus()).isEqualTo(202);
        UUID id = UUID.fromString(body(pending).get("redemptionId").asString());
        assertThat(body(pending).get("status").asString()).isEqualTo("RESERVING");
        assertThat(body(pending).has("code")).isFalse();

        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("RESERVING"); // still unknown: no failure assumed
        assertThat(count("select attempts from redemptions where id = ?", id)).isEqualTo(1);

        LOYALTY.down = false;
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("ISSUED");
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isEqualTo(5);
        assertThat(count("select count(*) from redemptions where id = ? and code_lookup is null", id)).isEqualTo(1);

        // The customer gets a code through the re-issue endpoint, and it works.
        JsonNode code = body(call("POST", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id + "/code", null));
        String proof = body(verify(r.cafe().staff(), code.get("code").asString())).get("verificationToken").asString();
        assertThat(redeem(r.cafe().staff(), id, proof, key()).getResponse().getStatus()).isEqualTo(200);
        assertThat(attempts(id)).isGreaterThanOrEqualTo(2);
    }

    @Test
    void aHoldCreatedButLostIsFoundByRecoveryNotCreatedTwice() throws Exception {
        Ready r = ready(5);
        LOYALTY.down = true;
        UUID id = UUID.fromString(body(request(r.customer(), r.reward())).get("redemptionId").asString());
        LOYALTY.down = false;
        // Simulate: Loyalty did create the hold, but Rewards never heard back.
        LOYALTY.holds.put(id, new FakeLoyalty.Hold(id, r.customer(), r.cafe().businessId(), "STAMPS", 5, "HELD", null, false));
        int creates = LOYALTY.createCalls.get();
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("ISSUED");
        assertThat(LOYALTY.createCalls.get()).isEqualTo(creates);
        assertThat(count("select count(*) from recovery_attempts where redemption_id = ? and result = 'RECOVERY_HOLD_FOUND'", id)).isEqualTo(1);
    }

    @Test
    void reservingThatNeverSucceedsIsReleasedThenFailed() throws Exception {
        Ready r = ready(5);
        LOYALTY.down = true;
        UUID id = UUID.fromString(body(request(r.customer(), r.reward())).get("redemptionId").asString());
        jdbc.update("update redemptions set created_at = now() - interval '16 minutes' where id = ?", id);
        LOYALTY.down = false;
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select failure_code from redemptions where id = ?", String.class, id)).isEqualTo("RESERVATION_TIMEOUT");
        // The release left a tombstone, so a delayed hold for this redemption can never succeed.
        assertThat(LOYALTY.holds.get(id).status()).isEqualTo("RELEASED");
        assertThat(LOYALTY.holds.get(id).tombstone()).isTrue();
        assertThat(request(r.customer(), r.reward()).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void loyaltyDownDuringRedeemCompletesWithExactlyOneDebit() throws Exception {
        Ready r = ready(5);
        JsonNode issued = body(request(r.customer(), r.reward()));
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String proof = body(verify(r.cafe().staff(), issued.get("code").asString())).get("verificationToken").asString();
        LOYALTY.down = true;
        MvcResult pending = redeem(r.cafe().staff(), id, proof, key());
        assertThat(pending.getResponse().getStatus()).isEqualTo(202);
        assertThat(body(pending).get("status").asString()).isEqualTo("REDEEMING");
        assertThat(stateOf(id)).isEqualTo("REDEEMING"); // never REDEEMED before Loyalty confirms
        assertThat(body(call("GET", r.cafe().staff(), "/api/v1/rewards/redemptions/" + id, null)).get("status").asString()).isEqualTo("REDEEMING");

        // Expiry never applies once REDEEMING.
        jdbc.update("update redemptions set expires_at = now() - interval '1 minute' where id = ?", id);
        recovery.expire();
        assertThat(stateOf(id)).isEqualTo("REDEEMING");

        LOYALTY.down = false;
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("REDEEMED");
        assertThat(LOYALTY.balance(r.customer(), r.cafe().businessId())).isZero();
        assertThat(LOYALTY.holds.get(id).status()).isEqualTo("CONSUMED");
    }

    @Test
    void aLostConsumeResponseIsReconciledWithoutASecondDebit() throws Exception {
        Ready r = ready(10);
        JsonNode issued = body(request(r.customer(), r.reward()));
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String proof = body(verify(r.cafe().staff(), issued.get("code").asString())).get("verificationToken").asString();
        LOYALTY.loseConsumeResponse = true;
        assertThat(redeem(r.cafe().staff(), id, proof, key()).getResponse().getStatus()).isEqualTo(202);
        assertThat(LOYALTY.balance(r.customer(), r.cafe().businessId())).isEqualTo(5); // Loyalty did debit
        LOYALTY.loseConsumeResponse = false;
        int consumes = LOYALTY.consumeCalls.get();
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("REDEEMED");
        assertThat(LOYALTY.consumeCalls.get()).isEqualTo(consumes); // read the hold, found CONSUMED, did not consume again
        assertThat(LOYALTY.balance(r.customer(), r.cafe().businessId())).isEqualTo(5);
        assertThat(count("select count(*) from recovery_attempts where redemption_id = ? and result = 'RECOVERY_DEBIT_FOUND'", id)).isEqualTo(1);
    }

    @Test
    void expiryReleasesTheHoldNotifiesAndFreesTheWallet() throws Exception {
        Ready r = ready(5);
        JsonNode issued = body(request(r.customer(), r.reward()));
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        jdbc.update("update redemptions set expires_at = now() - interval '1 second' where id = ?", id);
        assertThat(recovery.expire()).isGreaterThanOrEqualTo(1); // the database is shared with other test classes
        assertThat(stateOf(id)).isEqualTo("RELEASING");
        while (recovery.runOnce() > 0) {
            // drain
        }
        assertThat(stateOf(id)).isEqualTo("EXPIRED");
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isZero();
        assertThat(count("select count(*) from customer_reward_notifications where redemption_id = ? and type = 'REDEMPTION_EXPIRED'", id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from reward_unlocks where customer_id = ?", String.class, r.customer())).isEqualTo("AVAILABLE");
        assertThat(code(verify(r.cafe().staff(), issued.get("code").asString()))).isEqualTo("409 REDEMPTION_EXPIRED");
    }

    @Test
    void aReleaseThatFailsIsRetriedUntilItSucceeds() throws Exception {
        Ready r = ready(5);
        UUID id = UUID.fromString(body(request(r.customer(), r.reward())).get("redemptionId").asString());
        LOYALTY.down = true;
        JsonNode cancelled = body(call("POST", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id + "/cancel", null));
        assertThat(cancelled.get("status").asString()).isEqualTo("RELEASING");
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("RELEASING");
        LOYALTY.down = false;
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("CANCELLED");
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isZero();
    }

    @Test
    void anImpossibleLoyaltyAnswerGoesToNeedsReviewWithAnAlert() throws Exception {
        Ready r = ready(5);
        JsonNode issued = body(request(r.customer(), r.reward()));
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String proof = body(verify(r.cafe().staff(), issued.get("code").asString())).get("verificationToken").asString();
        LOYALTY.down = true;
        redeem(r.cafe().staff(), id, proof, key());
        LOYALTY.down = false;
        LOYALTY.holds.put(id, new FakeLoyalty.Hold(id, r.customer(), r.cafe().businessId(), "STAMPS", 5, "RELEASED", null, false)); // operator error
        due(id);
        recovery.runOnce();
        assertThat(stateOf(id)).isEqualTo("NEEDS_REVIEW");
        assertThat(count("select count(*) from audit_log where target_id = ? and action = 'REDEMPTION_NEEDS_REVIEW'", id.toString())).isEqualTo(1);
        assertThat(code(verify(r.cafe().staff(), issued.get("code").asString()))).isEqualTo("409 REDEMPTION_NOT_REDEEMABLE");
    }

    @Test
    void concurrentWorkerRunsProcessEachRedemptionOnce() throws Exception {
        List<UUID> ids = new ArrayList<>();
        List<Ready> ready = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            ready.add(ready(5));
        }
        LOYALTY.down = true;
        for (Ready r : ready) {
            ids.add(UUID.fromString(body(request(r.customer(), r.reward())).get("redemptionId").asString()));
        }
        LOYALTY.down = false;
        ids.forEach(this::due);
        int creates = LOYALTY.createCalls.get();
        List<Callable<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            runs.add(recovery::runOnce);
        }
        List<Integer> processed = runAll(runs);
        assertThat(processed.stream().mapToInt(Integer::intValue).sum()).isEqualTo(6);
        for (UUID id : ids) {
            assertThat(stateOf(id)).isEqualTo("ISSUED");
            assertThat(count("select count(*) from redemption_transitions where redemption_id = ? and to_status = 'ISSUED'", id)).isEqualTo(1);
        }
        assertThat(LOYALTY.createCalls.get() - creates).isEqualTo(6);
        // Running again finds nothing to do (safe to repeat).
        assertThat(recovery.runOnce()).isZero();
    }
}
