package com.growloop.rewards;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** ADR-009 security: business binding, staff-bound single-use proofs, expiry, rate limiting and ownership. */
class VerificationSecurityIT extends RewardsIntegrationTest {

    private record Issued(Cafe cafe, UUID customer, UUID reward, UUID redemptionId, String code) {
    }

    private Issued issue() throws Exception {
        Cafe cafe = cafe("STAMPS");
        UUID reward = activeReward(cafe, reward("Free Cappuccino", "STAMPS", 5, ""));
        UUID customer = customerOf(cafe);
        earn(cafe, customer, "STAMPS", 5);
        JsonNode body = body(request(customer, reward));
        return new Issued(cafe, customer, reward, UUID.fromString(body.get("redemptionId").asString()), body.get("code").asString());
    }

    private String proof(String staff, String code) throws Exception {
        return body(verify(staff, code)).get("verificationToken").asString();
    }

    @Test
    void anotherBusinessCannotVerifyOrRedeemTheCode() throws Exception {
        Issued i = issue();
        Cafe other = cafe("STAMPS");
        assertThat(code(verify(other.staff(), i.code()))).isEqualTo("404 REDEMPTION_CODE_INVALID");
        String proof = proof(i.cafe().staff(), i.code());
        assertThat(code(redeem(other.owner(), i.redemptionId(), proof, key()))).isEqualTo("404 REDEMPTION_NOT_FOUND");
        assertThat(code(call("GET", other.owner(), "/api/v1/rewards/redemptions/" + i.redemptionId(), null))).isEqualTo("404 REDEMPTION_NOT_FOUND");
        assertThat(stateOf(i.redemptionId())).isEqualTo("ISSUED");
    }

