package com.growloop.loyalty;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Account, ledger, summary, adjustment and customer endpoints: roles, tenant isolation and ownership. */
class AccountApiIT extends LoyaltyIntegrationTest {

    @Test
    void businessUsersSeeACustomersAccountWithRecentEntries() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        for (int i = 0; i < 12; i++) {
            purchase(cafe, customer, "100.00");
        }
        for (String token : new String[] {cafe.owner(), cafe.manager(), cafe.staff()}) {
            JsonNode a = body(call("GET", token, "/api/v1/loyalty/accounts/" + customer, null));
            assertThat(a.get("balance").asInt()).isEqualTo(12);
            assertThat(a.get("availableBalance").asInt()).isEqualTo(12);
            assertThat(a.get("heldBalance").asInt()).isZero();
            assertThat(a.get("rewardThreshold").asInt()).isEqualTo(5);
            assertThat(a.get("recentEntries")).hasSize(10);
            assertThat(a.get("recentEntries").get(0).get("accountSequence").asInt()).isEqualTo(12);
        }
        UUID fresh = customerOf(cafe);
        JsonNode empty = body(call("GET", cafe.staff(), "/api/v1/loyalty/accounts/" + fresh, null));
        assertThat(empty.get("accountId").isNull()).isTrue();
        assertThat(empty.get("balance").asInt()).isZero();
    }

    @Test
    void ownersAndManagersPageTheLedgerAccountsAndSummaryButStaffCannot() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID alice = customerOf(cafe);
        UUID bob = customerOf(cafe);
        UUID p1 = purchase(cafe, alice, "300.00");
        purchase(cafe, bob, "100.00");
        deliver(alice, purchaseCancelled(UUID.randomUUID(), p1, alice, cafe.businessId()));
        adjust(cafe.manager(), bob, 5, "Welcome bonus points");

        JsonNode txns = body(call("GET", cafe.owner(), "/api/v1/loyalty/accounts/" + alice + "/transactions?size=1", null));
        assertThat(txns.get("totalElements").asInt()).isEqualTo(2);
        assertThat(txns.get("totalPages").asInt()).isEqualTo(2);
        assertThat(txns.get("items").get(0).get("entryType").asString()).isEqualTo("REVERSAL");
        assertThat(body(call("GET", cafe.owner(), "/api/v1/loyalty/accounts/" + alice + "/transactions?entryType=EARN", null)).get("totalElements").asInt())
                .isEqualTo(1);

        JsonNode ledger = body(call("GET", cafe.manager(), "/api/v1/loyalty/ledger?sort=createdAt,asc", null));
        assertThat(ledger.get("totalElements").asInt()).isEqualTo(4);
        assertThat(ledger.get("items").get(0).get("entryType").asString()).isEqualTo("EARN");
        assertThat(body(call("GET", cafe.manager(), "/api/v1/loyalty/ledger?customerId=" + bob, null)).get("totalElements").asInt()).isEqualTo(2);
        assertThat(body(call("GET", cafe.manager(), "/api/v1/loyalty/ledger?entryType=ADJUSTMENT", null)).get("items").get(0).get("reason").asString())
                .isEqualTo("Welcome bonus points");

        JsonNode accounts = body(call("GET", cafe.owner(), "/api/v1/loyalty/accounts?sort=balance,desc", null));
        assertThat(accounts.get("totalElements").asInt()).isEqualTo(2);
        assertThat(accounts.get("items").get(0).get("customerId").asString()).isEqualTo(bob.toString());

        JsonNode summary = body(call("GET", cafe.owner(), "/api/v1/loyalty/summary", null));
        assertThat(summary.get("program").get("type").asString()).isEqualTo("POINTS");
        assertThat(summary.get("accounts").asInt()).isEqualTo(2);
        assertThat(summary.get("outstandingBalance").asInt()).isEqualTo(15);
        assertThat(summary.get("last30Days").get("awarded").asInt()).isEqualTo(40);
        assertThat(summary.get("last30Days").get("reversed").asInt()).isEqualTo(30);
        assertThat(summary.get("last30Days").get("adjusted").asInt()).isEqualTo(5);

        for (String path : new String[] {"/api/v1/loyalty/ledger", "/api/v1/loyalty/accounts", "/api/v1/loyalty/summary",
                "/api/v1/loyalty/accounts/" + alice + "/transactions"}) {
            assertThat(call("GET", cafe.staff(), path, null).getResponse().getStatus()).as(path).isEqualTo(403);
        }
    }

    @Test
    void adjustmentsAreIdempotentRoleCheckedAndCannotMakeTheBalanceNegative() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "100.00");
        String key = UUID.randomUUID().toString();
        String body = "{\"customerId\":\"" + customer + "\",\"delta\":2,\"reason\":\"Missed stamps on Monday\"}";
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/loyalty/adjustments")
                .header("Authorization", "Bearer " + cafe.owner()).header("Idempotency-Key", key).contentType("application/json").content(body);
        MvcResult first = mvc.perform(request).andReturn();
        MvcResult again = mvc.perform(request).andReturn();
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(again.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(first).get("entryType").asString()).isEqualTo("ADJUSTMENT");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(3);

        MvcResult negative = adjust(cafe.owner(), customer, -4, "Too many stamps removed");
        assertThat(body(negative).get("code").asString()).isEqualTo("ADJUSTMENT_WOULD_MAKE_BALANCE_NEGATIVE");
        assertThat(adjust(cafe.staff(), customer, 1, "Staff should not adjust").getResponse().getStatus()).isEqualTo(403);
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(3);
        assertThat(count("select count(*) from audit_log where action = 'ADJUSTMENT_POSTED' and business_id = ?", cafe.businessId())).isEqualTo(1);
    }

    @Test
    void customersSeeOnlyTheirOwnLoyaltyWithProgress() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID me = customerOf(cafe);
        UUID other = customerOf(cafe);
        purchase(cafe, me, "100.00");
        purchase(cafe, me, "100.00");
        purchase(cafe, me, "100.00");
        purchase(cafe, other, "100.00");
        JsonNode mine = body(call("GET", Tokens.customer(me), "/api/v1/loyalty/me", null));
        assertThat(mine.get("loyaltyType").asString()).isEqualTo("STAMPS");
        assertThat(mine.get("balance").asInt()).isEqualTo(3);
        assertThat(mine.get("progress").get("remaining").asInt()).isEqualTo(2);
        assertThat(mine.get("progress").get("percent").asInt()).isEqualTo(60);
        assertThat(mine.get("programStatus").asString()).isEqualTo("ACTIVE");
        JsonNode history = body(call("GET", Tokens.customer(me), "/api/v1/loyalty/me/transactions", null));
        assertThat(history.get("totalElements").asInt()).isEqualTo(3);
        assertThat(history.toString()).doesNotContain(other.toString(), "actorId", "accountId");

        // Customers can never use business endpoints or read another customer's account.
        assertThat(call("GET", Tokens.customer(me), "/api/v1/loyalty/accounts/" + other, null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", Tokens.customer(me), "/api/v1/loyalty/ledger", null).getResponse().getStatus()).isEqualTo(403);
        // And staff cannot use the customer endpoint.
        assertThat(call("GET", cafe.owner(), "/api/v1/loyalty/me", null).getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void aCustomerOfSeveralCafesChoosesOneAndCannotPickAStrangersCafe() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        activeProgram(a, stampProgram("0.00", 5));
        activeProgram(b, pointsProgram("100.00", 10, "0.00"));
        UUID me = customerOf(a);
        link(me, b.businessId());
        purchase(a, me, "100.00");
        purchase(b, me, "300.00");
        String token = Tokens.customer(me);
        assertThat(body(call("GET", token, "/api/v1/loyalty/me", null)).get("code").asString()).isEqualTo("BUSINESS_CONTEXT_REQUIRED");
        assertThat(body(call("GET", token, "/api/v1/loyalty/me?businessId=" + b.businessId(), null)).get("balance").asInt()).isEqualTo(30);
        assertThat(body(call("GET", token, "/api/v1/loyalty/me?businessId=" + a.businessId(), null)).get("loyaltyType").asString()).isEqualTo("STAMPS");
        assertThat(body(call("GET", token, "/api/v1/loyalty/me?businessId=" + cafe().businessId(), null)).get("code").asString())
                .isEqualTo("CUSTOMER_LINK_PENDING");
    }

    @Test
    void businessACannotReadBusinessBLoyaltyData() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        activeProgram(a, stampProgram("0.00", 5));
        activeProgram(b, stampProgram("0.00", 5));
        UUID bCustomer = customerOf(b);
        purchase(b, bCustomer, "100.00");
        MvcResult r = call("GET", a.owner(), "/api/v1/loyalty/accounts/" + bCustomer, null);
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(r).get("code").asString()).isEqualTo("CUSTOMER_LINK_PENDING");
        assertThat(call("GET", a.owner(), "/api/v1/loyalty/accounts/" + bCustomer + "/transactions", null).getResponse().getStatus()).isEqualTo(409);
        assertThat(body(call("GET", a.owner(), "/api/v1/loyalty/ledger?customerId=" + bCustomer, null)).get("totalElements").asInt()).isZero();
        assertThat(body(call("GET", a.owner(), "/api/v1/loyalty/accounts", null)).get("totalElements").asInt()).isZero();
        assertThat(body(adjust(a.owner(), bCustomer, 5, "Trying another cafe")).get("code").asString()).isEqualTo("CUSTOMER_LINK_PENDING");
        // Client-supplied IDs in the body are rejected outright.
        MvcResult withBusiness = call("POST", a.owner(), "/api/v1/loyalty/adjustments",
                "{\"customerId\":\"" + bCustomer + "\",\"businessId\":\"" + b.businessId() + "\",\"delta\":1,\"reason\":\"Sneaky business\"}");
        assertThat(withBusiness.getResponse().getStatus()).isEqualTo(400);
        assertThat(balance(b.businessId(), bCustomer)).isEqualTo(1);
    }

    @Test
    void aCafeWithoutAnActivatedProgramSaysSo() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        assertThat(body(call("GET", Tokens.customer(customer), "/api/v1/loyalty/me", null)).get("code").asString()).isEqualTo("NO_LOYALTY_PROGRAM");
        assertThat(body(call("GET", cafe.owner(), "/api/v1/loyalty/summary", null)).get("program").isNull()).isTrue();
    }

    @Test
    void invalidTokensAreRejected() throws Exception {
        Cafe cafe = cafe();
        for (String token : new String[] {Tokens.signedByUnknownKey(cafe.ownerId(), cafe.businessId()), Tokens.hs256(cafe.ownerId(), cafe.businessId()),
                Tokens.staffWith(cafe.ownerId(), cafe.businessId(), c -> c.audience("rewards-service")), "garbage"}) {
            assertThat(call("GET", token, "/api/v1/loyalty/summary", null).getResponse().getStatus()).isEqualTo(401);
        }
        assertThat(call("GET", Tokens.staffWithoutBusiness(UUID.randomUUID()), "/api/v1/loyalty/summary", null).getResponse().getStatus()).isEqualTo(403);
    }
}
