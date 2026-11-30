# customer-service

**Owner:** Person B · **Port:** 8083 · **Database:** `customer_db` (user `customer_svc`, owned exclusively) · **Package:** `com.growloop.customer`

## Responsibility
Customer profile (customerId = Identity sub), customer-business memberships, consents and preferences, CustomerRegistered/membership/erasure events via outbox, erasure coordination, customer summary projection.

Binding decisions: ADR-003, ADR-006, ADR-011, ADR-012. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/customer/openapi.yaml`) is written at the start of Phase 2 (OI-5).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 8 addition (customer erasure, ADR-012)
- **Coordinator.** `POST /api/v1/customers/me/erasure-requests` (customer token, `{confirm: true}`) and `GET .../{id}`.
  - Needs a recent sign-in: the token `auth_time` must be within `CUSTOMER_REAUTH_WINDOW` (default 10 minutes), otherwise `403 REAUTHENTICATION_REQUIRED`.
  - One transaction: the request row, the profile anonymized (name becomes "Deleted customer"; mobile number, email and date of birth cleared; preferences deleted; consent history kept), every membership set to `ERASED`, and `CustomerMembershipStatusChanged` plus `CustomerErasureRequested` written to the outbox.
  - One request per customer: repeating it returns the same request and sends nothing again.
- **Completion.** `erasure_requests` is `REQUESTED` until identity, purchase, loyalty, rewards and engagement have each confirmed on `growloop.privacy.erasure-confirmations.v1` (group `customer-service-erasure-v1`), then `COMPLETED`. Repeated confirmations change nothing; unknown requests, wrong customers and unknown services go to the DLT.
- **Stall alert.** An hourly job logs a warning and counts `growloop.customer.erasure.stalled` once for each request still unconfirmed after `CUSTOMER_ERASURE_STALL_AFTER` (default 7 days).
- This service creates the confirmation topic and its DLT at startup. Retention of ledger, purchase, redemption and audit rows stays indefinite (OI-2 default); there is no purge job.

## Phase 8 addition (dashboard summary, ADR-011 §8)

- `GET /api/v1/customers/summary`: OWNER and MANAGER only (`403` for STAFF). `totalCustomers` is the number of ACTIVE memberships of the token's business; `newLast7Days` and `newLast30Days` count those that joined in the window (business calendar days, including today).
- Built only from this service's own `customer_memberships`; no other service is called. Calendar: `CUSTOMER_BUSINESS_TIME_ZONE` (default `Asia/Kolkata`).

## Phase 4 addition (customer summary projection, L3)
- Consumes `growloop.purchase.events.v1` and `growloop.loyalty.events.v1` (group `customer-service-v1`), with the inbox in `processed_events` and poison messages sent to `<topic>.dlt`.
- Maintains `customer_business_summaries`:
  - total non-cancelled purchases and the last purchase time;
  - loyalty type and balance, applied only when `accountSequence` is newer than the stored one.
- Search and detail now return these fields. They are non-authoritative; detail screens call Loyalty.

## Phase 3 addition (business-user search)
- `GET /api/v1/customers` and `GET /api/v1/customers/{customerId}` for OWNER, MANAGER and STAFF of the token's business.
- **Owners and managers** get the FULL view and can browse.
- **Staff** get the LIMITED view (number masked to the last four digits) and must search with at least 3 characters (`400 SEARCH_TERM_TOO_SHORT`).
- **Search** matches the name, phone digits or customer ID. `ids=` (up to 100) lets the Business Portal show names next to purchases.
- **Isolation:** only customers with a membership in that business are visible; others are `404 CUSTOMER_NOT_FOUND`.
- **Summary fields** (`totalPurchases`, `lastPurchaseAt`, `loyaltyType`, `loyaltyBalance`) come from the Phase 4 summary projection; they are `null` until the first event for that membership.

## Phase 2 status
**Phase 2: implemented.** Authenticated registration (customerId = token `sub`), verified mobile number from Identity (OI-1, never from the client), join by slug through Business's public lookup, idempotent memberships, consents and preferences, profile updates (merge semantics), `CustomerRegistered` through the transactional outbox to `growloop.customer.events.v1` (topic + DLT owned and created here). Flyway `V1__customer_schema.sql`. Tests: `CustomerRegistrationIT` (real Kafka + PostgreSQL).

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8083`) |
| `CUSTOMER_BUSINESS_TIME_ZONE` | Calendar for the summary windows (default `Asia/Kolkata`) |
| `CUSTOMER_REAUTH_WINDOW` | How recent the sign-in must be to request erasure (default `10m`) |
| `CUSTOMER_ERASURE_STALL_AFTER` | Age after which an unconfirmed erasure request raises an alert (default `7d`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/customer_db`) |
| `DATABASE_USERNAME` | DB user (default `customer_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers (default `localhost:9092`); consumer group `customer-service-v1` |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-customer                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8083/actuator/health/readiness
./mvnw -pl services/customer-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `customer_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
