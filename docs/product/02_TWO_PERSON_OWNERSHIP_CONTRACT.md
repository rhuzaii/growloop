# 02 — Two-Person Work Split and Ownership Contract

> **Phase 0 revision (2026-11-28):** one developer delivers both workstreams in one monorepo. Person A/B remain **ownership boundaries** for folders, services, contracts and handoffs, and the project owner is the single approver of shared contracts (ADR-001). The scope clarifications from the accepted ADRs are listed in §9. The original text is in commit `4108192`.

## 1. Division principle

Split by **bounded business capability plus its user-facing experience**, not by arbitrary files. Each person owns a vertical slice and can build it using the published contracts and local mocks.

The two slices must not share domain tables, Java packages, controllers, or business logic.

## 2. Person A — Platform and Business Operations

**Accountable owner:** Person A  
**Primary language/framework:** Java + Spring Boot for backend; React + TypeScript for Business Portal.

### Owns these deployable services
1. **API Gateway**
   - Routing to services.
   - CORS policy.
   - Request/correlation ID propagation.
   - Rate limiting hooks/configuration.
   - No business logic and no direct database access.
2. **Identity Service**
   - Business/staff account credentials.
   - Login, token issuance/refresh/revocation as agreed.
   - Roles and permissions.
   - JWT issuer configuration and security documentation.
3. **Business Service**
   - Business profile and settings.
   - Business public slug/join identifier.
   - Business QR join URL metadata (QR image generation can be frontend or backend utility; business identity must be backend-owned).
4. **Staff membership/access capability**
   - Staff-to-business membership and role assignment. This can live inside Business Service for MVP; do not create a separate microservice without a clear need.

