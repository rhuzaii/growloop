package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** GET /api/v1/rewards/summary (ADR-011 §8): only REDEEMED counts, windows, STAFF scope, tenant isolation and access. */
class SummaryIT extends RewardsIntegrationTest {

    private static final String PATH = "/api/v1/rewards/summary";
    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");
    private static final Duration MILLI = Duration.ofMillis(1);
    private static final List<String> NOT_REDEEMED = List.of("RESERVING", "ISSUED", "REDEEMING", "RELEASING", "EXPIRED", "CANCELLED", "FAILED",
            "NEEDS_REVIEW");

    private static Instant startOfDay(int daysFromToday) {
        return LocalDate.now(KOLKATA).plusDays(daysFromToday).atStartOfDay(KOLKATA).toInstant();
    }

    /** Inserts a redemption straight into this service's own table, for a fresh customer (one open redemption per customer and reward). */
    private void redemption(Cafe cafe, UUID rewardId, String status, Instant redeemedAt, UUID redeemedBy) {
        UUID customer = customerOf(cafe);
        UUID version = jdbc.queryForObject("select current_version_id from rewards where id = ?", UUID.class, rewardId);
        boolean redeemed = "REDEEMED".equals(status);
        jdbc.update("""
                insert into redemptions (id, business_id, customer_id, reward_id, reward_version_id, loyalty_type, amount, status, release_target,
                                         created_at, redeemed_at, redeemed_by, ledger_entry_id)
                values (?, ?, ?, ?, ?, 'STAMPS', 5, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), cafe.businessId(), customer, rewardId, version, status, "RELEASING".equals(status) ? "EXPIRED" : null,
                Timestamp.from(Instant.now()), redeemed ? Timestamp.from(redeemedAt) : null, redeemed ? redeemedBy : null,
                redeemed ? UUID.randomUUID() : null);
    }

    private JsonNode summary(String token) throws Exception {
        MvcResult r = call("GET", token, PATH, null);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return body(r);
    }

    private static void assertWindows(JsonNode s, int today, int last7, int last30) {
        assertThat(s.get("today").get("redeemed").asInt()).as("today").isEqualTo(today);
        assertThat(s.get("last7Days").get("redeemed").asInt()).as("last7Days").isEqualTo(last7);
        assertThat(s.get("last30Days").get("redeemed").asInt()).as("last30Days").isEqualTo(last30);
    }

    @Test
    void aBusinessWithoutRedemptionsGetsZeros() throws Exception {
        Cafe cafe = cafe("STAMPS");
        for (String token : new String[] {cafe.owner(), cafe.manager()}) {
            JsonNode s = summary(token);
            assertThat(s.get("view").asString()).isEqualTo("FULL");
            assertThat(s.get("timeZone").asString()).isEqualTo("Asia/Kolkata");
            assertWindows(s, 0, 0, 0);
        }
        JsonNode staff = summary(cafe.staff());
        assertThat(staff.get("view").asString()).isEqualTo("LIMITED");
        assertThat(staff.get("today").get("redeemed").asInt()).isZero();
    }

    @Test
    void onlyRedeemedRedemptionsAreCountedWhateverTheOtherStates() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free coffee", "STAMPS", 5, ""));
        redemption(cafe, reward, "REDEEMED", startOfDay(0).plusSeconds(60), cafe.staffId());
        for (String status : NOT_REDEEMED) {
            redemption(cafe, reward, status, null, null);
        }
        assertThat(count("select count(*) from redemptions where business_id = ?", cafe.businessId())).isEqualTo(1 + NOT_REDEEMED.size());

        assertWindows(summary(cafe.owner()), 1, 1, 1);
    }

    @Test
    void windowsFollowBusinessCalendarDaysInKolkataAtTheirExactBoundaries() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free coffee", "STAMPS", 5, ""));
        UUID staff = cafe.staffId();
        redemption(cafe, reward, "REDEEMED", startOfDay(0), staff);                       // today, first instant
        redemption(cafe, reward, "REDEEMED", startOfDay(0).minus(MILLI), staff);          // yesterday, last instant
        redemption(cafe, reward, "REDEEMED", startOfDay(1).minus(MILLI), staff);          // today, last instant
        redemption(cafe, reward, "REDEEMED", startOfDay(1), staff);                       // tomorrow: in no window
        redemption(cafe, reward, "REDEEMED", startOfDay(-6), staff);                      // day 7, first instant
        redemption(cafe, reward, "REDEEMED", startOfDay(-6).minus(MILLI), staff);         // just before day 7
        redemption(cafe, reward, "REDEEMED", startOfDay(-29), staff);                     // day 30, first instant
        redemption(cafe, reward, "REDEEMED", startOfDay(-29).minus(MILLI), staff);        // just before day 30: in no window

        assertWindows(summary(cafe.owner()), 2, 4, 6);
    }

    @Test
    void staffSeeOnlyTheRedemptionsTheyCompletedAndOnlyToday() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free coffee", "STAMPS", 5, ""));
        UUID otherStaff = UUID.randomUUID();
        redemption(cafe, reward, "REDEEMED", startOfDay(0).plusSeconds(10), cafe.staffId());
        redemption(cafe, reward, "REDEEMED", startOfDay(0).minus(MILLI), cafe.staffId());       // mine, yesterday
        redemption(cafe, reward, "REDEEMED", startOfDay(0).plusSeconds(20), otherStaff);
        redemption(cafe, reward, "REDEEMED", startOfDay(0).plusSeconds(30), otherStaff);

        JsonNode mine = summary(cafe.staff());
        assertThat(mine.get("view").asString()).isEqualTo("LIMITED");
        assertThat(mine.get("today").get("redeemed").asInt()).isEqualTo(1);
        assertThat(mine.get("last7Days").isNull()).isTrue();
        assertThat(mine.get("last30Days").isNull()).isTrue();
        assertThat(summary(Tokens.staff(otherStaff, cafe.businessId(), "STAFF")).get("today").get("redeemed").asInt()).isEqualTo(2);
        assertWindows(summary(cafe.owner()), 3, 4, 4);
    }

    @Test
    void aBusinessNeverSeesAnotherBusinessesRedemptions() throws Exception {
        Cafe a = cafe("STAMPS");
        Cafe b = cafe("STAMPS");
        UUID rewardA = activeReward(a, reward("A coffee", "STAMPS", 5, ""));
        UUID rewardB = activeReward(b, reward("B coffee", "STAMPS", 5, ""));
        redemption(a, rewardA, "REDEEMED", startOfDay(0).plusSeconds(5), a.staffId());
        redemption(b, rewardB, "REDEEMED", startOfDay(0).plusSeconds(5), b.staffId());
        redemption(b, rewardB, "REDEEMED", startOfDay(0).plusSeconds(6), b.staffId());

        assertWindows(summary(a.owner()), 1, 1, 1);
        assertWindows(summary(b.owner()), 2, 2, 2);
        MvcResult r = mvc.perform(get(PATH + "?businessId=" + b.businessId()).header("Authorization", "Bearer " + a.owner())).andReturn();
        assertWindows(body(r), 1, 1, 1);
    }

    @Test
    void anonymousCustomerAndUnscopedTokensAreRefused() throws Exception {
        Cafe cafe = cafe("STAMPS");
        assertThat(mvc.perform(get(PATH)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(call("GET", Tokens.signedByUnknownKey(cafe.ownerId(), cafe.businessId()), PATH, null).getResponse().getStatus()).isEqualTo(401);
        assertThat(call("GET", Tokens.hs256(cafe.ownerId(), cafe.businessId()), PATH, null).getResponse().getStatus()).isEqualTo(401);
        assertThat(call("GET", Tokens.customer(UUID.randomUUID()), PATH, null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", Tokens.staffWithoutBusiness(cafe.ownerId()), PATH, null).getResponse().getStatus()).isEqualTo(403);
    }
}
