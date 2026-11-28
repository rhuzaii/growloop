package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** GET /purchases, GET /purchases/{id} and GET /customers/me/purchases: filters, paging, sorting, role views. */
class PurchaseQueryIT extends PurchaseIntegrationTest {

    @Test
    void ownerFiltersByCustomerStatusAndDateRange() throws Exception {
        Cafe cafe = cafe();
        UUID alice = customerOf(cafe);
        UUID bob = customerOf(cafe);
        UUID a1 = recordPurchase(cafe, alice, "10.00");
        UUID a2 = recordPurchase(cafe, alice, "20.00");
        UUID b1 = recordPurchase(cafe, bob, "30.00");
        Instant tenDaysAgo = Instant.now().minus(Duration.ofDays(10));
        setPurchasedAt(a1, tenDaysAgo);
        cancel(cafe.owner(), a2, key(), "{\"reasonCode\":\"DUPLICATE\"}");

        assertThat(ids(cafe.owner(), "/api/v1/purchases")).containsExactly(b1, a2, a1);
        assertThat(ids(cafe.owner(), "/api/v1/purchases?customerId=" + alice)).containsExactly(a2, a1);
        assertThat(ids(cafe.owner(), "/api/v1/purchases?status=CANCELLED")).containsExactly(a2);
        assertThat(ids(cafe.owner(), "/api/v1/purchases?status=COMPLETED")).containsExactly(b1, a1);
        Instant fiveDaysAgo = Instant.now().minus(Duration.ofDays(5));
        assertThat(ids(cafe.owner(), "/api/v1/purchases?from=" + fiveDaysAgo)).containsExactly(b1, a2);
        assertThat(ids(cafe.owner(), "/api/v1/purchases?to=" + fiveDaysAgo)).containsExactly(a1);
        assertThat(ids(cafe.owner(), "/api/v1/purchases?customerId=" + alice + "&status=COMPLETED&to=" + fiveDaysAgo)).containsExactly(a1);
    }

