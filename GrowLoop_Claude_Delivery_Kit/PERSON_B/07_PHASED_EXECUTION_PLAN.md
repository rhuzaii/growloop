# 07 — Phased Execution Plan and Claude Work Gates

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

## Phase 1 — Repository and infrastructure skeleton

**Person A leads; Person B reviews and tests own service scaffold.**

Deliver:
- Maven parent/build convention.
- Service folder structure.
- React app structure for both portals.
- Docker Compose for PostgreSQL (separate DBs), Kafka, and optional Redis.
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
- Identity Service login/token foundation.
- Business Service profile and public join lookup.
- Gateway routing and JWT propagation/validation.
- Business Portal shell, auth flow, profile, QR join URL.

**Person B**
- Customer Service profile and business association.
- Customer Portal shell, QR landing page and registration screens using mocks.
- Finalize Customer API and registration identity handoff.

Exit gate:
- Business owner can authenticate and retrieve business profile.
- Public join slug resolves correct business without exposing private data.
- Customer portal can render onboarding with mock API and later real API.
- Customer-business association tests pass.
- No frontend is coupled to service database internals.

## Phase 3 — Purchase vertical slice

**Person B leads Purchase; Person A integrates Business Portal purchase UI against contract.**

Deliver:
- Customer search API integration.
- Purchase create/history/cancel.
- Idempotency-Key enforcement.
- Outbox publisher and `PurchaseCreated`/`PurchaseCancelled`.
- Business Portal purchase form and history.
- Customer Portal purchase history integration (mock until ready).

Exit gate:
- Staff can record one purchase.
- Repeated identical request with same idempotency key does not create duplicate purchase.
- Event is published only after DB commit.
- Unauthorized staff/customer cannot access another business/customer purchase.

## Phase 4 — Loyalty engine

**Person B owns service; Person A owns business configuration UI.**

Deliver:
- Program create/update/activate.
- Stamp and points rules with explicit calculation logic.
- Loyalty ledger and account balance.
- Purchase event consumer with inbox idempotency.
- Customer loyalty dashboard/history.
- Business Portal loyalty configuration UI.

Exit gate:
- One eligible purchase awards exactly one expected loyalty transaction.
- Replayed Kafka event does not double-award.
- Ineligible purchase awards nothing.
- Purchase cancellation creates compensating ledger entry.
- Balance is derivable/reconcilable from ledger.

## Phase 5 — Rewards and redemption

**Person B owns Rewards Service; Person A owns business reward management/verification UI.**

Deliver:
- Reward catalogue CRUD.
- Customer eligibility and redemption request.
- Secure one-time code.
- Staff verify/redeem operation.
- Customer reward history and status.
- Agreed Loyalty debit/reservation integration.

Exit gate:
- Ineligible customer cannot request reward.
- Valid reward can be redeemed once.
- Concurrent/replayed redemption attempts cannot redeem twice or debit twice.
- Expired/invalid code is rejected.
- Audit trail exists.

## Phase 6 — End-to-end hardening and core MVP acceptance

Both people:
- Run end-to-end workflow.
- Add contract tests and Testcontainers integration tests.
- Test failure/retry/replay cases.
- Validate business/customer isolation.
- Fix accessibility/responsive defects.
- Verify empty/loading/error states.
- Update API docs and runbooks.

Exit gate:
- All core MVP acceptance criteria in `11_INTEGRATION_CHECKLIST.md` pass.
- No critical/high security issues known.
- No mock data in production paths.
- Both portals work against real services through Gateway.

## Phase 7 — Campaigns, notifications and analytics (post-core)

Suggested assignment:
- Person A: Campaign Service + Notification Service + Business Portal campaign UI.
- Person B: Analytics Service/read model + Customer Portal offers/notifications UI.
- Joint: event contracts and end-to-end tests.

Build only basic predefined segments and one notification channel. Analytics must consume events or read APIs; it must not query other service databases.

Exit gate:
- Campaign can target a defined audience, preview recipients, activate, and track delivery/redemption.
- Notification failures are logged/retried.
- Basic metrics have documented formulas and date ranges.

## Phase 8 — Production readiness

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

## Stop conditions

Stop and ask the user/team when:
- A contract is missing or contradictory.
- A requested feature is outside MVP scope.
- A database ownership boundary would be crossed.
- A service needs a new dependency not in the approved stack.
- A test fails and root cause is unclear.
- A change breaks another person's contract.
- More than one reasonable business interpretation exists.
