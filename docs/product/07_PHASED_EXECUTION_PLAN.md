# 07 — Phased Execution Plan and Claude Work Gates

> **Phase 0 revision (2026-11-28):** one developer delivers both workstreams (ADR-001). Additions required by the accepted ADRs are marked **[ADR-xxx]**. The original text is in commit `4108192`.

## Operating rule for every phase

Claude must:
1. Read the PRD and all relevant contracts.
2. Inspect the current repository before proposing edits.
3. State assumptions and list files it intends to create/change.
4. Produce a short implementation plan.
5. Implement only the current phase.
6. Run tests/build/lint relevant to the phase.
7. Report exact results and known gaps.
8. Stop and wait for approval before starting the next phase.

Claude must not silently skip a failed test, broaden scope, rewrite unrelated files, or move to the next phase automatically.

## Phase 0 — Contract alignment (both people; no feature coding)

**Goal:** remove ambiguity before code.

Tasks:
- Agree on Java/Spring Boot versions and Maven structure.
- Confirm identity/registration boundary.
- Confirm OTP development/production approach.
- Confirm how Rewards and Loyalty coordinate balance reservation/debit.
- Confirm JWT claims and roles.
- Confirm API error schema, ID format, currency and timestamps.
- Freeze v1 OpenAPI and event contracts.
- Agree local ports, service names, environment variables.

Exit gate:
- No unresolved contract affecting another person's implementation.
- Both portals can use sample JSON/mock APIs.
- Architecture decision records (ADRs) created for unresolved design choices.

**Status: completed 2026-11-28 (OI-1 and OI-5 resolved; see `09_PHASE_0_DECISION_LOG.md`).** Outputs: ADR-001…ADR-014, revised `04`/`05`/`06`, decision log, `PRD_CHANGE_REGISTER.md`, handoff `docs/handoffs/phase-0.md`. v1 contracts are frozen in `04`/`05`. Per OI-5 (resolved), OpenAPI/JSON Schema files are transcribed from them at the start of each implementing phase, before any code.

## Phase 1 — Repository and infrastructure skeleton

**Person A leads; Person B reviews and tests own service scaffold.**

Deliver:
- Maven parent/build convention.
- Service folder structure.
- React app structure for both portals.
- Docker Compose for PostgreSQL (separate databases and users), Kafka (KRaft) and **Redis (required, ADR-005)**. Ports and names per `09` §3.
- Re-verify and pin Spring Boot 4.1.x + Spring Cloud 2025.1.x (≥ 2025.1.2) from official sources **[ADR-014]**.
- `contracts/shared/` schemas (error, event envelope) **[OI-5]**.
- `platform-common` technical helpers only if needed: correlation ID, Problem Details, principal extraction, idempotency/outbox/inbox support **[ADR-004, ADR-006, ADR-011]**.
- Health check conventions.
- `.env.example` with placeholders only.
- CI workflow for build/test.
- README run instructions.

Do not implement all domain features in this phase.

Exit gate:
- Empty service skeletons start independently.
- Frontend apps start independently.
- Docker dependencies healthy.
- CI runs successfully.

## Phase 2 — Identity, business and customer foundation

**Person A**
- Identity Service: owner/staff login, RS256/JWKS, refresh sessions with rotation, reuse detection and CSRF, lockout, role grants, active-business selection, service tokens **[ADR-004, ADR-005]**.
- Identity customer OTP request/verify with the dev fixed-code adapter **[ADR-003]**.
- Business Service: profile, public join lookup, `businessCode`, join slug, **durable owner-registration workflow**, staff directory and identity-operations worker **[ADR-002, ADR-011]**.
- Gateway: ordered routes, JWT validation, CORS allowlist, Redis rate limits, `/internal/**` blocked **[ADR-005]**.
- Business Portal: shell, registration (with status polling), login, business selection, profile, QR join URL, staff management.

