package com.growloop.loyalty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.growloop.loyalty.service.ReconciliationJob;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Redemption holds (ADR-008; contracts/loyalty/openapi.yaml tag "internal"). */
class HoldIT extends LoyaltyIntegrationTest {

    @Autowired
    ReconciliationJob reconciliation;

    private MvcResult internal(String method, String token, String path, String body) throws Exception {
        var b = "GET".equals(method) ? get(path) : post(path);
        b.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) {
            b.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(b).andReturn();
    }

    private MvcResult hold(UUID holdId, UUID customer, UUID business, String type, long amount) throws Exception {
        return internal("POST", Tokens.rewardsService(), "/internal/v1/loyalty/holds", "{\"holdId\":\"" + holdId + "\",\"customerId\":\"" + customer
                + "\",\"businessId\":\"" + business + "\",\"loyaltyType\":\"" + type + "\",\"amount\":" + amount + "}");
    }

    private MvcResult consume(UUID holdId) throws Exception {
        return internal("POST", Tokens.rewardsService(), "/internal/v1/loyalty/holds/" + holdId + "/consume", null);
    }

    private MvcResult release(UUID holdId) throws Exception {
        return internal("POST", Tokens.rewardsService(), "/internal/v1/loyalty/holds/" + holdId + "/release", null);
    }

    private JsonNode status(UUID holdId) throws Exception {
        return body(internal("GET", Tokens.rewardsService(), "/internal/v1/loyalty/holds/" + holdId, null));
    }

    /** A café with an active stamp program and a customer holding {@code stamps} stamps. */
    private record Setup(Cafe cafe, UUID customer) {
    }

