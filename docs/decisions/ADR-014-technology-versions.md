# ADR-014 — Technology versions and libraries

- **ADR ID:** ADR-014
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (root build: Person A; inherited by every module)
- **Decision covered:** A14 (approved with modification: Spring Boot 4.1.x with a compatible Spring Cloud 2025.1.x release; exact patch versions verified from official Spring sources before pinning; no mixing of incompatible releases)

## Context

`01` proposed Java 21 and "one compatible stable Spring Boot 3.x release". The project owner approved Spring Boot **4.1.x**, a deviation from `01`, with Spring Cloud **2025.1.x**. This avoids starting on a framework line near the end of its open-source support.

## Decision

### Backend

| Component | Decision |
|---|---|
| Java | **21** (LTS) |
| Spring Boot | **4.1.x**, pinned to one exact patch in the root parent POM |
| Spring Cloud | **2025.1.x (Oakwood)**, imported as the `spring-cloud-dependencies` BOM in the root POM, pinned to one exact service release |
| Gateway | Spring Cloud Gateway, **reactive (WebFlux) server variant**, with the Redis rate limiter |
| Security | Spring Security OAuth2 Resource Server in every service. Identity mints tokens with Spring Security's JOSE support (`JwtEncoder`, Nimbus). A full authorization server is not used, because the flows are custom (OTP, owner registration). |
| Persistence | Spring Data JPA, PostgreSQL, Flyway (versions managed by the Boot BOM) |
| Messaging | Spring for Apache Kafka (managed by the Boot BOM) |
| API docs | springdoc-openapi, using a release line documented as compatible with Boot 4.1 (checked at Phase 1) |
| Testing | JUnit 5, Mockito, Spring Boot Test, Testcontainers (managed by the BOM) |
| Build | Maven multi-module. Child modules declare no versions for Boot- or Cloud-managed artifacts. Maven Enforcer requires Java 21, a minimum Maven version, dependency convergence and bans duplicate Spring Boot/Cloud BOM imports. |
| Infrastructure images | PostgreSQL, Apache Kafka (KRaft mode, no ZooKeeper) and Redis, at current stable releases pinned by exact image tag in Phase 1 |

### Version verification (performed 2026-11-28 against official Spring sources)
- `https://spring.io/projects/spring-cloud` (Release train ↔ Spring Boot compatibility table): **"2025.1.x aka Oakwood — 4.0.x, 4.1.x (Starting with 2025.1.2)"**. Any 2025.1 release **from 2025.1.2 onward** is compatible with Boot 4.1.x; 2025.1.0 and 2025.1.1 are not.
- `https://github.com/spring-cloud/spring-cloud-release/wiki/Supported-Versions`: "Spring Cloud 2025.1 (Oakwood) supports Spring Boot 4.1.x and 4.0.x."
- `https://github.com/spring-projects/spring-boot/releases`: the latest 4.1.x patch on that date is **v4.1.3** (released 19 Nov 2026). (v4.2.0 was also released the same day; it was **not** chosen, and its Spring Cloud compatibility was not confirmed.)
- `https://github.com/spring-cloud/spring-cloud-release/releases`: the latest 2025.1.x release is **v2025.1.5** (20 Nov 2026), which includes Spring Cloud Gateway 5.0.5.
- **Candidate pin:** Spring Boot **4.1.3** + Spring Cloud **2025.1.5**.
- **Not confirmed from official pages on 2026-11-28** (the pages did not render the data); these must be re-checked at the start of Phase 1:
  - the OSS support end dates for Boot 4.1.x, 4.0.x and 3.5.x;
  - the official statement that Java 21 is supported by Boot 4.1 (Boot 4's Java baseline is below 21, but this is to be confirmed from the official system-requirements page before pinning).
- **Rule:** at the start of Phase 1, re-check the latest 4.1.x and 2025.1.x patches and the compatibility table. Pin the then-latest compatible pair and record it in the Phase 1 handoff. Never upgrade Boot or Cloud independently of each other.

### Frontend (both portals)
React with TypeScript (strict mode) and Vite, plus:

| Purpose | Library |
|---|---|
| Styling | Tailwind CSS; no second UI component library |
| Server state | TanStack Query |
| Routing | React Router |
| Mocks | MSW, behind an explicit development flag only |
| API types | openapi-typescript, generated from `contracts/*/openapi.yaml` |
| Unit/component tests | Vitest + Testing Library |
| End-to-end tests | Playwright (Phase 6) |

Exact versions are pinned in Phase 1 using a Node.js LTS release. The choice between npm and pnpm workspaces is made in Phase 1 and recorded there.

## Consequences

- The whole repository uses one Boot/Cloud pair, managed in a single place.
- `01` §5 and `08` are updated to reference this ADR. This deviation is recorded in the decision log (D-01).

## Contract updates required
- [x] `01` §5 engineering defaults
- [x] `08` repository and engineering standards
- [x] Decision log D-01, D-14
