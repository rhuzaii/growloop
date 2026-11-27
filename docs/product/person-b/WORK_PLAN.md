# Person B — Customer, Purchase and Loyalty Work Plan

## Ownership boundary
You own Customer, Purchase, Loyalty, Rewards services and Customer Portal. You do not own API Gateway, Identity, Business Service, Business Portal or root infrastructure files except by approved coordination.

## Service deliverables
### Customer Service
- Customer profile and business association.
- Customer-facing profile operations.
- Authorized business customer search.
- Consent/preferences fields where required.
- No password or OTP credential storage if Identity owns authentication.

### Purchase Service
- Manual purchase recording, items/description, amount, currency and status.
- Idempotency key enforcement.
- Purchase history and cancellation/reversal.
- Transactional outbox for committed purchase events.

### Loyalty Service
- One active primary program per business.
- Stamp or points rule calculation.
- Loyalty account, immutable ledger and balance.
- Purchase event consumer with inbox/idempotency.
- Reversal ledger entries for cancelled purchases.
- Loyalty balance and transaction APIs.

### Rewards Service
- Reward catalogue and active state.
- Eligibility and redemption lifecycle.
- Secure one-time, expiring redemption codes.
- Atomic staff verification/redemption.
- Agreed idempotent loyalty reserve/consume/release interaction.

## Customer Portal deliverables
- QR landing and public business identification.
- Customer registration/login experience.
- Customer dashboard and loyalty progress.
- Loyalty transaction history.
- Purchase history.
- Reward catalogue and eligibility.
- Redemption code display/status/history.
- Customer profile/preferences.
- Mobile-first responsive UI.

## Person B phase checklist

### Phase 0 — Contract alignment (no feature coding)
- Agree customer OTP and identity ownership with Person A.
- Agree customer registration/association API.
- Agree purchase event payload and outbox/inbox behaviour.
- Agree points/stamps rule shapes and one-active-program constraint.
- Agree reward redemption consistency and loyalty debit/reservation.
- Freeze OpenAPI/event contracts jointly.

### Phase 1 — Repository/service skeletons
- Add Customer, Purchase, Loyalty, Rewards independent Spring Boot modules.
- Add independent DB configuration/migrations per service.
- Add Customer Portal React/TypeScript app.
- Use approved root build conventions; avoid editing Person A-owned build/Gateway files without coordination.
- Add health endpoints and local run instructions.

### Phase 2 — Customer foundation
- Implement customer profile and business association.
- Implement QR join landing and registration UI against contract mocks.
- Integrate public business lookup contract.
- Add customer ownership/business association tests.
- Use approved Identity/OTP integration boundary.

### Phase 3 — Purchase vertical slice
- Implement purchase create/read/history/cancel.
- Validate customer belongs to authenticated business.
- Enforce idempotency key.
- Add transactional outbox and PurchaseCreated/PurchaseCancelled events.
- Add integration tests for duplicate requests and unauthorized access.
- Integrate customer purchase history UI.

### Phase 4 — Loyalty engine
- Implement stamp and points rules.
- Implement ledger and balance.
- Consume purchase events idempotently.
- Publish LoyaltyAwarded/LoyaltyReversed/LoyaltyAdjusted/LoyaltyRedeemed for every ledger entry. ~~RewardUnlocked~~ moved to Rewards (ADR-007).
- Implement cancellation compensation.
- Integrate customer loyalty dashboard/history.
- Expose configuration APIs for Person A's Business Portal.

### Phase 5 — Rewards and redemption
- Implement catalogue, eligibility, redemption request and verification.
- Implement high-entropy expiring single-use codes; store hashes where feasible.
- Make concurrent/replayed redemption safe.
- Integrate approved Loyalty reserve/consume/release API.
- Integrate Customer Portal reward flow and Person A's Business Portal verification UI.

### Phase 6 — Integration/hardening
- Run end-to-end customer → purchase → loyalty → reward workflow.
- Add contract, integration and end-to-end tests.
- Validate duplicate Kafka event, cancellation, concurrency and tenant isolation.
- Remove production-path mocks.
- Complete handoff report.

### Phase 7 — Later analytics
- Own Analytics Service/read model only after Phase 6 passes.
- Consume events or use documented APIs; never query other service databases.
- Define metric formulas and date ranges before coding.

### Phase 8 — Production readiness
- Add service deployment config, resource/health checks, logs and metrics.
- Support CI/CD and deployment tests with Person A.
- Validate backup/restore and failure recovery.

## Person B's definition of done
- Owned services are independently runnable Spring Boot applications.
- Each service owns its database and migrations.
- Purchase-to-loyalty processing is reliable and idempotent.
- Loyalty ledger is auditable and balances are correct.
- Redemption cannot be duplicated under concurrent requests.
- Customer Portal uses Gateway APIs and is mobile-first.
- OpenAPI/event docs and tests exist.
- Handoff template completed with READY_FOR_INTEGRATION.

## Phase 0 scope changes (accepted ADRs, 2026-11-28)
- **Customer:** `customerId` = Identity `sub`; authenticated registration without `otp` (ADR-003); outbox events `CustomerRegistered`/membership/erasure from **Phase 2** (ADR-006); erasure coordination (ADR-012); customer summary projection in Phase 4 (ADR-011).
- **Purchase, Loyalty, Rewards:** customer-link projections with readiness handling (`CUSTOMER_LINK_PENDING`) (ADR-006).
- **Loyalty:** immutable program versions, precise money and rounding rules, exact reversals, deferred partial refunds and expiry (ADR-010); holds API (ADR-008); balance events for every ledger entry. Loyalty no longer emits `RewardUnlocked` (ADR-007).
- **Rewards:** owns eligibility and emits `RewardUnlocked` per `rewardId` (ADR-007); `REDEEMING` state and recovery worker (ADR-008); verification proof and limits (ADR-009); in-app reward notifications (ADR-013).
- **Customer Portal:** OTP flow, pending-link loading state, redemption status polling, notifications, erasure request.