    private Setup stamps(int stamps) throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        for (int i = 0; i < stamps; i++) {
            purchase(cafe, customer, "150.00");
        }
        return new Setup(cafe, customer);
    }

    private long held(UUID business, UUID customer) {
        return count("select held_total from loyalty_accounts where business_id = ? and customer_id = ?", business, customer);
    }

    @Test
    void createReplayConsumePostsOneRedeemAndPublishesLoyaltyRedeemed() throws Exception {
        Setup s = stamps(6);
        UUID holdId = UUID.randomUUID();

        MvcResult created = hold(holdId, s.customer(), s.cafe().businessId(), "STAMPS", 5);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(created).get("status").asString()).isEqualTo("HELD");
        assertThat(body(created).get("availableBalanceAfter").asLong()).isEqualTo(1);
        assertThat(held(s.cafe().businessId(), s.customer())).isEqualTo(5);
        assertThat(balance(s.cafe().businessId(), s.customer())).isEqualTo(6);

        MvcResult replay = hold(holdId, s.customer(), s.cafe().businessId(), "STAMPS", 5);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(held(s.cafe().businessId(), s.customer())).isEqualTo(5);

        // The business's customer view shows the hold.
        JsonNode account = body(call("GET", s.cafe().owner(), "/api/v1/loyalty/accounts/" + s.customer(), null));
        assertThat(account.get("heldBalance").asLong()).isEqualTo(5);
        assertThat(account.get("availableBalance").asLong()).isEqualTo(1);

        MvcResult consumed = consume(holdId);
        assertThat(consumed.getResponse().getStatus()).isEqualTo(200);
        JsonNode c = body(consumed);
        assertThat(c.get("status").asString()).isEqualTo("CONSUMED");
        UUID entryId = UUID.fromString(c.get("ledgerEntryId").asString());
        assertThat(balance(s.cafe().businessId(), s.customer())).isEqualTo(1);
        assertThat(held(s.cafe().businessId(), s.customer())).isZero();

        MvcResult again = consume(holdId);
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(again).get("ledgerEntryId").asString()).isEqualTo(entryId.toString());
        assertThat(count("select count(*) from loyalty_ledger where entry_type = 'REDEEM' and source_id = ?", holdId)).isEqualTo(1);
        assertThat(count("select delta from loyalty_ledger where id = ?", entryId)).isEqualTo(-5);
        assertThat(status(holdId).get("status").asString()).isEqualTo("CONSUMED");

        List<ConsumerRecord<String, String>> events = recordsWithKey(LOYALTY_TOPIC, s.customer().toString(), 7);
        JsonNode redeemed = events.stream().map(r -> json.readTree(r.value())).filter(e -> "LoyaltyRedeemed".equals(e.get("eventType").asString()))
                .findFirst().orElseThrow();
        assertThat(redeemed.get("payload").get("entryType").asString()).isEqualTo("REDEEM");
        assertThat(redeemed.get("payload").get("delta").asLong()).isEqualTo(-5);
        assertThat(redeemed.get("payload").get("sourceType").asString()).isEqualTo("REDEMPTION_HOLD");
        assertThat(redeemed.get("payload").get("sourceId").asString()).isEqualTo(holdId.toString());
        assertThat(redeemed.get("payload").get("accountSequence").asLong()).isEqualTo(7);
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void definitiveRejections() throws Exception {
        Setup s = stamps(3);
        UUID business = s.cafe().businessId();
        assertThat(code(hold(UUID.randomUUID(), s.customer(), business, "STAMPS", 4))).isEqualTo("409 INSUFFICIENT_AVAILABLE_BALANCE");
        assertThat(code(hold(UUID.randomUUID(), s.customer(), business, "POINTS", 1))).isEqualTo("422 LOYALTY_TYPE_MISMATCH");
        assertThat(code(hold(UUID.randomUUID(), UUID.randomUUID(), business, "STAMPS", 1))).isEqualTo("409 LOYALTY_ACCOUNT_NOT_FOUND");
        assertThat(code(hold(UUID.randomUUID(), s.customer(), UUID.randomUUID(), "STAMPS", 1))).isEqualTo("409 LOYALTY_ACCOUNT_NOT_FOUND");

        UUID holdId = UUID.randomUUID();
        assertThat(hold(holdId, s.customer(), business, "STAMPS", 2).getResponse().getStatus()).isEqualTo(201);
        assertThat(code(hold(holdId, s.customer(), business, "STAMPS", 3))).isEqualTo("422 IDEMPOTENCY_MISMATCH");
        assertThat(code(hold(UUID.randomUUID(), s.customer(), business, "STAMPS", 2))).isEqualTo("409 INSUFFICIENT_AVAILABLE_BALANCE");
        assertThat(code(consume(UUID.randomUUID()))).isEqualTo("404 HOLD_NOT_FOUND");
        assertThat(hold(UUID.randomUUID(), s.customer(), business, "STAMPS", 0).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void releaseRestoresAvailableAndTombstonesBlockLateCreates() throws Exception {
        Setup s = stamps(5);
        UUID business = s.cafe().businessId();
        UUID holdId = UUID.randomUUID();
        hold(holdId, s.customer(), business, "STAMPS", 5);
        MvcResult released = release(holdId);
        assertThat(released.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(released).get("status").asString()).isEqualTo("RELEASED");
        assertThat(held(business, s.customer())).isZero();
        assertThat(release(holdId).getResponse().getStatus()).isEqualTo(200);
        assertThat(code(consume(holdId))).isEqualTo("409 HOLD_RELEASED");
        assertThat(code(hold(holdId, s.customer(), business, "STAMPS", 5))).isEqualTo("409 HOLD_RELEASED");
        assertThat(count("select count(*) from loyalty_ledger where source_id = ?", holdId)).isZero();

        // Unknown holdId: release records a tombstone; a delayed create can never succeed afterwards.
        UUID late = UUID.randomUUID();
        assertThat(status(late).get("status").asString()).isEqualTo("NONE");
        MvcResult tomb = release(late);
        assertThat(tomb.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(tomb).get("hold").isNull()).isTrue();
        assertThat(code(hold(late, s.customer(), business, "STAMPS", 1))).isEqualTo("409 HOLD_RELEASED");

        // Consumed holds cannot be released.
        UUID used = UUID.randomUUID();
        hold(used, s.customer(), business, "STAMPS", 5);
        consume(used);
        assertThat(code(release(used))).isEqualTo("409 HOLD_CONSUMED");
        assertThat(balance(business, s.customer())).isZero();
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void holdsArePermanentRecordsThatOnlyLeaveHeldOnce() throws Exception {
        Setup s = stamps(2);
        UUID holdId = UUID.randomUUID();
        hold(holdId, s.customer(), s.cafe().businessId(), "STAMPS", 1);
        release(holdId);
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update loyalty_holds set status = 'HELD', resolved_at = null where hold_id = ?", holdId));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("delete from loyalty_holds where hold_id = ?", holdId));
    }

    @Test
    void concurrentHoldsNeverOverCommitTheAvailableBalance() throws Exception {
        Setup s = stamps(5);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            calls.add(() -> hold(UUID.randomUUID(), s.customer(), s.cafe().businessId(), "STAMPS", 1).getResponse().getStatus());
        }
        List<Integer> statuses = runAll(calls);
        assertThat(statuses.stream().filter(x -> x == 201).count()).isEqualTo(5);
        assertThat(statuses.stream().filter(x -> x == 409).count()).isEqualTo(7);
        assertThat(held(s.cafe().businessId(), s.customer())).isEqualTo(5);
    }

    @Test
    void concurrentConsumesOfOneHoldDebitOnce() throws Exception {
        Setup s = stamps(5);
        UUID holdId = UUID.randomUUID();
        hold(holdId, s.customer(), s.cafe().businessId(), "STAMPS", 5);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> consume(holdId).getResponse().getStatus());
        }
        assertThat(runAll(calls)).containsOnly(200);
        assertThat(count("select count(*) from loyalty_ledger where entry_type = 'REDEEM' and source_id = ?", holdId)).isEqualTo(1);
        assertThat(balance(s.cafe().businessId(), s.customer())).isZero();
        assertThat(held(s.cafe().businessId(), s.customer())).isZero();
    }

    @Test
    void concurrentConsumeAndReleaseResolveToExactlyOneOutcome() throws Exception {
        Setup s = stamps(5);
        UUID holdId = UUID.randomUUID();
        hold(holdId, s.customer(), s.cafe().businessId(), "STAMPS", 5);
        List<Integer> statuses = runAll(List.of(() -> consume(holdId).getResponse().getStatus(), () -> release(holdId).getResponse().getStatus()));
        String state = status(holdId).get("status").asString();
        assertThat(state).isIn("CONSUMED", "RELEASED");
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(balance(s.cafe().businessId(), s.customer())).isEqualTo("CONSUMED".equals(state) ? 0 : 5);
        assertThat(held(s.cafe().businessId(), s.customer())).isZero();
    }

    @Test
    void reversalAfterAHoldMayMakeAvailableNegativeButBlocksNewHolds() throws Exception {
        Setup s = stamps(2);
        UUID business = s.cafe().businessId();
        UUID purchase = purchase(s.cafe(), s.customer(), "150.00");
        hold(UUID.randomUUID(), s.customer(), business, "STAMPS", 3);
        deliver(s.customer(), purchaseCancelled(UUID.randomUUID(), purchase, s.customer(), business));
        JsonNode account = body(call("GET", s.cafe().owner(), "/api/v1/loyalty/accounts/" + s.customer(), null));
        assertThat(account.get("availableBalance").asLong()).isEqualTo(-1);
        assertThat(code(hold(UUID.randomUUID(), s.customer(), business, "STAMPS", 1))).isEqualTo("409 INSUFFICIENT_AVAILABLE_BALANCE");
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void internalApiAcceptsOnlyServiceTokensWithTheRightScope() throws Exception {
        Setup s = stamps(1);
        String body = "{\"holdId\":\"" + UUID.randomUUID() + "\",\"customerId\":\"" + s.customer() + "\",\"businessId\":\"" + s.cafe().businessId()
                + "\",\"loyaltyType\":\"STAMPS\",\"amount\":1}";
        assertThat(internal("POST", s.cafe().owner(), "/internal/v1/loyalty/holds", body).getResponse().getStatus()).isEqualTo(401);
        assertThat(internal("POST", Tokens.customer(s.customer()), "/internal/v1/loyalty/holds", body).getResponse().getStatus()).isEqualTo(401);
        assertThat(internal("POST", Tokens.service("rewards-service", "identity-service", "loyalty.holds"), "/internal/v1/loyalty/holds", body)
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(internal("POST", Tokens.service("rewards-service", "loyalty-service", "loyalty.programs.read"), "/internal/v1/loyalty/holds", body)
                .getResponse().getStatus()).isEqualTo(403);
        assertThat(internal("GET", Tokens.service("rewards-service", "loyalty-service", "loyalty.holds"),
                "/internal/v1/loyalty/programs/activated?businessId=" + s.cafe().businessId(), null).getResponse().getStatus()).isEqualTo(403);
        // Service tokens do not open the user API.
        assertThat(call("GET", Tokens.rewardsService(), "/api/v1/loyalty/accounts/" + s.customer(), null).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void activatedProgramReadGivesTheTypeOrNoLoyaltyProgram() throws Exception {
        Cafe cafe = cafe();
        String path = "/internal/v1/loyalty/programs/activated?businessId=" + cafe.businessId();
        assertThat(code(internal("GET", Tokens.rewardsService(), path, null))).isEqualTo("404 NO_LOYALTY_PROGRAM");
        UUID programId = activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        JsonNode view = body(internal("GET", Tokens.rewardsService(), path, null));
        assertThat(view.get("programId").asString()).isEqualTo(programId.toString());
        assertThat(view.get("loyaltyType").asString()).isEqualTo("POINTS");
        assertThat(view.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(view.get("rewardThreshold").asInt()).isEqualTo(100);
    }

    private String code(MvcResult r) throws Exception {
        return r.getResponse().getStatus() + " " + body(r).path("code").asString();
    }

    private static List<Integer> runAll(List<Callable<Integer>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            List<Integer> out = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(calls)) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdown();
        }
    }
}