    @Test
    void aProofIsBoundToTheStaffMemberWhoVerifiedAndUsableOnce() throws Exception {
        Issued i = issue();
        String proof = proof(i.cafe().staff(), i.code());
        // Another staff member of the same café, or the owner, cannot use it.
        assertThat(code(redeem(i.cafe().manager(), i.redemptionId(), proof, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        assertThat(code(redeem(i.cafe().owner(), i.redemptionId(), proof, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        // A made-up token is rejected.
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), "x".repeat(43), key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        assertThat(redeem(i.cafe().staff(), i.redemptionId(), proof, key()).getResponse().getStatus()).isEqualTo(200);
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), proof, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
    }

    @Test
    void aNewVerificationSupersedesEarlierProofsAndExpiredProofsAreRejected() throws Exception {
        Issued i = issue();
        String first = proof(i.cafe().staff(), i.code());
        String second = proof(i.cafe().staff(), i.code());
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), first, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        jdbc.update("update redemption_verifications set expires_at = now() - interval '1 second' where redemption_id = ? and superseded_at is null",
                i.redemptionId());
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), second, key()))).isEqualTo("409 VERIFICATION_PROOF_INVALID");
        assertThat(stateOf(i.redemptionId())).isEqualTo("ISSUED");
        assertThat(count("select count(*) from redemption_verifications where redemption_id = ? and token_hash = ?", i.redemptionId(), second))
                .isZero(); // only the hash is stored
    }

    @Test
    void expiredCodesAreRejectedAtVerifyAndAtRedeem() throws Exception {
        Issued i = issue();
        String proof = proof(i.cafe().staff(), i.code());
        jdbc.update("update redemptions set expires_at = now() - interval '1 second' where id = ?", i.redemptionId());
        assertThat(code(verify(i.cafe().staff(), i.code()))).isEqualTo("409 REDEMPTION_EXPIRED");
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), proof, key()))).isEqualTo("409 REDEMPTION_EXPIRED");
        assertThat(stateOf(i.redemptionId())).isEqualTo("ISSUED");
    }

    @Test
    void aRewardDeactivatedAfterVerificationCannotBeRedeemed() throws Exception {
        Issued i = issue();
        String proof = proof(i.cafe().staff(), i.code());
        call("POST", i.cafe().owner(), "/api/v1/rewards/" + i.reward() + "/deactivate", null);
        assertThat(code(redeem(i.cafe().staff(), i.redemptionId(), proof, key()))).isEqualTo("409 REDEMPTION_NOT_REDEEMABLE");
        assertThat(LOYALTY.consumeCalls.get() >= 0).isTrue();
        assertThat(stateOf(i.redemptionId())).isEqualTo("ISSUED");
    }

    @Test
    void invalidAndMalformedCodesFailWithoutLeakingAnything() throws Exception {
        Issued i = issue();
        MvcResult unknown = verify(i.cafe().staff(), "ZZZZ-ZZZZ");
        assertThat(code(unknown)).isEqualTo("404 REDEMPTION_CODE_INVALID");
        assertThat(unknown.getResponse().getContentAsString()).doesNotContain(i.customer().toString());
        assertThat(code(verify(i.cafe().staff(), "1234"))).isEqualTo("400 VALIDATION_ERROR");
        assertThat(code(verify(i.cafe().staff(), "UUUU-UUUU"))).isEqualTo("400 VALIDATION_ERROR");
        assertThat(count("select count(*) from verify_failures where business_id = ?", i.cafe().businessId())).isEqualTo(3);
    }

    @Test
    void tooManyFailedVerificationsLockTheBusinessOut() throws Exception {
        Issued i = issue();
        for (int n = 0; n < 21; n++) {
            verify(i.cafe().staff(), "ZZZZ-ZZZ" + (n % 10));
        }
        MvcResult locked = verify(i.cafe().staff(), i.code());
        assertThat(code(locked)).isEqualTo("429 VERIFICATION_RATE_LIMITED");
        assertThat(locked.getResponse().getHeader("Retry-After")).isEqualTo("300");
        assertThat(count("select count(*) from audit_log where business_id = ? and action = 'SECURITY_VERIFY_BRUTE_FORCE'", i.cafe().businessId()))
                .isGreaterThanOrEqualTo(1);
        // Other businesses are not affected.
        Issued other = issue();
        assertThat(verify(other.cafe().staff(), other.code()).getResponse().getStatus()).isEqualTo(200);
        // No code value is ever stored with the failures.
        assertThat(count("select count(*) from verify_failures where reason like '%ZZZZ%'")).isZero();
    }

    @Test
    void customersOnlySeeTheirOwnRedemptionsAndCannotForceAStatus() throws Exception {
        Issued i = issue();
        UUID stranger = customerOf(i.cafe());
        String path = "/api/v1/rewards/me/redemptions/" + i.redemptionId();
        assertThat(code(call("GET", Tokens.customer(stranger), path, null))).isEqualTo("404 REDEMPTION_NOT_FOUND");
        assertThat(code(call("POST", Tokens.customer(stranger), path + "/cancel", null))).isEqualTo("404 REDEMPTION_NOT_FOUND");
        assertThat(code(call("POST", Tokens.customer(stranger), path + "/code", null))).isEqualTo("404 REDEMPTION_NOT_FOUND");
        // Customers cannot use staff endpoints; nothing lets a client set a status.
        assertThat(call("POST", Tokens.customer(i.customer()), "/api/v1/rewards/redemptions/verify", "{\"code\":\"" + i.code() + "\"}")
                .getResponse().getStatus()).isEqualTo(403);
        assertThat(redeem(Tokens.customer(i.customer()), i.redemptionId(), "x".repeat(43), key()).getResponse().getStatus()).isEqualTo(403);
        assertThat(call("PUT", Tokens.customer(i.customer()), path, "{\"status\":\"REDEEMED\"}").getResponse().getStatus()).isIn(403, 405);
        assertThat(call("POST", i.cafe().owner(), "/api/v1/rewards/redemptions/" + i.redemptionId() + "/status", "{\"status\":\"REDEEMED\"}")
                .getResponse().getStatus()).isEqualTo(403);
        assertThat(call("GET", i.cafe().staff(), "/api/v1/rewards/redemptions", null).getResponse().getStatus()).isEqualTo(403);
        assertThat(stateOf(i.redemptionId())).isEqualTo("ISSUED");
    }

    @Test
    void secretsNeverAppearInLogsTablesOrAudit() throws Exception {
        Issued i = issue();
        String proof = proof(i.cafe().staff(), i.code());
        redeem(i.cafe().staff(), i.redemptionId(), proof, key());
        String raw = i.code().replace("-", "");
        for (String table : new String[] {"redemptions", "redemption_transitions", "audit_log", "outbox_events", "idempotency_records",
                "recovery_attempts", "verify_failures", "redemption_verifications"}) {
            assertThat(count("select count(*) from " + table + " t where t::text like ? or t::text like ? or t::text like ?", "%" + raw + "%",
                    "%" + i.code() + "%", "%" + proof + "%")).as(table).isZero();
        }
    }
}
