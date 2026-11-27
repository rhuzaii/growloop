# 01 — Product Scope and Engineering Decisions

## 1. Product definition

GrowLoop is a B2B2C customer loyalty and engagement platform for an initial café/coffee-shop use case.

- **Business Portal:** business owner, manager, and staff operations.
- **Customer Portal:** mobile-first QR-accessible web application; no app installation.
- **Backend:** independently deployable Java/Spring Boot microservices.
- **Initial business model:** one café deployment/use case, with business ownership fields and tenant-safe design so future multi-business support is not blocked.

The original PRD remains authoritative for detailed product behaviour.

## 2. MVP user journeys

The MVP must prove these connected journeys, not merely display disconnected screens:

1. Business owner registers, logs in, and configures business profile.
2. Business obtains a business-specific QR join link.
3. Customer joins through that QR route and creates an account/profile.
4. Authorized staff finds a customer and records a purchase.
5. Purchase is stored once and emits a purchase event.
6. Loyalty service evaluates the active program and awards stamps or points.
7. Customer sees balance and loyalty history.
8. Customer requests an eligible reward.
9. Staff verifies and redeems the single-use code.
10. Business sees customer, purchase, loyalty, and redemption information.

Campaigns, notifications, and analytics are added after the core lifecycle is stable.

## 3. MVP feature priority

### Must ship in the first functional MVP
- Business owner authentication.
- Business profile and QR join link.
- Staff roles and access control at a practical MVP level.
- Customer registration/login and business association.
- Customer search and profile view for authorized business users.
- Manual purchase entry and purchase history.
- One active loyalty program per business.
- Configurable stamp-based OR points-based program; support both rule types in the model, but do not require multiple concurrent programs.
- Immutable loyalty transaction ledger and balance view.
- Reward catalogue, eligibility, single-use redemption code, and staff verification.
- Basic business and customer dashboards.
- Audit trail for sensitive operations.
- Docker Compose local environment and automated tests.

### Later MVP increments (after the core loop works)
- Campaign creation and basic customer targeting.
- One notification channel, selected by the team; use a provider abstraction.
- Basic analytics read model and date filters.
- CI/CD and AWS deployment.
- Monitoring, tracing, load/security testing.

## 4. Explicitly out of scope for initial delivery

Do not implement unless the product owner approves a scope change:
- POS or billing system.
- Online ordering, delivery, or payment processing.
- Inventory/accounting.
- Marketplace or multi-café discovery.
- Platform-admin dashboard.
- Subscription billing.
- AI recommendations or predictive churn.
- Advanced segmentation/marketing automation.
- WhatsApp integration unless explicitly selected as the initial notification channel.
- Multiple simultaneous loyalty programs.
- Multi-branch management.

## 5. Proposed MVP engineering decisions

These are implementation defaults to prevent Claude from inventing a different design in each service.

| Topic | Proposed decision |
|---|---|
| Java | Java 21 LTS |
| Spring Boot | ~~One compatible stable Spring Boot 3.x release~~ **[Changed: ADR-014]** Spring Boot 4.1.x with Spring Cloud 2025.1.x (≥ 2025.1.2), one exact pair pinned in the parent build |
| Build | Maven multi-module repository |
| Frontend | React + TypeScript + Vite |
| UI styling | One selected styling system and shared design tokens; do not mix multiple UI libraries |
| API | REST JSON, version prefix `/api/v1` |
| API docs | OpenAPI 3, generated/published per service |
| Auth | Spring Security resource-server JWT validation; Identity service issues tokens |
| Database | PostgreSQL; one database/schema ownership boundary per service |
| Messaging | Kafka for asynchronous domain events |
| Cache | Redis only when a measured use case exists (OTP/rate limiting/cache); do not add cache everywhere. **[Phase 0]** Required for OTP and rate limiting (ADR-005). |
| Local environment | Docker Compose |
| Testing | JUnit 5, Mockito, Spring Boot Test, Testcontainers |
| Observability | Structured logs, health endpoints, correlation IDs; add metrics/tracing incrementally |
| IDs | UUID |
| Time | Store timestamps in UTC; serialize ISO-8601 UTC |
| Money | `BigDecimal` and explicit currency code; never float/double |
| Pagination | `page`, `size`, `sort`; enforce maximum page size |
| Idempotency | Required for purchase creation, event consumption, and redemption |
| API errors | Consistent RFC 7807-style Problem Details response |

### Authentication decision

The PRD allows mobile OTP and password/passwordless alternatives. To keep the MVP implementable:
- Business owner/staff: email + password for MVP.
- Customer: mobile number + OTP only if an OTP provider is selected and configured. Otherwise provide a clearly labelled development OTP adapter for local development and do not pretend it is production verification.
- Do not store plaintext passwords or OTPs.
- Refresh-token strategy must be documented before implementation. Prefer secure, revocable refresh tokens stored hashed server-side if refresh tokens are implemented.

### Loyalty decision

For the MVP, a business has one active primary program at a time. A program is either `STAMPS` or `POINTS`. Keep the domain model extensible, but do not build a general-purpose rule engine. Use explicit, tested rule types.

### Notification decision

The initial delivery channel is a team decision. Implement a provider interface and one concrete adapter only. In local development, a logging/mock adapter is acceptable. Clearly distinguish mock delivery from real delivery.

### Phase 0 resolutions (2026-11-28)

These open choices are now decided in `docs/decisions/`:
- **Refresh tokens:** ADR-005.
- **Customer OTP:** ADR-003.
- **Loyalty precision and rules:** ADR-010.
- **Notifications:** ADR-013. Basic reward notifications are in-app in Phase 5; the external channel follows in Phase 7.
- **Account deletion:** ADR-012. It remains in scope and is a production-readiness requirement.
- **Redis:** now required, for OTP state and rate limiting (ADR-005), which matches the "measured use case" rule above.
- **Explicit MVP deferrals:** product/category eligibility, point expiry and partial refunds (ADR-010).

All differences from the PRD are listed in `PRD_CHANGE_REGISTER.md`.

## 6. Definition of a working MVP

The core loop is accepted only when a real customer can join using the café QR route, staff can record a purchase, the independent Loyalty Service processes the purchase event exactly once logically, the customer sees the earned stamp/points, and staff can redeem an eligible reward once. Screenshots or mocked frontend-only state do not satisfy this criterion.
