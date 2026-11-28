package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

/** Duplicate submissions and racing cancellations against real PostgreSQL. */
class PurchaseConcurrencyIT extends PurchaseIntegrationTest {

    private static final int THREADS = 8;

    @Test
    void simultaneousRequestsWithTheSameKeyCreateExactlyOnePurchase() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String key = key();
        String body = purchaseBody(customer, "150.00");
        List<MvcResult> results = race(() -> createPurchase(cafe.staff(), key, body));

        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where partition_key = ?", customer.toString())).isEqualTo(1);
        for (MvcResult r : results) {
            int status = r.getResponse().getStatus();
            assertThat(status).isIn(201, 409);
            if (status == 409) {
                assertThat(body(r).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_IN_PROGRESS");
                assertThat(body(r).get("retryable").asBoolean()).isTrue();
            }
        }
        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201).count()).isGreaterThanOrEqualTo(1);
        // After the winner commits, a retry with the same key replays it.
        MvcResult retry = createPurchase(cafe.staff(), key, body);
        assertThat(retry.getResponse().getStatus()).isEqualTo(201);
        assertThat(retry.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
    }

    @Test
    void concurrentCancellationsWithDifferentKeysSucceedExactlyOnce() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "90.00");
        List<MvcResult> results = race(() -> cancel(cafe.owner(), id, key(), "{\"reasonCode\":\"DUPLICATE\"}"));

        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 200).count()).isEqualTo(1);
        for (MvcResult r : results) {
            if (r.getResponse().getStatus() != 200) {
                assertThat(r.getResponse().getStatus()).isEqualTo(409);
                assertThat(body(r).get("code").asString()).isEqualTo("PURCHASE_ALREADY_CANCELLED");
            }
        }
        assertThat(count("select count(*) from outbox_events where aggregate_id = ? and event_type = 'PurchaseCancelled'", id)).isEqualTo(1);
        assertThat(count("select count(*) from audit_log where action = 'PURCHASE_CANCELLED' and target_id = ?", id.toString())).isEqualTo(1);
    }

    @Test
    void differentKeysAreDifferentPurchases() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        List<MvcResult> results = race(() -> createPurchase(cafe.staff(), key(), purchaseBody(customer, "10.00")));
        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus()).isEqualTo(201));
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(THREADS);
    }

    /** Starts THREADS copies of the call at the same moment and returns every result. */
    private static List<MvcResult> race(Callable<MvcResult> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
