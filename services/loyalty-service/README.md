# loyalty-service

**Owner:** Person B · **Port:** 8085 · **Database:** `loyalty_db` (user `loyalty_svc`, owned exclusively) · **Package:** `com.growloop.loyalty`

## Responsibility
Loyalty programs with immutable versions, stamp/points rules, append-only ledger, accounts, holds (hold/consume/release internal API), balance events, customer-link projection.

Binding decisions: ADR-007, ADR-008, ADR-010. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/loyalty/openapi.yaml`) is written at the start of Phase 4 (OI-5).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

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
