# business-service

**Owner:** Person A · **Port:** 8082 · **Database:** `business_db` (user `business_svc`, owned exclusively) · **Package:** `com.growloop.business`

## Responsibility
Business profile and settings, join slug and QR join URL, businessCode, staff directory, durable owner-registration workflow and identity-operations worker (calls Identity internal APIs).

Binding decisions: ADR-002, ADR-011. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Its OpenAPI document (`contracts/business/openapi.yaml`) is written at the start of Phase 2 (OI-5).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 2 status
**Phase 2: implemented.** Durable owner-registration workflow (`PENDING_IDENTITY → COMPLETED`, compensation to `FAILED`, `STUCK` + hourly reconciliation) with a recovery worker; business profile with ETag/If-Match; join slug and status (owner); QR join link; staff directory with durable identity operations (add, activation code, role change, suspend/reactivate) and lazy activation reconciliation. Flyway `V1__business_schema.sql`. Tests: `RegistrationWorkflowIT`, `StaffAndProfileIT` (against a programmable Identity stub).

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8082`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/business_db`) |
| `DATABASE_USERNAME` | DB user (default `business_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-business                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8082/actuator/health/readiness
./mvnw -pl services/business-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `business_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
