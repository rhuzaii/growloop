package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** GET /api/v1/purchases/summary (ADR-011 §8): windows, cancellations, STAFF scope, tenant isolation and access. */
class PurchaseSummaryIT extends PurchaseIntegrationTest {

    private static final String PATH = "/api/v1/purchases/summary";
    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");

    private static Instant startOfDay(int daysFromToday) {
        return LocalDate.now(KOLKATA).plusDays(daysFromToday).atStartOfDay(KOLKATA).toInstant();
    }

    private static final java.time.Duration MILLI = java.time.Duration.ofMillis(1);

    private JsonNode summary(String token) throws Exception {
        MvcResult r = getAs(token, PATH);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return body(r);
    }

    private static void assertWindow(JsonNode window, int count, String total, int cancelled) {
        assertThat(window.get("count").asInt()).isEqualTo(count);
        assertThat(window.get("total").asString()).isEqualTo(total);
        assertThat(window.get("cancelled").asInt()).isEqualTo(cancelled);
    }

    @Test
    void aBusinessWithoutPurchasesGetsZeroWindowsAndTheSummaryPathIsNotAPurchaseId() throws Exception {
        Cafe cafe = cafe();
        for (String token : new String[] {cafe.owner(), cafe.manager()}) {
            JsonNode s = summary(token);
            assertThat(s.get("view").asString()).isEqualTo("FULL");
            assertThat(s.get("timeZone").asString()).isEqualTo("Asia/Kolkata");
            assertWindow(s.get("today"), 0, "0.00", 0);
            assertWindow(s.get("last7Days"), 0, "0.00", 0);
            assertWindow(s.get("last30Days"), 0, "0.00", 0);
        }
        JsonNode staff = summary(cafe.staff());
        assertThat(staff.get("view").asString()).isEqualTo("LIMITED");
        assertWindow(staff.get("today"), 0, "0.00", 0);
    }

    @Test
    void windowsFollowBusinessCalendarDaysInKolkataAtTheirExactBoundaries() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        // Amounts are powers of two, so every total identifies exactly which purchases were counted.
        UUID todayFirstInstant = recordPurchase(cafe, customer, "1.00");
        UUID yesterdayLastInstant = recordPurchase(cafe, customer, "2.00");
        UUID todayLastInstant = recordPurchase(cafe, customer, "4.00");
        UUID tomorrowFirstInstant = recordPurchase(cafe, customer, "8.00");
        UUID day7First = recordPurchase(cafe, customer, "16.00");
        UUID justBeforeDay7 = recordPurchase(cafe, customer, "32.00");
        UUID day30First = recordPurchase(cafe, customer, "64.00");
        UUID justBeforeDay30 = recordPurchase(cafe, customer, "128.00");
        setPurchasedAt(todayFirstInstant, startOfDay(0));
        setPurchasedAt(yesterdayLastInstant, startOfDay(0).minus(MILLI));
        setPurchasedAt(todayLastInstant, startOfDay(1).minus(MILLI));
        setPurchasedAt(tomorrowFirstInstant, startOfDay(1));
        setPurchasedAt(day7First, startOfDay(-6));
        setPurchasedAt(justBeforeDay7, startOfDay(-6).minus(MILLI));
        setPurchasedAt(day30First, startOfDay(-29));
        setPurchasedAt(justBeforeDay30, startOfDay(-29).minus(MILLI));

