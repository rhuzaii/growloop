# 03 — System Architecture and Spring Boot Microservices

## 1. Architecture goals

- Independently deployable Spring Boot services.
- Clear bounded contexts and database ownership.
- Contract-first REST and Kafka communication.
- Strong consistency inside a service; eventual consistency across services.
- No distributed monolithic codebase or shared database.
- Start with a small number of real services; do not introduce infrastructure without a use case.

## 2. Logical architecture

```text
                 React + TypeScript Applications
              Business Portal | Customer Portal
                          |
                          v
                    Spring Cloud Gateway
                          |
       +------------------+--------------------+
       |                  |                    |
       v                  v                    v
 Identity Service   Business Service    Customer Service
       |                  |                    |
       |                  |                    |
       +------------------+--------------------+
                          |
          +---------------+-------------------+
          |               |                   |
          v               v                   v
    Purchase Service  Loyalty Service   Rewards Service
          |               ^                   |
          |               |                   |
          +---- Kafka ----+-------------------+
                          |
                Later: Campaign / Notification /
                       Analytics services
```

This is a logical view. Each service is its own Spring Boot application and process. Do not implement all services as packages inside one Spring Boot application and call it microservices.

## 3. MVP deployable services

| Service | Owner | Owns | Database |
|---|---|---|---|
| API Gateway | A | Edge routing, CORS, rate limits, request IDs | None |
| Identity | A | Credentials, **authoritative role grants**, token issuance, customer OTP, service tokens **[ADR-002–005]** | `identity_db` |
| Business | A | Business profile, settings, **staff directory**, public join slug, `businessCode`, registration/staff workflows **[ADR-002]** | `business_db` |
| Customer | B | Customer profile, business association | `customer_db` |
| Purchase | B | Purchases, items, status, idempotency | `purchase_db` |
| Loyalty | B | Programs, accounts, ledger, balances | `loyalty_db` |
| Rewards | B | Reward catalogue, redemption records/codes | `rewards_db` |
| Engagement **[New: ADR-015, Phase 6]** | B | Missions, challenges, visit streaks, badges, achievements, engagement settings (derived from Purchase and Loyalty events; bonuses only through Loyalty) | `engagement_db` |

Later, if activated:
- Campaign Service: campaigns, segments, offer eligibility and redemptions.
- Notification Service: templates, preferences, delivery attempts, provider adapter.
- Analytics Service: read-optimized projections/aggregates.

Do not create separate microservices for staff, QR, loyalty ledger, or reward catalogue in the MVP. These are capabilities inside the owning service.

## 4. Service boundaries

> **Phase 0 revision (2026-11-28):** the boundaries below include the accepted ADRs in `docs/decisions/`. The original text is in commit `4108192`.

### API Gateway
- Routes per the ordered routing table in `04` §10. In particular, `/api/v1/customers/me/purchases/**` goes to Purchase, before the general `/api/v1/customers/**` route **[ADR-011]**.
- **Never routes** `/internal/**`, `/.well-known/**` or service actuator endpoints **[ADR-005]**.
- **Validates** user JWTs on protected routes (signature via JWKS, `iss`, `aud`, expiry), and every service validates again **[ADR-005]**.
- Strict CORS allowlist, Redis-backed rate limiting, stripping of spoofable inbound headers **[ADR-005]**.
- Propagates `X-Correlation-Id`.
- Must not own business entities, perform loyalty calculations, or connect to service databases.

### Identity Service
- **A leaf service: makes no outbound synchronous calls to other GrowLoop services [ADR-002].** It may consume Kafka events (erasure, ADR-012).
- Owns authentication identities and the credential lifecycle for owners and staff (email/password) and customers (mobile OTP) **[ADR-003]**.
- Owns the **authoritative role grants** `(user, business, role)` and mints tokens from them **[ADR-002, ADR-004]**.
- Issues RS256 access tokens (JWKS on the internal network), rotating refresh sessions, and service tokens through client credentials **[ADR-005]**.
- Active-business selection and switching for staff with several grants **[ADR-004]**.
- A business association is never trusted merely because the browser submits a `businessId`.

### Business Service
- Owns business profiles, public join slug, `businessCode`, business settings and the **staff directory** (display copy of roles) **[ADR-002, ADR-011]**.
- **Coordinates** owner registration (durable workflow) and staff provisioning and role changes (durable command log) by calling Identity's internal endpoints. It is the only caller of those endpoints and never handles passwords **[ADR-002]**.
- Exposes business public information needed by QR onboarding.
- A QR code contains only a public join URL/slug, never a secret or authorization token.

### Customer Service
- Owns the customer profile (`customerId` = Identity `sub`) and customer–business memberships **[ADR-003]**.
- Publishes `CustomerRegistered`, `CustomerMembershipStatusChanged` and `CustomerErasureRequested` through a transactional outbox **[ADR-006, ADR-012]**.
- Coordinates customer erasure **[ADR-012]**. From Phase 4, it maintains a customer summary projection for business search **[ADR-011]**.
- Exposes customer-facing profile endpoints and authorized business customer search.
- Does not own credentials.

