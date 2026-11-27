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

## Final pins (Phase 1, 2026-11-28)

The following was verified from official sources and recorded before pinning (OI-7):

| Component | Pinned | Evidence |
|---|---|---|
| Java | 21 | Boot 4.1.3 system requirements: "requires at least Java 17 and is compatible with versions up to and including Java 27" |
| Spring Boot | 4.1.3 | Maven Central (latest 4.1.x). spring.io generations API: 4.1.x open-source support ends 2027-07-31, commercial support ends 2028-07-31 |
| Spring Cloud | 2025.1.5 (Gateway 5.0.5) | spring.io compatibility table "2025.1.x … 4.0.x, 4.1.x (Starting with 2025.1.2)"; generations API: open-source support ends 2027-07-31 |
| Managed by Boot | Spring Framework 7.0.11, Spring Security 7.1.3, Hibernate 7.4.15, Flyway 12.4.0, PostgreSQL JDBC 42.7.14, Kafka clients 4.2.2, Spring Kafka 4.1.3, Jackson 3.1.8, Testcontainers 2.0.5 | `spring-boot-dependencies-4.1.3.pom` |
| springdoc-openapi | 3.2.0 | release notes: "Spring Boot 4.1.x line" |
| Maven | 3.9.11 (wrapper) | Boot requires Maven ≥ 3.6.3 |
| Images | postgres:18.7-alpine, apache/kafka:4.2.2 (matches the managed Kafka client), redis:8.12.0-alpine | Docker Hub |
| Node.js | 24.22.3 LTS (`.nvmrc`) | Node 20 reached end-of-life on 2026-04-30 and is rejected by React Router 8, MSW 3, Vitest 5 and jsdom 31. Node 24 is supported until 2028-04-30. |
| pnpm | 12.23.0 | OI-6 |
| TypeScript | **5.9.3** | openapi-typescript 7.13.0 (the latest release) declares `typescript ^5.x`, and typescript-eslint 8.74 supports TypeScript < 6.1. TypeScript 6 or 7 would break the type generator, so 5.9.x is the newest version satisfying every peer. |
| Frontend libraries | React 19.3.1, Vite 8.4.0, @vitejs/plugin-react 6.3.0, Tailwind 4.3.5, TanStack Query 5.108.4, React Router 8.5.3, MSW 3.0.8, openapi-typescript 7.13.0, Vitest 5.1.2, Testing Library React 16.3.3, jest-dom 8.0.0, jsdom 31.0.1, Playwright 1.65.1, ESLint 10.15.0 + typescript-eslint 8.74.0 | npm. ESLint 10.15.0 rather than 10.16.0, because 10.16.0 was published the day before and pnpm's release-age guard is kept on. |

ESLint was added as the frontend linter because `08` §6 requires lint and typecheck gates.

## Consequences

- The whole repository uses one Boot/Cloud pair, managed in a single place.
- `01` §5 and `08` are updated to reference this ADR. This deviation is recorded in the decision log (D-01).

## Contract updates required
- [x] `01` §5 engineering defaults
- [x] `08` repository and engineering standards
- [x] Decision log D-01, D-14
