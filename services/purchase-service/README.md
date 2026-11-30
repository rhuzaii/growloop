# purchase-service

**Owner:** Person B · **Port:** 8084 · **Database:** `purchase_db` (user `purchase_svc`, owned exclusively) · **Package:** `com.growloop.purchase`

## Responsibility
Manual purchase recording, items, cancellation, Idempotency-Key enforcement, PurchaseCreated/PurchaseCancelled via outbox, customer-link projection.

Binding decisions: ADR-006, ADR-010, ADR-011. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Contract: `contracts/purchase/openapi.yaml`; events `contracts/events/purchase/` (Phase 3, decisions D1–D9).

## Phase 3 status (purchase management)
- **API, through the Gateway:**
  - `POST /api/v1/purchases`: OWNER, MANAGER, STAFF; Idempotency-Key required.
  - `GET /api/v1/purchases`: OWNER/MANAGER see all purchases; STAFF see today's (Asia/Kolkata) or one customer's.
  - `GET /api/v1/purchases/{id}`: same business, or the customer who made it.
  - `POST /api/v1/purchases/{id}/cancel`: OWNER, MANAGER; reason code required.
  - `GET /api/v1/customers/me/purchases`: the customer's own history.
- **Tenant scope:** the business comes only from the token's `business_id`. A body with `businessId` (or any unknown field) is `400`. Another café's purchase is `404`.
- **Customer check:** uses only the local `customer_business_links` projection. A missing link is the retryable `409 CUSTOMER_LINK_PENDING` (`Retry-After: 2`); a non-ACTIVE link is `422`.
- **Money:** INR only, two decimals, never rounded, `0 < amount ≤ PURCHASE_MAX_AMOUNT`, and items must add up exactly (ADR-010 §1).
- **Idempotency:** `idempotency_records` are scoped by business and route and kept 24 hours.
  - A PostgreSQL advisory lock gives `409 IDEMPOTENCY_KEY_IN_PROGRESS` while a request with the same key is running.
  - The same key and body replays the stored response with `Idempotent-Replayed: true`; a different body is `422`.
- **Cancellation:** `COMPLETED → CANCELLED`, one way. The row is locked, so concurrent cancellations succeed once. The original row is kept; purchases and items have a no-delete trigger.
- **Events:** `PurchaseCreated` / `PurchaseCancelled` v1 on `growloop.purchase.events.v1`, key = customerId.
  - Written to `outbox_events` in the same transaction, then published by the relay with retry and backoff; `FAILED` after 10 attempts.
  - The topic and its DLT are created by this service.
  - Payloads carry IDs, amounts and statuses only.
- **Audit:** append-only `audit_log` (`PURCHASE_CREATED`, `PURCHASE_CANCELLED`).
- **Summary (Phase 8, ADR-011 §8):** `GET /api/v1/purchases/summary` — OWNER and MANAGER (FULL), STAFF (LIMITED: own purchases, today only). Windows: today, 7 and 30 business calendar days; COMPLETED count and total, CANCELLED reported separately.
- **Not here:** no loyalty calculation (Phase 4).

## Phase 8 addition (customer erasure, ADR-012)
- Consumes `CustomerMembershipStatusChanged`: an `ERASED` link blocks new purchases (`422 CUSTOMER_MEMBERSHIP_NOT_ACTIVE`); an older version never reactivates it.
- Consumes `CustomerErasureRequested`: Purchase holds no personal data (IDs, amounts and statuses), so it keeps every row and confirms through its outbox on `growloop.privacy.erasure-confirmations.v1`. Nothing is changed or deleted.

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 2 addition (approved Q1)
Customer-link projection only:
- consumes `growloop.customer.events.v1` (group `purchase-service-v1`);
- inbox table `processed_events`, so duplicate deliveries are skipped;
- `customer_business_links`, an ID-only projection that ignores stale `membershipVersion`s;
- poison messages go to `growloop.customer.events.v1.dlt`.

Phase 3 replaced the deny-all API with the purchase endpoints above.

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8084`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/purchase_db`) |
| `DATABASE_USERNAME` | DB user (default `purchase_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers (default `localhost:9092`); consumer group `purchase-service-v1` |
| `JWT_ISSUER` | Expected token issuer, **required** (Phase 3) |
| `IDENTITY_JWKS_URI` | Identity public keys (default `http://localhost:8081/.well-known/jwks.json`) |
| `PURCHASE_MAX_AMOUNT` | Largest accepted purchase in INR (default `1000000.00`) |
| `PURCHASE_BUSINESS_TIME_ZONE` | Calendar for STAFF "today" and the summary windows (default `Asia/Kolkata`) |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-purchase                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8084/actuator/health/readiness
./mvnw -pl services/purchase-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `purchase_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
