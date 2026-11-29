package com.growloop.engagement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.growloop.engagement.service.TransientEventException;
import com.growloop.platform.messaging.PoisonMessageException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Mission progress from trusted events (E2–E7): derived, duplicate-safe, completed exactly once. */
class ProgressIT extends EngagementIntegrationTest {

    private int current(UUID customer, UUID missionId) throws Exception {
        return myMission(customer, missionId).get("progress").get("goals").get(0).get("current").asInt();
    }

    @Test
    void aThreeVisitMissionCountsDistinctDaysAndCompletesOnce() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(3, "AUTO"));
        UUID customer = customerOf(cafe);

        purchaseAt(cafe, customer, "150.00", istNoon(3));
        purchaseAt(cafe, customer, "150.00", istNoon(3).plusSeconds(3600)); // same local day: still one visit
        assertThat(current(customer, missionId)).isEqualTo(1);
        purchaseAt(cafe, customer, "50.00", istNoon(2)); // below the minimum
        assertThat(current(customer, missionId)).isEqualTo(1);
        purchaseAt(cafe, customer, "150.00", istNoon(2));
        assertThat(current(customer, missionId)).isEqualTo(2);
        purchaseAt(cafe, customer, "150.00", istNoon(1));

        JsonNode done = myMission(customer, missionId);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("progress").get("percent").asInt()).isEqualTo(100);
        purchaseAt(cafe, customer, "150.00", istNoon(0)); // further visits change nothing
        assertThat(count("select count(*) from mission_participations where mission_id = ? and status = 'COMPLETED'", missionId)).isEqualTo(1);
        assertThat(count("select count(*) from achievements where mission_id = ? and kind = 'MISSION_COMPLETED'", missionId)).isEqualTo(1);

        List<ConsumerRecord<String, String>> events = recordsUntil(ENGAGEMENT_TOPIC, customer.toString(), "MissionCompleted");
        List<String> types = events.stream().map(e -> json.readTree(e.value()).get("eventType").asString()).toList();
        assertThat(types).contains("MissionStarted", "MissionProgressUpdated", "MissionCompleted");
        assertThat(types.stream().filter("MissionCompleted"::equals).count()).isEqualTo(1);
    }

    @Test
    void duplicateAndRepublishedPurchaseEventsNeverCountTwice() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, mission("PURCHASE_COUNT", "[{\"metric\":\"PURCHASE_COUNT\",\"target\":3,\"withinDays\":null}]", "AUTO",
                "{\"kind\":\"NONE\",\"amount\":null}", ""));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = purchaseCreated(eventId, purchaseId, customer, cafe.businessId(), "150.00", istNoon(1));
        deliverPurchase(customer, event);
        deliverPurchase(customer, event);
        deliverPurchase(customer, purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), "150.00", istNoon(1))); // new eventId
        assertThat(current(customer, missionId)).isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isEqualTo(1);
    }

    @Test
    void joinRequiredMissionsCountOnlyFromTheJoin() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(2, "JOIN_REQUIRED"));
        UUID customer = customerOf(cafe);
        purchaseAt(cafe, customer, "150.00", istNoon(2)); // before joining
        JsonNode before = myMission(customer, missionId);
        assertThat(before.get("status").asString()).isEqualTo("NOT_JOINED");
        assertThat(before.get("joinable").asBoolean()).isTrue();

        assertThat(call("POST", Tokens.customer(customer), "/api/v1/engagement/me/missions/" + missionId + "/join", null).getResponse().getStatus())
                .isEqualTo(201);
        assertThat(call("POST", Tokens.customer(customer), "/api/v1/engagement/me/missions/" + missionId + "/join", null).getResponse().getStatus())
                .isEqualTo(200);
        purchaseAt(cafe, customer, "150.00", java.time.Instant.now()); // after the join
        assertThat(current(customer, missionId)).isEqualTo(1);
        assertThat(count("select count(*) from mission_participations where mission_id = ?", missionId)).isEqualTo(1);
    }

    @Test
    void concurrentJoinsRespectTheParticipantLimit() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, with(visits(2, "JOIN_REQUIRED"), "{\"maxParticipants\":3}"));
        List<Callable<Integer>> joins = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            UUID customer = customerOf(cafe);
            joins.add(() -> call("POST", Tokens.customer(customer), "/api/v1/engagement/me/missions/" + missionId + "/join", null).getResponse().getStatus());
        }
        List<Integer> statuses = runAll(joins);
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(3);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(5);
        assertThat(count("select count(*) from mission_participations where mission_id = ?", missionId)).isEqualTo(3);
    }

    @Test
    void concurrentEventsForOneCustomerCompleteOnce() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, mission("PURCHASE_COUNT", "[{\"metric\":\"PURCHASE_COUNT\",\"target\":5,\"withinDays\":null}]", "AUTO",
                "{\"kind\":\"NONE\",\"amount\":null}", ""));
        UUID customer = customerOf(cafe);
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> {
                purchase(cafe, customer);
                return true;
            });
        }
        runAll(calls);
        assertThat(current(customer, missionId)).isEqualTo(5);
        assertThat(count("select count(*) from mission_participations where mission_id = ? and status = 'COMPLETED'", missionId)).isEqualTo(1);
        assertThat(count("select count(*) from achievements where mission_id = ?", missionId)).isEqualTo(1);
    }

    @Test
    void aPausedMissionRecordsProgressAndCompletesOnResume() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(1, "AUTO"));
        call("POST", cafe.owner(), "/api/v1/engagement/missions/" + missionId + "/pause", null);
        UUID customer = customerOf(cafe);
        purchase(cafe, customer);
        JsonNode paused = myMission(customer, missionId);
        assertThat(paused.get("progress").get("percent").asInt()).isEqualTo(100);
        assertThat(paused.get("status").asString()).isEqualTo("IN_PROGRESS");
        call("POST", cafe.owner(), "/api/v1/engagement/missions/" + missionId + "/activate", null);
        jobs.processReevaluations();
        assertThat(myMission(customer, missionId).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void cancellationsCorrectIncompleteProgressButNeverRevokeACompletion() throws Exception {
        Cafe cafe = cafe();
        UUID twoVisits = activeMission(cafe, visits(2, "AUTO"));
        UUID fiveVisits = activeMission(cafe, with(visits(5, "AUTO"), "{\"name\":\"Five visits\"}"));
        UUID customer = customerOf(cafe);
        UUID first = purchaseAt(cafe, customer, "150.00", istNoon(2));
        purchaseAt(cafe, customer, "150.00", istNoon(1));
        assertThat(myMission(customer, twoVisits).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(current(customer, fiveVisits)).isEqualTo(2);

        deliverPurchase(customer, purchaseCancelled(first, customer, cafe.businessId()));
        assertThat(myMission(customer, twoVisits).get("status").asString()).isEqualTo("COMPLETED"); // never revoked (E7)
        assertThat(current(customer, fiveVisits)).isEqualTo(1); // incomplete progress corrected
        assertThat(count("select count(*) from audit_log where business_id = ? and action = 'ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION'",
                cafe.businessId())).isEqualTo(1);
        assertThat(body(call("GET", cafe.owner(), "/api/v1/engagement/summary", null)).get("cancelledAfterCompletion").asLong()).isEqualTo(1);
    }

    @Test
    void aCancellationArrivingFirstMeansThePurchaseNeverCounts() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(3, "AUTO"));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        deliverPurchase(customer, purchaseCancelled(purchaseId, customer, cafe.businessId()));
        deliverPurchase(customer, purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), "150.00", istNoon(1)));
        assertThat(myMission(customer, missionId).get("progress").get("percent").asInt()).isZero();
    }

    @Test
    void loyaltyEarnedCountsEarnMinusReversalOfPurchases() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, mission("LOYALTY_EARNED", "[{\"metric\":\"LOYALTY_EARNED\",\"target\":70,\"withinDays\":null}]", "AUTO",
                "{\"kind\":\"NONE\",\"amount\":null}", ""));
        UUID customer = customerOf(cafe);
        UUID a = purchaseAt(cafe, customer, "300.00", istNoon(1));
        UUID b = purchaseAt(cafe, customer, "300.00", istNoon(1));
        UUID earnA = UUID.randomUUID();
        deliverLoyalty(customer, loyaltyEvent("LoyaltyAwarded", earnA, a, customer, cafe.businessId(), 30));
        deliverLoyalty(customer, loyaltyEvent("LoyaltyAwarded", earnA, a, customer, cafe.businessId(), 30)); // same entry again
        deliverLoyalty(customer, loyaltyEvent("LoyaltyAwarded", UUID.randomUUID(), b, customer, cafe.businessId(), 30));
        deliverLoyalty(customer, loyaltyEvent("LoyaltyReversed", UUID.randomUUID(), b, customer, cafe.businessId(), -30));
        assertThat(current(customer, missionId)).isEqualTo(30);
    }

    @Test
    void poisonAndUnlinkedEventsAreRejected() {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String good = purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, cafe.businessId(), "150.00", istNoon(1));
        assertThrows(PoisonMessageException.class, () -> consumer.onPurchaseEvent(new ConsumerRecord<>(PURCHASE_TOPIC, 0, 0, "wrong-key", good)));
        assertThrows(PoisonMessageException.class, () -> deliverPurchase(customer, good.replace("\"150.00\"", "\"150.5\"")));
        assertThrows(PoisonMessageException.class, () -> deliverPurchase(customer, good.replace("\"currency\":\"INR\"", "\"currency\":\"USD\"")));
        UUID stranger = UUID.randomUUID();
        assertThrows(TransientEventException.class, () -> deliverPurchase(stranger,
                purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), stranger, cafe.businessId(), "150.00", istNoon(1))));
        assertThat(count("select count(*) from visit_purchases where customer_id = ?", customer)).isZero();
    }

    @Test
    void kafkaDeliveryWorksEndToEnd() throws Exception {
        Cafe cafe = cafe();
        UUID missionId = activeMission(cafe, visits(1, "AUTO"));
        UUID customer = customerOf(cafe);
        kafkaTemplate.send(PURCHASE_TOPIC, customer.toString(),
                purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, cafe.businessId(), "150.00", istNoon(0))).get();
        waitFor(() -> count("select count(*) from mission_participations where mission_id = ? and status = 'COMPLETED'", missionId) == 1);
    }
}
