package com.growloop.engagement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Streaks in the business time zone (E1, E8), milestones and badges once (E9, E10). */
class StreakBadgeIT extends EngagementIntegrationTest {

    private JsonNode streak(UUID customer) throws Exception {
        return body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/streak", null));
    }

    @Test
    void consecutiveDaysBuildAStreakAndSameDayPurchasesCountOnce() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        purchaseAt(cafe, customer, "150.00", istNoon(2));
        purchaseAt(cafe, customer, "150.00", istNoon(2).plusSeconds(600));
        purchaseAt(cafe, customer, "150.00", istNoon(1));
        purchaseAt(cafe, customer, "150.00", istNoon(0));
        JsonNode s = streak(customer);
        assertThat(s.get("current").asInt()).isEqualTo(3);
        assertThat(s.get("longest").asInt()).isEqualTo(3);
        assertThat(s.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(s.get("milestonesReached").get(0).asInt()).isEqualTo(3); // default milestones 3, 7, 14
        assertThat(s.get("nextMilestone").asInt()).isEqualTo(7);
        assertThat(s.get("recentVisitDays").size()).isEqualTo(3);
        assertThat(count("select count(*) from streak_milestones where customer_id = ?", customer)).isEqualTo(1);
        // A duplicate delivery of the third day's event changes nothing.
        purchaseAt(cafe, customer, "150.00", istNoon(0).plusSeconds(60));
        assertThat(count("select count(*) from streak_milestones where customer_id = ?", customer)).isEqualTo(1);
        assertThat(count("select count(*) from achievements where customer_id = ? and kind = 'STREAK_MILESTONE'", customer)).isEqualTo(1);
    }

