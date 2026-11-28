package com.growloop.business;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** Durable owner-registration workflow (ADR-002 §3): completion, idempotency, compensation, recovery and STUCK. */
class RegistrationWorkflowIT extends BusinessIntegrationTest {

    @AfterEach
    void reset() {
        StubIdentity.activationMode = "OK";
    }

    @Test
    void registrationCompletesInlineAndIsIdempotent() throws Exception {
        String key = key();
        MvcResult first = register(key, "Coffee House Indiranagar");
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = body(first);
        assertThat(body.get("status").asString()).isEqualTo("COMPLETED");
        UUID businessId = UUID.fromString(body.get("businessId").asString());

        var row = jdbc.queryForMap("select business_code, join_slug, status from businesses where id = ?", businessId);
        assertThat((String) row.get("business_code")).matches("^CAF-\\d{5,}$");
        assertThat(row.get("join_slug")).isEqualTo("coffee-house-indiranagar");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("select count(*) from staff_directory where business_id = ? and role = 'OWNER' and email = 'owner@example.com'",
                Integer.class, businessId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select ticket_ciphertext from business_registrations where business_id = ?", String.class, businessId))
                .as("ticket wiped at terminal state").isNull();

        MvcResult repeat = register(key, "Coffee House Indiranagar");
        assertThat(repeat.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(repeat).get("registrationId").asString()).isEqualTo(body.get("registrationId").asString());
        mvc.perform(post("/api/v1/businesses/register").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"registrationTicket\":\"rt_other\",\"businessName\":\"Another\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        mvc.perform(get("/api/v1/businesses/public/coffee-house-indiranagar"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.businessId").value(businessId.toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.businessCode").doesNotExist());
    }

    @Test
    void idempotencyKeyIsRequired() throws Exception {
        mvc.perform(post("/api/v1/businesses/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"registrationTicket\":\"rt_x\",\"businessName\":\"Cafe\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    void identityOutageIsRecoveredByTheWorker() throws Exception {
        StubIdentity.activationMode = "UNAVAILABLE";
        MvcResult accepted = register(key(), "Outage Cafe");
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        UUID registrationId = UUID.fromString(body(accepted).get("registrationId").asString());
        mvc.perform(get("/api/v1/businesses/registrations/" + registrationId)).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        assertThat(jdbc.queryForObject("select status from businesses b join business_registrations r on r.business_id = b.id where r.id = ?",
                String.class, registrationId)).isEqualTo("PENDING_ACTIVATION");

        StubIdentity.activationMode = "OK";
        jdbc.update("update business_registrations set next_attempt_at = now() where id = ?", registrationId);
        waitUntil(() -> "COMPLETED".equals(state(registrationId)), 10_000);
        mvc.perform(get("/api/v1/businesses/registrations/" + registrationId))
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.businessId").isNotEmpty());
    }

    @Test
    void identityTimeoutIsTransientNotAFailure() throws Exception {
        StubIdentity.activationMode = "SLOW";
        MvcResult accepted = register(key(), "Slow Cafe");
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        UUID registrationId = UUID.fromString(body(accepted).get("registrationId").asString());
        assertThat(state(registrationId)).isEqualTo("PENDING_IDENTITY");
        assertThat(jdbc.queryForObject("select last_error_code from business_registrations where id = ?", String.class, registrationId))
                .isEqualTo("IDENTITY_UNREACHABLE");
    }

    @Test
    void definitiveRejectionCompensatesAndReleasesTheSlug() throws Exception {
        StubIdentity.activationMode = "REJECT_TICKET";
        MvcResult failed = register(key(), "Rejected Cafe");
        assertThat(failed.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(failed).get("code").asString()).isEqualTo("REGISTRATION_TICKET_INVALID");
        assertThat(jdbc.queryForObject("select count(*) from businesses where join_slug = 'rejected-cafe' and status = 'REGISTRATION_FAILED'",
                Integer.class)).isEqualTo(1);
        mvc.perform(get("/api/v1/businesses/public/rejected-cafe")).andExpect(status().isNotFound());

        StubIdentity.activationMode = "OK";
        MvcResult retry = register(key(), "Rejected Cafe");
        assertThat(retry.getResponse().getStatus()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select join_slug from businesses where id = ?", String.class,
                UUID.fromString(body(retry).get("businessId").asString()))).isEqualTo("rejected-cafe");
    }

    @Test
    void emailConflictIsReportedAs409() throws Exception {
        StubIdentity.activationMode = "REJECT_EMAIL";
        MvcResult failed = register(key(), "Email Cafe");
        assertThat(failed.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(failed).get("code").asString()).isEqualTo("EMAIL_ALREADY_REGISTERED");
    }

    @Test
    void repeatedTransientFailuresBecomeStuckButStayInProgressPublicly() throws Exception {
        StubIdentity.activationMode = "UNAVAILABLE";
        UUID registrationId = UUID.fromString(body(register(key(), "Stuck Cafe")).get("registrationId").asString());
        for (int i = 0; i < 4 && !"STUCK".equals(state(registrationId)); i++) {
            jdbc.update("update business_registrations set next_attempt_at = now() where id = ?", registrationId);
            int attempts = jdbc.queryForObject("select attempts from business_registrations where id = ?", Integer.class, registrationId);
            waitUntil(() -> jdbc.queryForObject("select attempts from business_registrations where id = ?", Integer.class, registrationId) > attempts
                    || "STUCK".equals(state(registrationId)), 10_000);
        }
        assertThat(state(registrationId)).isEqualTo("STUCK");
        mvc.perform(get("/api/v1/businesses/registrations/" + registrationId)).andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        // Hourly reconciliation retries STUCK registrations; activation is idempotent, so it can still complete.
        StubIdentity.activationMode = "OK";
        jdbc.update("update business_registrations set next_attempt_at = now() where id = ?", registrationId);
        waitUntil(() -> "COMPLETED".equals(state(registrationId)), 10_000);
    }

    @Test
    void concurrentDuplicateSubmissionsCreateOneRegistration() throws Exception {
        String key = key();
        Callable<String> submit = () -> body(register(key, "Parallel Cafe")).get("registrationId").asString();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<String>> results = pool.invokeAll(List.of(submit, submit, submit, submit));
            String first = results.getFirst().get();
            for (Future<String> f : results) {
                assertThat(f.get()).isEqualTo(first);
            }
        }
        assertThat(jdbc.queryForObject("select count(*) from business_registrations where idempotency_key = ?", Integer.class, key))
                .isEqualTo(1);
    }

    @Test
    void auditLogIsAppendOnly() throws Exception {
        activeBusiness("Audit Cafe");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("delete from audit_log"))
                .hasMessageContaining("append-only");
    }

    @Test
    void unknownRegistrationIs404() throws Exception {
        mvc.perform(get("/api/v1/businesses/registrations/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }
}