### Owns the Business Portal
- Business owner registration/login screens.
- Business dashboard shell and navigation.
- Business profile/settings.
- Staff management (MVP role set).
- QR join-link display/download.
- Customer list/search/profile view (read through Customer API contract; use mock data until Person B endpoint is ready).
- Purchase entry/history UI (calls Person B's Purchase API; use mocks until ready).
- Loyalty program configuration UI (calls Person B's Loyalty API; use mocks until ready).
- Reward management and redemption verification UI (calls Person B's Rewards API; use mocks until ready).
- Later campaign/analytics screens only after agreement on phase scope.

### Owns these cross-cutting assets
- Gateway route configuration.
- Identity/JWT contract.
- Business API OpenAPI document.
- Business Portal shell/design system foundation.
- Root Docker Compose and local environment integration **after both service sets can run independently**.
- CI baseline and repository-level build conventions, coordinated with Person B.

### Must deliver
- OpenAPI contracts for Identity and Business.
- JWT claims contract.
- Gateway routing table.
- Business Portal that runs against mock APIs.
- Dockerfiles and health endpoints for owned services.
- Unit/integration tests and local run instructions.

## 3. Person B — Customer, Purchase and Loyalty Operations

**Accountable owner:** Person B  
**Primary language/framework:** Java + Spring Boot for backend; React + TypeScript for Customer Portal.

### Owns these deployable services
1. **Customer Service**
   - Customer profile.
   - Customer registration profile data.
   - Customer-business association.
   - Customer search and customer-facing profile operations.
   - Customer communication preferences/consent fields where needed.
2. **Purchase Service**
   - Manual purchase recording.
   - Purchase items/description and totals.
   - Purchase status and cancellation/reversal.
   - Idempotent purchase creation.
   - Publish purchase domain events.
3. **Loyalty Service**
   - Program configuration.
   - Stamp and points earning rules.
   - Loyalty account/balance.
   - Immutable ledger.
   - Purchase event consumption and reversal handling.
4. **Rewards Service**
   - Reward catalogue.
   - Eligibility checks.
   - Redemption request/code generation.
   - Staff verification and atomic single-use redemption.

### Owns the Customer Portal
- QR landing/business identification screen.
- Customer registration/login UI.
- Customer home/dashboard.
- Loyalty balance and progress.
- Loyalty transaction history.
- Purchase history.
- Reward catalogue and eligibility.
- Redemption code display/status.
- Customer profile and preferences.

### Owns these cross-cutting assets
- Customer, Purchase, Loyalty, Rewards OpenAPI documents.
- Kafka event schemas produced/consumed by owned services.
- Customer Portal design and mobile-first behaviour.
- Test fixtures and local mocks for Person A's Business Portal integration.
- Dockerfiles and health endpoints for owned services.

### Must deliver
- OpenAPI contracts for owned services.
- Event schemas and consumer idempotency.
- Independent database ownership.
- Customer Portal that runs against mock APIs.
- Unit/integration/contract tests and local run instructions.

## 4. Shared responsibilities — decisions, not shared code ownership

Both people jointly approve:
- Domain terminology and ID formats.
- API error envelope.
- JWT claims and role names.
- Kafka event envelope and naming.
- API versioning and compatibility rules.
- Local environment ports and service names.
- Contract changes that affect the other person's slice.
- End-to-end acceptance criteria.

One person must be named the final maintainer for each shared file. Avoid both people editing the same shared file simultaneously.

## 5. Dependency rules that make parallel work possible

1. **Contract before implementation:** the owning person writes the OpenAPI/event contract first.
2. **Mock-first UI:** each portal is developed against mock responses generated from the contract. No frontend waits for backend completion.
3. **No cross-service database access:** Person A must never query Person B's tables; Person B must never query Person A's tables.
4. **No shared entity classes:** use UUIDs and small API DTOs. Do not import another service's JPA entities.
5. **No synchronous call chains for ordinary workflows:** use Kafka for purchase-to-loyalty and downstream notifications/analytics. Use REST only when an immediate answer is necessary.
6. **Gateway is not a backend monolith:** it routes and applies edge concerns only.
7. **No speculative service splitting:** each named service is a deployable Spring Boot application with its own responsibility; do not create additional services for every table.
8. **Independent run:** each owner must provide a local profile and mock/stub configuration so their slice can be demonstrated without the other slice running.

## 6. Workload balancing and scope guard

Person B owns four domain services with the highest transaction complexity. Person A owns three platform services and the business portal. To keep work balanced:
- Person A establishes repository/build conventions and gateway/security foundation early.
- Person B starts with Customer + Purchase contracts and a vertical slice, not all four services at once.
- Campaign, Notification, and Analytics are **not assigned as immediate parallel work**. They are Phase 2 extensions after the core loop. At that point, assign Campaign + Notification to Person A and Analytics read model to Person B, unless team capacity suggests otherwise.
- Avoid building every PRD feature before the core purchase-to-reward loop works.

## 7. File and directory ownership

| Area | Owner |
|---|---|
| `services/api-gateway/**` | A |
| `services/identity-service/**` | A |
| `services/business-service/**` | A |
| `services/customer-service/**` | B |
| `services/purchase-service/**` | B |
| `services/loyalty-service/**` | B |
| `services/rewards-service/**` | B |
| `frontend/business-portal/**` | A |
| `frontend/customer-portal/**` | B |
| `contracts/identity/**`, `contracts/business/**` | A |
| `contracts/customer/**`, `contracts/purchase/**`, `contracts/loyalty/**`, `contracts/rewards/**` | B |
| `contracts/shared/**` | Joint approval; one designated editor per change |
| `infra/docker/**`, root build/CI | A as maintainer; B reviews |
| `docs/architecture/**` | Joint review; assign one editor per document |

## 8. Handoff format

(Unchanged. Handoffs are labelled Person A, Person B or Joint and stored in `docs/handoffs/`.)


Every completed phase handoff must include:
- What is complete.
- Exact services/modules changed.
- API/event contract version.
- How to run locally.
- Tests run and results.
- Known limitations.
- Environment variables required (names only; never secrets).
- Screenshots or a short recording for UI work.
- Explicit statement: `READY_FOR_INTEGRATION: YES/NO`.

## 9. Ownership clarifications from Phase 0 (accepted ADRs)

| Item | Owner | Source |
|---|---|---|
| Owner and staff identities, **authoritative role grants**, active-business selection, refresh sessions, CSRF tokens, service tokens (client credentials), JWKS | A (Identity) | ADR-002, ADR-004, ADR-005 |
| **Customer OTP request/verify**, customer identities (`customerId = sub`) and the internal customer-contact endpoint used by Customer Service | A (Identity). Added to Person A's scope; the original work plan listed owner/staff only. | ADR-003 |
| Durable owner-registration workflow, staff directory (display copy of role), identity-operations worker, `businessCode` | A (Business) | ADR-002, ADR-011 |
| Gateway route order, CORS allowlist, Redis rate limits, blocking `/internal/**` | A (Gateway) | ADR-005 |
| `CustomerRegistered` / membership / erasure events (outbox), erasure coordination, customer summary projection | B (Customer) | ADR-006, ADR-011, ADR-012 |
| Customer-link projections in Purchase, Loyalty and Rewards | B | ADR-006 |
| Loyalty holds API, program versions, balance events (`LoyaltyAwarded`/`Reversed`/`Adjusted`/`Redeemed`) | B (Loyalty) | ADR-007, ADR-008, ADR-010 |
| Reward eligibility, `RewardUnlocked` per reward, redemption state machine and recovery, verification proof, **in-app reward notifications** | B (Rewards) | ADR-007, ADR-008, ADR-009, ADR-013 |
| Business Portal: registration status polling, business selection/switching, staff activation codes, two-step verification UI with `REDEEMING` handling | A | ADR-002, ADR-004, ADR-008, ADR-009 |
| Customer Portal: OTP flow, `CUSTOMER_LINK_PENDING` loading state, redemption status polling, notification list, erasure request | B | ADR-003, ADR-006, ADR-008, ADR-012, ADR-013 |
| `contracts/shared/**`, `docs/decisions/**`, `docs/product/**` | Project owner approves; Claude edits only with approval | ADR-001 |
| Erasure participation (each service erases its own data) | Every service owner | ADR-012 |

No new microservice is added. The MVP remains the 7 services in §2–§3, and Campaign, Notification and Analytics remain later services (§6).
