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
| Identity | A | Credentials, roles, token issuance | `identity_db` |
| Business | A | Business profile, settings, staff membership, public join slug | `business_db` |
| Customer | B | Customer profile, business association | `customer_db` |
| Purchase | B | Purchases, items, status, idempotency | `purchase_db` |
| Loyalty | B | Programs, accounts, ledger, balances | `loyalty_db` |
| Rewards | B | Reward catalogue, redemption records/codes | `rewards_db` |

Later, if activated:
- Campaign Service: campaigns, segments, offer eligibility and redemptions.
- Notification Service: templates, preferences, delivery attempts, provider adapter.
- Analytics Service: read-optimized projections/aggregates.

Do not create separate microservices for staff, QR, loyalty ledger, or reward catalogue in the MVP. These are capabilities inside the owning service.

## 4. Service boundaries

### API Gateway
- Routes `/api/v1/auth/**` to Identity.
- Routes `/api/v1/businesses/**` and `/api/v1/staff/**` to Business.
- Routes `/api/v1/customers/**` to Customer.
- Routes `/api/v1/purchases/**` to Purchase.
- Routes `/api/v1/loyalty/**` to Loyalty.
- Routes `/api/v1/rewards/**` to Rewards.
- Validates or relays JWT according to the chosen Spring Cloud Gateway security setup.
- Propagates `X-Correlation-Id`.
- Must not own business entities, perform loyalty calculations, or connect to service databases.

### Identity Service
- Owns authentication identities and credential lifecycle.
- Issues signed access tokens.
- JWT must include stable subject (`sub`), roles/authorities, issuer, audience, issued-at, expiry, and relevant business context only when safely established.
- Business association must not be trusted merely because the browser submits a `businessId`.
- Services validate JWT signatures and authorization locally using the agreed issuer/JWK configuration.

### Business Service
- Owns business profiles, public join slug, business settings, and staff memberships.
- Exposes business public information needed by QR onboarding.
- Owns the authoritative business membership/role mapping or coordinates with Identity through a documented contract.
- A QR code contains only a public join URL/slug, never a secret or authorization token.

### Customer Service
- Owns customer profile and the customer-to-business association.
- Enforces customer identity and association rules.
- Exposes customer-facing profile endpoints and authorized business customer search.
- Does not own credentials.

### Purchase Service
- Owns purchase records and item/description data.
- Accepts manual purchase entry by authorized business staff.
- Requires an idempotency key on create.
- On successful commit, reliably publishes `PurchaseCreated`.
- Cancellation/reversal publishes `PurchaseCancelled` or `PurchaseReversed` according to the state model.

### Loyalty Service
- Owns programs, earning rules, accounts, balances, and immutable ledger.
- Consumes purchase events.
- Enforces idempotent event processing.
- Stores the event ID/consumer processing record.
- Emits `LoyaltyAwarded` and `RewardUnlocked` where applicable.
- Does not update Purchase database records.

### Rewards Service
- Owns reward catalogue and redemption lifecycle.
- Validates eligibility against its own redemption state and the required loyalty balance through a documented service contract or a carefully designed event projection.
- Generates high-entropy, time-limited, single-use codes; store a hash of the code where feasible.
- Enforces atomic redemption with database constraints/locking.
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

### Kafka
Use Kafka for events:
- Purchase created/cancelled.
- Loyalty awarded/unlocked.
- Reward redeemed.
- Later campaign activated and notification requested.

For reliable publishing, use the transactional outbox pattern in Purchase and any other service that both commits domain data and publishes an event. Consumers must be idempotent.

## 6. Database ownership

- Each service has its own database or isolated schema and credentials.
- A service may not read/write another service's tables.
- Cross-service references are UUID values, not database foreign keys.
- Use service APIs or events to obtain external data.
- For local development, one PostgreSQL container may host multiple databases, but each service gets a separate database and credentials.
- Do not use one shared JPA entity module.

## 7. Suggested technology choices

- Spring Boot 3.x (single pinned version), Spring Security, Spring Data JPA, Bean Validation.
- Spring Cloud Gateway for edge routing.
- Spring Kafka for event publishing/consuming.
- PostgreSQL per service.
- Redis only for OTP/rate-limit/short-lived state if required.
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
