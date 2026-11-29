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

/** Engagement bonuses (ADR-015 G12; contracts/loyalty/README.md §6). */
class BonusIT extends LoyaltyIntegrationTest {

    @Autowired
    ReconciliationJob reconciliation;

    private MvcResult bonus(String token, UUID bonusId, UUID customer, UUID business, String type, long amount) throws Exception {
        return mvc.perform(post("/internal/v1/loyalty/bonuses").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bonusId\":\"" + bonusId + "\",\"customerId\":\"" + customer + "\",\"businessId\":\"" + business + "\",\"loyaltyType\":\"" + type
                        + "\",\"amount\":" + amount + ",\"reason\":\"Mission completed: Three visits\"}")).andReturn();
    }

    private MvcResult bonus(UUID bonusId, UUID customer, UUID business, String type, long amount) throws Exception {
        return bonus(Tokens.engagementService(), bonusId, customer, business, type, amount);
    }

    private String code(MvcResult r) throws Exception {
        return r.getResponse().getStatus() + " " + body(r).path("code").asString();
    }

    @Test
    void aBonusPostsOneAppendOnlyEntryAndPublishesLoyaltyBonusAwarded() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "150.00");
        UUID bonusId = UUID.randomUUID();

        MvcResult first = bonus(bonusId, customer, cafe.businessId(), "STAMPS", 2);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(first).get("balanceAfter").asLong()).isEqualTo(3);
        MvcResult replay = bonus(bonusId, customer, cafe.businessId(), "STAMPS", 2);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(replay).get("ledgerEntryId").asString()).isEqualTo(body(first).get("ledgerEntryId").asString());
        assertThat(code(bonus(bonusId, customer, cafe.businessId(), "STAMPS", 3))).isEqualTo("422 IDEMPOTENCY_MISMATCH");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(3);
        assertThat(count("select count(*) from loyalty_ledger where entry_type = 'BONUS' and source_id = ?", bonusId)).isEqualTo(1);

        JsonNode status = body(mvc.perform(get("/internal/v1/loyalty/bonuses/" + bonusId).header(HttpHeaders.AUTHORIZATION,
                "Bearer " + Tokens.engagementService())).andReturn());
        assertThat(status.get("status").asString()).isEqualTo("POSTED");
        assertThat(body(mvc.perform(get("/internal/v1/loyalty/bonuses/" + UUID.randomUUID()).header(HttpHeaders.AUTHORIZATION,
                "Bearer " + Tokens.engagementService())).andReturn()).get("status").asString()).isEqualTo("NONE");

        // The business and the customer see it in the ledger.
        JsonNode ledger = body(call("GET", cafe.owner(), "/api/v1/loyalty/accounts/" + customer + "/transactions?sort=createdAt,asc", null));
        assertThat(ledger.get("items").get(1).get("entryType").asString()).isEqualTo("BONUS");
        assertThat(ledger.get("items").get(1).get("sourceType").asString()).isEqualTo("ENGAGEMENT");

        List<ConsumerRecord<String, String>> events = recordsWithKey(LOYALTY_TOPIC, customer.toString(), 2);
        JsonNode awarded = events.stream().map(r -> json.readTree(r.value())).filter(e -> "LoyaltyBonusAwarded".equals(e.get("eventType").asString()))
                .findFirst().orElseThrow();
        assertThat(awarded.get("payload").get("entryType").asString()).isEqualTo("BONUS");
        assertThat(awarded.get("payload").get("delta").asLong()).isEqualTo(2);
        assertThat(awarded.get("payload").get("sourceId").asString()).isEqualTo(bonusId.toString());
        assertThat(awarded.get("payload").get("accountSequence").asLong()).isEqualTo(2);
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void aBonusCreatesTheAccountWhenNeededAndChecksTheProgram() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        assertThat(code(bonus(UUID.randomUUID(), customer, cafe.businessId(), "POINTS", 5))).isEqualTo("422 NO_LOYALTY_PROGRAM");
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        assertThat(code(bonus(UUID.randomUUID(), customer, cafe.businessId(), "STAMPS", 5))).isEqualTo("422 LOYALTY_TYPE_MISMATCH");
        assertThat(bonus(UUID.randomUUID(), customer, cafe.businessId(), "POINTS", 50).getResponse().getStatus()).isEqualTo(201);
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(50);
        assertThat(bonus(UUID.randomUUID(), customer, cafe.businessId(), "POINTS", 0).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void concurrentPostsOfOneBonusCreditOnce() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID bonusId = UUID.randomUUID();
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> bonus(bonusId, customer, cafe.businessId(), "STAMPS", 1).getResponse().getStatus());
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : pool.invokeAll(calls)) {
            statuses.add(f.get());
        }
        pool.shutdown();
        assertThat(statuses).containsOnly(200, 201);
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(1);
    }

    @Test
    void onlyTheEngagementScopeMayPostBonuses() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        assertThat(bonus(Tokens.rewardsService(), UUID.randomUUID(), customer, cafe.businessId(), "STAMPS", 1).getResponse().getStatus()).isEqualTo(403);
        assertThat(bonus(cafe.owner(), UUID.randomUUID(), customer, cafe.businessId(), "STAMPS", 1).getResponse().getStatus()).isEqualTo(401);
        assertThat(bonus(Tokens.customer(customer), UUID.randomUUID(), customer, cafe.businessId(), "STAMPS", 1).getResponse().getStatus()).isEqualTo(401);
        assertThat(balance(cafe.businessId(), customer)).isZero();
    }
}
