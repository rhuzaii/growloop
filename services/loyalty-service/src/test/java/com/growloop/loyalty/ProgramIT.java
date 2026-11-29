package com.growloop.loyalty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Program lifecycle and immutable versioning (ADR-010 §3, Phase 4 L8), roles and tenant isolation. */
class ProgramIT extends LoyaltyIntegrationTest {

    private MvcResult update(String token, UUID id, String etag, String body) throws Exception {
        var b = put("/api/v1/loyalty/programs/" + id).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (etag != null) {
            b.header("If-Match", etag);
        }
        return mvc.perform(b).andReturn();
    }

    @Test
    void createEditActivateVersionAndDeactivate() throws Exception {
        Cafe cafe = cafe();
        MvcResult created = call("POST", cafe.manager(), "/api/v1/loyalty/programs", stampProgram("100.00", 5));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode p = body(created);
        UUID id = UUID.fromString(p.get("programId").asString());
        assertThat(p.get("status").asString()).isEqualTo("DRAFT");
        assertThat(p.get("currentVersion").get("versionNumber").asInt()).isEqualTo(1);
        assertThat(p.get("currentVersion").get("effectiveFrom").isNull()).isTrue();
        assertThat(created.getResponse().getHeader("ETag")).isEqualTo(p.get("etag").asString());

        // A DRAFT is edited in place: still version 1, type may change.
        MvcResult edited = update(cafe.owner(), id, p.get("etag").asString(), pointsProgram("100.00", 10, "0.00"));
        assertThat(edited.getResponse().getStatus()).isEqualTo(200);
        JsonNode e = body(edited);
        assertThat(e.get("type").asString()).isEqualTo("POINTS");
        assertThat(e.get("versionCount").asInt()).isEqualTo(1);
        assertThat(e.get("currentVersion").get("earningRule").get("pointsPerStep").asInt()).isEqualTo(10);

        JsonNode active = body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + id + "/activate", null));
        assertThat(active.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(active.get("everActivated").asBoolean()).isTrue();
        assertThat(active.get("currentVersion").get("effectiveFrom").asString()).endsWith("Z");

        // An ACTIVE program's edit creates version 2; version 1 is closed and kept unchanged.
        MvcResult v2 = update(cafe.owner(), id, active.get("etag").asString(), pointsProgram("50.00", 7, "0.00"));
        JsonNode d = body(v2);
        assertThat(d.get("versionCount").asInt()).isEqualTo(2);
        assertThat(d.get("currentVersion").get("versionNumber").asInt()).isEqualTo(2);
        assertThat(d.get("versions")).hasSize(2);
        JsonNode v1 = d.get("versions").get(1);
        assertThat(v1.get("earningRule").get("pointsPerStep").asInt()).isEqualTo(10);
        assertThat(v1.get("effectiveTo").asString()).isEqualTo(d.get("currentVersion").get("effectiveFrom").asString());
        assertThat(d.get("status").asString()).isEqualTo("ACTIVE");

        // The type is locked once activated.
        MvcResult locked = update(cafe.owner(), id, d.get("etag").asString(), stampProgram("0.00", 5));
        assertThat(body(locked).get("code").asString()).isEqualTo("PROGRAM_TYPE_LOCKED");

        JsonNode inactive = body(call("POST", cafe.manager(), "/api/v1/loyalty/programs/" + id + "/deactivate", null));
        assertThat(inactive.get("status").asString()).isEqualTo("INACTIVE");
        assertThat(inactive.get("statusHistory")).hasSize(3);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + id + "/activate", null)).get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void effectiveVersionsCannotBeChangedOrDeletedInTheDatabase() throws Exception {
        Cafe cafe = cafe();
        UUID id = activeProgram(cafe, stampProgram("0.00", 5));
        try {
            jdbc.update("update program_versions set minimum_purchase_amount = 1 where program_id = ?", id);
            throw new AssertionError("update should fail");
        } catch (Exception ex) {
            assertThat(ex).hasMessageContaining("immutable");
        }
        try {
            jdbc.update("delete from program_versions where program_id = ?", id);
            throw new AssertionError("delete should fail");
        } catch (Exception ex) {
            assertThat(ex).hasMessageContaining("immutable");
        }
    }

    @Test
    void staleOrMissingEtagIsRefused() throws Exception {
        Cafe cafe = cafe();
        JsonNode p = body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", stampProgram("0.00", 5)));
        UUID id = UUID.fromString(p.get("programId").asString());
        assertThat(update(cafe.owner(), id, null, stampProgram("0.00", 6)).getResponse().getStatus()).isEqualTo(428);
        assertThat(update(cafe.owner(), id, p.get("etag").asString(), stampProgram("0.00", 6)).getResponse().getStatus()).isEqualTo(200);
        MvcResult stale = update(cafe.owner(), id, p.get("etag").asString(), stampProgram("0.00", 7));
        assertThat(stale.getResponse().getStatus()).isEqualTo(412);
        assertThat(body(stale).get("code").asString()).isEqualTo("PRECONDITION_FAILED");
    }

    @Test
    void oneActiveProgramAndOnlyOneEverActivated() throws Exception {
        Cafe cafe = cafe();
        UUID first = activeProgram(cafe, stampProgram("0.00", 5));
        UUID second = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", pointsProgram("100.00", 10, "0.00")))
                .get("programId").asString());
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + second + "/activate", null)).get("code").asString())
                .isEqualTo("ACTIVE_PROGRAM_EXISTS");
        call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + first + "/deactivate", null);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + second + "/activate", null)).get("code").asString())
                .isEqualTo("PROGRAM_REPLACEMENT_NOT_SUPPORTED");
    }

    @Test
    void onlyDraftsCanBeDeletedAndDraftsCannotBeDeactivated() throws Exception {
        Cafe cafe = cafe();
        UUID draft = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", stampProgram("0.00", 5))).get("programId").asString());
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + draft + "/deactivate", null)).get("code").asString())
                .isEqualTo("PROGRAM_NOT_ACTIVATED");
        assertThat(mvc.perform(delete("/api/v1/loyalty/programs/" + draft).header(HttpHeaders.AUTHORIZATION, "Bearer " + cafe.owner()))
                .andReturn().getResponse().getStatus()).isEqualTo(204);
        UUID active = activeProgram(cafe, stampProgram("0.00", 5));
        MvcResult refused = mvc.perform(delete("/api/v1/loyalty/programs/" + active).header(HttpHeaders.AUTHORIZATION, "Bearer " + cafe.owner())).andReturn();
        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(refused).get("code").asString()).isEqualTo("PROGRAM_NOT_DRAFT");
    }

    @Test
    void invalidConfigurationsAreRejected() throws Exception {
        Cafe cafe = cafe();
        String mismatch = program("X", "STAMPS", POINTS_RULE.formatted("100.00", 10, "0.00"), 5);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", mismatch)).get("code").asString()).isEqualTo("RULE_TYPE_MISMATCH");
        String usd = program("X", "STAMPS", "{\"kind\":\"ONE_STAMP_PER_ELIGIBLE_PURCHASE\",\"minimumPurchaseAmount\":\"0.00\",\"currency\":\"USD\"}", 5);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", usd)).get("code").asString()).isEqualTo("UNSUPPORTED_CURRENCY");
        String window = stampProgram("0.00", 5).replace("\"startsAt\":null,\"endsAt\":null", "\"startsAt\":\"2030-01-02T00:00:00Z\",\"endsAt\":\"2030-01-01T00:00:00Z\"");
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", window)).get("code").asString()).isEqualTo("INVALID_PROGRAM_WINDOW");
        MvcResult bad = call("POST", cafe.owner(), "/api/v1/loyalty/programs", pointsProgram("0.00", 10, "0.00"));
        assertThat(bad.getResponse().getStatus()).isEqualTo(400);
        assertThat(call("POST", cafe.owner(), "/api/v1/loyalty/programs", stampProgram("0.00", 5).replace("}", ",\"businessId\":\"" + UUID.randomUUID() + "\"}"))
                .getResponse().getStatus()).isEqualTo(400);
        String ended = stampProgram("0.00", 5).replace("\"endsAt\":null", "\"endsAt\":\"2020-01-01T00:00:00Z\"");
        UUID endedId = UUID.fromString(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs", ended)).get("programId").asString());
        assertThat(body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/" + endedId + "/activate", null)).get("code").asString())
                .isEqualTo("PROGRAM_INVALID");
    }

    @Test
    void previewUsesTheServerCalculation() throws Exception {
        Cafe cafe = cafe();
        JsonNode r = body(call("POST", cafe.owner(), "/api/v1/loyalty/programs/preview",
                "{\"type\":\"POINTS\",\"earningRule\":" + POINTS_RULE.formatted("100.00", 10, "50.00") + ",\"amounts\":[\"250.00\",\"99.99\",\"49.99\"]}"));
        assertThat(r.get("results").get(0).get("award").asInt()).isEqualTo(20);
        assertThat(r.get("results").get(1).get("outcome").asString()).isEqualTo("NOTHING_TO_AWARD");
        assertThat(r.get("results").get(2).get("outcome").asString()).isEqualTo("BELOW_MINIMUM");
        assertThat(count("select count(*) from loyalty_programs where business_id = ?", cafe.businessId())).isZero();
    }

    @Test
    void staffAndCustomersCannotManagePrograms() throws Exception {
        Cafe cafe = cafe();
        UUID id = activeProgram(cafe, stampProgram("0.00", 5));
        String customer = Tokens.customer(customerOf(cafe));
        for (String token : new String[] {cafe.staff(), customer}) {
            assertThat(call("POST", token, "/api/v1/loyalty/programs", stampProgram("0.00", 5)).getResponse().getStatus()).isEqualTo(403);
            assertThat(call("GET", token, "/api/v1/loyalty/programs", null).getResponse().getStatus()).isEqualTo(403);
            assertThat(call("POST", token, "/api/v1/loyalty/programs/" + id + "/deactivate", null).getResponse().getStatus()).isEqualTo(403);
        }
        // Everyone in the café (and its customers) can see the public active program.
        assertThat(body(call("GET", cafe.staff(), "/api/v1/loyalty/programs/active", null)).get("name").asString()).isEqualTo("Coffee Club");
        assertThat(body(call("GET", customer, "/api/v1/loyalty/programs/active", null)).get("programId").asString()).isEqualTo(id.toString());
    }

    @Test
    void anotherBusinessCannotSeeOrChangeTheProgram() throws Exception {
        Cafe a = cafe();
        Cafe b = cafe();
        UUID id = activeProgram(a, stampProgram("0.00", 5));
        assertThat(call("GET", b.owner(), "/api/v1/loyalty/programs/" + id, null).getResponse().getStatus()).isEqualTo(404);
        assertThat(call("POST", b.owner(), "/api/v1/loyalty/programs/" + id + "/deactivate", null).getResponse().getStatus()).isEqualTo(404);
        assertThat(body(call("GET", b.owner(), "/api/v1/loyalty/programs", null))).isEmpty();
        assertThat(body(call("GET", b.staff(), "/api/v1/loyalty/programs/active", null)).get("code").asString()).isEqualTo("NO_ACTIVE_PROGRAM");
    }
}
