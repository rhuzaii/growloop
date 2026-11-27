# Person A — Platform and Business Portal Work Plan

## Ownership boundary
You own API Gateway, Identity Service, Business Service, staff membership/roles, Business Portal, root build/CI/local infrastructure baseline. You do not own Customer, Purchase, Loyalty, Rewards services or Customer Portal.

## Service deliverables
### API Gateway
- Route requests to independently deployed services.
- CORS, correlation ID, rate limiting hooks, health routing.
- No domain logic and no database.

### Identity Service
- Business owner and staff identity lifecycle.
- Password hashing, login, JWT issue/refresh/revocation per approved decision.
- JWT issuer/JWK publication and security documentation.
- Identity must not own business profile or customer profile.

### Business Service
- Business profile/settings.
- Public join slug and QR join URL.
- Staff membership and roles, if this is the agreed ownership boundary.
- Public business lookup returns only safe fields.

## Business Portal deliverables
- Authentication and app shell.
- Business profile and settings.
- Staff management.
- QR join link display/download.
- Dashboard shell.
- Customer list/search/profile views through Customer API.
- Purchase entry/history through Purchase API.
- Loyalty program configuration through Loyalty API.
- Reward catalogue and staff redemption verification through Rewards API.
- Campaign UI only in the later approved phase.

## Person A phase checklist

### Phase 0 — Contract alignment (no feature coding)
- Confirm exact Java/Spring Boot versions, Maven structure, JWT issuer/audience/claims/roles.
- Agree business registration orchestration and failure compensation.
- Agree staff membership source of truth.
- Agree public QR slug and customer onboarding contract with Person B.
- Agree API error format, ports, environment variables and shared naming.
- Freeze shared contracts with Person B.

### Phase 1 — Repository/infrastructure foundation
- Establish root Maven build conventions and service skeleton pattern.
- Establish Gateway, Identity, Business service skeletons.
- Establish Business Portal skeleton.
- Create local Docker Compose integration with separate service databases and Kafka.
- CI build/test baseline and `.env.example`.
- Ensure Person B can add their own service modules without editing your owned modules.

### Phase 2 — Identity/business foundation
- Implement Identity auth and JWT.
- Implement Business profile and public join lookup.
- Implement Gateway routes and security boundary.
- Implement Business Portal auth, profile, QR join link.
- Use mock fixtures for customer/purchase/loyalty/reward screens.

### Phase 3 — Purchase UI integration
- Build staff purchase-entry UI and history UI against Person B's approved OpenAPI/mock.
- Do not implement purchase business logic in the Business Service or Gateway.
- Verify error/loading/success/duplicate-submission states.

### Phase 4 — Loyalty configuration UI
- Build loyalty program configuration screen against Person B's contract.
- Support stamp and points configuration forms as specified.
- Do not calculate authoritative loyalty awards in React.

### Phase 5 — Rewards UI
- Build reward management and staff verification screens against Rewards API.
- Show invalid, expired, already redeemed and successful states.
- Do not implement redemption state in Business Service.

### Phase 6 — Integration/hardening
- Integrate both portals through Gateway.
- Validate owner/manager/staff permissions.
- Test cross-business access denial and API error handling.
- Run end-to-end acceptance flow with Person B.

### Phase 7 — Later engagement features
- Own Campaign Service and Notification Service only after Phase 6 passes.
- Coordinate event contracts before implementation.
- Build campaign management screens and delivery status views.

### Phase 8 — Production readiness
- Own deployment/CI integration baseline with Person B review.
- Add deployment config, secrets integration, health checks, logs, metrics and runbooks.
- Never put secrets in source control.

## Person A's definition of done
- Owned Spring Boot services run independently.
- OpenAPI docs and tests exist.
- Business Portal uses Gateway APIs and has no production mock data.
- Business roles are enforced server-side.
- No cross-service database access.
- Handoff template completed with READY_FOR_INTEGRATION.

## Phase 0 scope changes (accepted ADRs, 2026-11-28)
- **Identity also owns customer OTP request/verify and customer identities** (ADR-003), role grants and active-business selection (ADR-004), refresh sessions with rotation, reuse detection and CSRF, plus service tokens and JWKS (ADR-005). Identity makes no outbound calls (ADR-002).
- **Business coordinates owner registration as a durable workflow** and staff provisioning and role changes through an identity-operations worker. Business never handles passwords (ADR-002). It also owns `businessCode` (ADR-011).
- **Gateway:** ordered routes (`04` §10), JWT validation, strict CORS, Redis rate limits, `/internal/**` blocked (ADR-005).
- **Business Portal:** registration status polling, business selection/switching, staff activation codes, two-step redemption verification with `REDEEMING` handling (ADR-002, ADR-004, ADR-008, ADR-009); basic dashboard (ADR-011 §8).
- Phase 2 now includes the OTP and service-token work. Phase 7 Notification consumes `RewardUnlocked`/`RewardRedeemed` (ADR-013) and joins erasure (ADR-012).
