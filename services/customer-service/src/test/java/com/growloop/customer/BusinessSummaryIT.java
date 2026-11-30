package com.growloop.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GET /api/v1/customers/summary (ADR-011 §8): counts from this service's own memberships, windows, roles and tenant isolation. */
@SpringBootTest(properties = {"growloop.customer.service-client-secret=test", "growloop.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
class BusinessSummaryIT {

    private static final String PATH = "/api/v1/customers/summary";
    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");
    private static final Duration MILLI = Duration.ofMillis(1);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(
            System.getProperty("growloop.postgres.image", "postgres:18.7-alpine")).withDatabaseName("customer_db");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.2.2");

    @DynamicPropertySource
    static void stubs(DynamicPropertyRegistry r) {
        r.add("growloop.customer.issuer", () -> Stubs.ISSUER);
        r.add("growloop.customer.jwks-uri", () -> Stubs.uri() + "/.well-known/jwks.json");
        r.add("growloop.customer.identity-internal-uri", Stubs::uri);
        r.add("growloop.customer.identity-token-uri", () -> Stubs.uri() + "/internal/v1/oauth/token");
        r.add("growloop.customer.business-public-uri", Stubs::uri);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;

    private final UUID business = UUID.randomUUID();
    private final String owner = Stubs.staffToken(UUID.randomUUID(), business, "OWNER");
    private final String manager = Stubs.staffToken(UUID.randomUUID(), business, "MANAGER");
    private final String staff = Stubs.staffToken(UUID.randomUUID(), business, "STAFF");

    private static Instant startOfDay(int daysFromToday) {
        return LocalDate.now(KOLKATA).plusDays(daysFromToday).atStartOfDay(KOLKATA).toInstant();
    }

    @Test
    void aBusinessWithoutCustomersGetsZeros() throws Exception {
        for (String token : new String[] {owner, manager}) {
            JsonNode s = ok(token);
            assertThat(s.get("timeZone").asString()).isEqualTo("Asia/Kolkata");
            assertThat(s.get("totalCustomers").asInt()).isZero();
            assertThat(s.get("newLast7Days").asInt()).isZero();
            assertThat(s.get("newLast30Days").asInt()).isZero();
        }
    }

    @Test
    void onlyActiveMembershipsAreCountedAndWindowsFollowCalendarDaysInKolkata() throws Exception {
        member(business, "ACTIVE", startOfDay(0));                       // today, first instant
        member(business, "ACTIVE", startOfDay(0).minus(MILLI));          // yesterday, last instant
        member(business, "ACTIVE", startOfDay(1).minus(MILLI));          // today, last instant
        member(business, "ACTIVE", startOfDay(1));                       // tomorrow: in no "new" window, still a customer
        member(business, "ACTIVE", startOfDay(-6));                      // day 7, first instant
        member(business, "ACTIVE", startOfDay(-6).minus(MILLI));         // just before day 7
        member(business, "ACTIVE", startOfDay(-29));                     // day 30, first instant
        member(business, "ACTIVE", startOfDay(-29).minus(MILLI));        // just before day 30
        for (String status : new String[] {"SUSPENDED", "LEFT", "ERASED"}) {
            member(business, status, startOfDay(0).plusSeconds(60));     // never counted, whatever their join date
        }

        JsonNode s = ok(owner);
        assertThat(s.get("totalCustomers").asInt()).isEqualTo(8);
        assertThat(s.get("newLast7Days").asInt()).isEqualTo(4);           // today x2, yesterday, day 7
        assertThat(s.get("newLast30Days").asInt()).isEqualTo(6);          // + just before day 7, day 30
    }

    @Test
    void aBusinessNeverCountsAnotherBusinessesCustomers() throws Exception {
        UUID other = UUID.randomUUID();
        member(business, "ACTIVE", startOfDay(0).plusSeconds(5));
        member(other, "ACTIVE", startOfDay(0).plusSeconds(5));
        member(other, "ACTIVE", startOfDay(0).plusSeconds(6));

        assertThat(ok(owner).get("totalCustomers").asInt()).isEqualTo(1);
        assertThat(ok(Stubs.staffToken(UUID.randomUUID(), other, "OWNER")).get("totalCustomers").asInt()).isEqualTo(2);
        // A client-supplied business is not an input: the query string is ignored and the token's business is used.
        MvcResult r = mvc.perform(get(PATH + "?businessId=" + other).header(HttpHeaders.AUTHORIZATION, "Bearer " + owner)).andReturn();
        assertThat(body(r).get("totalCustomers").asInt()).isEqualTo(1);
    }

    @Test
    void staffCustomersAnonymousAndUnscopedTokensAreRefused() throws Exception {
        assertThat(call(staff).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(Stubs.customerToken(UUID.randomUUID())).getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get(PATH)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(call("not-a-jwt").getResponse().getStatus()).isEqualTo(401);
    }

    private void member(UUID businessId, String status, Instant joinedAt) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into customers (id, full_name, mobile_number, created_at, updated_at) values (?, 'Test Customer', ?, ?, ?)", id,
                "+9198" + String.format("%08d", Math.abs(id.getLeastSignificantBits() % 100_000_000L)), now, now);
        jdbc.update("""
                insert into customer_memberships (id, customer_id, business_id, status, membership_version, joined_at, updated_at)
                values (?, ?, ?, ?, 1, ?, ?)""", UUID.randomUUID(), id, businessId, status, Timestamp.from(joinedAt), now);
    }

    private MvcResult call(String token) throws Exception {
        return mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
    }

    private JsonNode ok(String token) throws Exception {
        MvcResult r = call(token);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return body(r);
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