    @Test
    void aMissedDayBreaksTheStreakButKeepsTheLongest() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        purchaseAt(cafe, customer, "150.00", istNoon(5));
        purchaseAt(cafe, customer, "150.00", istNoon(4));
        JsonNode s = streak(customer); // last visit 4 days ago: broken
        assertThat(s.get("current").asInt()).isZero();
        assertThat(s.get("status").asString()).isEqualTo("BROKEN");
        assertThat(s.get("longest").asInt()).isEqualTo(2);
        purchaseAt(cafe, customer, "150.00", istNoon(0));
        assertThat(streak(customer).get("current").asInt()).isEqualTo(1);
        assertThat(streak(customer).get("longest").asInt()).isEqualTo(2);
    }

    @Test
    void justAfterMidnightCountsForTheBusinessLocalDay() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        LocalDate today = LocalDate.now(ist);
        Instant yesterdayLate = today.minusDays(1).atTime(23, 50).atZone(ist).toInstant();
        Instant todayEarly = today.atTime(0, 10).atZone(ist).toInstant(); // previous calendar day in UTC
        purchaseAt(cafe, customer, "150.00", yesterdayLate);
        purchaseAt(cafe, customer, "150.00", todayEarly);
        JsonNode s = streak(customer);
        assertThat(s.get("current").asInt()).isEqualTo(2);
        assertThat(s.get("lastVisitDate").asString()).isEqualTo(today.toString());
        assertThat(s.get("today").asString()).isEqualTo(today.toString());
    }

    @Test
    void aMilestoneIsNotRepeatedWhenACancellationSplitsTheStreak() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID d3 = purchaseAt(cafe, customer, "150.00", istNoon(3));
        purchaseAt(cafe, customer, "150.00", istNoon(2));
        purchaseAt(cafe, customer, "150.00", istNoon(1));
        purchaseAt(cafe, customer, "150.00", istNoon(0));
        assertThat(count("select count(*) from streak_milestones where customer_id = ? and milestone = 3", customer)).isEqualTo(1);
        deliverPurchase(customer, purchaseCancelled(d3, customer, cafe.businessId()));
        JsonNode s = streak(customer);
        assertThat(s.get("current").asInt()).isEqualTo(3);
        assertThat(s.get("longest").asInt()).isEqualTo(4); // never reduced (E8)
        assertThat(count("select count(*) from streak_milestones where customer_id = ? and milestone = 3", customer)).isEqualTo(1);
    }

    @Test
    void settingsChangeTheTimeZoneAndGapRules() throws Exception {
        Cafe cafe = cafe();
        JsonNode settings = body(call("GET", cafe.owner(), "/api/v1/engagement/settings", null));
        assertThat(settings.get("timeZone").asString()).isEqualTo("Asia/Kolkata");
        String etag = settings.get("etag").asString();
        String body = "{\"timeZone\":\"Asia/Kolkata\",\"streak\":{\"enabled\":true,\"allowedGapDays\":1,\"milestones\":[2,5],\"minimumPurchaseAmount\":\"0.00\"}}";
        assertThat(call("PUT", cafe.owner(), "/api/v1/engagement/settings", body).getResponse().getStatus()).isEqualTo(428);
        var put = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/engagement/settings")
                .header("Authorization", "Bearer " + cafe.owner()).header("If-Match", etag).contentType("application/json");
        assertThat(mvc.perform(put.content(body)).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(code(mvc.perform(put.content(body.replace("Asia/Kolkata", "Mars/Olympus"))).andReturn())).isEqualTo("400 VALIDATION_ERROR");
        assertThat(call("PUT", cafe.staff(), "/api/v1/engagement/settings", body).getResponse().getStatus()).isEqualTo(403);

        UUID customer = customerOf(cafe);
        purchaseAt(cafe, customer, "150.00", istNoon(4));
        purchaseAt(cafe, customer, "150.00", istNoon(2)); // one missed day allowed
        purchaseAt(cafe, customer, "150.00", istNoon(0));
        JsonNode s = streak(customer);
        assertThat(s.get("current").asInt()).isEqualTo(3);
        assertThat(s.get("allowedGapDays").asInt()).isEqualTo(1);
        assertThat(s.get("milestonesReached").toString()).contains("2");
    }

    @Test
    void badgesUnlockOnceAndAreNeverRevokedOrDuplicated() throws Exception {
        Cafe cafe = cafe();
        UUID first = activeBadge(cafe, "First Visit", "VISIT_COUNT", 1);
        UUID regular = activeBadge(cafe, "Regular", "PURCHASE_COUNT", 3);
        UUID customer = customerOf(cafe);
        UUID p1 = purchase(cafe, customer);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", first, customer)).isEqualTo(1);
        purchase(cafe, customer);
        purchase(cafe, customer);
        purchase(cafe, customer);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", first, customer)).isEqualTo(1);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", regular, customer)).isEqualTo(1);
        deliverPurchase(customer, purchaseCancelled(p1, customer, cafe.businessId()));
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", regular, customer)).isEqualTo(1);

        JsonNode collection = body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/badges", null));
        assertThat(collection.size()).isEqualTo(2);
        assertThat(collection.get(0).get("unlocked").asBoolean()).isTrue();
        assertThat(body(call("GET", cafe.owner(), "/api/v1/engagement/badges/" + first + "/unlocks", null)).get("totalElements").asLong()).isEqualTo(1);
        // The database refuses to change or delete achievement history, and to insert a second unlock.
        assertThrows(Exception.class, () -> jdbc.update("delete from achievements where customer_id = ?", customer));
        assertThrows(Exception.class, () -> jdbc.update("""
                insert into achievements (id, customer_id, business_id, kind, title, badge_id, source_key, unlocked_at)
                values (?, ?, ?, 'BADGE_UNLOCKED', 'x', ?, ?, now())""", UUID.randomUUID(), customer, cafe.businessId(), first, "manual:" + UUID.randomUUID()));
    }

    @Test
    void aBadgeActivatedLaterUnlocksAtTheNextEventAndLockedBadgesShowProgress() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        purchase(cafe, customer);
        UUID three = activeBadge(cafe, "Three purchases", "PURCHASE_COUNT", 3);
        UUID ten = activeBadge(cafe, "Ten purchases", "PURCHASE_COUNT", 10);
        JsonNode before = body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/badges", null));
        assertThat(before.get(0).get("unlocked").asBoolean()).isFalse();
        assertThat(before.get(0).get("current").asLong()).isEqualTo(2);
        purchase(cafe, customer);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", three, customer)).isEqualTo(1);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", ten, customer)).isZero();
        JsonNode dashboard = body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me", null));
        assertThat(dashboard.get("badgesUnlocked").asLong()).isEqualTo(1);
        assertThat(dashboard.get("badgesTotal").asLong()).isEqualTo(2);
        assertThat(dashboard.get("recentAchievements").get(0).get("title").asString()).isEqualTo("Three purchases");
    }

    @Test
    void missionMasterCountsCompletedMissions() throws Exception {
        Cafe cafe = cafe();
        activeMission(cafe, visits(1, "AUTO"));
        UUID master = activeBadge(cafe, "Mission Master", "MISSIONS_COMPLETED", 1);
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        assertThat(count("select count(*) from achievements where badge_id = ? and customer_id = ?", master, customer)).isEqualTo(1);
    }
}
