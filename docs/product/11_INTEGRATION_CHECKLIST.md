# 11 — Integration Checklist and Acceptance Gates

## 1. Contract readiness

- [ ] Service list and owners agreed.
- [ ] API base paths and endpoint shapes frozen.
- [ ] JWT issuer/audience/claims/roles agreed.
- [ ] Customer registration/OTP ownership agreed.
- [ ] Business registration orchestration agreed.
- [ ] Purchase event schema agreed.
- [ ] Loyalty idempotency and reversal behaviour agreed.
- [ ] Reward redemption and loyalty debit/reservation flow agreed.
- [ ] Error response schema agreed.
- [ ] Ports, environment variables, and Docker service names agreed.
- [ ] **[Phase 0]** ADR-001…ADR-014 accepted; open items OI-1 (resolved: internal lookup) and OI-5 (resolved: per-phase machine-readable contracts).

## 2. Independent development readiness

- [ ] Person A can run Gateway/Identity/Business without Person B's services.
- [ ] Person B can run Customer/Purchase/Loyalty/Rewards without Person A's services, using documented auth mocks/dev profile where necessary.
- [ ] Business Portal runs against mock API fixtures.
- [ ] Customer Portal runs against mock API fixtures.
- [ ] Mock fixtures validate against OpenAPI contracts.
- [ ] Each service has its own database credentials and migrations.
- [ ] No service imports another service's JPA entities.

## 3. Core end-to-end acceptance

### Business onboarding
- [ ] Owner registers and logs in.
- [ ] Business profile can be created/updated.
- [ ] Public join slug resolves correct business.
- [ ] QR route contains no secrets.
- [ ] Staff role assignment follows permission rules (ADR-011 §3).
- [ ] Registration survives an Identity outage (retry → COMPLETED) and compensates on an invalid ticket (ADR-002).
- [ ] Multi-business staff select/switch business; a forged `businessId` is rejected (ADR-004).
- [ ] Refresh rotation, reuse detection, CSRF and Origin checks, and cookie flags verified (ADR-005).

### Customer onboarding
- [ ] Customer opens QR route.
- [ ] Correct business branding/public data is displayed.
- [ ] Customer registers and is associated with the business.
- [ ] Customer cannot access another customer's profile.
- [ ] Customer cannot switch business by editing a client-supplied ID.
- [ ] OTP rate limits and attempt limits enforced; the dev OTP adapter cannot start under `prod` (ADR-003).
- [ ] A just-registered customer gets `CUSTOMER_LINK_PENDING` (retryable) and then succeeds; no cross-tenant leakage (ADR-006).

### Purchase
- [ ] Authorized staff can find a customer.
- [ ] Staff can record a purchase.
- [ ] Invalid amounts/items are rejected.
- [ ] Duplicate idempotency key does not create duplicate purchase.
- [ ] Purchase history is visible to authorized staff and owning customer.
- [ ] Unauthorized cross-business reads are rejected.
- [ ] Cancellation creates an auditable state change.

### Loyalty
- [ ] Business can configure one active primary program.
- [ ] Eligible purchase awards expected points/stamps.
- [ ] Ineligible purchase awards nothing.
- [ ] Duplicate event does not duplicate ledger entry.
- [ ] Customer can see balance and ledger history.
- [ ] Cancellation creates a compensating ledger entry.
- [ ] Historical ledger records are not silently rewritten (no UPDATE/DELETE privilege on the ledger).
- [ ] Program edits create new versions; delayed events use the version effective at `purchasedAt` (ADR-010).
- [ ] Points truncate (₹250 → 20 at 10 per ₹100); money input with more than 2 decimals is rejected (ADR-010).

### Rewards
- [ ] Business can create/activate/deactivate reward.
- [ ] Customer can see active reward catalogue.
- [ ] Eligibility is checked server-side.
- [ ] Redemption code expires as configured.
- [ ] Staff can verify and redeem.
- [ ] Reuse/concurrent redemption is rejected.
- [ ] Loyalty debit/reservation happens exactly once.
- [ ] Redemption history is visible to customer/business as authorized.
- [ ] `REDEEMED` appears only after Loyalty confirms the debit; a Loyalty outage leaves `REDEEMING`, which recovers to one debit (ADR-008).
- [ ] Verification proof is bound to staff and business, expires in 2 minutes, and is single-use; all conditions are revalidated at redeem (ADR-009).
- [ ] `RewardUnlocked` emitted once per crossed reward with `rewardId`; in-app reward notifications shown (ADR-007, ADR-013).

### Account erasure (Phase 6; production gate in Phase 8)
- [ ] Customer erasure anonymizes personal data in every participating service and keeps ledger, purchase, redemption and audit integrity (ADR-012).

## 4. Microservices quality gates

- [ ] Every service is an independently runnable Spring Boot application.
- [ ] Every service owns its database/schema.
- [ ] No cross-service database access.
- [ ] Gateway contains no domain logic.
- [ ] REST calls have timeouts.
- [ ] Events have IDs, versions, timestamps, tenant context, correlation IDs.
- [ ] Outbox is used for reliable event publication.
- [ ] Consumers are idempotent.
- [ ] Dead-letter strategy exists for failed messages.
- [ ] Health/readiness endpoints exist.
- [ ] OpenAPI docs are published per service.

## 5. Security and quality gates

- [ ] Passwords are hashed.
- [ ] Tokens are validated for issuer, audience, signature, and expiry.
- [ ] Every protected service authorizes roles/ownership.
- [ ] No secrets committed.
- [ ] No raw OTP/token/redemption code in logs.
- [ ] CORS is restricted.
- [ ] Sensitive endpoints are rate-limited.
- [ ] `/internal/**` is unreachable through Gateway and rejects user tokens; service tokens are checked for `aud` and scope (ADR-005).
- [ ] Unit tests pass.
- [ ] Integration tests pass.
- [ ] Contract tests pass.
- [ ] Frontend typecheck/lint/build passes.
- [ ] Responsive/mobile checks pass.
- [ ] No production route uses mock data.

## 6. Final demo script

1. Start all dependencies and services with Docker Compose.
2. Log in as café owner.
3. Update café profile and display QR join link.
4. Open QR route as a new customer and register.
5. Log in as staff.
6. Search for the customer and record a purchase.
7. Show Purchase Service record and Kafka event.
8. Show Loyalty Service ledger award and updated balance.
9. Refresh customer portal and show progress.
10. Customer requests an eligible reward.
11. Staff verifies and redeems the code.
12. Attempt the same redemption again and show safe rejection.
13. Show business dashboard/history and audit records.
14. Demonstrate duplicate purchase request and duplicate event protection.
14a. Show the customer's in-app "reward unlocked" and "reward redeemed" notifications (ADR-013).
15. Demonstrate an unauthorized cross-customer or cross-business request being rejected.
