# Claude Phase Handoff — Phase 6 (Customer engagement and gamification)

- **Project:** GrowLoop
- **Owner:** Joint. Person B: Engagement Service, Loyalty bonus API, Rewards bonus handling, Customer Portal engagement. Person A: Business Portal engagement screens, Identity client and Gateway route (configuration only), infrastructure and Makefile. One developer and approver (ADR-001).
- **Phase / task:** Phase 6 (`07` Phase 6, re-planned by ADR-015: the old Phase 6 hardening is now Phase 8, production readiness Phase 9)
- **Branch / commit:** `main`. Contracts committed in `94cb238` (not pushed). Implementation **uncommitted**, awaiting approval.
- **Contract version:** v1. ADR-015 (G1–G16) and decisions E1–E12 approved 2026-11-29 (decision log OI-12; PRD change register P-29).

## Implemented
- **Engagement Service (B, new, port 8087, `engagement_db`):**
  - **Configuration** (owners and managers):
    - per-café time zone and streak rules, with `If-Match`;
    - missions: visits, purchases (optional rolling days), consecutive visit days, loyalty earned, or a combination; minimum purchase, window, AUTO or JOIN_REQUIRED, participant limit, optional loyalty bonus; lifecycle DRAFT → ACTIVE ⇄ PAUSED → ENDED → ARCHIVED; goals locked after activation (trigger);
    - challenges (2–5 missions);
    - badges (condition locked after activation).
  - **Engine:**
    - consumes purchase and loyalty events (inbox, schema, key and tenant checks, DLT);
    - stores facts by source ID and **recomputes** progress, streaks and badges from them, never "+1";
    - one local transaction per event, with the customer row locked.
  - **Exactly once:** unique participations, a completed participation is final (trigger), append-only achievements with unique `(kind, source_key)` and one unlock per badge and customer, streak milestones unique per run.
  - **Time zone:** visits are café-local calendar days.
  - **Cancellation (E7):** unfinished progress and current streaks are recomputed. Completions, badges, milestones and bonuses are never revoked; such cases are audited and counted for the business.
  - **Outcomes worker:** bonus through Loyalty with `bonusId = completionId`. On an unknown answer it reads first, then retries; a definitive rejection becomes FAILED, audited.
  - **Jobs:** re-evaluation requests, end job (24 h grace), hourly reconciliation of derived values (audited).
  - **Customer API:** read-only, except joining.
  - **Events:** 7 engagement event types via the outbox.
  - **Metrics:** 8 metrics on the service port.
- **Loyalty (B):**
  - `POST`/`GET /internal/v1/loyalty/bonuses` (scope `loyalty.bonuses`), idempotent on `bonusId`, account row locked;
  - ledger entry `BONUS` with source `ENGAGEMENT` (`V5__bonus_entries.sql`, one bonus per completion);
  - `LoyaltyBonusAwarded` v1.
- **Rewards (B):** `LoyaltyBonusAwarded` is applied to the balance projection, so a bonus can unlock a reward.
- **Identity (A, configuration only):** service client `engagement-service` with scopes `loyalty.bonuses`, `loyalty.programs.read`; it has no hold scopes.
- **Gateway (A, configuration only):** route `/api/v1/engagement/**` → `ENGAGEMENT_URI`, bearer required, rate limit 300 per minute per subject.
- **Infrastructure (A):**
  - `engagement_db` and role (the init script is now idempotent per database);
  - `make infra-ensure-dbs`, `make run-engagement`, `make engagement-events`, `make engagement-dead-letters`;
  - `.env.example` keys.
- **Business Portal (A):** **Engagement** (owners and managers) with:
  - summary metrics, recent activity with customer names, the streak table, and time-zone and streak settings;
  - **Missions:** list with status filter; create and edit with preview; activate, pause, resume, end and archive behind confirmations; participants with progress and bonus status;
  - **Challenges:** create, activate, end, archive; participants;
  - **Badges:** create with preview; activate and deactivate; unlocks;
  - BONUS label in loyalty activity.
- **Customer Portal (B):**
  - **Progress:** visit streak with a 14-day strip and the next milestone; missions with join and progress bars; challenges; the badge collection, locked with progress or unlocked; completed missions with bonus status; achievement history;
  - mission detail; a **Home** summary; BONUS label.

## Found and fixed during real-stack testing
- **What failed:** the hourly outbox purge in Engagement also deleted from `idempotency_records`. That table exists in Rewards (the code was copied) but not in Engagement, so the job failed at every run, starting at startup.
- **Effect:** no data effect. The outbox purge ran before the failing statement.
- **Why tests missed it:** the scheduler's error was only logged, so no test failed.
- **Fix:** the statement was removed. The regression test `OutcomeAndSecurityIT.theHourlyPurgeRunsAgainstThisServicesSchema` runs the purge against the real schema.
- **After the restart:** the log has no errors, and reconciliation reports that derived values match the facts.

