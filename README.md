# GrowLoop

Café-focused customer loyalty and engagement platform (B2B2C). Its parts:
- a **Business Portal** for owners, managers and staff;
- a mobile-first, QR-accessible **Customer Portal**;
- eight independently deployable **Spring Boot microservices**, each owning its own database.

> **Status: Phase 6 (customer engagement and gamification).**
> - **Phase 2:** onboarding and sign-in.
> - **Phase 3:** purchases.
> - **Phase 4:** stamp and points programs with immutable versions, an append-only loyalty ledger fed by purchase events,
>   exact reversals on cancellation, and the loyalty screens in both portals.
> - **Phase 5:** reward catalogue with versions, per-reward unlocks from loyalty events, a customer wallet, one-time
>   redemption codes verified by staff in two steps, loyalty holds and debits with a recovery worker, and in-app reward
>   notifications.
> - **Phase 6:** missions, challenges, visit streaks in the café's time zone, badges and achievements, all derived from
>   purchase and loyalty events by a new Engagement Service, with loyalty bonuses on completion and screens in both portals.
> Product truth: [`docs/product/00_ORIGINAL_GROWLOOP_PRD.md`](docs/product/00_ORIGINAL_GROWLOOP_PRD.md).
> Approved architecture: [`docs/decisions/`](docs/decisions/README.md) (ADR-001…015) and the frozen v1 contracts in
> [`docs/product/04_API_CONTRACTS.md`](docs/product/04_API_CONTRACTS.md) / [`05_EVENT_CONTRACTS.md`](docs/product/05_EVENT_CONTRACTS.md).
> Working rules for Claude: [`CLAUDE.md`](CLAUDE.md).

## Repository layout

| Path | What | Owner |
|---|---|---|
| `pom.xml`, `mvnw` | Maven parent: Spring Boot 4.1.3 + Spring Cloud 2025.1.5, Maven Enforcer (bans service-to-service dependencies) | A (B reviews) |
| `platform/platform-common` | Technical helpers only: correlation ID filter, Problem Details handler. **No domain code.** | A (B reviews) |
| `services/api-gateway` | Edge routing, CORS, rate limits, JWT validation (WebFlux) · :8080 | A |
| `services/identity-service` | Credentials, role grants, tokens, customer OTP · :8081 · `identity_db` | A |
| `services/business-service` | Business profile, join slug, staff directory, registration workflow · :8082 · `business_db` | A |
| `services/customer-service` | Customer profile and memberships · :8083 · `customer_db` | B |
| `services/purchase-service` | Purchases and cancellations · :8084 · `purchase_db` | B |
| `services/loyalty-service` | Programs, ledger, balances, holds · :8085 · `loyalty_db` | B |
| `services/rewards-service` | Rewards, redemptions, codes · :8086 · `rewards_db` | B |
| `services/engagement-service` | Missions, challenges, streaks, badges, achievements · :8087 · `engagement_db` | B |
| `frontend/business-portal` | React portal for businesses · :5173 | A |
| `frontend/customer-portal` | Mobile-first React portal for customers · :5174 | B |
| `contracts/` | Shared JSON Schemas, common OpenAPI components, validation tooling; per-service contracts added per phase | Joint |
| `infra/docker`, `infra/scripts` | Docker Compose (PostgreSQL, Kafka KRaft, Redis) and helper scripts | A (B reviews) |
| `docs/` | Product docs, ADRs, runbooks, phase handoffs | Joint |
| `.github/workflows/ci.yml` | CI: backend, contracts, frontend, infrastructure, secret scan | A (B reviews) |

Every service is a separate Spring Boot application with its own database, credentials and Flyway migrations. Services share no entities and never read another service's database. The PostgreSQL roles physically cannot connect to another service's database.

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | **21** | `make` finds it automatically (`infra/scripts/java-home.sh`); otherwise set `JAVA_HOME` |
| Docker | Docker Desktop / Engine with Compose v2 | Needed for local infrastructure and integration tests (Testcontainers) |
| Node.js | **24 LTS** (`.nvmrc`) | `nvm install && nvm use` |
| pnpm | 12.23.0 (pinned in `package.json`) | `corepack enable` |
| Maven | none needed | the wrapper `./mvnw` downloads Maven 3.9.11 |

## First-time setup

```bash
nvm use                      # Node 24
corepack enable              # provides the pinned pnpm
make setup                   # creates .env with random local credentials, installs JS dependencies
make infra-up                # PostgreSQL + Kafka + Redis, waits until healthy
make infra-verify            # health + per-service database ownership/isolation + Kafka + Redis auth
make build                   # all backend modules and both portals
```

`make env` also upgrades an existing `.env`: it appends any keys added in later phases without touching existing values.

## Try the Phase 2 journeys locally

```bash
make infra-up
make run-identity   # each in its own terminal (or background): identity, business, customer, gateway
make run-business
make run-customer
make run-gateway
make dev-portals    # Business Portal http://localhost:5173 · Customer Portal http://localhost:5174
```

