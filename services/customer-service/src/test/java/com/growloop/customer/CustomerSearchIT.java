package com.growloop.customer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

/** Phase 3 business-user customer search and details: full vs limited views, STAFF limits, tenant isolation. */
@SpringBootTest(properties = {"growloop.customer.service-client-secret=test", "growloop.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
class CustomerSearchIT {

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

    @Test
    void ownerAndManagerSeeTheFullView() throws Exception {
        UUID rahul = customer(business, "Rahul Sharma", "+919876543210", "rahul@example.com", "ACTIVE", true);
        for (String token : List.of(owner, manager)) {
            JsonNode c = ok(token, "/api/v1/customers/" + rahul);
            assertThat(c.get("view").asString()).isEqualTo("FULL");
            assertThat(c.get("fullName").asString()).isEqualTo("Rahul Sharma");
            assertThat(c.get("mobileNumber").asString()).isEqualTo("+919876543210");
            assertThat(c.get("email").asString()).isEqualTo("rahul@example.com");
            assertThat(c.get("membershipStatus").asString()).isEqualTo("ACTIVE");
            assertThat(c.get("marketingConsent").asBoolean()).isTrue();
            // Phase 3 D3: present but null until the Phase 4 summary projection.
            assertThat(c.has("totalPurchases") && c.get("totalPurchases").isNull()).isTrue();
            assertThat(c.has("loyaltyBalance") && c.get("loyaltyBalance").isNull()).isTrue();
        }
        JsonNode list = ok(owner, "/api/v1/customers");
        assertThat(list.get("totalElements").asInt()).isEqualTo(1);
        assertThat(list.get("items").get(0).get("view").asString()).isEqualTo("FULL");
    }

    @Test
    void staffGetTheLimitedViewOnlyAndMustSearch() throws Exception {
        UUID rahul = customer(business, "Rahul Sharma", "+919876543210", "rahul@example.com", "ACTIVE", true);
        MvcResult browse = get(staff, "/api/v1/customers");
        assertThat(browse.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(browse).get("code").asString()).isEqualTo("SEARCH_TERM_TOO_SHORT");
        assertThat(body(get(staff, "/api/v1/customers?q=ra")).get("code").asString()).isEqualTo("SEARCH_TERM_TOO_SHORT");

        JsonNode found = ok(staff, "/api/v1/customers?q=rah");
        assertThat(found.get("totalElements").asInt()).isEqualTo(1);
        JsonNode item = found.get("items").get(0);
        assertThat(item.get("view").asString()).isEqualTo("LIMITED");
        assertThat(item.get("mobileNumberMasked").asString()).isEqualTo("*********3210");
        String raw = get(staff, "/api/v1/customers/" + rahul).getResponse().getContentAsString();
        assertThat(raw).contains("LIMITED").doesNotContain("+919876543210", "rahul@example.com", "dateOfBirth", "marketingConsent");
    }

    @Test
    void searchMatchesNamePhoneDigitsAndCustomerId() throws Exception {
        UUID priya = customer(business, "Priya Nair", "+919811122233", null, "ACTIVE", false);
        customer(business, "Arjun Mehta", "+919800000001", null, "ACTIVE", false);
        assertThat(names(ok(staff, "/api/v1/customers?q=PRIYA"))).containsExactly("Priya Nair");
        assertThat(names(ok(staff, "/api/v1/customers?q=1112"))).containsExactly("Priya Nair");
        assertThat(names(ok(staff, "/api/v1/customers?q=98111-22233"))).containsExactly("Priya Nair");
        assertThat(names(ok(staff, "/api/v1/customers?q=" + priya))).containsExactly("Priya Nair");
        customer(business, "100% Arabica Fan", "+919877766655", null, "ACTIVE", false);
        // "%" (sent encoded as %25) is a literal character, not a LIKE wildcard that would match everyone.
        assertThat(names(ok(owner, "/api/v1/customers?q=%"))).containsExactly("100% Arabica Fan");
        assertThat(names(ok(owner, "/api/v1/customers?sort=fullName,asc"))).containsExactly("100% Arabica Fan", "Arjun Mehta", "Priya Nair");
        assertThat(names(ok(owner, "/api/v1/customers?sort=fullName,desc&size=1"))).containsExactly("Priya Nair");
    }

    @Test
    void idsLookupReturnsOnlyThisCafesCustomers() throws Exception {
        UUID mine = customer(business, "Kavya Rao", "+919822233344", null, "ACTIVE", false);
        UUID theirs = customer(UUID.randomUUID(), "Other Cafe Customer", "+919833344455", null, "ACTIVE", false);
        JsonNode r = ok(staff, "/api/v1/customers?ids=" + mine + "," + theirs);
        assertThat(names(r)).containsExactly("Kavya Rao");
    }

    @Test
    void customersOfOtherCafesAreInvisible() throws Exception {
        UUID theirs = customer(UUID.randomUUID(), "Hidden Person", "+919844455566", null, "ACTIVE", false);
        MvcResult r = get(owner, "/api/v1/customers/" + theirs);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(r).get("code").asString()).isEqualTo("CUSTOMER_NOT_FOUND");
        assertThat(ok(owner, "/api/v1/customers?q=Hidden").get("totalElements").asInt()).isZero();
        assertThat(ok(owner, "/api/v1/customers?businessId=" + UUID.randomUUID()).get("totalElements").asInt()).isZero();
    }

    @Test
    void ownersMayFilterByStatusAndStaffOnlySeeActiveMembers() throws Exception {
        UUID left = customer(business, "Former Member", "+919855566677", null, "LEFT", false);
        assertThat(ok(owner, "/api/v1/customers").get("totalElements").asInt()).isZero();
        assertThat(names(ok(owner, "/api/v1/customers?status=LEFT"))).containsExactly("Former Member");
        assertThat(ok(staff, "/api/v1/customers?q=Former&status=LEFT").get("totalElements").asInt()).isZero();
        assertThat(get(staff, "/api/v1/customers/" + left).getResponse().getStatus()).isEqualTo(404);
        assertThat(get(owner, "/api/v1/customers/" + left).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void customerTokensAndStaffWithoutABusinessAreDenied() throws Exception {
        assertThat(get(Stubs.customerToken(UUID.randomUUID()), "/api/v1/customers").getResponse().getStatus()).isEqualTo(403);
        assertThat(get(Stubs.customerToken(UUID.randomUUID()), "/api/v1/customers/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/customers")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void invalidQueriesAre400() throws Exception {
        for (String q : List.of("size=0", "size=101", "page=-1", "sort=mobileNumber,asc", "status=GONE", "ids=not-a-uuid")) {
            MvcResult r = get(owner, "/api/v1/customers?" + q);
            assertThat(r.getResponse().getStatus()).as(q).isEqualTo(400);
        }
    }

    private UUID customer(UUID businessId, String name, String mobile, String email, String status, boolean marketing) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into customers (id, full_name, mobile_number, email, created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                id, name, mobile, email, now, now);
        jdbc.update("""
                insert into customer_memberships (id, customer_id, business_id, status, membership_version, joined_at, updated_at)
                values (?, ?, ?, ?, 1, ?, ?)""", UUID.randomUUID(), id, businessId, status, now, now);
        jdbc.update("insert into communication_preferences (customer_id, marketing_consent, updated_at) values (?, ?, ?)", id, marketing, now);
        return id;
    }

    private MvcResult get(String token, String path) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
    }

    private JsonNode ok(String token, String path) throws Exception {
        MvcResult r = get(token, path);
        assertThat(r.getResponse().getStatus()).as(path + " " + r.getResponse().getContentAsString()).isEqualTo(200);
        return body(r);
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        page.get("items").forEach(i -> names.add(i.get("fullName").asString()));
        return names;
    }
}
