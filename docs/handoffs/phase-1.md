# Claude Phase Handoff — Phase 1 (Repository and infrastructure foundation)

- **Project:** GrowLoop
- **Owner:** Joint. Person A leads the build, infrastructure and CI; Person B's service modules and Customer Portal are scaffolded in the same pattern. One developer and approver (ADR-001).
- **Phase and task:** Phase 1, the repository and infrastructure skeleton (`07` Phase 1)
- **Branch / commit:** `main`. Phase 0 is `b7c016e`; Phase 1 changes are **uncommitted**, awaiting approval.
- **Contract version:** v1 (unchanged). Added the machine-readable `contracts/shared/` foundation (OI-5).

## Implemented
- **Version decisions:**
  - OI-6: pnpm 12.23.0 workspaces.
  - OI-7: Java 21 + Spring Boot 4.1.3 + Spring Cloud 2025.1.5, verified from official sources and recorded in ADR-014 and decision log §4.
- **Maven parent:**
  - pinned Boot and Cloud BOMs;
  - Maven Enforcer: Java 21, Maven ≥ 3.9, and a ban on any `com.growloop:*-service` / `api-gateway` dependency, which a negative test proves;
  - unit and integration tests split (Surefire / Failsafe);
  - Maven wrapper pinned to 3.9.11.
- **`platform-common`** (technical only): correlation-ID filter, Problem Details exception handler matching `contracts/shared/problem-details.schema.json`, `ApiException`, auto-configuration.
- **Seven independent Spring Boot applications.** Each has its own datasource, Flyway location and health/liveness/readiness probes, plus a deny-all security baseline (`401`), no default user, and springdoc off by default. Infrastructure clients are added per owner:
  - Redis: Gateway and Identity only;
  - Kafka: Customer, Purchase, Loyalty and Rewards only.
- **Two independent portals** (React 19, strict TypeScript 5.9, Vite 8, Tailwind 4, TanStack Query, React Router 8, MSW 3, openapi-typescript, Vitest, Testing Library, ESLint, Playwright). Each has:
  - a typed Gateway client with Problem Details errors and correlation IDs;
  - mocks only behind a development flag, with **no mock code in production bundles** (CI checks this).
- **Shared contracts:** Problem Details and event-envelope JSON Schemas, common OpenAPI components, valid/invalid examples, and a validator (strict JSON Schema 2020-12 compile, positive and negative examples, forbidden personal-data fields in event payloads, Redocly lint).
- **Docker Compose:**
  - PostgreSQL 18.7 (six databases, six roles, `CONNECT` revoked from `PUBLIC`), Kafka 4.2.2 KRaft (auto-create off), Redis 8.12 (password required);
  - health checks, named volumes, ports bound to 127.0.0.1;
  - `.env.example` placeholders plus `init-env.sh` for random local credentials.
- **Developer experience:**
  - root `Makefile`, `README.md` and `docs/runbooks/local-development.md`;
  - a README per service and per portal;
  - CI workflow with backend, contracts and frontend, infrastructure, and gitleaks jobs.

## Files and services changed
- **New:** `pom.xml`, `mvnw`, `.mvn/wrapper/maven-wrapper.properties`, `Makefile`, `README.md`, `package.json`, `pnpm-workspace.yaml`, `pnpm-lock.yaml`, `.nvmrc`, `.gitignore`, `.gitattributes`, `.editorconfig`, `.env.example`, `.gitleaksignore`, `.github/workflows/ci.yml`, `platform/platform-common/**`, `services/*/**` (7 modules), `frontend/business-portal/**`, `frontend/customer-portal/**`, `contracts/**`, `infra/docker/**`, `infra/scripts/**`, `docs/runbooks/local-development.md`, `docs/handoffs/phase-1.md`.
- **Modified docs:** `docs/product/09_PHASE_0_DECISION_LOG.md` (OI-6, OI-7 resolved), `docs/decisions/ADR-014-technology-versions.md` (final pins), `docs/product/08_REPOSITORY_AND_ENGINEERING_STANDARDS.md` (layout).

