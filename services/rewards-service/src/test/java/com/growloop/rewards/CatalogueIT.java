package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Reward catalogue (R1–R3, R6, R10): lifecycle, immutable versions, program-type checks, roles and tenant isolation. */
class CatalogueIT extends RewardsIntegrationTest {

    private MvcResult edit(Cafe cafe, UUID rewardId, String body, String etag) throws Exception {
        var b = put("/api/v1/rewards/" + rewardId).header(HttpHeaders.AUTHORIZATION, "Bearer " + cafe.owner())
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (etag != null) {
            b.header(HttpHeaders.IF_MATCH, etag);
        }
        return mvc.perform(b).andReturn();
    }

    @Test
    void draftIsEditedInPlaceThenEveryEditAfterActivationIsANewImmutableVersion() throws Exception {
        Cafe cafe = cafe("STAMPS");
        MvcResult created = call("POST", cafe.owner(), "/api/v1/rewards", reward("Free Cappuccino", "STAMPS", 5, ""));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode r = body(created);
        UUID id = UUID.fromString(r.get("rewardId").asString());
        assertThat(r.get("status").asString()).isEqualTo("DRAFT");
        assertThat(r.get("versionNumber").asInt()).isEqualTo(1);
        assertThat(r.get("businessId").asString()).isEqualTo(cafe.businessId().toString());

        MvcResult draftEdit = edit(cafe, id, reward("Free Latte", "STAMPS", 6, ""), created.getResponse().getHeader(HttpHeaders.ETAG));
        assertThat(draftEdit.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(draftEdit).get("versionNumber").asInt()).isEqualTo(1);
        assertThat(body(draftEdit).get("name").asString()).isEqualTo("Free Latte");

        MvcResult activated = call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null);
        assertThat(body(activated).get("status").asString()).isEqualTo("ACTIVE");
        UUID v1 = UUID.fromString(body(activated).get("rewardVersionId").asString());

        String etag = body(activated).get("etag").asString();
        assertThat(edit(cafe, id, reward("Free Latte", "STAMPS", 8, ""), null).getResponse().getStatus()).isEqualTo(428);
        assertThat(edit(cafe, id, reward("Free Latte", "STAMPS", 8, ""), "\"999\"").getResponse().getStatus()).isEqualTo(412);
        MvcResult v2 = edit(cafe, id, reward("Free Latte", "STAMPS", 8, ""), etag);
        assertThat(v2.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(v2).get("versionNumber").asInt()).isEqualTo(2);
        assertThat(body(v2).get("requiredBalance").asInt()).isEqualTo(8);
        assertThat(code(edit(cafe, id, reward("Free Latte", "POINTS", 8, ""), body(v2).get("etag").asString()))).isEqualTo("422 REWARD_TYPE_LOCKED");

        JsonNode versions = body(call("GET", cafe.manager(), "/api/v1/rewards/" + id + "/versions", null));
        assertThat(versions.size()).isEqualTo(2);
        assertThat(versions.get(0).get("versionNumber").asInt()).isEqualTo(2);
        assertThat(versions.get(1).get("requiredBalance").asInt()).isEqualTo(6);
        assertThat(versions.get(1).get("effectiveTo").isNull()).isFalse();