**Person B**
- Customer Service: profile (`customerId = sub`), memberships, consents, authenticated registration, **outbox publishing `CustomerRegistered`** **[ADR-003, ADR-006]**.
- Shared inbox/outbox implementation proven here first; customer-link projection consumers scaffolded in Purchase, Loyalty and Rewards **[ADR-006]**. **[Phase 2 Q1, approved]** In those three services, only the consumer, the inbox and the `customer_business_links` projection: no purchase, loyalty or reward logic.
- Customer Portal: shell, QR landing, OTP login, registration, `CUSTOMER_LINK_PENDING` handling.
- Verified mobile number fetched from Identity's internal contact endpoint at first registration (OI-1, ADR-003). Person A adds that endpoint in Identity.

Exit gate:
- Business owner can authenticate and retrieve business profile.
- Public join slug resolves correct business without exposing private data.
- Customer portal can render onboarding with mock API and later real API.
- Customer-business association tests pass.
- No frontend is coupled to service database internals.
- Registration recovery tests pass: Identity unavailable → retry → COMPLETED; invalid ticket → COMPENSATING → FAILED; duplicate request → same result **[ADR-002]**.
- Token tests pass: expired, wrong issuer/audience, tampered and `HS256` tokens rejected in every service; refresh reuse revokes the family; CSRF/Origin checks enforced **[ADR-005]**.
- Multi-business staff can select and switch business; a forged `businessId` is rejected **[ADR-004]**.

## Phase 3 — Purchase vertical slice

**Person B leads Purchase; Person A integrates Business Portal purchase UI against contract.**

Deliver:
- Customer search API integration.
- Purchase create/history/cancel.
- Idempotency-Key enforcement.
- Outbox publisher and `PurchaseCreated`/`PurchaseCancelled` (keyed by `customerId`, no `eligibleForLoyalty`) **[ADR-011]**.
- Money validation per ADR-010 §1; cancellation by OWNER/MANAGER with a reason code.
- Business Portal purchase form and history.
- Customer Portal purchase history integration (mock until ready).

Exit gate:
- Staff can record one purchase.
- Repeated identical request with same idempotency key does not create duplicate purchase.
- Event is published only after DB commit.
- Unauthorized staff/customer cannot access another business/customer purchase.
- An unprojected customer returns retryable `CUSTOMER_LINK_PENDING`, and a retry with the same key succeeds once projected **[ADR-006]**.

## Phase 4 — Loyalty engine

**Person B owns service; Person A owns business configuration UI.**

Deliver:
- Program create/update/activate/deactivate with **immutable versions** **[ADR-010]**.
- Stamp and points rules with explicit calculation logic (floor truncation; rules applied from the version effective at `purchasedAt`).
- Append-only loyalty ledger (DB privileges), account balance, **holds** (internal hold/consume/release API) **[ADR-008]**.
- Loyalty balance events (`LoyaltyAwarded`/`Reversed`/`Adjusted`/`Redeemed`) via outbox **[ADR-007]**.
- Customer summary projection in Customer Service **[ADR-011]**.
- Purchase event consumer with inbox idempotency.
- Customer loyalty dashboard/history.
- Business Portal loyalty configuration UI.

Exit gate:
- One eligible purchase awards exactly one expected loyalty transaction.
- Replayed Kafka event does not double-award.
- Ineligible purchase awards nothing.
- Purchase cancellation creates compensating ledger entry.
- Balance is derivable/reconcilable from ledger.
- Concurrent holds cannot exceed available balance; hold/consume/release are idempotent **[ADR-008]**.
- Negative balance after reversal is shown correctly; ineligible outcomes are recorded **[ADR-010]**.

## Phase 5 — Rewards and redemption

**Person B owns Rewards Service; Person A owns business reward management/verification UI.**

Deliver:
- Reward catalogue CRUD.
- Customer eligibility and redemption request.
- Secure one-time code.
- Staff verify/redeem operation.
- Customer reward history and status.
- Agreed Loyalty debit/reservation integration: state machine `RESERVING → ISSUED → REDEEMING → REDEEMED`, recovery worker **[ADR-008]**.
- Two-step verification with a bound 2-minute proof and full revalidation at redeem **[ADR-009]**.
- Balance projection from loyalty events; `RewardUnlocked` per `rewardId` **[ADR-007]**.
- **In-app reward notifications** (unlocked, redeemed, expired) in the Customer Portal **[ADR-013]**.