### Purchase Service
- Owns purchase records and item/description data.
- Accepts manual purchase entry by authorized business staff. It validates the customer link against its local projection from customer events **[ADR-006]**.
- Requires an idempotency key on create and cancel **[ADR-011]**.
- On successful commit, reliably publishes `PurchaseCreated`. Cancellation publishes `PurchaseCancelled`, the single cancellation event; `PurchaseReversed` is not used **[ADR-011]**.

### Loyalty Service
- Owns programs with **immutable versions**, earning rules, accounts, balances, the append-only ledger and **holds** **[ADR-008, ADR-010]**.
- Consumes purchase events (inbox, idempotent) and customer events (link projection).
- Emits `LoyaltyAwarded`, `LoyaltyReversed`, `LoyaltyAdjusted` and `LoyaltyRedeemed` for every ledger entry. It **no longer emits `RewardUnlocked`** **[ADR-007]**.
- Exposes the internal hold → consume → release API to Rewards **[ADR-008]**.
- Does not update Purchase database records and does not own the reward catalogue.

### Rewards Service
- Owns the reward catalogue, **reward eligibility** and the redemption lifecycle **[ADR-007]**.
- Consumes loyalty events into a **non-authoritative** balance projection used only for unlock detection. It emits `RewardUnlocked` **with a `rewardId` for each reward unlocked** **[ADR-007]**.
- Redemption state machine `RESERVING → ISSUED → REDEEMING → REDEEMED`. It calls Loyalty to hold, consume and release, and runs a recovery worker; `REDEEMED` only after Loyalty confirms the debit **[ADR-008]**.
- Generates 8-character Crockford Base32 codes (HMAC-stored, 15-minute expiry, single use). Two-step verification with a 2-minute proof bound to staff and business; everything is revalidated at redeem **[ADR-009]**.
- Owns in-app reward notifications for customers **[ADR-013]**.
- Must not permit replay or double redemption.

## 5. Synchronous vs asynchronous communication

### REST
Use REST when the caller needs an immediate response:
- Login/token issuance.
- Public business lookup by QR slug.
- Customer profile lookup.
- Purchase submission response.
- Loyalty balance query.
- Reward catalogue query.
- Redemption verification response.

Avoid deep REST chains. A request should not synchronously traverse five services.

Approved synchronous calls between services **[ADR-002, ADR-003, ADR-005, ADR-008]**:

| Caller | Callee | Purpose |
|---|---|---|
| Business | Identity (internal) | owner activation, staff provisioning, grants, labels |
| Customer | Business (public) | resolve join slug at registration |
| Customer | Identity (internal) | fetch verified mobile number at first registration (OI-1) |
| Rewards | Loyalty (internal) | hold / consume / release |
| All services | Identity | JWKS (cached) and service tokens |

Identity calls no one, so there is no cycle. Every call has 1 s connect and 3 s read timeouts and is idempotent or safe to retry.

### Kafka
Use Kafka for events **[Changed: ADR-006, ADR-007, ADR-012]**:
- Customer membership registered / status changed / erasure requested.
- Purchase created / cancelled.
- Loyalty awarded / reversed / adjusted / redeemed.
- Reward unlocked (from Rewards) / redemption requested / redeemed.
- Erasure confirmations (Phase 6).
- Later: campaign activated and notification requested.

For reliable publishing, use the transactional outbox pattern in every service that both commits domain data and publishes an event (Customer, Purchase, Loyalty, Rewards, and erasure participants). Consumers must be idempotent (inbox).

## 6. Database ownership

- Each service has its own database or isolated schema and credentials.
- A service may not read/write another service's tables.
- Cross-service references are UUID values, not database foreign keys.
- Use service APIs or events to obtain external data.
- For local development, one PostgreSQL container may host multiple databases, but each service gets a separate database and credentials.
- Do not use one shared JPA entity module.

## 7. Suggested technology choices

- Spring Boot 4.1.x with Spring Cloud 2025.1.x (single pinned pair, ADR-014), Spring Security, Spring Data JPA, Bean Validation.
- Spring Cloud Gateway for edge routing.
- Spring Kafka for event publishing/consuming.
- PostgreSQL per service.
- Redis for OTP state and Gateway rate limiting only (ADR-005); not a domain data store.
- Flyway for database migrations.
- OpenAPI for REST contracts.
- Testcontainers for integration tests.
- Docker Compose for local development.

## 8. Resilience and consistency

- Set connect/read timeouts on all outbound HTTP calls.
- Use bounded retries only for transient failures and only where the operation is idempotent.
- Do not blindly retry non-idempotent writes.
- Use dead-letter topics for repeatedly failing Kafka messages.
- Preserve event ordering per aggregate key where needed (e.g. purchase/customer account key).
- Include event version and event ID.
- Use optimistic locking or atomic SQL updates for balance/redemption concurrency.
- Expose `/actuator/health` and readiness/liveness checks.
- Never silently swallow failed event processing.

## 9. Architecture anti-patterns prohibited

- One Spring Boot application with many controller packages pretending to be microservices.
- One database shared by all services.
- Cross-service JPA repositories.
- Circular synchronous REST dependencies.
- Business logic in API Gateway.
- Frontend calculating authoritative points/stamps.
- Kafka used for every trivial request.
- Excessive generic frameworks, abstractions, or microservices.
- A service created solely because a table exists.