        // The database refuses to change or delete a version that has been in force.
        assertThrows(Exception.class, () -> jdbc.update("update reward_versions set required_balance = 1 where id = ?", v1));
        assertThrows(Exception.class, () -> jdbc.update("delete from reward_versions where id = ?", v1));
    }

    @Test
    void lifecycleTransitionsAndArchiveNeverDeletes() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID id = createReward(cafe, reward("Free Brownie", "STAMPS", 5, ""));
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/deactivate", null))).isEqualTo("409 REWARD_INVALID_STATE");
        call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null);
        assertThat(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null).getResponse().getStatus()).isEqualTo(200);
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/archive", null))).isEqualTo("409 REWARD_INVALID_STATE");
        assertThat(body(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/deactivate", null)).get("status").asString()).isEqualTo("INACTIVE");
        assertThat(body(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null)).get("status").asString()).isEqualTo("ACTIVE");
        call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/deactivate", null);
        assertThat(body(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/archive", null)).get("status").asString()).isEqualTo("ARCHIVED");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards/" + id + "/activate", null))).isEqualTo("409 REWARD_INVALID_STATE");
        JsonNode r = body(call("GET", cafe.owner(), "/api/v1/rewards/" + id, null));
        assertThat(code(edit(cafe, id, reward("x y", "STAMPS", 5, ""), r.get("etag").asString()))).isEqualTo("409 REWARD_INVALID_STATE");
        assertThat(count("select count(*) from rewards where id = ?", id)).isEqualTo(1);
        assertThat(count("select count(*) from audit_log where target_id = ? and action like 'REWARD_%'", id.toString())).isGreaterThanOrEqualTo(6);
    }

    @Test
    void theLoyaltyTypeMustMatchTheProgramAndActivationNeedsAProgram() throws Exception {
        Cafe cafe = cafe("POINTS");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards", reward("Free Coffee", "STAMPS", 5, "")))).isEqualTo("422 LOYALTY_TYPE_MISMATCH");

        Cafe noProgram = cafe("STAMPS");
        LOYALTY.programs.remove(noProgram.businessId());
        UUID draft = createReward(noProgram, reward("Free Coffee", "STAMPS", 5, "")); // allowed before the program exists
        assertThat(code(call("POST", noProgram.owner(), "/api/v1/rewards/" + draft + "/activate", null))).isEqualTo("422 NO_LOYALTY_PROGRAM");

        LOYALTY.programsDown = true;
        MvcResult down = call("POST", cafe.owner(), "/api/v1/rewards", reward("₹50 off", "POINTS", 100, ""));
        assertThat(code(down)).isEqualTo("503 SERVICE_UNAVAILABLE");
        assertThat(down.getResponse().getHeader("Retry-After")).isNotNull();
    }

    @Test
    void invalidConfigurationsAreRejected() throws Exception {
        Cafe cafe = cafe("POINTS");
        assertThat(call("POST", cafe.owner(), "/api/v1/rewards", with(reward("x", "POINTS", 100, ""), "{}")).getResponse().getStatus()).isEqualTo(400);
        assertThat(call("POST", cafe.owner(), "/api/v1/rewards",
                with(reward("₹50 off", "POINTS", 100, ""), "{\"rewardType\":\"FIXED_DISCOUNT\"}")).getResponse().getStatus()).isEqualTo(400);
        MvcResult fixed = call("POST", cafe.owner(), "/api/v1/rewards",
                with(reward("₹50 off", "POINTS", 100, ""), "{\"rewardType\":\"FIXED_DISCOUNT\",\"discountAmount\":\"50.00\"}"));
        assertThat(fixed.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(fixed).get("discountAmount").asString()).isEqualTo("50.00");
        // A client-supplied businessId or status is an unknown field.
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards", with(reward("Free tea", "POINTS", 80, ""),
                "{\"businessId\":\"" + UUID.randomUUID() + "\"}")))).isEqualTo("400 VALIDATION_ERROR");
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards", with(reward("Free tea", "POINTS", 80, ""), "{\"status\":\"ACTIVE\"}"))))
                .isEqualTo("400 VALIDATION_ERROR");
        UUID expired = createReward(cafe, with(reward("Old offer", "POINTS", 80, ""), "{\"expiresAt\":\"" + Instant.now().minusSeconds(60) + "\"}"));
        assertThat(code(call("POST", cafe.owner(), "/api/v1/rewards/" + expired + "/activate", null))).isEqualTo("422 REWARD_CONFIGURATION_INVALID");
    }

    @Test
    void rolesAndTenantIsolation() throws Exception {
        Cafe cafe = cafe("STAMPS");
        Cafe other = cafe("STAMPS");
        UUID id = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        assertThat(call("POST", cafe.staff(), "/api/v1/rewards", reward("x y", "STAMPS", 5, "")).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("POST", cafe.staff(), "/api/v1/rewards/" + id + "/deactivate", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", cafe.staff(), "/api/v1/rewards/" + id + "/versions", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", cafe.staff(), "/api/v1/rewards/" + id, null).getResponse().getStatus()).isEqualTo(200);
        UUID customer = customerOf(cafe);
        assertThat(call("POST", Tokens.customer(customer), "/api/v1/rewards", reward("x y", "STAMPS", 5, "")).getResponse().getStatus())
                .isEqualTo(403);

        assertThat(code(call("GET", other.owner(), "/api/v1/rewards/" + id, null))).isEqualTo("404 REWARD_NOT_FOUND");
        assertThat(code(call("POST", other.owner(), "/api/v1/rewards/" + id + "/deactivate", null))).isEqualTo("404 REWARD_NOT_FOUND");
        assertThat(body(call("GET", other.owner(), "/api/v1/rewards", null)).get("totalElements").asLong()).isZero();
        assertThat(call("GET", Tokens.staffWithoutBusiness(UUID.randomUUID()), "/api/v1/rewards", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", Tokens.signedByUnknownKey(UUID.randomUUID(), cafe.businessId()), "/api/v1/rewards", null).getResponse().getStatus())
                .isEqualTo(401);
    }

    @Test
    void businessCatalogueFiltersAndSearches() throws Exception {
        Cafe cafe = cafe("STAMPS");
        activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        createReward(cafe, reward("Free Brownie", "STAMPS", 8, ""));
        assertThat(body(call("GET", cafe.owner(), "/api/v1/rewards", null)).get("totalElements").asLong()).isEqualTo(2);
        assertThat(body(call("GET", cafe.owner(), "/api/v1/rewards?status=DRAFT", null)).get("items").get(0).get("name").asString())
                .isEqualTo("Free Brownie");
        assertThat(body(call("GET", cafe.owner(), "/api/v1/rewards?q=cappu", null)).get("totalElements").asLong()).isEqualTo(1);
        assertThat(call("GET", cafe.owner(), "/api/v1/rewards?status=GONE", null).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void customersSeeOnlyActiveInWindowRewardsOfTheirCafeWithEligibilityHints() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID coffee = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID later = activeReward(cafe, with(reward("Winter special", "STAMPS", 3, ""), "{\"validFrom\":\"" + Instant.now().plusSeconds(86400) + "\"}"));
        UUID draft = createReward(cafe, reward("Secret", "STAMPS", 1, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 3);

        JsonNode list = body(call("GET", Tokens.customer(customer), "/api/v1/rewards", null));
        assertThat(list.get("totalElements").asLong()).isEqualTo(1);
        JsonNode item = list.get("items").get(0);
        assertThat(item.get("rewardId").asString()).isEqualTo(coffee.toString());
        assertThat(item.get("eligibility").get("status").asString()).isEqualTo("NEEDS_MORE_BALANCE");
        assertThat(item.get("eligibility").get("remaining").asLong()).isEqualTo(2);
        assertThat(item.has("totalLimit")).isFalse();

        earn(cafe, customer, "STAMPS", 5);
        assertThat(body(call("GET", Tokens.customer(customer), "/api/v1/rewards/" + coffee, null)).get("eligibility").get("status").asString())
                .isEqualTo("ELIGIBLE");
        assertThat(code(call("GET", Tokens.customer(customer), "/api/v1/rewards/" + draft, null))).isEqualTo("404 REWARD_NOT_FOUND");
        assertThat(code(call("GET", Tokens.customer(customer), "/api/v1/rewards/" + later, null))).isEqualTo("404 REWARD_NOT_FOUND");

        Cafe other = cafe("STAMPS");
        UUID otherReward = activeReward(other, reward("Free Tea", "STAMPS", 1, ""));
        assertThat(code(call("GET", Tokens.customer(customer), "/api/v1/rewards/" + otherReward, null))).isEqualTo("409 CUSTOMER_LINK_PENDING");
        assertThat(code(call("GET", Tokens.customer(customer), "/api/v1/rewards?businessId=" + other.businessId(), null)))
                .isEqualTo("409 CUSTOMER_LINK_PENDING");
    }
}