Exit gate:
- Ineligible customer cannot request reward.
- Valid reward can be redeemed once.
- Concurrent/replayed redemption attempts cannot redeem twice or debit twice.
- Expired/invalid code is rejected.
- Audit trail exists.
- Failure injection: Loyalty unavailable during request → `RESERVING` resolves to `ISSUED` or `FAILED`; during redeem → `REDEEMING` resolves to `REDEEMED` with exactly one debit **[ADR-008]**.
- A verification proof from another staff member or business, or one that has expired, is rejected **[ADR-009]**.
- `RewardUnlocked` is emitted once per crossed reward; reward notifications are visible to the customer **[ADR-007, ADR-013]**.

## Phase 6 — Customer engagement and gamification **[New: ADR-015]**

Person B owns the Engagement Service and Customer Portal engagement; Person A owns the Business Portal engagement screens, the Gateway route and the infrastructure baseline. Missions, challenges, visit streaks, badges and achievements derived from Purchase and Loyalty events; bonuses as Loyalty `BONUS` entries (`contracts/engagement`).

Exit gate: missions complete exactly once from trusted events; streaks follow the business time zone; badges unlock once; duplicate and out-of-order events change nothing twice; tenant isolation and security tests pass; both portals work against real services.

## Phase 7 — Campaigns, notifications and analytics (post-core)

Suggested assignment:
- Person A: Campaign Service + Notification Service + Business Portal campaign UI.
- Person B: Analytics Service/read model + Customer Portal offers/notifications UI.
- Joint: event contracts and end-to-end tests.

Build only basic predefined segments and one notification channel (OI-4). Notification consumes `RewardUnlocked`/`RewardRedeemed` for the external channel; decide whether the in-app feed moves from Rewards **[ADR-013]**. Campaign, Notification and Analytics join the erasure workflow **[ADR-012]**, as does Engagement **[ADR-015]**. Analytics must consume events or read APIs; it must not query other service databases.

Exit gate:
- Campaign can target a defined audience, preview recipients, activate, and track delivery/redemption.
- Notification failures are logged/retried.
- Basic metrics have documented formulas and date ranges.

## Phase 8 — End-to-end hardening and core MVP acceptance **[Moved from Phase 6 by ADR-015]**

Both people:
- Run end-to-end workflow.
- Add contract tests and Testcontainers integration tests.
- Test failure/retry/replay cases.
- Validate business/customer isolation.
- Fix accessibility/responsive defects.
- Verify empty/loading/error states.
- Update API docs and runbooks.
- **Customer erasure workflow** for Identity, Customer, Purchase, Loyalty, Rewards and Engagement **[ADR-012, ADR-015]**.
- Basic business dashboard from the summary endpoints **[ADR-011 §8]**.

Exit gate:
- All core MVP acceptance criteria in `11_INTEGRATION_CHECKLIST.md` pass.
- No critical/high security issues known.
- No mock data in production paths.
- Both portals work against real services through Gateway.

## Phase 9 — Production readiness

Joint:
- Docker images and deployment manifests.
- GitHub Actions CI/CD.
- AWS environment configuration.
- Secrets management.
- Observability and alerting.
- Backup/restore test.
- Load and security tests.
- Operational runbook.

Exit gate:
- Reproducible deployment.
- Health/readiness checks.
- Restore process verified.
- No secrets in repository.
- Performance targets measured, not merely claimed.
- End-to-end customer erasure verified in a deployed-like environment; retention period (OI-2) confirmed **[ADR-012]**.
- Production SMS/OTP provider configured; dev OTP adapter proven unable to start in `prod` (OI-3) **[ADR-003]**.

## Stop conditions

Stop and ask the user/team when:
- A contract is missing or contradictory.
- A requested feature is outside MVP scope.
- A database ownership boundary would be crossed.
- A service needs a new dependency not in the approved stack.
- A test fails and root cause is unclear.
- A change breaks another person's contract.
- More than one reasonable business interpretation exists.
