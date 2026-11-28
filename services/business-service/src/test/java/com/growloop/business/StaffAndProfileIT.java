package com.growloop.business;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** Staff directory, role rules (ADR-011 §3), tenant isolation and profile/ETag behaviour. */
class StaffAndProfileIT extends BusinessIntegrationTest {

    @Test
    void ownerAddsStaffWhoBecomesActiveAfterActivation() throws Exception {
        UUID[] biz = activeBusiness("Staff Cafe");
        String owner = StubIdentity.staffToken(biz[1], biz[0], "OWNER");
        JsonNode added = addStaff(owner, "barista-" + UUID.randomUUID() + "@example.com", "STAFF", 202);
        assertThat(added.get("status").asString()).isEqualTo("PENDING_ACTIVATION");
        String staffId = added.get("staffId").asString();
        String userId = added.get("userId").asString();

        mvc.perform(post("/api/v1/staff/" + staffId + "/activation-code").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.activationCode").value("K7Q2M-9XPLW"));

        StubIdentity.grantIdentityStatus.put(userId, "ACTIVE"); // the staff member activated in Identity
        mvc.perform(get("/api/v1/staff/" + staffId).header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(post("/api/v1/staff/" + staffId + "/activation-code").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_NOT_PENDING_ACTIVATION"));
    }

    @Test
    void roleRulesAreEnforcedByTheService() throws Exception {
        UUID[] biz = activeBusiness("Roles Cafe");
        String owner = StubIdentity.staffToken(biz[1], biz[0], "OWNER");
        String manager = StubIdentity.staffToken(UUID.randomUUID(), biz[0], "MANAGER");
        String staff = StubIdentity.staffToken(UUID.randomUUID(), biz[0], "STAFF");

        addStaff(staff, "x-" + UUID.randomUUID() + "@example.com", "STAFF", 403);
        addStaff(manager, "m-" + UUID.randomUUID() + "@example.com", "MANAGER", 403);
        JsonNode staffMember = addStaff(manager, "s-" + UUID.randomUUID() + "@example.com", "STAFF", 202);
        mvc.perform(get("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + staff)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager)).andExpect(status().isOk());

        // Only the owner changes roles; the owner cannot be suspended.
        String id = staffMember.get("staffId").asString();
        mvc.perform(patch("/api/v1/staff/" + id + "/role").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager)
                        .header(HttpHeaders.IF_MATCH, "\"" + staffMember.get("version").asLong() + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MANAGER\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/staff/" + id + "/role").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner)
                        .header(HttpHeaders.IF_MATCH, "\"" + staffMember.get("version").asLong() + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MANAGER\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.role").value("MANAGER")).andExpect(jsonPath("$.rolePending").isEmpty());
        String ownerStaffId = jdbc.queryForObject("select id::text from staff_directory where business_id = ? and role = 'OWNER'",
                String.class, biz[0]);
        mvc.perform(post("/api/v1/staff/" + ownerStaffId + "/suspend").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_CANNOT_BE_SUSPENDED"));
        mvc.perform(post("/api/v1/staff/" + id + "/suspend").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("SUSPENDED"));
        mvc.perform(post("/api/v1/staff/" + id + "/reactivate").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner))
                .andExpect(status().isAccepted());
    }

    @Test
    void staffAddIsIdempotentAndDuplicatesAreRejected() throws Exception {
        UUID[] biz = activeBusiness("Idem Cafe");
        String owner = StubIdentity.staffToken(biz[1], biz[0], "OWNER");
        String email = "dup-" + UUID.randomUUID() + "@example.com";
        String key = key();
        String body = "{\"email\":\"" + email + "\",\"displayName\":\"Dup\",\"role\":\"STAFF\"}";
        String first = body(mvc.perform(post("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted()).andReturn()).get("staffId").asString();
        mvc.perform(post("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.staffId").value(first));
        mvc.perform(post("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_ALREADY_EXISTS"));
    }

    @Test
    void provisioningOutageIsRecoveredByTheWorker() throws Exception {
        UUID[] biz = activeBusiness("Outage Staff Cafe");
        String owner = StubIdentity.staffToken(biz[1], biz[0], "OWNER");
        StubIdentity.provisionMode = "UNAVAILABLE";
        try {
            JsonNode added = addStaff(owner, "o-" + UUID.randomUUID() + "@example.com", "STAFF", 202);
            assertThat(added.get("status").asString()).isEqualTo("PENDING_PROVISIONING");
            StubIdentity.provisionMode = "OK";
            jdbc.update("update identity_operations set next_attempt_at = now() where staff_id = ?::uuid", added.get("staffId").asString());
            waitUntil(() -> "PENDING_ACTIVATION".equals(jdbc.queryForObject("select status from staff_directory where id = ?::uuid",
                    String.class, added.get("staffId").asString())), 10_000);
        } finally {
            StubIdentity.provisionMode = "OK";
        }
    }

    @Test
    void tenantIsolation() throws Exception {
        UUID[] a = activeBusiness("Tenant A");
        UUID[] b = activeBusiness("Tenant B");
        String ownerA = StubIdentity.staffToken(a[1], a[0], "OWNER");
        String ownerB = StubIdentity.staffToken(b[1], b[0], "OWNER");
        String staffOfA = addStaff(ownerA, "a-" + UUID.randomUUID() + "@example.com", "STAFF", 202).get("staffId").asString();

        mvc.perform(get("/api/v1/staff/" + staffOfA).header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/staff/" + staffOfA + "/suspend").header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB))
                .andExpect(status().isNotFound());
        JsonNode list = body(mvc.perform(get("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB)).andReturn());
        list.get("items").forEach(item -> assertThat(item.get("staffId").asString()).isNotEqualTo(staffOfA));
        mvc.perform(get("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB))
                .andExpect(jsonPath("$.businessId").value(b[0].toString()));

        // Tokens without a business scope, customer tokens and missing tokens are rejected.
        mvc.perform(get("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + StubIdentity.staffToken(a[1], null, null)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + StubIdentity.customerToken(UUID.randomUUID())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/businesses/me")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void profileUpdatesUseEtagsAndRespectRoles() throws Exception {
        UUID[] biz = activeBusiness("Profile Cafe");
        String owner = StubIdentity.staffToken(biz[1], biz[0], "OWNER");
        String manager = StubIdentity.staffToken(UUID.randomUUID(), biz[0], "MANAGER");
        String staff = StubIdentity.staffToken(UUID.randomUUID(), biz[0], "STAFF");
        String etag = mvc.perform(get("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + staff))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        String update = "{\"name\":\"Profile Cafe Renamed\",\"description\":\"Nice\",\"phone\":\"+918041234567\",\"address\":{\"line1\":\"12 Road\",\"city\":\"Bengaluru\",\"country\":\"IN\"}}";

        mvc.perform(put("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + staff).header(HttpHeaders.IF_MATCH, etag)
                .contentType(MediaType.APPLICATION_JSON).content(update)).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager).header(HttpHeaders.IF_MATCH, "\"999\"")
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.code").value("PRECONDITION_FAILED"));
        String newEtag = mvc.perform(put("/api/v1/businesses/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager).header(HttpHeaders.IF_MATCH, etag)
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Profile Cafe Renamed"))
                .andExpect(jsonPath("$.address.city").value("Bengaluru")).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(newEtag).isNotEqualTo(etag);
        waitUntil(() -> StubIdentity.labelCalls.stream().anyMatch(c -> c.contains("Profile Cafe Renamed")), 70_000);

        mvc.perform(patch("/api/v1/businesses/me/join-slug").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager).header(HttpHeaders.IF_MATCH, newEtag)
                .contentType(MediaType.APPLICATION_JSON).content("{\"joinSlug\":\"profile-cafe-new\"}")).andExpect(status().isForbidden());
        String slugEtag = mvc.perform(patch("/api/v1/businesses/me/join-slug").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header(HttpHeaders.IF_MATCH, newEtag)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"joinSlug\":\"profile-cafe-new\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        mvc.perform(get("/api/v1/businesses/me/qr").header(HttpHeaders.AUTHORIZATION, "Bearer " + staff))
                .andExpect(jsonPath("$.joinUrl").value("http://localhost:5174/join/profile-cafe-new"));

        activeBusiness("Taken Slug");
        mvc.perform(patch("/api/v1/businesses/me/join-slug").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header(HttpHeaders.IF_MATCH, slugEtag)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"joinSlug\":\"taken-slug\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOIN_SLUG_TAKEN"));

        mvc.perform(patch("/api/v1/businesses/me/status").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner).header(HttpHeaders.IF_MATCH, slugEtag)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"INACTIVE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INACTIVE"));
        mvc.perform(get("/api/v1/businesses/public/profile-cafe-new")).andExpect(status().isNotFound());
    }

    private JsonNode addStaff(String token, String email, String role, int expectedStatus) throws Exception {
        var result = mvc.perform(post("/api/v1/staff").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\",\"displayName\":\"Ravi\",\"role\":\"" + role + "\"}"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
        return body(result);
    }
}
