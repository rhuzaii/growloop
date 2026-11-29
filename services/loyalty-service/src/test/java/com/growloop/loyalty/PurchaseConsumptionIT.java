package com.growloop.loyalty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.growloop.loyalty.service.ReconciliationJob;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** PurchaseCreated / PurchaseCancelled consumption (contracts/loyalty/README.md §1) against real PostgreSQL and Kafka. */
class PurchaseConsumptionIT extends LoyaltyIntegrationTest {

    @Autowired
    ReconciliationJob reconciliation;

    private String outcome(UUID purchaseId) {
        return jdbc.queryForObject("select outcome from purchase_outcomes where purchase_id = ?", String.class, purchaseId);
    }

    @Test
    void aQualifyingPurchaseAwardsOneStampAndProgressIncreases() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("100.00", 5));
        UUID customer = customerOf(cafe);
        UUID first = purchase(cafe, customer, "120.00");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(1);
        assertThat(outcome(first)).isEqualTo("AWARDED");
        purchase(cafe, customer, "100.00");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(2);
        UUID small = purchase(cafe, customer, "99.99");
        assertThat(outcome(small)).isEqualTo("BELOW_MINIMUM");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(2);
        assertThat(count("select count(*) from loyalty_ledger where customer_id = ?", customer)).isEqualTo(2);
        assertThat(count("select count(*) from loyalty_ledger where customer_id = ? and account_sequence in (1, 2)", customer)).isEqualTo(2);
    }

    @Test
    void pointsFollowTheConfiguredRuleWithTruncation() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "250.00");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(20);
        UUID tiny = purchase(cafe, customer, "99.99");
        assertThat(outcome(tiny)).isEqualTo("NOTHING_TO_AWARD");
        purchase(cafe, customer, "100.00");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(30);
    }

    @Test
    void duplicateDeliveryNeverAwardsTwice() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        String event = purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), "150.00", Instant.now());
        deliver(customer, event);
        deliver(customer, event);
        deliver(customer, event);
        // Even a re-published event with a NEW eventId for the same purchase cannot earn again.
        deliver(customer, purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), "150.00", Instant.now()));
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(1);
        assertThat(count("select count(*) from loyalty_ledger where source_id = ?", purchaseId)).isEqualTo(1);
    }

    @Test
    void cancellationPostsAnExactCompensatingReversalOnceAndKeepsTheOriginal() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID customer = customerOf(cafe);
        UUID purchaseId = purchase(cafe, customer, "350.00");
        purchase(cafe, customer, "100.00");
        JsonNode earnBefore = json.valueToTree(jdbc.queryForMap("select id, delta, balance_after, account_sequence from loyalty_ledger where source_id = ?",
                purchaseId));
        String cancel = purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId());
        deliver(customer, cancel);
        deliver(customer, cancel);
        deliver(customer, purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId()));

        assertThat(balance(cafe.businessId(), customer)).isEqualTo(10);
        assertThat(count("select count(*) from loyalty_ledger where source_id = ? and entry_type = 'REVERSAL' and delta = -30", purchaseId)).isEqualTo(1);
        JsonNode earnAfter = json.valueToTree(jdbc.queryForMap("select id, delta, balance_after, account_sequence from loyalty_ledger where source_id = ? and entry_type = 'EARN'",
                purchaseId));
        assertThat(earnAfter).isEqualTo(earnBefore);
        assertThat(jdbc.queryForObject("select cancel_outcome from purchase_outcomes where purchase_id = ?", String.class, purchaseId)).isEqualTo("REVERSED");
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void cancellingAPurchaseThatEarnedNothingRecordsNoAwardToReverse() {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID purchaseId = purchase(cafe, customer, "10.00"); // no program yet
        assertThat(outcome(purchaseId)).isEqualTo("NO_ACTIVE_PROGRAM");
        deliver(customer, purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId()));
        assertThat(jdbc.queryForObject("select cancel_outcome from purchase_outcomes where purchase_id = ?", String.class, purchaseId))
                .isEqualTo("NO_AWARD_TO_REVERSE");
        assertThat(count("select count(*) from loyalty_ledger where customer_id = ?", customer)).isZero();
    }

    @Test
    void aCancellationArrivingFirstMeansThePurchaseNeverEarns() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        deliver(customer, purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId()));
        deliver(customer, purchaseCreated(UUID.randomUUID(), purchaseId, customer, cafe.businessId(), "200.00", Instant.now()));
        assertThat(outcome(purchaseId)).isEqualTo("CANCELLED_BEFORE_AWARD");
        assertThat(balance(cafe.businessId(), customer)).isZero();
        assertThat(count("select count(*) from loyalty_ledger where source_id = ?", purchaseId)).isZero();
    }

    @Test
    void reversalsMayMakeTheBalanceNegative() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID customer = customerOf(cafe);
        UUID purchaseId = purchase(cafe, customer, "500.00");
        assertThat(adjust(cafe.owner(), customer, -40, "Points spent manually").getResponse().getStatus()).isEqualTo(201);
        deliver(customer, purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId()));
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(-40);
    }

    @Test
    void theVersionAndStatusInForceAtPurchaseTimeAreUsed() throws Exception {
        Cafe cafe = cafe();
        UUID programId = activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID customer = customerOf(cafe);
        Instant underV1 = Instant.now();
        Thread.sleep(20);
        JsonNode p = body(call("GET", cafe.owner(), "/api/v1/loyalty/programs/" + programId, null));
        var b = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/loyalty/programs/" + programId)
                .header("Authorization", "Bearer " + cafe.owner()).header("If-Match", p.get("etag").asString())
                .contentType("application/json").content(pointsProgram("100.00", 50, "0.00"));
        mvc.perform(b).andReturn();
        // A DELAYED event for a purchase made under version 1 still earns with version 1's rule.
        UUID delayed = UUID.randomUUID();
        deliver(customer, purchaseCreated(UUID.randomUUID(), delayed, customer, cafe.businessId(), "200.00", underV1));
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(20);
        UUID current = purchase(cafe, customer, "200.00");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(120);
        assertThat(jdbc.queryForObject("select v.version_number from loyalty_ledger l join program_versions v on v.id = l.program_version_id where l.source_id = ?",
                Integer.class, delayed)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select v.version_number from loyalty_ledger l join program_versions v on v.id = l.program_version_id where l.source_id = ?",
                Integer.class, current)).isEqualTo(2);

        // Purchases while INACTIVE, or before activation, never earn, not even after reactivation.
        call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + programId + "/deactivate", null);
        UUID whileInactive = purchase(cafe, customer, "500.00");
        call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + programId + "/activate", null);
        assertThat(outcome(whileInactive)).isEqualTo("NO_ACTIVE_PROGRAM");
        UUID beforeActivation = UUID.randomUUID();
        deliver(customer, purchaseCreated(UUID.randomUUID(), beforeActivation, customer, cafe.businessId(), "500.00",
                Instant.now().minus(Duration.ofDays(3))));
        assertThat(outcome(beforeActivation)).isEqualTo("NO_ACTIVE_PROGRAM");
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(120);
    }

    @Test
    void purchasesOutsideTheProgramWindowDoNotEarn() throws Exception {
        Cafe cafe = cafe();
        String windowed = stampProgram("0.00", 5).replace("\"startsAt\":null", "\"startsAt\":\"" + Instant.now().plus(Duration.ofDays(1)) + "\"");
        activeProgram(cafe, windowed);
        UUID customer = customerOf(cafe);
        assertThat(outcome(purchase(cafe, customer, "100.00"))).isEqualTo("OUTSIDE_PROGRAM_WINDOW");
    }

    @Test
    void theLedgerIsAppendOnly() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID purchaseId = purchase(cafe, customer, "100.00");
        // Two independent guards: REVOKE for the service role (checked first; the tests run as a non-superuser role like
        // production) and the append-only trigger behind it.
        assertThatThrownBy(() -> jdbc.update("update loyalty_ledger set delta = 5 where source_id = ?", purchaseId))
                .rootCause().hasMessageContaining("permission denied for table loyalty_ledger");
        assertThatThrownBy(() -> jdbc.update("delete from loyalty_ledger where source_id = ?", purchaseId))
                .rootCause().hasMessageContaining("permission denied for table loyalty_ledger");
        assertThatThrownBy(() -> jdbc.update("truncate loyalty_ledger")).rootCause().hasMessageContaining("permission denied");
        assertThat(count("select count(*) from loyalty_ledger where source_id = ? and delta = 1", purchaseId)).isEqualTo(1);
    }

    @Test
    void aFailureRollsBackLedgerBalanceOutcomeAndInboxTogether() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = purchaseCreated(eventId, purchaseId, customer, cafe.businessId(), "100.00", Instant.now());
        jdbc.execute("""
                create or replace function fail_loyalty_outbox() returns trigger language plpgsql as $$
                begin if new.partition_key = '%s' then raise exception 'simulated outbox failure'; end if; return new; end; $$""".formatted(customer));
        jdbc.execute("create trigger fail_loyalty_outbox before insert on outbox_events for each row execute function fail_loyalty_outbox()");
        try {
            assertThatThrownBy(() -> deliver(customer, event)).hasMessageContaining("simulated");
        } finally {
            jdbc.execute("drop trigger fail_loyalty_outbox on outbox_events");
            jdbc.execute("drop function fail_loyalty_outbox()");
        }
        assertThat(count("select count(*) from loyalty_ledger where source_id = ?", purchaseId)).isZero();
        assertThat(count("select count(*) from loyalty_accounts where customer_id = ?", customer)).isZero();
        assertThat(count("select count(*) from purchase_outcomes where purchase_id = ?", purchaseId)).isZero();
        assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isZero();
        deliver(customer, event); // redelivery after the fault succeeds exactly once
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(1);
    }

    @Test
    void eventsThroughKafkaArePublishedAsLoyaltyEventsAndPoisonGoesToTheDlt() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        UUID purchaseId = UUID.randomUUID();
        UUID purchaseEvent = UUID.randomUUID();
        kafkaTemplate.send(PURCHASE_TOPIC, customer.toString(), purchaseCreated(purchaseEvent, purchaseId, customer, cafe.businessId(), "100.00",
                Instant.now())).get();
        kafkaTemplate.send(PURCHASE_TOPIC, customer.toString(), purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId())).get();
        String wrongKey = purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, cafe.businessId(), "100.00", Instant.now());
        kafkaTemplate.send(PURCHASE_TOPIC, "not-the-customer", wrongKey).get();
        String usd = purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, cafe.businessId(), "100.00", Instant.now()).replace("INR", "USD");
        kafkaTemplate.send(PURCHASE_TOPIC, customer.toString(), usd).get();

        List<ConsumerRecord<String, String>> published = recordsWithKey(LOYALTY_TOPIC, customer.toString(), 2);
        assertThat(published).hasSize(2);
        JsonNode awarded = json.readTree(published.get(0).value());
        JsonNode reversed = json.readTree(published.get(1).value());
        assertThat(awarded.get("eventType").asString()).isEqualTo("LoyaltyAwarded");
        assertThat(reversed.get("eventType").asString()).isEqualTo("LoyaltyReversed");
        assertThat(awarded.get("producer").asString()).isEqualTo("loyalty-service");
        assertThat(awarded.get("aggregateType").asString()).isEqualTo("LoyaltyAccount");
        assertThat(awarded.get("causationId").asString()).isEqualTo(purchaseEvent.toString());
        assertThat(awarded.get("businessId").asString()).isEqualTo(cafe.businessId().toString());
        JsonNode p = awarded.get("payload");
        assertThat(p.propertyNames()).containsExactlyInAnyOrder("ledgerEntryId", "accountId", "customerId", "businessId", "programId", "programVersionId",
                "loyaltyType", "entryType", "delta", "balanceAfter", "accountSequence", "sourceType", "sourceId", "postedAt");
        assertThat(p.get("delta").asInt()).isEqualTo(1);
        assertThat(p.get("accountSequence").asInt()).isEqualTo(1);
        assertThat(reversed.get("payload").get("delta").asInt()).isEqualTo(-1);
        assertThat(reversed.get("payload").get("accountSequence").asInt()).isEqualTo(2);
        assertThat(reversed.get("payload").get("balanceAfter").asInt()).isZero();

        List<String> dead = new ArrayList<>(recordsWithKey(PURCHASE_TOPIC + ".dlt", "not-the-customer", 1).stream().map(ConsumerRecord::value).toList());
        dead.addAll(recordsWithKey(PURCHASE_TOPIC + ".dlt", customer.toString(), 1).stream().map(ConsumerRecord::value).toList());
        assertThat(dead).contains(wrongKey, usd);
    }

    @Test
    void anUnprojectedCustomerIsRetriedThenDeadLetteredWithoutAnyAward() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID stranger = UUID.randomUUID();
        String event = purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), stranger, cafe.businessId(), "100.00", Instant.now());
        kafkaTemplate.send(PURCHASE_TOPIC, stranger.toString(), event).get();
        assertThat(recordsWithKey(PURCHASE_TOPIC + ".dlt", stranger.toString(), 1)).extracting(ConsumerRecord::value).contains(event);
        assertThat(count("select count(*) from loyalty_ledger where customer_id = ?", stranger)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from processed_events", Long.class)).isPositive();
    }

    @Test
    void concurrentEventsForANewCustomerCreateOneAccountAndAConsistentBalance() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 50));
        UUID customer = customerOf(cafe);
        int n = 12;
        List<String> events = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            events.add(purchaseCreated(UUID.randomUUID(), UUID.randomUUID(), customer, cafe.businessId(), "100.00", Instant.now()));
        }
        events.add(events.getFirst()); // plus a duplicate delivered at the same time
        race(events.stream().map(e -> (Runnable) () -> deliver(customer, e)).toList());
        assertThat(count("select count(*) from loyalty_accounts where customer_id = ?", customer)).isEqualTo(1);
        assertThat(balance(cafe.businessId(), customer)).isEqualTo(n);
        assertThat(count("select max(account_sequence) from loyalty_ledger where customer_id = ?", customer)).isEqualTo(n);
        assertThat(reconciliation.run()).isEmpty();
    }

    @Test
    void concurrentCancellationsReverseOnce() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, pointsProgram("100.00", 10, "0.00"));
        UUID customer = customerOf(cafe);
        UUID purchaseId = purchase(cafe, customer, "300.00");
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String e = purchaseCancelled(UUID.randomUUID(), purchaseId, customer, cafe.businessId());
            tasks.add(() -> deliver(customer, e));
        }
        race(tasks);
        assertThat(count("select count(*) from loyalty_ledger where source_id = ? and entry_type = 'REVERSAL'", purchaseId)).isEqualTo(1);
        assertThat(balance(cafe.businessId(), customer)).isZero();
    }

    @Test
    void reconciliationReportsButNeverRepairsAMismatch() throws Exception {
        Cafe cafe = cafe();
        activeProgram(cafe, stampProgram("0.00", 5));
        UUID customer = customerOf(cafe);
        purchase(cafe, customer, "100.00");
        jdbc.update("update loyalty_accounts set balance = 99 where customer_id = ?", customer); // simulate corruption (test only)
        try {
            List<ReconciliationJob.Mismatch> found = reconciliation.run();
            assertThat(found).anySatisfy(m -> {
                assertThat(m.balance()).isEqualTo(99);
                assertThat(m.ledgerSum()).isEqualTo(1);
            });
            assertThat(balance(cafe.businessId(), customer)).as("never auto-repaired").isEqualTo(99);
            assertThat(count("select count(*) from audit_log where action = 'RECONCILIATION_MISMATCH' and business_id = ?", cafe.businessId())).isPositive();
        } finally {
            jdbc.update("update loyalty_accounts set balance = 1 where customer_id = ?", customer);
        }
    }

    private static void race(List<Runnable> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Runnable t : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    t.run();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @SuppressWarnings("unused")
    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }
}
