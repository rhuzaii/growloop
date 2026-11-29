package com.growloop.engagement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Bonus outcomes through Loyalty (E11), mission management rules and security (E12, G15). */
class OutcomeAndSecurityIT extends EngagementIntegrationTest {

    private static String bonusMission(int visits, int bonus) {
        return mission("VISIT_COUNT", "[{\"metric\":\"VISIT_COUNT\",\"target\":" + visits + ",\"withinDays\":null}]", "AUTO",
                "{\"kind\":\"LOYALTY_BONUS\",\"amount\":" + bonus + "}", "");
    }

    private String outcomeStatus(UUID missionId, UUID customer) {
        return jdbc.queryForObject("""
                select o.status from outcomes o join mission_participations mp on mp.completion_id = o.completion_id
                where mp.mission_id = ? and mp.customer_id = ?""", String.class, missionId, customer);
    }

    @Test
    void aCompletionBonusIsGrantedOnceThroughLoyalty() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, bonusMission(1, 2));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("PENDING");
        jobs.grantOutcomes();
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("GRANTED");
        assertThat(LOYALTY.total(customer)).isEqualTo(2);
        jobs.grantOutcomes();
        assertThat(LOYALTY.total(customer)).isEqualTo(2);
        assertThat(myMission(customer, missionId).get("outcomeStatus").asString()).isEqualTo("GRANTED");
    }

    @Test
    void loyaltyUnavailableOrALostResponseNeverGrantsTwice() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, bonusMission(1, 3));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        LOYALTY.down = true;
        jobs.grantOutcomes();
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("PENDING");
        LOYALTY.down = false;
        LOYALTY.losePostResponse = true;
        jdbc.update("update outcomes set next_attempt_at = now() where customer_id = ?", customer);
        jobs.grantOutcomes(); // applied by Loyalty; the response (and the inline retry's replay) are lost
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("PENDING");
        LOYALTY.losePostResponse = false;
        int posts = LOYALTY.posts.get();
        jdbc.update("update outcomes set next_attempt_at = now() where customer_id = ?", customer);
        jobs.grantOutcomes(); // reads the bonus first: already posted
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("GRANTED");
        assertThat(LOYALTY.posts.get()).isEqualTo(posts);
        assertThat(LOYALTY.total(customer)).isEqualTo(3);
    }

    @Test
    void aDefinitiveRejectionIsFailedAndAudited() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, bonusMission(1, 2));
        LOYALTY.programs.put(cafe.businessId(), "POINTS"); // the program changed type after activation
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        // A slow machine can turn an attempt into an unknown answer (timeout): the worker then retries, as in production.
        for (int attempt = 0; attempt < 3 && "PENDING".equals(outcomeStatus(missionId, customer)); attempt++) {
            jdbc.update("update outcomes set next_attempt_at = now() where customer_id = ?", customer);
            jobs.grantOutcomes();
        }
        assertThat(outcomeStatus(missionId, customer)).isEqualTo("FAILED");
        assertThat(count("select count(*) from audit_log where business_id = ? and action = 'ENGAGEMENT_OUTCOME_FAILED'", cafe.businessId())).isEqualTo(1);
        assertThat(myMission(customer, missionId).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void aBonusMissionNeedsALoyaltyProgramToActivate() throws Exception {
        Cafe cafe = cafe();
        LOYALTY.programs.remove(cafe.businessId());
        UUID id = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/engagement/missions", bonusMission(1, 2))).get("missionId").asString());
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/activate", null))).isEqualTo("422 NO_LOYALTY_PROGRAM");
        LOYALTY.programs.put(cafe.businessId(), "STAMPS");
        LOYALTY.down = true;
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/activate", null))).isEqualTo("503 SERVICE_UNAVAILABLE");
    }

    @Test
    void goalsAreLockedAfterActivationAndTheLifecycleIsEnforced() throws Exception {
        Cafe cafe = cafe();
        String original = visits(3, "AUTO");
        MvcResult created = call("POST", cafe.owner(), "/api/v1/engagement/missions", original);
        UUID id = UUID.fromString(body(created).get("missionId").asString());
        assertThat(body(created).get("status").asString()).isEqualTo("DRAFT");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/pause", null))).isEqualTo("409 ENGAGEMENT_INVALID_STATE");
        JsonNode active = body(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/activate", null));
        var put = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/engagement/missions/" + id)
                .header("Authorization", "Bearer " + cafe.owner()).header("If-Match", active.get("etag").asString()).contentType("application/json");
        assertThat(code(mvc.perform(put.content(visits(5, "AUTO"))).andReturn())).isEqualTo("422 MISSION_GOAL_LOCKED");
        JsonNode renamed = body(mvc.perform(put.content(with(original, "{\"name\":\"Three-visit week\"}"))).andReturn());
        assertThat(renamed.get("name").asString()).isEqualTo("Three-visit week");
        // PostgreSQL keeps microseconds: re-sending a start time with nanoseconds is not a goal change (found on Linux CI).
        String precise = with(visits(3, "AUTO"), "{\"startsAt\":\"2026-09-01T00:00:00.123456789Z\"}");
        UUID second = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/engagement/missions", precise)).get("missionId").asString());
        JsonNode secondActive = body(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + second + "/activate", null));
        var rename = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/engagement/missions/" + second)
                .header("Authorization", "Bearer " + cafe.owner()).header("If-Match", secondActive.get("etag").asString()).contentType("application/json");
        MvcResult renamedPrecise = mvc.perform(rename.content(with(precise, "{\"name\":\"Renamed\"}"))).andReturn();
        assertThat(renamedPrecise.getResponse().getStatus()).isEqualTo(200);
        assertThrows(Exception.class, () -> jdbc.update("update missions set goals = '[]' where id = ?", id));
        call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/end", null);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/archive", null)).get("status").asString()).isEqualTo("ARCHIVED");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions/" + id + "/activate", null))).isEqualTo("409 ENGAGEMENT_INVALID_STATE");
    }

    @Test
    void invalidConfigurationsAreRejected() throws Exception {
        Cafe cafe = cafe();
        String wrongGoal = mission("VISIT_COUNT", "[{\"metric\":\"PURCHASE_COUNT\",\"target\":3,\"withinDays\":null}]", "AUTO",
                "{\"kind\":\"NONE\",\"amount\":null}", "");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions", wrongGoal))).isEqualTo("400 VALIDATION_ERROR");
        String combo = mission("COMBINATION", "[{\"metric\":\"VISIT_COUNT\",\"target\":3,\"withinDays\":null},{\"metric\":\"VISIT_COUNT\",\"target\":2,"
                + "\"withinDays\":null}]", "AUTO", "{\"kind\":\"NONE\",\"amount\":null}", "");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions", combo))).isEqualTo("400 VALIDATION_ERROR");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions", with(visits(3, "AUTO"),
                "{\"businessId\":\"" + UUID.randomUUID() + "\"}")))).isEqualTo("400 VALIDATION_ERROR");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/engagement/missions", with(visits(3, "AUTO"),
                "{\"outcome\":{\"kind\":\"LOYALTY_BONUS\",\"amount\":null}}")))).isEqualTo("400 VALIDATION_ERROR");
    }

    @Test
    void tenantIsolationAndRoles() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID missionId = activeMission(a, visits(3, "JOIN_REQUIRED"));
        assertThat(code(call("GET", b.owner(), "/api/v1/engagement/missions/" + missionId, null))).isEqualTo("404 MISSION_NOT_FOUND");
        assertThat(code(call("POST", b.owner(), "/api/v1/engagement/missions/" + missionId + "/pause", null))).isEqualTo("404 MISSION_NOT_FOUND");
        assertThat(body(call("GET", b.owner(), "/api/v1/engagement/missions", null)).get("totalElements").asLong()).isZero();
        assertThat(call("POST", a.staff(), "/api/v1/engagement/missions", visits(3, "AUTO")).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", a.staff(), "/api/v1/engagement/missions/" + missionId, null).getResponse().getStatus()).isEqualTo(200);
        assertThat(call("GET", a.staff(), "/api/v1/engagement/missions/" + missionId + "/participants", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", a.staff(), "/api/v1/engagement/summary", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", Tokens.signedByUnknownKey(UUID.randomUUID(), a.businessId()), "/api/v1/engagement/missions", null).getResponse().getStatus())
                .isEqualTo(401);

        // A customer of B cannot see or join A's mission; customers cannot use business endpoints.
        UUID customerOfB = customerOf(b);
        assertThat(code(call("GET", Tokens.customer(customerOfB), "/api/v1/engagement/me/missions/" + missionId, null))).isEqualTo("409 CUSTOMER_LINK_PENDING");
        assertThat(code(call("POST", Tokens.customer(customerOfB), "/api/v1/engagement/me/missions/" + missionId + "/join", null)))
                .isEqualTo("409 CUSTOMER_LINK_PENDING");
        assertThat(call("POST", Tokens.customer(customerOfB), "/api/v1/engagement/missions", visits(3, "AUTO")).getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void customersCannotWriteProgressStreaksOrBadgesAndSeeOnlyTheirOwnData() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(3, "AUTO"));
        UUID badgeId = activeBadge(cafe, "First Visit", "VISIT_COUNT", 1);
        UUID alice = customerOf(cafe);
        UUID bob = customerOf(cafe);
        purchase(cafe, alice);
        String bobToken = Tokens.customer(bob);
        for (String[] attempt : new String[][] {{"POST", "/api/v1/engagement/me/missions/" + missionId + "/progress"},
                {"PUT", "/api/v1/engagement/me/missions/" + missionId}, {"POST", "/api/v1/engagement/me/streak"},
                {"POST", "/api/v1/engagement/me/badges/" + badgeId + "/unlock"}, {"POST", "/api/v1/engagement/me/achievements"}}) {
            assertThat(call(attempt[0], bobToken, attempt[1], "{\"current\":3}").getResponse().getStatus()).as(attempt[1]).isIn(403, 404, 405);
        }
        assertThat(count("select count(*) from achievements where customer_id = ?", bob)).isZero();
        assertThat(myMission(bob, missionId).get("progress").get("percent").asInt()).isZero();
        assertThat(body(call("GET", bobToken, "/api/v1/engagement/me/streak", null)).get("current").asInt()).isZero();
        assertThat(body(call("GET", bobToken, "/api/v1/engagement/me/achievements", null)).get("totalElements").asLong()).isZero();
        assertThat(body(call("GET", Tokens.customer(alice), "/api/v1/engagement/me/achievements", null)).get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    void challengesCompleteWhenAllTheirMissionsAreCompleted() throws Exception {
        Cafe cafe = cafe();
        UUID one = activeMission(cafe, visits(1, "AUTO"));
        UUID two = activeMission(cafe, with(visits(2, "AUTO"), "{\"name\":\"Two visits\"}"));
        String body = "{\"name\":\"Regular\",\"description\":null,\"missionIds\":[\"" + one + "\",\"" + two + "\"],\"startsAt\":\""
                + java.time.Instant.now().minusSeconds(86400 * 30) + "\",\"endsAt\":null,\"participation\":\"AUTO\",\"outcome\":{\"kind\":\"NONE\",\"amount\":null}}";
        UUID challengeId = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/engagement/challenges", body)).get("challengeId").asString());
        assertThat(call("POST", cafe.owner(), "/api/v1/engagement/challenges/" + challengeId + "/activate", null).getResponse().getStatus()).isEqualTo(200);
        UUID customer = customerOf(cafe);
        purchaseAt(cafe, customer, "150.00", istNoon(1));
        JsonNode halfway = body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/challenges", null)).get(0);
        assertThat(halfway.get("missionsCompleted").asInt()).isEqualTo(1);
        assertThat(halfway.get("status").asString()).isEqualTo("IN_PROGRESS");
        purchaseAt(cafe, customer, "150.00", istNoon(0));
        JsonNode done = body(call("GET", Tokens.customer(customer), "/api/v1/engagement/me/challenges", null)).get(0);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(count("select count(*) from achievements where challenge_id = ? and kind = 'CHALLENGE_COMPLETED'", challengeId)).isEqualTo(1);
        assertThat(body(call("GET", cafe.owner(), "/api/v1/engagement/summary", null)).get("challengesCompleted").asLong()).isEqualTo(1);
    }

    @Autowired
    private ApplicationContext context;

    @Test
    void theHourlyPurgeRunsAgainstThisServicesSchema() {
        // Real-stack finding: the purge once also deleted from a table that only Rewards has, failing every hour.
        Object scheduler = context.getBean("outboxScheduler");
        Executable purge = () -> ReflectionTestUtils.invokeMethod(scheduler, "purge");
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(purge);
    }

    @Test
    void reconciliationRecomputesDerivedProgressAndAuditsTheCorrection() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(5, "AUTO"));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        jdbc.update("update mission_participations set progress = '[{\"metric\":\"VISIT_COUNT\",\"target\":5,\"current\":4}]', percent = 80 "
                + "where mission_id = ? and customer_id = ?", missionId, customer);
        assertThat(jobs.reconcile()).isGreaterThanOrEqualTo(1);
        assertThat(myMission(customer, missionId).get("progress").get("goals").get(0).get("current").asInt()).isEqualTo(1);
        assertThat(count("select count(*) from audit_log where business_id = ? and action = 'ENGAGEMENT_RECONCILED'", cafe.businessId())).isEqualTo(1);
    }
}
