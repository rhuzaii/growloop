# identity-service

**Owner:** Person A · **Port:** 8081 · **Database:** `identity_db` (user `identity_svc`, owned exclusively) · **Package:** `com.growloop.identity`

## Responsibility
Login identities and credentials (owner/staff email+password, customer mobile OTP), authoritative role grants, active-business selection, RS256 access tokens + JWKS, rotating refresh sessions, service tokens. Leaf service: makes no outbound calls to other GrowLoop services.

Binding decisions: ADR-002, ADR-003, ADR-004, ADR-005. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/identity/openapi.yaml`) is written at the start of Phase 2 (OI-5).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Redis);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8081`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/identity_db`) |
| `DATABASE_USERNAME` | DB user (default `identity_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis connection (OTP state and counters, ADR-005) |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-identity                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8081/actuator/health/readiness
./mvnw -pl services/identity-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `identity_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
