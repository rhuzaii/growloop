# purchase-service

**Owner:** Person B · **Port:** 8084 · **Database:** `purchase_db` (user `purchase_svc`, owned exclusively) · **Package:** `com.growloop.purchase`

## Responsibility
Manual purchase recording, items, cancellation, Idempotency-Key enforcement, PurchaseCreated/PurchaseCancelled via outbox, customer-link projection.

Binding decisions: ADR-006, ADR-010, ADR-011. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/purchase/openapi.yaml`) is written at the start of Phase 3 (OI-5).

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

There is no business logic and no API yet: every API request is denied.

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
