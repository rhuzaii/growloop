package com.growloop.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Owner registration, staff provisioning/activation, login, grants and business selection (ADR-002, ADR-004). */
class OwnerAndStaffIT extends IdentityIntegrationTest {

    @Test
    void ownerRegistersActivatesAndLogsInWithABusinessScopedToken() throws Exception {
        String email = uniqueEmail();
        UUID[] ids = registerOwner(email);
        MvcResult login = login(email, PASSWORD);
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        JsonNode token = body(login);
        assertThat(token.get("role").asString()).isEqualTo("OWNER");
        assertThat(token.get("activeBusinessId").asString()).isEqualTo(ids[1].toString());
        assertThat(token.get("requiresBusinessSelection").asBoolean()).isFalse();
        String setCookie = login.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).contains("__Secure-gl_rt_staff=", "HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth");
        assertThat(token.has("refreshToken")).isFalse();

        mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token.get("accessToken").asString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(ids[0].toString()))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.memberships[0].businessLabel").value("Coffee House"));
    }

    @Test
    void ownerActivationIsIdempotentPerRegistrationAndTicketsAreSingleUse() throws Exception {
        String email = uniqueEmail();
        String ticket = body(mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ownerName\":\"A\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated()).andReturn()).get("registrationTicket").asString();
        // A pending owner cannot log in yet.
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("REGISTRATION_INCOMPLETE"));

        String token = provisioningToken();
        UUID registrationId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        String activation = "{\"registrationId\":\"" + registrationId + "\",\"registrationTicket\":\"" + ticket
                + "\",\"businessId\":\"" + businessId + "\",\"businessLabel\":\"Cafe\"}";
        String first = body(mvc.perform(post("/internal/v1/owner-activations").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(activation)).andExpect(status().isOk()).andReturn()).get("userId").asString();
        mvc.perform(post("/internal/v1/owner-activations").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(activation))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(first));
        mvc.perform(post("/internal/v1/owner-activations").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(activation.replace(registrationId.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("TICKET_ALREADY_USED_BY_OTHER_REGISTRATION"));
        // The email is now taken.
        mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\":\"B\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"));
    }

    @Test
    void invalidTicketIsADefinitiveRejection() throws Exception {
        mvc.perform(post("/internal/v1/owner-activations").header(HttpHeaders.AUTHORIZATION, "Bearer " + provisioningToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"registrationId\":\"" + UUID.randomUUID() + "\",\"registrationTicket\":\"rt_bogus\",\"businessId\":\""
                                + UUID.randomUUID() + "\",\"businessLabel\":\"X\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("REGISTRATION_TICKET_INVALID"));
    }

    @Test
    void weakPasswordsAreRejected() throws Exception {
        mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\":\"A\",\"email\":\"" + uniqueEmail() + "\",\"password\":\"password1234\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PASSWORD_POLICY_VIOLATION"));
        mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\":\"A\",\"email\":\"" + uniqueEmail() + "\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void staffActivationCodeFlowAndAbuseProtection() throws Exception {
        UUID businessId = registerOwner(uniqueEmail())[1];
        String staffEmail = uniqueEmail();
        String token = provisioningToken();
        JsonNode provisioned = body(mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), businessId, staffEmail, "STAFF")))
                .andExpect(status().isOk()).andReturn());
        assertThat(provisioned.get("identityStatus").asString()).isEqualTo("PENDING_ACTIVATION");
        String userId = provisioned.get("userId").asString();

        String code = issueCode(token, userId, businessId);
        assertThat(code).matches("^[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z]{5}$");

        // Wrong code → generic error; a re-issued code invalidates the old one.
        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON)
                        .content(activation(staffEmail, "ZZZZZ-ZZZZZ")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ACTIVATION_CODE_INVALID"));
        String newCode = issueCode(token, userId, businessId);
        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON).content(activation(staffEmail, code)))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON)
                        .content(activation(staffEmail, newCode.toLowerCase().replace("-", ""))))
                .andExpect(status().isNoContent());
        // Reusing the consumed code fails.
        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON).content(activation(staffEmail, newCode)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ACTIVATION_CODE_INVALID"));

        JsonNode staffToken = body(login(staffEmail, PASSWORD));
        assertThat(staffToken.get("role").asString()).isEqualTo("STAFF");
        assertThat(staffToken.get("activeBusinessId").asString()).isEqualTo(businessId.toString());
    }

    @Test
    void activationCodeIsInvalidatedAfterFiveFailures() throws Exception {
        UUID businessId = registerOwner(uniqueEmail())[1];
        String staffEmail = uniqueEmail();
        String token = provisioningToken();
        String userId = body(mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), businessId, staffEmail, "STAFF")))
                .andReturn()).get("userId").asString();
        String code = issueCode(token, userId, businessId);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON)
                    .content(activation(staffEmail, "00000-0000" + i))).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON).content(activation(staffEmail, code)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ACTIVATION_CODE_INVALID"));
    }

    @Test
    void provisioningIsIdempotentAndRejectsMismatchedReuse() throws Exception {
        UUID businessId = registerOwner(uniqueEmail())[1];
        String token = provisioningToken();
        UUID op = UUID.randomUUID();
        String email = uniqueEmail();
        String first = body(mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(op, businessId, email, "STAFF"))).andReturn()).get("userId").asString();
        mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(op, businessId, email, "STAFF")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(first));
        mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(op, businessId, email, "MANAGER")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_MISMATCH"));
        mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), businessId, email, "STAFF")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GRANT_ALREADY_EXISTS"));
    }

    @Test
    void pendingStaffIdentityCannotBeTakenOverThroughOwnerRegistration() throws Exception {
        UUID businessId = registerOwner(uniqueEmail())[1];
        String staffEmail = uniqueEmail();
        mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + provisioningToken())
                .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), businessId, staffEmail, "STAFF")));
        mvc.perform(post("/api/v1/auth/owner-registrations").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\":\"Attacker\",\"email\":\"" + staffEmail + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"));
    }

    @Test
    void multiBusinessStaffSelectsAnAuthorizedBusinessOnly() throws Exception {
        String staffEmail = uniqueEmail();
        UUID[] owner = registerOwner(staffEmail);
        UUID secondBusiness = registerOwner(uniqueEmail())[1];
        mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + provisioningToken())
                        .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), secondBusiness, staffEmail, "MANAGER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.identityStatus").value("ACTIVE"));

        MvcResult login = login(staffEmail, PASSWORD);
        JsonNode unscoped = body(login);
        assertThat(unscoped.get("requiresBusinessSelection").asBoolean()).isTrue();
        assertThat(unscoped.get("role").isNull()).isTrue();
        assertThat(unscoped.get("memberships").size()).isEqualTo(2);
        String accessToken = unscoped.get("accessToken").asString();
        var cookie = refreshCookie(login, "__Secure-gl_rt_staff");

        // Unauthorized business → 403, never trusted.
        mvc.perform(post("/api/v1/auth/session/active-business").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BUSINESS_ACCESS_DENIED"));

        mvc.perform(post("/api/v1/auth/session/active-business").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessId\":\"" + secondBusiness + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeBusinessId").value(secondBusiness.toString()))
                .andExpect(jsonPath("$.role").value("MANAGER"));
        assertThat(owner[1]).isNotEqualTo(secondBusiness);
    }

    @Test
    void customersCannotSelectABusiness() throws Exception {
        mvc.perform(post("/api/v1/auth/session/active-business").header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAccessToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    @Test
    void suspendingAGrantRevokesSessionsAndOwnerGrantIsImmutable() throws Exception {
        UUID[] owner = registerOwner(uniqueEmail());
        String staffEmail = uniqueEmail();
        String token = provisioningToken();
        String userId = body(mvc.perform(post("/internal/v1/staff-provisionings").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(staffProvisioning(UUID.randomUUID(), owner[1], staffEmail, "STAFF")))
                .andReturn()).get("userId").asString();
        mvc.perform(post("/api/v1/auth/staff-activations").contentType(MediaType.APPLICATION_JSON)
                .content(activation(staffEmail, issueCode(token, userId, owner[1])))).andExpect(status().isNoContent());
        MvcResult login = login(staffEmail, PASSWORD);
        JsonNode tokens = body(login);

        mvc.perform(get("/internal/v1/grants").param("businessId", owner[1].toString()).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(put("/internal/v1/grants/" + userId + "/" + owner[1]).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operationId\":\"" + UUID.randomUUID() + "\",\"role\":\"STAFF\",\"status\":\"SUSPENDED\",\"expectedVersion\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUSPENDED")).andExpect(jsonPath("$.version").value(2));

        mvc.perform(post("/api/v1/auth/refresh").cookie(refreshCookie(login, "__Secure-gl_rt_staff")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", tokens.get("csrfToken").asString()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        mvc.perform(put("/internal/v1/grants/" + owner[0] + "/" + owner[1]).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operationId\":\"" + UUID.randomUUID() + "\",\"role\":\"STAFF\",\"status\":\"SUSPENDED\",\"expectedVersion\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_GRANT_IMMUTABLE"));
    }

    @Test
    void repeatedFailedLoginsLockTheAccountWithAGenericError() throws Exception {
        String email = uniqueEmail();
        registerOwner(email);
        for (int i = 0; i < 5; i++) {
            assertThat(login(email, "wrong-password-" + i).getResponse().getStatus()).isEqualTo(401);
        }
        MvcResult locked = login(email, PASSWORD);
        assertThat(locked.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(locked).get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(login("nobody-" + UUID.randomUUID() + "@example.com", PASSWORD).getResponse().getStatus()).isEqualTo(401);
    }

    private String customerAccessToken() throws Exception {
        String mobile = "+9198" + String.format("%08d", (long) (Math.random() * 100_000_000));
        String requestId = body(mvc.perform(post("/api/v1/auth/customer/otp/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"mobileNumber\":\"" + mobile + "\"}")).andReturn()).get("otpRequestId").asString();
        return body(mvc.perform(post("/api/v1/auth/customer/otp/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"otpRequestId\":\"" + requestId + "\",\"mobileNumber\":\"" + mobile + "\",\"otp\":\"123456\"}")).andReturn())
                .get("accessToken").asString();
    }

    private String issueCode(String token, String userId, UUID businessId) throws Exception {
        return body(mvc.perform(post("/internal/v1/staff/" + userId + "/activation-codes").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"businessId\":\"" + businessId + "\"}"))
                .andExpect(status().isOk()).andReturn()).get("activationCode").asString();
    }

    private static String staffProvisioning(UUID op, UUID businessId, String email, String role) {
        return "{\"operationId\":\"" + op + "\",\"businessId\":\"" + businessId + "\",\"businessLabel\":\"Cafe\",\"email\":\""
                + email + "\",\"displayName\":\"Ravi\",\"role\":\"" + role + "\"}";
    }

    private static String activation(String email, String code) {
        return "{\"email\":\"" + email + "\",\"activationCode\":\"" + code + "\",\"password\":\"" + PASSWORD + "\"}";
    }
}
