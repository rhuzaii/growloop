package com.growloop.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** POST /purchases/{id}/cancel (ADR-010 §5): roles, reasons, one-way transition, history preserved, audit and outbox. */
class PurchaseCancellationIT extends PurchaseIntegrationTest {

    private static final String ENTERED_IN_ERROR = "{\"reasonCode\":\"ENTERED_IN_ERROR\"}";

    @Test
    void ownerCancelsAndTheOriginalPurchaseIsPreserved() throws Exception {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        UUID id = recordPurchase(cafe, customer, "120.00");
        MvcResult r = cancel(cafe.owner(), id, key(), ENTERED_IN_ERROR);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode p = body(r);
        assertThat(p.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(p.get("cancelReasonCode").asString()).isEqualTo("ENTERED_IN_ERROR");
        assertThat(p.get("cancelledBy").asString()).isEqualTo(cafe.ownerId().toString());
        assertThat(p.get("cancelledAt").asString()).endsWith("Z");
        assertThat(p.get("amount").asString()).isEqualTo("120.00");
        assertThat(p.get("recordedBy").asString()).isEqualTo(cafe.staffId().toString());

        assertThat(count("select count(*) from purchases where id = ? and status = 'CANCELLED' and amount = 120.00", id)).isEqualTo(1);
        assertThat(count("select count(*) from audit_log where action = 'PURCHASE_CANCELLED' and target_id = ? and reason = 'ENTERED_IN_ERROR'",
                id.toString())).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where aggregate_id = ? and event_type = 'PurchaseCancelled' and partition_key = ?",
                id, customer.toString())).isEqualTo(1);
        // Cancelled purchases stay in the history.
        JsonNode list = body(getAs(cafe.owner(), "/api/v1/purchases?customerId=" + customer));
        assertThat(list.get("totalElements").asInt()).isEqualTo(1);
        assertThat(list.get("items").get(0).get("status").asString()).isEqualTo("CANCELLED");
    }

    @Test
    void managerCanCancelWithANoteForOther() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "60.00");
        MvcResult r = cancel(cafe.manager(), id, key(), "{\"reasonCode\":\"OTHER\",\"note\":\"Charged at the other counter\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("cancelNote").asString()).isEqualTo("Charged at the other counter");
        assertThat(body(r).get("cancelledBy").asString()).isEqualTo(cafe.managerId().toString());
    }

    @Test
    void staffCannotCancel() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "60.00");
        MvcResult r = cancel(cafe.staff(), id, key(), ENTERED_IN_ERROR);
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(count("select count(*) from purchases where id = ? and status = 'COMPLETED'", id)).isEqualTo(1);
    }

    @Test
    void aPurchaseCannotBeCancelledTwice() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "60.00");
        assertThat(cancel(cafe.owner(), id, key(), ENTERED_IN_ERROR).getResponse().getStatus()).isEqualTo(200);
        MvcResult again = cancel(cafe.manager(), id, key(), "{\"reasonCode\":\"DUPLICATE\"}");
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("PURCHASE_ALREADY_CANCELLED");
        assertThat(body(again).get("retryable").asBoolean()).isFalse();
        assertThat(count("select count(*) from outbox_events where aggregate_id = ? and event_type = 'PurchaseCancelled'", id)).isEqualTo(1);
        assertThat(count("select count(*) from purchases where id = ? and cancel_reason_code = 'ENTERED_IN_ERROR'", id)).isEqualTo(1);
    }

    @Test
    void theSameCancellationRetriedWithItsKeyIsReplayed() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "60.00");
        String key = key();
        MvcResult first = cancel(cafe.owner(), id, key, ENTERED_IN_ERROR);
        MvcResult retry = cancel(cafe.owner(), id, key, ENTERED_IN_ERROR);
        assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(retry)).isEqualTo(body(first));
        MvcResult differentReason = cancel(cafe.owner(), id, key, "{\"reasonCode\":\"DUPLICATE\"}");
        assertThat(body(differentReason).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void aReasonIsRequiredAndOtherNeedsANote() throws Exception {
        Cafe cafe = cafe();
        UUID id = recordPurchase(cafe, customerOf(cafe), "60.00");
        assertThat(body(cancel(cafe.owner(), id, key(), "{}")).get("code").asString()).isEqualTo("VALIDATION_ERROR");
        assertThat(body(cancel(cafe.owner(), id, key(), "{\"reasonCode\":\"CHANGED_MIND\"}")).get("code").asString()).isEqualTo("VALIDATION_ERROR");
        MvcResult noNote = cancel(cafe.owner(), id, key(), "{\"reasonCode\":\"OTHER\"}");
        assertThat(noNote.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(noNote).get("fieldErrors").get(0).get("field").asString()).isEqualTo("note");
        assertThat(count("select count(*) from purchases where id = ? and status = 'COMPLETED'", id)).isEqualTo(1);
    }

    @Test
    void anUnknownPurchaseIsNotFound() throws Exception {
        MvcResult r = cancel(cafe().owner(), UUID.randomUUID(), key(), ENTERED_IN_ERROR);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(r).get("code").asString()).isEqualTo("PURCHASE_NOT_FOUND");
    }

    @Test
    void purchaseRowsCannotBeDeletedEvenByTheService() {
        Cafe cafe = cafe();
        UUID customer = customerOf(cafe);
        try {
            UUID id = recordPurchase(cafe, customer, "10.00");
            jdbc.update("delete from purchases where id = ?", id);
            throw new AssertionError("delete should have failed");
        } catch (Exception e) {
            assertThat(e).hasMessageContaining("purchases are never deleted");
        }
    }
}
