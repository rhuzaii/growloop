# rewards-service

**Owner:** Person B · **Port:** 8086 · **Database:** `rewards_db` (user `rewards_svc`, owned exclusively) · **Package:** `com.growloop.rewards`

## Responsibility
Reward catalogue and eligibility, RewardUnlocked per reward, redemption state machine with recovery, codes and verification proofs, in-app reward notifications, loyalty balance and customer-link projections.

Binding decisions: ADR-007, ADR-008, ADR-009, ADR-013. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/rewards/openapi.yaml`) is written at the start of Phase 5 (OI-5).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 2 addition (approved Q1)
Customer-link projection only:
- consumes `growloop.customer.events.v1` (group `rewards-service-v1`);
- inbox table `processed_events`, so duplicate deliveries are skipped;
- `customer_business_links`, an ID-only projection that ignores stale `membershipVersion`s;
- poison messages go to `growloop.customer.events.v1.dlt`.

There is no business logic and no API yet: every API request is denied.

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8086`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/rewards_db`) |
| `DATABASE_USERNAME` | DB user (default `rewards_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers (default `localhost:9092`); consumer group `rewards-service-v1` |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-rewards                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8086/actuator/health/readiness
./mvnw -pl services/rewards-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `rewards_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