## API/event contract changes
- None to v1. Added `contracts/shared/` (Problem Details schema, event-envelope schema, `common.openapi.yaml`) as transcriptions of `04` §1–3 and `05` §1.

## Database migrations
- None. Each service has an empty, owned `db/migration` location. The first migrations arrive with each service's phase.

## Tests and exact results (2026-11-28)
| Command | Result |
|---|---|
| `make ci` | exit 0 |
| `./mvnw verify` (in `make ci`) | BUILD SUCCESS. Unit: platform-common 6, gateway 2. Integration (Testcontainers PostgreSQL 18.7 / Redis 8.12): gateway 2, identity 4, business 4, customer 4, purchase 4, loyalty 4, rewards 4. **0 failures.** |
| `pnpm contracts:validate` | 2 schemas, 12 checks passed; Redocly valid. The negative test (broken example, personal-data field) fails as expected. |
| `pnpm lint` / `typecheck` / `test` / `build` | 0 lint problems; typecheck clean; 7/7 tests per portal; both builds succeed; no MSW code in `dist` |
| Playwright smoke (`pnpm --filter … e2e`) | 1/1 passed per portal (Chromium headless) |
| `./mvnw -pl services/<svc> -am package -DskipTests` × 7 | all 7 build independently |
| Enforcer negative test (purchase → customer-service) | fails with `BannedDependencies` as intended; restored afterwards |
| `make infra-up` + `make infra-verify` | 3/3 containers healthy; 6/6 own-database connections OK; **36/36 cross-database connections denied**; wrong password rejected; Kafka topic create/list/delete OK with auto-create disabled; Redis authentication required |
| `make run-<service>` × 7 against Compose | readiness UP for all (db for 6 services; Redis for Gateway and Identity); `/api/v1/*` returns 401; `X-Correlation-Id` echoed |
| gitleaks (git history) | no leaks found. Three reviewed false positives in the original kit prose are allowlisted by exact fingerprint. |

## Manual verification
See `README.md` "First-time setup": `make setup && make infra-up && make infra-verify && make run-identity`, then `curl localhost:8081/actuator/health/readiness`.

## Known limitations / follow-up
- CI has not run on GitHub yet: nothing is pushed. It ran locally through `make ci`, `make infra-verify` and a gitleaks scan.
- Kafka topic definitions and creation come with the first producer (Phase 2, ADR-006). Auto-creation is disabled.
- Dockerfiles and deployment images are deferred to Phase 8. The `02` per-service Dockerfile deliverable is not yet done.
- Security is a deny-all placeholder until Phase 2: JWT resource server, Problem Details bodies for `401`/`403`, Gateway routes, CORS and rate limits.
- Integration tests cover PostgreSQL and Redis. Kafka connectivity is checked by `infra-verify`, and the first Kafka integration tests arrive with Phase 2 producers.
- Local machine notes: a native PostgreSQL and Redis already occupy 5432 and 6379, so this machine's `.env` uses 15432 and 16379. `JAVA_HOME` points to JDK 17; `make` locates JDK 21 automatically.
- Harmless warnings: Flyway "No migrations found" (expected); Hibernate HV000271 from Spring Cloud Gateway's own `routes` property.

## Security and failure cases checked
- No secrets committed (gitleaks); `.env` git-ignored and created with mode 600.
- Database isolation enforced by PostgreSQL privileges, not convention.
- All container ports bound to localhost only; Redis requires a password.
- Services refuse to start without their database password (no defaults).
- No default in-memory user; deny-all until Phase 2.
- Problem Details never leak internal messages (unit-tested).
- Production bundles exclude mock code (CI check).

## Integration notes
- Person A Phase 2: Identity, Business and Gateway build on the existing modules, `platform-common` and `contracts/shared/common.openapi.yaml`. Start by writing `contracts/identity/openapi.yaml` and `contracts/business/openapi.yaml` (OI-5).
- Person B Phase 2: Customer starts with `contracts/customer/openapi.yaml` and the customer event schemas under `contracts/events/`, followed by the outbox (ADR-006).

**READY_FOR_INTEGRATION:** YES, for the Phase 1 foundation (all Phase 1 exit-gate checks pass). **Phase 2 has not started** and waits for explicit approval.
