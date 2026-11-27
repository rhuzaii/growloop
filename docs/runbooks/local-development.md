# Runbook — local development

## Infrastructure

| Container | Image | Host port (default) | Purpose |
|---|---|---|---|
| `postgres` | `postgres:18.7-alpine` | 127.0.0.1:`POSTGRES_PORT` (5432) | One instance with six databases and six login roles |
| `kafka` | `apache/kafka:4.2.2` (KRaft, single node) | 127.0.0.1:`KAFKA_PORT` (9092) | Domain events; **topic auto-creation disabled** |
| `redis` | `redis:8.12.0-alpine` | 127.0.0.1:`REDIS_PORT` (6379) | Gateway rate limits, Identity OTP state; password required |

- **Kafka listeners:**
  - `HOST` is `localhost:${KAFKA_PORT}`, used by services running on the host;
  - `INTERNAL` is `kafka:29092`, used by containers.
- **Data** lives in the named volumes `growloop_postgres-data`, `growloop_kafka-data` and `growloop_redis-data`.

### Database ownership
`infra/docker/postgres/init/01-create-service-databases.sh` runs **once**, when the PostgreSQL volume is first created. For each service it creates the role `<svc>_svc`, which owns `<svc>_db`:
- `CONNECT` is revoked from `PUBLIC` on every database, including `postgres` and `template1`;
- so a role can open only its own database.

`make infra-verify` proves this. It connects with every role to every database and expects only the owned one to succeed.

To change passwords or re-run the initialisation:

```bash
make infra-reset    # deletes the volumes (all local data)
rm .env && make env # optional: new random credentials
make infra-up
```

### Kafka topics
Topics are created explicitly. The topic definitions and an idempotent topic-creation step arrive with the first producer in Phase 2 (`05` §2, ADR-006). To inspect them:

```bash
docker compose --env-file .env -f infra/docker/docker-compose.yml exec kafka \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092 --list
```

## Running services
- **Run a service:** `make run-<service>` packages the module and starts its jar with `env -i`, passing **only** that service's own variables. Each service reads `DATABASE_URL`, `DATABASE_USERNAME` and `DATABASE_PASSWORD`; the password has no default.
- **Health:**
  - `/actuator/health/liveness` and `/actuator/health/readiness`;
  - readiness includes `db`, and also `redis` for Identity and the Gateway;
  - `show-details` is `never`.
- **Security baseline (Phase 1):** everything except health and info returns `401`. Phase 2 replaces this with JWT resource-server security.
- **Logs:** human-readable by default with `[correlationId]` in every line. Use `SPRING_PROFILES_ACTIVE=json` for ECS JSON logs.
- **Generated API docs** (springdoc) are disabled unless `SPRINGDOC_ENABLED=true`. The contracts in `contracts/` are the source of truth.

## Tests
- **Unit tests:** `*Test.java`, run by Surefire.
- **Integration tests:** `*IT.java`, run by Failsafe. They start real PostgreSQL and Redis containers through Testcontainers, using the same image tags as Compose (defined in the root `pom.xml`).
- **Skip flags:**
  - `-DskipTests` skips everything;
  - `-DskipITs` runs unit tests only;
  - `-DskipUTs=true` runs integration tests only.
- **Frontend:** Vitest, Testing Library and MSW (`src/mocks/server.ts`). Playwright smoke tests run against the production build.

## Troubleshooting
| Symptom | Fix |
|---|---|
| `RequireJavaVersion ... 17 is not in the allowed range [21,22)` | Run through `make`, which locates JDK 21, or `export JAVA_HOME=$(infra/scripts/java-home.sh)` |
| `ports are not available ... address already in use` | Another local PostgreSQL, Redis or Kafka is running. Change `POSTGRES_PORT` / `REDIS_PORT` / `KAFKA_PORT` in `.env` |
| `Node 24 required` | `nvm install && nvm use` |
| `pnpm: command not found` | `corepack enable` |
| A service fails with `password authentication failed` | `.env` was regenerated after the volume was created. Run `make infra-reset && make infra-up` |