**Found by GitHub CI (Linux) after the first push:**
- **What failed:** renaming an active mission was refused with `MISSION_GOAL_LOCKED` when the client's start time had nanoseconds. Linux clocks give nanoseconds, while PostgreSQL stores microseconds, rounded.
- **Why it was missed locally:** macOS clocks give microseconds, which hid the problem.
- **Fix:** missions and challenges now treat start times within 1 µs as unchanged.
- **Test:** a deterministic test (`.123456789Z`) now fails on every platform without the fix.
- **Retry test:** the bonus-rejection test now retries an attempt that timed out on a loaded machine, as the worker does in production.

**Observed and expected:** on its first start, Engagement reads the full event history while its customer-link projection is still catching up. Two events were retried once (transient `CUSTOMER_LINK_PENDING`), then all 68 were processed; nothing was dead-lettered.

## Database migrations
| Service | Migration | Tables / changes |
|---|---|---|
| engagement | `V1__customer_link_projection.sql` | `customer_business_links`, `processed_events` |
| engagement | `V2__engagement.sql` | Facts: `visit_purchases`, `loyalty_earnings`. Settings and streaks: `engagement_settings`, `customer_engagement`, `streak_milestones`. Missions: `missions` (goal lock), `mission_participations` (completion final). Challenges: `challenges`, `challenge_missions`, `challenge_participations`. Badges and history: `outcomes`, `badges` (condition lock), `achievements` (append-only). Operations: `reevaluation_requests`, `outbox_events`, `audit_log` (append-only) |
| loyalty | `V5__bonus_entries.sql` | entry type BONUS, source type ENGAGEMENT, unique index one bonus per completion |

## API / event contract changes
- **Implemented as approved in `94cb238`:**
  - `contracts/engagement/openapi.yaml`, `contracts/engagement/README.md`;
  - `contracts/events/engagement/*` (7 schemas);
  - the Loyalty bonus endpoints and `LoyaltyBonusAwarded.v1`.
- **No changes to contracts during implementation.**

## Tests and results (2026-11-29)
| Command | Result |
|---|---|
| `./mvnw -pl services/engagement-service -am verify` | **45 tests, 0 failures**. Unit: StreaksTest 8, GoalsTest 7. Integration: ProgressIT 11, StreakBadgeIT 8, OutcomeAndSecurityIT 11 (1 new after the real-stack finding) |
| Loyalty `BonusIT` | 4 new; full Loyalty suite 68 passed (non-superuser database role) |
| Rewards `UnlockIT` | 9 passed (1 new: bonus entries) |
| Identity `CustomerOtpAndInternalIT` | 10 passed (engagement client) |
| Business Portal Vitest | 63 passed (11 new) |
| Customer Portal Vitest | 41 passed (8 new) |
| `make ci` (contracts, lint, typecheck, Vitest, builds, `./mvnw verify` for all modules) | **exit 0** (before the purge fix): 340 backend tests (platform-common 16, gateway 11, identity 29, business 16, customer 18, purchase 77, loyalty 68, rewards 61, engagement 44), 104 frontend tests, contracts valid (20 schemas, 105 checks) |
| Playwright `engagement.spec.ts`, real stack (8 services, Kafka) | **passed** (58 s), covering: <br>• mission created and activated in the portal, joined in the Customer Portal <br>• a ₹50 purchase not counted <br>• completion once, bonus GRANTED, one BONUS ledger entry (+2), balance 4 <br>• badge unlocked, achievements shown <br>• participants shown to the business <br>• another café refused (`404 MISSION_NOT_FOUND`) <br>• a cancellation after completion keeps the completion and is counted |
| Database check after the e2e run | 1 completion, 1 achievement, 1 GRANTED outcome, 1 BONUS entry, 1 `ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION` audit |
| gitleaks (git history; CI mode) | no leaks. Working-tree hits are only the git-ignored `.env`, `target/` build output and an already-reviewed doc line |

One `make ci` run failed once with a timing flake in the existing `auth.test.tsx` (4 s), while a gitleaks Docker scan was loading the machine. It passed 5 times afterwards, alone and in the CI step. The test was not changed.

## Manual verification
[`docs/testing/PHASE_6_MANUAL_TESTING_GUIDE.md`](../testing/PHASE_6_MANUAL_TESTING_GUIDE.md) covers the 19 scenarios. Screenshots from the real-stack run are in `docs/handoffs/phase-6-screenshots/`.

## Known limitations / follow-up
- **Manual streak testing:** purchase times are set by the server, so streaks across days need either several days or backdated test events published to Kafka (documented in the guide, local only).
- **Badge back-fill:** a badge activated later unlocks at the customer's next event; there is no mass back-fill (E9).
- **Participant names:** participant tables in the challenge and badge-unlock views show short customer IDs. The mission participant table and the dashboard resolve names.
- **Events:** engagement events have no consumer yet; Campaigns and Notifications are Phase 7.
- **Jobs:** they run in every instance; conditional updates and unique keys make that safe at MVP scale.
- **Development signing key:** without `JWT_PRIVATE_KEY_PATH`, restarting Identity requires restarting the other services.
- **CI:** CI does not run the Playwright tests (Phase 8 hardening).