    @Test
    void pagingAndSortingAreStable() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        List<UUID> created = new ArrayList<>();
        Instant base = Instant.now().minus(Duration.ofMinutes(10));
        for (String amount : List.of("50.00", "10.00", "40.00", "20.00", "30.00")) {
            UUID id = recordPurchase(cafe, customer, amount);
            setPurchasedAt(id, base.plusSeconds(created.size())); // distinct, increasing times
            created.add(id);
        }
        JsonNode page0 = body(getAs(cafe.owner(), "/api/v1/purchases?size=2&page=0&sort=amount,asc"));
        assertThat(page0.get("totalElements").asInt()).isEqualTo(5);
        assertThat(page0.get("totalPages").asInt()).isEqualTo(3);
        assertThat(page0.get("size").asInt()).isEqualTo(2);
        assertThat(amounts(page0)).containsExactly("10.00", "20.00");
        assertThat(amounts(body(getAs(cafe.owner(), "/api/v1/purchases?size=2&page=2&sort=amount,asc")))).containsExactly("50.00");
        assertThat(amounts(body(getAs(cafe.owner(), "/api/v1/purchases?sort=amount,desc")))).containsExactly("50.00", "40.00", "30.00", "20.00", "10.00");
        assertThat(ids(cafe.owner(), "/api/v1/purchases?sort=purchasedAt,asc")).containsExactlyElementsOf(created);
        assertThat(body(getAs(cafe.owner(), "/api/v1/purchases?page=9")).get("items")).isEmpty();
    }

    @Test
    void invalidQueryValuesAre400() throws Exception {
        Cafe cafe = cafe();
        for (String q : List.of("size=0", "size=101", "page=-1", "sort=customerId,asc", "customerId=nope", "status=REFUNDED",
                "from=2026-11-28T10:00:00Z&to=2026-11-28T09:00:00Z", "from=yesterday")) {
            MvcResult r = getAs(cafe.owner(), "/api/v1/purchases?" + q);
            assertThat(r.getResponse().getStatus()).as(q).isEqualTo(400);
            assertThat(body(r).get("code").asString()).as(q).isEqualTo("VALIDATION_ERROR");
        }
    }

    @Test
    void staffSeeTodaysPurchasesOrOneCustomersHistory() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID old = recordPurchase(cafe, customer, "10.00");
        UUID today = recordPurchase(cafe, customer, "20.00");
        setPurchasedAt(old, Instant.now().minus(Duration.ofDays(3)));

        assertThat(ids(cafe.staff(), "/api/v1/purchases")).containsExactly(today);
        // A wider range is narrowed to today for STAFF, never widened.
        assertThat(ids(cafe.staff(), "/api/v1/purchases?from=" + Instant.now().minus(Duration.ofDays(30)))).containsExactly(today);
        assertThat(ids(cafe.staff(), "/api/v1/purchases?customerId=" + customer)).containsExactly(today, old);
        assertThat(ids(cafe.owner(), "/api/v1/purchases")).containsExactly(today, old);
    }

    @Test
    void detailsAreReturnedForTheSameBusiness() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID id = recordPurchase(cafe, customer, "88.00");
        for (String token : List.of(cafe.owner(), cafe.manager(), cafe.staff(), Tokens.customer(customer))) {
            MvcResult r = getAs(token, "/api/v1/purchases/" + id);
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(body(r).get("amount").asString()).isEqualTo("88.00");
        }
    }

    @Test
    void customersSeeTheirOwnHistoryAtTheirCafe() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID first = recordPurchase(cafe, customer, "15.00");
        UUID second = recordPurchase(cafe, customer, "25.00");
        cancel(cafe.owner(), first, key(), "{\"reasonCode\":\"OTHER\",\"note\":\"Internal note never shown\"}");
        recordPurchase(cafe, customerOf(cafe), "99.00"); // another customer of the same café

        MvcResult r = getAs(Tokens.customer(customer), "/api/v1/customers/me/purchases");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode page = body(r);
        assertThat(page.get("businessId").asString()).isEqualTo(cafe.businessId().toString());
        assertThat(page.get("totalElements").asInt()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("purchaseId").asString()).isEqualTo(second.toString());
        assertThat(page.get("items").get(1).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(page.get("items").get(1).get("cancelledAt").asString()).endsWith("Z");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("recordedBy", "cancelNote", "Internal note");
        assertThat(body(getAs(Tokens.customer(customer), "/api/v1/customers/me/purchases?status=COMPLETED")).get("totalElements").asInt())
                .isEqualTo(1);
    }

    @Test
    void customersWithSeveralCafesMustChooseOne() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID customer = customerOf(a);
        link(customer, b.businessId(), "ACTIVE");
        recordPurchase(a, customer, "10.00");
        recordPurchase(b, customer, "20.00");
        String token = Tokens.customer(customer);
        MvcResult none = getAs(token, "/api/v1/customers/me/purchases");
        assertThat(none.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(none).get("code").asString()).isEqualTo("BUSINESS_CONTEXT_REQUIRED");
        JsonNode atB = body(getAs(token, "/api/v1/customers/me/purchases?businessId=" + b.businessId()));
        assertThat(atB.get("totalElements").asInt()).isEqualTo(1);
        assertThat(atB.get("items").get(0).get("amount").asString()).isEqualTo("20.00");
    }

    @Test
    void aCustomerWithoutAProjectedCafeGetsRetryablePending() throws Exception {
        MvcResult r = getAs(Tokens.customer(UUID.randomUUID()), "/api/v1/customers/me/purchases");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(r).get("code").asString()).isEqualTo("CUSTOMER_LINK_PENDING");
        assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("2");
    }

    private List<UUID> ids(String token, String path) throws Exception {
        MvcResult r = getAs(token, path);
        assertThat(r.getResponse().getStatus()).as(path + " " + r.getResponse().getContentAsString()).isEqualTo(200);
        List<UUID> ids = new ArrayList<>();
        body(r).get("items").forEach(i -> ids.add(UUID.fromString(i.get("purchaseId").asString())));
        return ids;
    }

    private static List<String> amounts(JsonNode page) {
        List<String> amounts = new ArrayList<>();
        page.get("items").forEach(i -> amounts.add(i.get("amount").asString()));
        return amounts;
    }
}
