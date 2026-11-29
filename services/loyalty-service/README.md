# loyalty-service

**Owner:** Person B · **Port:** 8085 · **Database:** `loyalty_db` (user `loyalty_svc`, owned exclusively) · **Package:** `com.growloop.loyalty`

## Responsibility
Loyalty programs with immutable versions, stamp/points rules, append-only ledger, accounts, holds (hold/consume/release internal API), balance events, customer-link projection.

Binding decisions: ADR-007, ADR-008, ADR-010. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Contracts: `contracts/loyalty/openapi.yaml`, `contracts/loyalty/README.md` (event consumption and recovery), `contracts/events/loyalty/` (decisions L1–L12).

## Phase 4 status (loyalty engine)
- **Programs:**
  - draft → active ⇄ inactive; one ACTIVE program and one ever-activated program per café;
  - immutable versions: a draft is edited in place; once activated, every change is a new version effective now, guarded by a database trigger;
  - a status history so each purchase is evaluated with the status, version and window in force at its `purchasedAt`;
  - a server-side preview.
- **Rules (`EarningRules`):**
  - eligible when `amount ≥ minimum`;
  - stamps: 1 per eligible purchase;
  - points: `floor(amount ÷ step) × perStep`;
  - an award of 0 creates no entry.
- **Consumer (`PurchaseEventConsumer`, group `loyalty-service-v1`):** strict validation (poison goes to the DLT).
  - **One transaction:** the inbox row, the purchase outcome, the ledger entry, the balance and the outbox event commit together.
  - **Retries:** a missing customer link is transient (retry, then DLT).
  - **Reversal:** exactly `−EARN.delta`.
  - **Out of order:** a cancellation that arrives first is remembered, so the purchase never earns.
- **Ledger:** append-only.
  - A trigger forbids updates and deletes, and `UPDATE`/`DELETE`/`TRUNCATE` are revoked from the service role.
  - Unique constraints allow one EARN and one REVERSAL per purchase, and `(account, sequence)` is unique.
  - Balances change only through `LedgerService` in the same transaction.
- **Events:** `LoyaltyAwarded` / `LoyaltyReversed` / `LoyaltyAdjusted` v1 on `growloop.loyalty.events.v1` (key customerId) via the outbox.
- **API:** programs, the active program, accounts, the customer ledger, business activity, summary, adjustments (Idempotency-Key), and the customer's own balance, progress and history.
- **Operations:**
  - metrics at `/actuator/metrics` on this port only (`growloop.loyalty.events`, `growloop.loyalty.dead_letters`, `growloop.loyalty.reconciliation.mismatches`, Kafka lag);
  - an hourly and startup **reconciliation** that reports mismatches and never repairs them; corrections are ADJUSTMENT entries;
  - `make loyalty-events`, `make loyalty-dead-letters`.
- **Not here:** redemption holds and `LoyaltyRedeemed` (Phase 5, L2). `heldBalance` is 0 until then.

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 2 addition (approved Q1)
Customer-link projection only:
- consumes `growloop.customer.events.v1` (group `loyalty-service-v1`);
- inbox table `processed_events`, so duplicate deliveries are skipped;
- `customer_business_links`, an ID-only projection that ignores stale `membershipVersion`s;
- poison messages go to `growloop.customer.events.v1.dlt`.

Phase 4 replaced the deny-all API with the loyalty endpoints above.

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8085`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/loyalty_db`) |
| `DATABASE_USERNAME` | DB user (default `loyalty_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers (default `localhost:9092`); consumer group `loyalty-service-v1` |
| `JWT_ISSUER` | Expected token issuer, **required** (Phase 4) |
| `IDENTITY_JWKS_URI` | Identity public keys (default `http://localhost:8081/.well-known/jwks.json`) |
| `LOYALTY_RECONCILIATION_CRON` | Ledger/balance check schedule (default hourly, `0 0 * * * *`) |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-loyalty                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8085/actuator/health/readiness
./mvnw -pl services/loyalty-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `loyalty_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
