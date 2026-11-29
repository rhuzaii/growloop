package com.growloop.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Customer OTP (ADR-003) and service-to-service protection of internal endpoints (ADR-005 §8, OI-1). */
class CustomerOtpAndInternalIT extends IdentityIntegrationTest {

    @Autowired
    StringRedisTemplate redis;

    @Test
    void otpLoginFindsOrCreatesExactlyOneIdentityPerNumber() throws Exception {
        String mobile = randomMobile();
        JsonNode first = verify(mobile, request(mobile), "123456");
        assertThat(first.get("principalType").asString()).isEqualTo("CUSTOMER");
        assertThat(first.get("role").asString()).isEqualTo("CUSTOMER");
        String customerId = body(me(first.get("accessToken").asString())).get("userId").asString();

        redis.delete(redis.keys("identity:otp:cooldown:*"));
        JsonNode second = verify(mobile, request(mobile), "123456");
        assertThat(body(me(second.get("accessToken").asString())).get("userId").asString()).isEqualTo(customerId);
    }

    @Test
    void otpIsSingleUseAndLimitedToFiveAttempts() throws Exception {
        String mobile = randomMobile();
        String requestId = request(mobile);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(requestId, mobile, "00000" + i)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OTP_INVALID"));
        }
        // The correct code no longer works after the attempt limit.
        mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(requestId, mobile, "123456")))
                .andExpect(status().isBadRequest());

        redis.delete(redis.keys("identity:otp:cooldown:*"));
        String fresh = request(mobile);
        verify(mobile, fresh, "123456");
        mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(fresh, mobile, "123456")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void expiredOrForeignChallengesAreRejected() throws Exception {
        String mobile = randomMobile();
        String requestId = request(mobile);
        // A challenge cannot be redeemed for another number.
        mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(requestId, randomMobile(), "123456")))
                .andExpect(status().isBadRequest());
        redis.delete("identity:otp:req:" + requestId); // what Redis TTL expiry does after 5 minutes
        mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(requestId, mobile, "123456")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OTP_INVALID"));
    }

    @Test
    void resendCooldownSilentlySuppressesCodesWithAnIdenticalResponse() throws Exception {
        String mobile = randomMobile();
        request(mobile);
        String suppressed = request(mobile); // within 30 s: accepted (202) but no challenge exists
        mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON).content(verifyBody(suppressed, mobile, "123456")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void customerContactLookupRequiresTheCustomerContactScope() throws Exception {
        String mobile = randomMobile();
        JsonNode tokens = verify(mobile, request(mobile), "123456");
        String customerId = body(me(tokens.get("accessToken").asString())).get("userId").asString();
        String path = "/internal/v1/customer-identities/" + customerId + "/contact";

        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.get("accessToken").asString()))
                .andExpect(status().isUnauthorized()); // user tokens are never accepted internally
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + provisioningToken()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        String contactToken = serviceToken("customer-service", CUSTOMER_SECRET, "identity-service", "identity.customer-contact");
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + contactToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mobileNumber").value(mobile))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(get("/internal/v1/customer-identities/" + UUID.randomUUID() + "/contact")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + contactToken)).andExpect(status().isNotFound());
    }

    @Test
    void serviceTokensRequireValidClientsGrantedScopesAndMatchingAudience() throws Exception {
        mvc.perform(post("/internal/v1/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials").param("audience", "identity-service"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CLIENT"));
        mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("customer-service", "wrong"))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials").param("audience", "identity-service"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("customer-service", CUSTOMER_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "identity-service").param("scope", "identity.provisioning"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SCOPE"));
        MvcResult ok = mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("customer-service", CUSTOMER_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials").param("audience", "identity-service"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expires_in").value(300)).andReturn();
        assertThat(body(ok).get("scope").asString()).isEqualTo("identity.customer-contact");
    }

    @Test
    void rewardsServiceGetsOnlyLoyaltyScopesForTheLoyaltyAudience() throws Exception {
        MvcResult ok = mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("rewards-service", REWARDS_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "loyalty-service").param("scope", "loyalty.holds loyalty.programs.read"))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(ok).get("scope").asString()).isEqualTo("loyalty.holds loyalty.programs.read");
        // No Identity scopes, and its Loyalty scopes are not valid for another audience.
        mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("rewards-service", REWARDS_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "identity-service").param("scope", "identity.grants"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SCOPE"));
        mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("business-service", BUSINESS_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "loyalty-service").param("scope", "loyalty.holds"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SCOPE"));
    }

    @Test
    void engagementServiceGetsBonusScopesButNotHolds() throws Exception {
        MvcResult ok = mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("engagement-service", ENGAGEMENT_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "loyalty-service").param("scope", "loyalty.bonuses loyalty.programs.read"))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(ok).get("scope").asString()).isEqualTo("loyalty.bonuses loyalty.programs.read");
        mvc.perform(post("/internal/v1/oauth/token").header(HttpHeaders.AUTHORIZATION, basic("engagement-service", ENGAGEMENT_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "client_credentials")
                        .param("audience", "loyalty-service").param("scope", "loyalty.holds"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SCOPE"));
    }

    @Test
    void jwksPublishesOnlyThePublicKey() throws Exception {
        mvc.perform(get("/.well-known/jwks.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
                .andExpect(jsonPath("$.keys[0].n").exists())
                .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                .andExpect(jsonPath("$.keys[0].p").doesNotExist());
    }

    @Test
    void healthAndUnknownPaths() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.components.db.status").value("UP")).andExpect(jsonPath("$.components.redis.status").value("UP"));
        mvc.perform(get("/api/v1/anything")).andExpect(status().isUnauthorized());
    }

    private String request(String mobile) throws Exception {
        return body(mvc.perform(post("/api/v1/auth/customer/otp/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mobileNumber\":\"" + mobile + "\"}")).andExpect(status().isAccepted()).andReturn()).get("otpRequestId").asString();
    }

    private JsonNode verify(String mobile, String requestId, String code) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON)
                .content(verifyBody(requestId, mobile, code))).andExpect(status().isOk()).andReturn();
        assertThat(r.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("__Secure-gl_rt_cust=");
        return body(r);
    }

    private static String verifyBody(String requestId, String mobile, String code) {
        return "{\"otpRequestId\":\"" + requestId + "\",\"mobileNumber\":\"" + mobile + "\",\"otp\":\"" + code + "\"}";
    }

    private static String randomMobile() {
        return "+9197" + String.format("%08d", (long) (Math.random() * 100_000_000));
    }

    private static String basic(String id, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes());
    }
}
