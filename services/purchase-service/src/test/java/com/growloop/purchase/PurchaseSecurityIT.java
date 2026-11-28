package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

/** Tenant isolation, role rules and token validation of the Purchase API. */
class PurchaseSecurityIT extends PurchaseIntegrationTest {

    @Test
    void businessACannotSeeBusinessBPurchases() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID bCustomer = customerOf(b);
        UUID bPurchase = recordPurchase(b, bCustomer, "70.00");

        MvcResult detail = getAs(a.owner(), "/api/v1/purchases/" + bPurchase);
        assertThat(detail.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(detail).get("code").asString()).isEqualTo("PURCHASE_NOT_FOUND");
        assertThat(body(getAs(a.owner(), "/api/v1/purchases")).get("totalElements").asInt()).isZero();
        assertThat(body(getAs(a.owner(), "/api/v1/purchases?customerId=" + bCustomer)).get("totalElements").asInt()).isZero();
        assertThat(cancel(a.owner(), bPurchase, key(), "{\"reasonCode\":\"DUPLICATE\"}").getResponse().getStatus()).isEqualTo(404);
        assertThat(count("select count(*) from purchases where id = ? and status = 'COMPLETED'", bPurchase)).isEqualTo(1);
    }

    @Test
    void staffCannotRecordAPurchaseForACustomerOfAnotherCafe() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID bCustomer = customerOf(b);
        MvcResult r = createPurchase(a.staff(), key(), purchaseBody(bCustomer, "10.00"));
        // Same answer as an unknown customer: nothing reveals that the customer exists at another café (ADR-006).
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(r).get("code").asString()).isEqualTo("CUSTOMER_LINK_PENDING");
        assertThat(count("select count(*) from purchases where customer_id = ?", bCustomer)).isZero();
    }

    @Test
    void aClientSuppliedBusinessIdCannotBypassTenantIsolation() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID bCustomer = customerOf(b);
        String withBusiness = purchaseBody(bCustomer, "10.00").replace("}", ",\"businessId\":\"" + b.businessId() + "\"}");
        MvcResult r = createPurchase(a.staff(), key(), withBusiness);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(r).get("code").asString()).isEqualTo("VALIDATION_ERROR");
        String withRecorder = purchaseBody(customerOf(a), "10.00").replace("}", ",\"recordedBy\":\"" + UUID.randomUUID() + "\"}");
        assertThat(createPurchase(a.staff(), key(), withRecorder).getResponse().getStatus()).isEqualTo(400);
        // A businessId query parameter on the list is ignored: the token's business always applies.
        recordPurchase(b, bCustomer, "10.00");
        assertThat(body(getAs(a.owner(), "/api/v1/purchases?businessId=" + b.businessId())).get("totalElements").asInt()).isZero();
        assertThat(count("select count(*) from purchases where business_id = ?", a.businessId())).isZero();
    }

    @Test
    void customersCannotSeeOtherCustomersPurchasesOrUseStaffEndpoints() throws Exception {
        Cafe cafe = cafe();
        UUID alice = customerOf(cafe);
        UUID bob = customerOf(cafe);
        UUID bobsPurchase = recordPurchase(cafe, bob, "33.00");
        String aliceToken = Tokens.customer(alice);

        assertThat(getAs(aliceToken, "/api/v1/purchases/" + bobsPurchase).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs(aliceToken, "/api/v1/purchases").getResponse().getStatus()).isEqualTo(403);
        assertThat(createPurchase(aliceToken, key(), purchaseBody(alice, "10.00")).getResponse().getStatus()).isEqualTo(403);
        assertThat(cancel(aliceToken, bobsPurchase, key(), "{\"reasonCode\":\"DUPLICATE\"}").getResponse().getStatus()).isEqualTo(403);
        assertThat(body(getAs(aliceToken, "/api/v1/customers/me/purchases")).get("totalElements").asInt()).isZero();
        // Selecting a café the customer does not belong to reveals nothing.
        Cafe other = cafe();
        assertThat(body(getAs(aliceToken, "/api/v1/customers/me/purchases?businessId=" + other.businessId())).get("code").asString())
                .isEqualTo("CUSTOMER_LINK_PENDING");
    }

    @Test
    void staffTokensCannotUseTheCustomerHistoryEndpoint() throws Exception {
        assertThat(getAs(cafe().owner(), "/api/v1/customers/me/purchases").getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void aStaffTokenWithoutAnActiveBusinessIsDenied() throws Exception {
        String token = Tokens.staffWithoutBusiness(UUID.randomUUID());
        assertThat(createPurchase(token, key(), purchaseBody(UUID.randomUUID(), "10.00")).getResponse().getStatus()).isEqualTo(403);
        assertThat(getAs(token, "/api/v1/purchases").getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void invalidTokensAreRejected() throws Exception {
        Cafe cafe = cafe();
        UUID user = cafe.ownerId();
        UUID business = cafe.businessId();
        List<String> invalid = List.of(
                Tokens.signedByUnknownKey(user, business),
                Tokens.hs256(user, business),
                Tokens.staffWith(user, business, c -> c.expirationTime(Date.from(Instant.now().minusSeconds(120)))),
                Tokens.staffWith(user, business, c -> c.issuer("http://evil.test")),
                Tokens.staffWith(user, business, c -> c.audience("business-service")),
                Tokens.staffWith(user, business, c -> c.claim("principal_type", "SERVICE")),
                "not-a-jwt");
        for (String token : invalid) {
            MvcResult r = mvc.perform(get("/api/v1/purchases").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
            assertThat(r.getResponse().getStatus()).isEqualTo(401);
            assertThat(body(r).get("code").asString()).isEqualTo("UNAUTHENTICATED");
        }
        assertThat(mvc.perform(get("/api/v1/purchases")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }
}
