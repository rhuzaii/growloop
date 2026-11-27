# 08 — Repository Layout and Engineering Standards

## 1. Recommended monorepo layout

```text
growloop/
├── CLAUDE.md
├── README.md
├── Makefile                        # [Phase 1] developer commands (make help)
├── pom.xml                         # Maven parent, if using multi-module Maven
├── platform/platform-common/       # [Phase 1] technical helpers only (correlation ID, Problem Details)
├── services/
│   ├── api-gateway/
│   ├── identity-service/
│   ├── business-service/
│   ├── customer-service/
│   ├── purchase-service/
│   ├── loyalty-service/
│   └── rewards-service/
├── frontend/
│   ├── business-portal/
│   └── customer-portal/
├── contracts/
│   ├── shared/
│   │   ├── api-error.schema.json
│   │   └── event-envelope.schema.json
│   ├── identity/openapi.yaml
│   ├── business/openapi.yaml
│   ├── customer/openapi.yaml
│   ├── purchase/openapi.yaml
│   ├── loyalty/openapi.yaml
│   ├── rewards/openapi.yaml
│   └── events/examples/
├── infra/
│   ├── docker/
│   │   └── docker-compose.yml
│   └── scripts/
├── docs/
│   ├── product/          # original PRD (unchanged) + contract pack 01–12 + PRD change register   [Phase 0]
│   │   ├── person-a/     # Person A work plan and start prompt
│   │   └── person-b/     # Person B work plan and start prompt
│   ├── architecture/
│   ├── decisions/        # ADR-001 … (accepted ADRs override older pack wording)
│   ├── runbooks/
│   └── handoffs/
└── .github/workflows/
```

A Maven multi-module build is recommended for consistent versions and shared build conventions. Do not create a shared domain/entity module. A small `platform-common` library is allowed only for truly technical primitives (e.g. correlation ID filter or error response utility) and must not contain domain models or business logic.

## 2. Spring Boot service package convention

```text
com.growloop.<service>
├── <Service>Application.java
├── config/
├── security/
├── api/
│   ├── controller/
│   ├── request/
│   └── response/
├── application/
│   ├── service/
│   └── port/
├── domain/
│   ├── model/
│   ├── service/
│   └── exception/
├── infrastructure/
│   ├── persistence/
│   │   ├── entity/
│   │   └── repository/
│   ├── messaging/
│   └── client/
└── exception/
```

Use this as a consistent guide, not a requirement to create empty layers/packages. Keep simple features simple.

## 3. Backend standards

- Constructor injection only.
- Controllers handle HTTP mapping/validation, not business rules.
- Use request/response DTOs; never expose JPA entities.
- Use Bean Validation at request boundaries.
- Use `@Transactional` at application use-case boundaries.
- Keep domain calculations deterministic and unit-testable.
- Use Flyway migrations; do not rely on Hibernate `ddl-auto=update` outside disposable local experiments.
- Prefer explicit enum/state transitions.
- Avoid giant service classes and generic utility dumping grounds.
- Do not swallow exceptions.
- Use structured logs with correlation ID.
- Use UTC `Instant` for timestamps unless a domain-specific timezone is required.
- Use `BigDecimal` for currency and explicit rounding rules.
- Use optimistic locking where concurrent edits matter.
- Validate pagination and filter inputs.

## 4. Frontend standards

- React + TypeScript; strict TypeScript mode.
- Feature-oriented folders.
- Shared API client with typed request/response types.
- API base URL from environment config; browsers call Gateway only.
- Separate auth/session handling from feature components.
- Keep server state in a suitable query/cache layer; avoid duplicating server data in global state.
- Forms have client validation for UX and server validation for authority.
- Every screen has loading, empty, error, and success states.
- Responsive/mobile-first customer portal.
- Accessible labels, keyboard navigation, contrast, and focus states.
- Do not hardcode mock data in production code paths.
- Use mock adapters/MSW or local fixtures behind an explicit development configuration.
- **[ADR-005]** Keep access tokens in memory only. Use single-flight refresh with `BroadcastChannel`, and send `X-CSRF-Token` on refresh and logout.
- **[ADR-010]** Never do authoritative money arithmetic in the browser. Send amounts as strings; any preview uses integer paise.

## 5. Testing pyramid

### Unit tests
- Domain calculations.
- Validators.
- Authorization decisions.
- State transitions.
- Mapping and idempotency logic.

### Service integration tests
- Controller + Spring context + database.
- Repository queries and migrations.
- Kafka serialization/consumer behaviour where relevant.
- Use Testcontainers where practical.

### Contract tests
- Validate responses against OpenAPI.
- Validate event JSON against event schema.
- Verify consumers tolerate additive optional fields.
- Ensure frontend mock fixtures conform to the published API contract.

### End-to-end tests
- Business login.
- QR onboarding.
- Purchase creation.
- Loyalty award.
- Customer balance.
- Reward redemption once.

Critical cases:
- Duplicate purchase request.
- Duplicate Kafka event.
- Purchase cancellation after award.
- Unauthorized cross-business query.
- Customer attempting to view another customer's data.
- Concurrent redemption.
- Expired redemption code.
- Notification provider failure (later phase).

## 6. Code quality and CI gates

A pull request cannot merge unless:
- Build succeeds.
- Unit tests pass.
- Relevant integration/contract tests pass.
- Lint/typecheck passes for frontend.
- No secrets are committed.
- OpenAPI/event contract changes are included.
- No unrelated formatting/rewrite churn.
- PR describes scope, test evidence, and migration notes.

## 7. Environment conventions

Use `.env.example` with variable names and safe placeholders. Never commit `.env`.

Suggested names:
- `SPRING_PROFILES_ACTIVE`
- `SERVER_PORT`
- `DATABASE_URL`
- `DATABASE_USERNAME`
- `DATABASE_PASSWORD`
- `KAFKA_BOOTSTRAP_SERVERS`
- `JWT_ISSUER_URI`
- `JWT_AUDIENCE`
- `CORS_ALLOWED_ORIGINS`
- `REDIS_HOST`
- `REDIS_PORT`

Each service documents its own required variables and local port in its README. Do not invent production secrets.

**[Phase 0]** The full approved list of ports, Docker service names, databases, consumer groups and environment variable names is in `09_PHASE_0_DECISION_LOG.md` §3. Framework and library versions follow ADR-014: Java 21, Spring Boot 4.1.x + Spring Cloud 2025.1.x pinned as one pair in the root POM, Maven Enforcer, and the frontend stack listed there.
