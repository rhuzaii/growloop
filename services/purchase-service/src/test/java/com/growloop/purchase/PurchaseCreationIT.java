package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** POST /purchases: persistence, validation, idempotency, ADR-006 readiness and transaction rollback. */
class PurchaseCreationIT extends PurchaseIntegrationTest {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void staffRecordsAPurchaseWithItemsAndEverythingIsStoredInOneTransaction() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        MvcResult r = createPurchase(cafe.staff(), key(), """
                {"customerId":"%s","currency":"INR","amount":"250","description":"Cappuccino and brownie",
                 "items":[{"name":"Cappuccino","quantity":1,"unitPrice":"150.00"},{"name":"Brownie","quantity":2,"unitPrice":"50"}]}
                """.formatted(customer));
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode p = body(r);
        UUID id = UUID.fromString(p.get("purchaseId").asString());
        assertThat(r.getResponse().getHeader("Location")).isEqualTo("/api/v1/purchases/" + id);
        assertThat(p.get("amount").asString()).isEqualTo("250.00");
        assertThat(p.get("currency").asString()).isEqualTo("INR");
        assertThat(p.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(p.get("businessId").asString()).isEqualTo(cafe.businessId().toString());
        assertThat(p.get("recordedBy").asString()).isEqualTo(cafe.staffId().toString());
        assertThat(p.get("purchasedAt").asString()).endsWith("Z");
        assertThat(p.get("items")).hasSize(2);
        assertThat(p.get("items").get(1).get("lineTotal").asString()).isEqualTo("100.00");
        assertThat(p.get("cancelledAt").isNull()).isTrue();

        assertThat(count("select count(*) from purchases where id = ? and business_id = ? and customer_id = ? and amount = 250.00", id,
                cafe.businessId(), customer)).isEqualTo(1);
        assertThat(count("select count(*) from purchase_items where purchase_id = ?", id)).isEqualTo(2);
        assertThat(count("select count(*) from audit_log where action = 'PURCHASE_CREATED' and target_id = ? and actor_id = ?",
                id.toString(), cafe.staffId().toString())).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where aggregate_id = ? and event_type = 'PurchaseCreated' and partition_key = ?",
                id, customer.toString())).isEqualTo(1);
    }

    @Test
    void invalidAmountsAndBodiesAreRejected() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        expect(cafe, purchaseBody(customer, "250.005"), 400, "VALIDATION_ERROR");
        expect(cafe, purchaseBody(customer, "0.00"), 400, "VALIDATION_ERROR");
        expect(cafe, purchaseBody(customer, "-1.00"), 400, "VALIDATION_ERROR");
        expect(cafe, purchaseBody(customer, "1000000.01"), 422, "AMOUNT_TOO_LARGE");
        expect(cafe, purchaseBody(customer, "250.00").replace("INR", "USD"), 422, "UNSUPPORTED_CURRENCY");
        expect(cafe, "{\"customerId\":\"" + customer + "\",\"currency\":\"INR\",\"amount\":\"10.00\"}", 400, "VALIDATION_ERROR");
        expect(cafe, "{\"customerId\":\"" + customer + "\",\"currency\":\"INR\",\"amount\":\"250.00\",\"items\":[{\"name\":\"Tea\",\"quantity\":1,\"unitPrice\":\"240.00\"}]}",
                422, "ITEM_TOTAL_MISMATCH");
        expect(cafe, "{not json", 400, "VALIDATION_ERROR");
        // A client-supplied timestamp is not part of the contract: no backdating (ADR-011 §7).
        expect(cafe, purchaseBody(customer, "10.00").replace("}", ",\"purchasedAt\":\"2020-01-01T00:00:00Z\"}"), 400, "VALIDATION_ERROR");
        MvcResult r = createPurchase(cafe.staff(), key(), purchaseBody(customer, "250.005"));
        assertThat(body(r).get("fieldErrors").get(0).get("field").asString()).isEqualTo("amount");
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isZero();
    }

    @Test
    void theIdempotencyKeyIsRequiredAndValidated() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        MvcResult missing = createPurchase(cafe.staff(), null, purchaseBody(customer, "10.00"));
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(missing).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        MvcResult malformed = createPurchase(cafe.staff(), "short", purchaseBody(customer, "10.00"));
        assertThat(body(malformed).get("code").asString()).isEqualTo("VALIDATION_ERROR");
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isZero();
    }

    @Test
    void sameKeyAndBodyReplaysTheOriginalResponseWithoutASecondPurchase() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String key = key();
        MvcResult first = createPurchase(cafe.staff(), key, purchaseBody(customer, "99.00"));
        MvcResult again = createPurchase(cafe.staff(), key, purchaseBody(customer, "99.00"));
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(again.getResponse().getStatus()).isEqualTo(201);
        assertThat(again.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(body(again)).isEqualTo(body(first));
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where partition_key = ?", customer.toString())).isEqualTo(1);
    }

    @Test
    void sameKeyWithADifferentBodyIs422AndCreatesNothing() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String key = key();
        assertThat(createPurchase(cafe.staff(), key, purchaseBody(customer, "99.00")).getResponse().getStatus()).isEqualTo(201);
        MvcResult reused = createPurchase(cafe.staff(), key, purchaseBody(customer, "100.00"));
        assertThat(reused.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(reused).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(1);
    }

    @Test
    void keysAreScopedByBusinessSoTwoCafesMayUseTheSameKey() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        String key = key();
        assertThat(createPurchase(a.staff(), key, purchaseBody(customerOf(a), "10.00")).getResponse().getStatus()).isEqualTo(201);
        MvcResult other = createPurchase(b.staff(), key, purchaseBody(customerOf(b), "10.00"));
        assertThat(other.getResponse().getStatus()).isEqualTo(201);
        assertThat(other.getResponse().getHeader("Idempotent-Replayed")).isNull();
    }

    @Test
    void aStoredFinalErrorIsReplayedForTheSameKeyAndBody() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String key = key();
        String tooLarge = purchaseBody(customer, "2000000.00");
        assertThat(body(createPurchase(cafe.staff(), key, tooLarge)).get("code").asString()).isEqualTo("AMOUNT_TOO_LARGE");
        assertThat(count("select count(*) from idempotency_records where idem_key = ? and response_status = 422", key)).isEqualTo(1);
        assertThat(body(createPurchase(cafe.staff(), key, tooLarge)).get("code").asString()).isEqualTo("AMOUNT_TOO_LARGE");
        assertThat(body(createPurchase(cafe.staff(), key, purchaseBody(customer, "20.00"))).get("code").asString())
                .isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void anUnprojectedCustomerIsRetryablePendingAndTheSameKeySucceedsOnceProjected() throws Exception {
        Cafe cafe = cafe();
        UUID customer = UUID.randomUUID();
        String key = key();
        MvcResult pending = createPurchase(cafe.staff(), key, purchaseBody(customer, "75.00"));
        assertThat(pending.getResponse().getStatus()).isEqualTo(409);
        assertThat(pending.getResponse().getHeader("Retry-After")).isEqualTo("2");
        JsonNode problem = body(pending);
        assertThat(problem.get("code").asString()).isEqualTo("CUSTOMER_LINK_PENDING");
        assertThat(problem.get("retryable").asBoolean()).isTrue();
        assertThat(count("select count(*) from idempotency_records where idem_key = ?", key)).as("retryable outcomes are not stored").isZero();

        // CustomerRegistered arrives through Kafka and is projected (ADR-006); the client retries with the SAME key.
        kafkaTemplate.send(CUSTOMER_TOPIC, customer.toString(),
                customerRegistered(UUID.randomUUID(), customer, cafe.businessId(), cafe.businessId(), 1, "ACTIVE")).get();
        waitFor(() -> count("select count(*) from customer_business_links where customer_id = ?", customer) == 1);
        MvcResult retried = createPurchase(cafe.staff(), key, purchaseBody(customer, "75.00"));
        assertThat(retried.getResponse().getStatus()).isEqualTo(201);
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isEqualTo(1);
    }

    @Test
    void aCustomerWhoseMembershipIsNotActiveCannotBeUsed() throws Exception {
        Cafe cafe = cafe();
        UUID customer = UUID.randomUUID();
        link(customer, cafe.businessId(), "SUSPENDED");
        expect(cafe, purchaseBody(customer, "10.00"), 422, "CUSTOMER_MEMBERSHIP_NOT_ACTIVE");
    }

    @Test
    void aFailureAfterThePurchaseInsertRollsBackEverything() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        String key = key();
        // Make the outbox insert (the last write of the transaction) fail for this customer only.
        jdbc.execute("""
                create or replace function fail_outbox_for_test() returns trigger language plpgsql as $$
                begin
                    if new.partition_key = '%s' then raise exception 'simulated outbox failure'; end if;
                    return new;
                end; $$""".formatted(customer));
        jdbc.execute("create trigger fail_outbox_for_test before insert on outbox_events for each row execute function fail_outbox_for_test()");
        try {
            MvcResult r = createPurchase(cafe.staff(), key, purchaseBody(customer, "42.00"));
            assertThat(r.getResponse().getStatus()).isEqualTo(500);
            assertThat(body(r).get("code").asString()).isEqualTo("INTERNAL_ERROR");
            assertThat(r.getResponse().getContentAsString()).doesNotContain("simulated", "outbox_events");
        } finally {
            jdbc.execute("drop trigger fail_outbox_for_test on outbox_events");
            jdbc.execute("drop function fail_outbox_for_test()");
        }
        assertThat(count("select count(*) from purchases where customer_id = ?", customer)).isZero();
        assertThat(count("select count(*) from audit_log where business_id = ?", cafe.businessId())).isZero();
        assertThat(count("select count(*) from idempotency_records where idem_key = ?", key)).isZero();
        // Nothing was stored, so the same key works once the fault is gone.
        assertThat(createPurchase(cafe.staff(), key, purchaseBody(customer, "42.00")).getResponse().getStatus()).isEqualTo(201);
    }

    private void expect(Cafe cafe, String body, int status, String code) throws Exception {
        MvcResult r = createPurchase(cafe.staff(), key(), body);
        assertThat(r.getResponse().getStatus()).as(body).isEqualTo(status);
        assertThat(body(r).get("code").asString()).as(body).isEqualTo(code);
    }
}
