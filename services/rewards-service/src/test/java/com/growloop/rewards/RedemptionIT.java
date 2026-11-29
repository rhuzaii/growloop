package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Redemption (ADR-008, ADR-009): request → code → verify → redeem, wallet states, limits, idempotency and concurrency. */
class RedemptionIT extends RewardsIntegrationTest {

    /** A café with an active 5-stamp reward and a customer who has unlocked it with {@code stamps} stamps. */
    private record Ready(Cafe cafe, UUID reward, UUID customer) {
    }

    private Ready ready(int stamps, String extra) throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, with(reward("Free Cappuccino", "STAMPS", 5, ""), extra));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", stamps);
        return new Ready(cafe, reward, customer);
    }

    private JsonNode issued(Ready r) throws Exception {
        MvcResult res = request(r.customer(), r.reward());
        assertThat(res.getResponse().getStatus()).as(res.getResponse().getContentAsString()).isEqualTo(201);
        return body(res);
    }

    private String proof(Ready r, String code) throws Exception {
        MvcResult v = verify(r.cafe().staff(), code);
        assertThat(v.getResponse().getStatus()).as(v.getResponse().getContentAsString()).isEqualTo(200);
        return body(v).get("verificationToken").asString();
    }

    @Test
    void fullRedemptionDebitsOnceAndIsTraceable() throws Exception {
        Ready r = ready(6, "{}");
        JsonNode issued = issued(r);
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String code = issued.get("code").asString();
        assertThat(code).matches("[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}");
        assertThat(issued.get("status").asString()).isEqualTo("ISSUED");
        assertThat(issued.get("reward").get("redemptionInstructions").asString()).isEqualTo("Show the code");
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isEqualTo(5);
        // The code is stored only as an HMAC.
        assertThat(count("select count(*) from redemptions where id = ? and code_lookup is not null and code_lookup <> ?", id,
                code.replace("-", ""))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from reward_unlocks where redemption_id = ?", String.class, id)).isEqualTo("IN_REDEMPTION");

        // Customer status polling never returns the code.
        JsonNode mine = body(call("GET", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id, null));
        assertThat(mine.get("status").asString()).isEqualTo("ISSUED");
        assertThat(mine.has("code")).isFalse();

        MvcResult v = verify(r.cafe().staff(), code.toLowerCase().replace("-", " "));
        assertThat(v.getResponse().getStatus()).isEqualTo(200);
        JsonNode verified = body(v);
        assertThat(verified.get("redemptionId").asString()).isEqualTo(id.toString());
        assertThat(verified.get("customerId").asString()).isEqualTo(r.customer().toString());
        assertThat(verified.get("reward").get("name").asString()).isEqualTo("Free Cappuccino");
        assertThat(stateOf(id)).isEqualTo("ISSUED"); // verify changes nothing

        MvcResult redeemed = redeem(r.cafe().staff(), id, verified.get("verificationToken").asString(), key());
        assertThat(redeemed.getResponse().getStatus()).as(redeemed.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(body(redeemed).get("status").asString()).isEqualTo("REDEEMED");
        assertThat(stateOf(id)).isEqualTo("REDEEMED");
        assertThat(LOYALTY.balance(r.customer(), r.cafe().businessId())).isEqualTo(1);
        assertThat(LOYALTY.consumeCalls.get()).isPositive();
        assertThat(jdbc.queryForObject("select status from reward_unlocks where redemption_id = ?", String.class, id)).isEqualTo("REDEEMED");

        // The same code cannot be used again.
        assertThat(code(verify(r.cafe().staff(), code))).isEqualTo("409 REDEMPTION_ALREADY_REDEEMED");

        // Lifecycle history for managers; status only for staff.
        JsonNode detail = body(call("GET", r.cafe().manager(), "/api/v1/rewards/redemptions/" + id, null));
        assertThat(detail.get("history").findValuesAsString("toStatus")).containsExactly("RESERVING", "ISSUED", "REDEEMING", "REDEEMED");
        assertThat(detail.get("redeemedBy").asString()).isEqualTo(r.cafe().staffId().toString());
        assertThat(detail.get("ledgerEntryId").isNull()).isFalse();
        assertThat(body(call("GET", r.cafe().staff(), "/api/v1/rewards/redemptions/" + id, null)).get("history").size()).isZero();
        assertThat(count("select count(*) from audit_log where target_id = ? and action in ('REDEMPTION_ISSUED', 'REDEMPTION_REDEEMED')",
                id.toString())).isEqualTo(2);
        assertThat(count("select count(*) from customer_reward_notifications where redemption_id = ? and type = 'REWARD_REDEEMED'", id)).isEqualTo(1);

        List<ConsumerRecord<String, String>> events = recordsWithKey(REWARD_TOPIC, r.customer().toString(), 3);
        List<String> types = events.stream().map(e -> json.readTree(e.value()).get("eventType").asString()).toList();
        assertThat(types).contains("RewardUnlocked", "RewardRedemptionRequested", "RewardRedeemed");
        for (ConsumerRecord<String, String> e : events) {
            assertThat(e.value()).doesNotContain(code).doesNotContain(code.replace("-", ""))
                    .doesNotContain(verified.get("verificationToken").asString());
        }
        JsonNode redeemedEvent = events.stream().map(e -> json.readTree(e.value())).filter(e -> "RewardRedeemed".equals(e.get("eventType").asString()))
                .findFirst().orElseThrow().get("payload");
        assertThat(redeemedEvent.get("amount").asInt()).isEqualTo(5);
        assertThat(redeemedEvent.get("redeemedBy").asString()).isEqualTo(r.cafe().staffId().toString());
    }

    @Test
    void rejectionsBeforeAnyHold() throws Exception {
        Ready low = ready(3, "{}");
        MvcResult insufficient = request(low.customer(), low.reward());
        assertThat(code(insufficient)).isEqualTo("409 INSUFFICIENT_AVAILABLE_BALANCE");
        assertThat(count("select count(*) from redemptions where customer_id = ? and status = 'FAILED' and failure_code = 'INSUFFICIENT_AVAILABLE_BALANCE'",
                low.customer())).isEqualTo(1);

        Ready r = ready(12, "{}");
        issued(r);
        assertThat(code(request(r.customer(), r.reward()))).isEqualTo("409 REDEMPTION_ALREADY_OPEN");

        call("POST", r.cafe().owner(), "/api/v1/rewards/" + r.reward() + "/deactivate", null);
        Ready other = ready(5, "{}");
        call("POST", other.cafe().owner(), "/api/v1/rewards/" + other.reward() + "/deactivate", null);
        assertThat(code(request(other.customer(), other.reward()))).isEqualTo("422 REWARD_NOT_AVAILABLE");

        Cafe elsewhere = cafe("STAMPS");
        UUID foreign = activeReward(elsewhere, reward("Free Tea", "STAMPS", 1, ""));
        assertThat(code(request(other.customer(), foreign))).isEqualTo("409 CUSTOMER_LINK_PENDING");
        jdbc.update("update customer_business_links set status = 'SUSPENDED' where customer_id = ?", other.customer());
        call("POST", other.cafe().owner(), "/api/v1/rewards/" + other.reward() + "/activate", null);
        assertThat(code(request(other.customer(), other.reward()))).isEqualTo("409 CUSTOMER_MEMBERSHIP_NOT_ACTIVE");
        assertThat(code(request(other.customer(), UUID.randomUUID()))).isEqualTo("404 REWARD_NOT_FOUND");
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/rewards/" + other.reward()
                + "/redemptions").header("Authorization", "Bearer " + Tokens.customer(other.customer()))).andReturn().getResponse().getStatus())
                .isEqualTo(400); // Idempotency-Key required
    }

    @Test
    void limitsAreEnforcedAtRequestAndRedeem() throws Exception {
        Ready r = ready(20, "{\"perCustomerLimit\":1}");
        JsonNode first = issued(r);
        UUID id = UUID.fromString(first.get("redemptionId").asString());
        assertThat(redeem(r.cafe().staff(), id, proof(r, first.get("code").asString()), key()).getResponse().getStatus()).isEqualTo(200);
        assertThat(code(request(r.customer(), r.reward()))).isEqualTo("409 REWARD_LIMIT_REACHED");
        JsonNode hint = body(call("GET", Tokens.customer(r.customer()), "/api/v1/rewards/" + r.reward(), null)).get("eligibility");
        assertThat(hint.get("status").asString()).isEqualTo("LIMIT_REACHED");

        Ready total = ready(10, "{\"totalLimit\":1}");
        UUID second = customerOf(total.cafe());
        earn(total.cafe(), second, "STAMPS", 10);
        issued(total);
        assertThat(code(request(second, total.reward()))).isEqualTo("409 REWARD_LIMIT_REACHED");
    }

    @Test
    void cancellingReleasesTheHoldAndFreesTheWalletEntry() throws Exception {
        Ready r = ready(5, "{}");
        JsonNode issued = issued(r);
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        JsonNode cancelled = body(call("POST", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id + "/cancel", null));
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isZero();
        assertThat(jdbc.queryForObject("select status from reward_unlocks where customer_id = ?", String.class, r.customer())).isEqualTo("AVAILABLE");
        assertThat(call("POST", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id + "/cancel", null).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(code(verify(r.cafe().staff(), issued.get("code").asString()))).isEqualTo("409 REDEMPTION_NOT_REDEEMABLE");
        // A new request works again.
        assertThat(request(r.customer(), r.reward()).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void reissuingACodeInvalidatesTheOldOneButKeepsTheExpiry() throws Exception {
        Ready r = ready(5, "{}");
        JsonNode issued = issued(r);
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String oldProof = proof(r, issued.get("code").asString());
        JsonNode again = body(call("POST", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions/" + id + "/code", null));
        assertThat(again.get("code").asString()).isNotEqualTo(issued.get("code").asString());
        assertThat(again.get("expiresAt").asString()).isEqualTo(issued.get("expiresAt").asString());
        assertThat(code(verify(r.cafe().staff(), issued.get("code").asString()))).isEqualTo("404 REDEMPTION_CODE_INVALID");
        assertThat(code(redeem(r.cafe().staff(), id, oldProof, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        assertThat(redeem(r.cafe().staff(), id, proof(r, again.get("code").asString()), key()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aRequestReplayedWithTheSameKeyNeverCreatesASecondRedemptionAndGetsAFreshCode() throws Exception {
        Ready r = ready(5, "{}");
        String k = key();
        MvcResult first = request(r.customer(), r.reward(), k);
        MvcResult replay = request(r.customer(), r.reward(), k);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(replay).get("redemptionId").asString()).isEqualTo(body(first).get("redemptionId").asString());
        assertThat(body(replay).get("code").asString()).isNotEqualTo(body(first).get("code").asString());
        assertThat(count("select count(*) from redemptions where customer_id = ?", r.customer())).isEqualTo(1);
        assertThat(count("select count(*) from idempotency_records where response_body::text like ?", "%" + body(first).get("code").asString() + "%"))
                .isZero(); // codes are never stored, not even in idempotency records
        UUID otherReward = activeReward(r.cafe(), reward("Free Muffin", "STAMPS", 1, ""));
        assertThat(code(request(r.customer(), otherReward, k))).isEqualTo("422 IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void concurrentRequestsForOneRewardOpenOneRedemption() throws Exception {
        Ready r = ready(50, "{}");
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> request(r.customer(), r.reward()).getResponse().getStatus());
        }
        List<Integer> statuses = runAll(calls);
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(statuses).allMatch(s -> s == 201 || s == 409);
        assertThat(count("select count(*) from redemptions where customer_id = ? and status in ('RESERVING', 'ISSUED', 'REDEEMING')", r.customer()))
                .isEqualTo(1);
        assertThat(LOYALTY.held(r.customer(), r.cafe().businessId())).isEqualTo(5);
    }

    @Test
    void concurrentAndRepeatedRedeemsCompleteOnceAndDebitOnce() throws Exception {
        Ready r = ready(5, "{}");
        JsonNode issued = issued(r);
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        String proof = proof(r, issued.get("code").asString());
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            calls.add(() -> redeem(r.cafe().staff(), id, proof, key()).getResponse().getStatus());
        }
        List<Integer> statuses = runAll(calls);
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(statuses).allMatch(s -> s == 200 || s == 409);
        assertThat(LOYALTY.balance(r.customer(), r.cafe().businessId())).isZero();
        assertThat(count("select count(*) from redemption_transitions where redemption_id = ? and to_status = 'REDEEMED'", id)).isEqualTo(1);

        // The same Idempotency-Key replays the result instead of failing.
        Ready again = ready(5, "{}");
        JsonNode second = issued(again);
        UUID id2 = UUID.fromString(second.get("redemptionId").asString());
        String proof2 = proof(again, second.get("code").asString());
        String k = key();
        assertThat(redeem(again.cafe().staff(), id2, proof2, k).getResponse().getStatus()).isEqualTo(200);
        MvcResult replay = redeem(again.cafe().staff(), id2, proof2, k);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
    }

    @Test
    void walletAndHistoryStayAvailable() throws Exception {
        Ready r = ready(5, "{}");
        JsonNode issued = issued(r);
        UUID id = UUID.fromString(issued.get("redemptionId").asString());
        redeem(r.cafe().staff(), id, proof(r, issued.get("code").asString()), key());
        JsonNode redeemed = body(call("GET", Tokens.customer(r.customer()), "/api/v1/rewards/me/unlocks?status=REDEEMED", null));
        assertThat(redeemed.get("totalElements").asLong()).isEqualTo(1);
        assertThat(redeemed.get("items").get(0).get("redemptionId").asString()).isEqualTo(id.toString());
        JsonNode history = body(call("GET", Tokens.customer(r.customer()), "/api/v1/rewards/me/redemptions?status=REDEEMED", null));
        assertThat(history.get("totalElements").asLong()).isEqualTo(1);
        JsonNode business = body(call("GET", r.cafe().owner(), "/api/v1/rewards/redemptions?customerId=" + r.customer(), null));
        assertThat(business.get("totalElements").asLong()).isEqualTo(1);
        assertThat(body(call("GET", r.cafe().owner(), "/api/v1/rewards/redemptions?status=CANCELLED", null)).get("totalElements").asLong()).isZero();
        // Editing or deactivating the reward keeps the history and the version it used.
        call("POST", r.cafe().owner(), "/api/v1/rewards/" + r.reward() + "/deactivate", null);
        JsonNode after = body(call("GET", r.cafe().owner(), "/api/v1/rewards/redemptions/" + id, null));
        assertThat(after.get("status").asString()).isEqualTo("REDEEMED");
        assertThat(after.get("reward").get("name").asString()).isEqualTo("Free Cappuccino");
    }
}