1. Register a café at http://localhost:5173/register. The dashboard shows the QR join link.
2. Under **Staff**, add a staff member and issue an activation code. They activate at http://localhost:5173/activate.
3. Open the join link (http://localhost:5174/join/<slug>) and sign in with any Indian mobile number.
   **Development OTP:** no SMS is sent; the code is the `GROWLOOP_DEV_OTP` value in your `.env`.

End-to-end tests against this running stack: `set -a; source .env; set +a; make e2e`.

## Try the Phase 6 journeys locally

Run `make env` and `make infra-ensure-dbs` (adds the Phase 6 keys and `engagement_db`), restart Identity and then the other
services, also run `make run-engagement`, and follow
[`docs/testing/PHASE_6_MANUAL_TESTING_GUIDE.md`](docs/testing/PHASE_6_MANUAL_TESTING_GUIDE.md).
- **Business Portal:** owners and managers use **Engagement**: summary, streak and time-zone settings, missions,
  challenges and badges.
- **Customer Portal:** **Progress** shows your visit streak, missions (with joining), challenges, badges and achievements;
  **Home** shows a short summary.
- **Events:** `make engagement-events`, `make engagement-dead-letters`.

## Try the Phase 5 journeys locally

Run `make env` (adds the Phase 5 keys to `.env`), restart Identity and then the other services, also run `make run-rewards`, and
follow [`docs/testing/PHASE_5_MANUAL_TESTING_GUIDE.md`](docs/testing/PHASE_5_MANUAL_TESTING_GUIDE.md).
- **Business Portal:** owners and managers manage rewards under **Rewards** (catalogue, versions, redemption history); every
  team member redeems customer codes under **Redeem**.
- **Customer Portal:** **Rewards** shows what you can get, your unlocked rewards and your history; redeeming shows a
  one-time code with a QR and a 15-minute countdown. **Alerts** lists reward notifications.
- **Events:** `make rewards-events`, `make rewards-dead-letters`.

## Try the Phase 4 journeys locally

Also run `make run-loyalty`, then follow [`docs/testing/PHASE_4_MANUAL_TESTING_GUIDE.md`](docs/testing/PHASE_4_MANUAL_TESTING_GUIDE.md).
- **Business Portal:** owners and managers configure programs under **Loyalty**. Each customer's page shows their stamps or points.
- **Customer Portal:** customers see their stamp card or points on **Home** and **Loyalty**.
- **Events:** `make loyalty-events` prints the published loyalty events; `make loyalty-dead-letters` prints the failed ones.

## Try the Phase 3 journeys locally

Also run `make run-purchase`. Then follow [`docs/testing/PHASE_3_MANUAL_TESTING_GUIDE.md`](docs/testing/PHASE_3_MANUAL_TESTING_GUIDE.md):
staff record a purchase under **Purchases → Record purchase**; owners and managers cancel it from its details page; the customer
sees it under **Purchases** in the Customer Portal; `make purchase-events` prints the published events.

> **Port conflicts:** if PostgreSQL or Redis already runs on your machine, change `POSTGRES_PORT` / `REDIS_PORT` /
> `KAFKA_PORT` in your local `.env` (for example 15432 / 16379), then run `make infra-up` again. The `make run-*`
> targets follow these values automatically.

## Everyday commands

```bash
make help                    # all commands
make run-identity            # run one service (also: run-gateway, run-business, run-customer, run-purchase, run-loyalty, run-rewards)
curl -s localhost:8081/actuator/health/readiness
make dev-business-portal     # http://localhost:5173
make dev-customer-portal     # http://localhost:5174   (make dev-portals runs both)
make test-unit               # backend unit tests (no Docker)
make test-integration        # backend integration tests (Testcontainers)
make test-frontend           # Vitest
make lint                    # ESLint + TypeScript
make contracts-validate      # JSON Schemas, examples and OpenAPI lint
make e2e                     # Playwright smoke tests
make ci                      # everything CI runs, locally
make infra-down              # stop infrastructure (keeps data); make infra-reset also deletes the data volumes
```

`make run-<service>` starts the service with **only its own** database and infrastructure credentials. Each service's README lists its variables.

## Environment and secrets

- `.env.example` lists every variable with placeholders. `make env` writes a git-ignored `.env` (mode 600) with random local values and never overwrites an existing file.
- Never commit `.env`, keys or tokens. CI scans the full git history with gitleaks. `.gitleaksignore` holds only reviewed, fingerprint-exact false positives.
- Frontend env files (`frontend/*/.env.example`) contain no secrets. Browsers call only the Gateway (`VITE_API_BASE_URL`).

## Continuous integration

`.github/workflows/ci.yml` runs on every push to `main` and on every pull request:

| Job | What it runs |
|---|---|
| Backend | `./mvnw verify`: enforcer rules, unit tests, Testcontainers integration tests for all eight services |
| Contracts and portals | contract validation, lint, typecheck, tests, build, and a check that no mock code is in production bundles |
| Infrastructure | Compose up, then `verify-infra.sh` (database ownership and isolation, Kafka, Redis auth) |
| Secrets | gitleaks over the full history |

## Working in phases

Development follows [`docs/product/07_PHASED_EXECUTION_PLAN.md`](docs/product/07_PHASED_EXECUTION_PLAN.md). Each phase ends with a handoff in [`docs/handoffs/`](docs/handoffs/) and waits for approval before the next one starts. More detail: [`docs/runbooks/local-development.md`](docs/runbooks/local-development.md).