        JsonNode s = summary(cafe.owner());
        assertWindow(s.get("today"), 2, "5.00", 0);                  // 1 + 4
        assertWindow(s.get("last7Days"), 4, "23.00", 0);             // 1 + 2 + 4 + 16
        assertWindow(s.get("last30Days"), 6, "119.00", 0);           // + 32 + 64; never 8 (tomorrow) or 128 (day 30)
    }

    @Test
    void cancelledPurchasesAreNeverCountedOrSummedButAreReportedInTheWindowOfTheirPurchaseTime() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        recordPurchase(cafe, customer, "10.00");
        UUID cancelledToday = recordPurchase(cafe, customer, "20.00");
        UUID cancelledThreeDaysAgo = recordPurchase(cafe, customer, "40.00");
        UUID completedThreeDaysAgo = recordPurchase(cafe, customer, "80.00");
        setPurchasedAt(cancelledThreeDaysAgo, startOfDay(-3).plusSeconds(3600));
        setPurchasedAt(completedThreeDaysAgo, startOfDay(-3).plusSeconds(7200));
        assertThat(cancel(cafe.owner(), cancelledToday, key(), "{\"reasonCode\":\"DUPLICATE\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(cancel(cafe.manager(), cancelledThreeDaysAgo, key(), "{\"reasonCode\":\"ENTERED_IN_ERROR\"}").getResponse().getStatus()).isEqualTo(200);

        JsonNode s = summary(cafe.owner());
        assertWindow(s.get("today"), 1, "10.00", 1);
        assertWindow(s.get("last7Days"), 2, "90.00", 2);
        assertWindow(s.get("last30Days"), 2, "90.00", 2);
        // The cancellation happened today, but the purchase belongs to the window of its purchasedAt.
        assertThat(count("select count(*) from purchases where business_id = ? and status = 'CANCELLED'", cafe.businessId())).isEqualTo(2);
    }

    @Test
    void staffSeeOnlyWhatTheyRecordedAndOnlyToday() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String otherStaff = Tokens.staff(UUID.randomUUID(), cafe.businessId(), "STAFF");
        UUID mineToday = recordPurchase(cafe, customer, "5.00");
        UUID mineCancelled = recordPurchase(cafe, customer, "7.00");
        UUID mineYesterday = recordPurchase(cafe, customer, "9.00");
        setPurchasedAt(mineYesterday, startOfDay(0).minus(MILLI));
        assertThat(createPurchase(otherStaff, key(), purchaseBody(customer, "100.00")).getResponse().getStatus()).isEqualTo(201);
        assertThat(cancel(cafe.owner(), mineCancelled, key(), "{\"reasonCode\":\"DUPLICATE\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(mineToday).isNotNull();

        JsonNode mine = summary(cafe.staff());
        assertThat(mine.get("view").asString()).isEqualTo("LIMITED");
        assertWindow(mine.get("today"), 1, "5.00", 1);
        assertThat(mine.get("last7Days").isNull()).isTrue();
        assertThat(mine.get("last30Days").isNull()).isTrue();
        JsonNode theirs = summary(otherStaff);
        assertWindow(theirs.get("today"), 1, "100.00", 0);

        JsonNode owner = summary(cafe.owner());
        assertThat(owner.get("view").asString()).isEqualTo("FULL");
        assertWindow(owner.get("today"), 2, "105.00", 1);
        assertWindow(owner.get("last7Days"), 3, "114.00", 1);
    }

    @Test
    void aBusinessNeverSeesAnotherBusinessesPurchases() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        recordPurchase(b, customerOf(b), "70.00");
        recordPurchase(a, customerOf(a), "3.00");

        assertWindow(summary(a.owner()).get("today"), 1, "3.00", 0);
        assertWindow(summary(b.owner()).get("today"), 1, "70.00", 0);
        // A client-supplied business is not an input: the query string is ignored and the token's business is used.
        MvcResult r = mvc.perform(get(PATH + "?businessId=" + b.businessId())
                .header("Authorization", "Bearer " + a.owner())).andReturn();
        assertWindow(body(r).get("today"), 1, "3.00", 0);
    }

    @Test
    void anonymousCustomerServiceAndUnscopedTokensAreRefused() throws Exception {
        Cafe cafe = cafe();
        assertThat(mvc.perform(get(PATH)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs(Tokens.signedByUnknownKey(cafe.ownerId(), cafe.businessId()), PATH).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs(Tokens.hs256(cafe.ownerId(), cafe.businessId()), PATH).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs(Tokens.customer(UUID.randomUUID()), PATH).getResponse().getStatus()).isEqualTo(403);
        assertThat(getAs(Tokens.staffWithoutBusiness(cafe.ownerId()), PATH).getResponse().getStatus()).isEqualTo(403);
    }
}
