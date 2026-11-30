# engagement-service

**Owner:** Person B · **Port:** 8087 · **Database:** `engagement_db` (user `engagement_svc`, owned exclusively) · **Package:** `com.growloop.engagement`

## Responsibility
Missions, challenges, visit streaks, badges and achievements (gamification).
- Progress is derived **only** from trusted purchase and loyalty events.
- Completion outcomes (loyalty bonuses) are requested from Loyalty through its internal API.

Binding decisions: ADR-015 (G1–G16) and the Phase 6 decisions E1–E12 in `contracts/engagement/README.md`, plus ADR-006 (customer link), ADR-010.
Contracts: `contracts/engagement/openapi.yaml`, `contracts/events/engagement/`, and Loyalty's `/internal/v1/loyalty/bonuses` (`contracts/loyalty/openapi.yaml`).

## Phase 8 addition (customer erasure, ADR-012, ADR-015)
- Consumes `CustomerMembershipStatusChanged`: an `ERASED` link ends the customer access to missions and badges; an older version never reactivates it.
- Consumes `CustomerErasureRequested`: Engagement holds only customer IDs with mission, streak, badge and achievement facts, so it keeps every row and confirms through its outbox on `growloop.privacy.erasure-confirmations.v1`.

## Phase 6 status
- **Configuration (owners and managers):**
  - **Settings:** per-café time zone (default `Asia/Kolkata`) and streak rules (enabled, 0–3 missed days allowed, milestones, minimum purchase), changed with `If-Match`. A change queues a re-evaluation of the café.
  - **Missions:** visits, purchases (optional rolling days), consecutive visit days, loyalty earned, or a combination of 2–3 goals; a minimum purchase, dates, AUTO or JOIN_REQUIRED participation, a participant limit, and an optional loyalty bonus.
    - Lifecycle: DRAFT → ACTIVE ⇄ PAUSED → ENDED → ARCHIVED.
    - Goals are locked after the first activation (trigger).
  - **Challenges** group 2–5 missions. **Badges** unlock on visits, purchases, longest streak, missions completed or loyalty earned; the condition is locked after activation.
- **Engine (consumer group `engagement-service-v1`):**
  - consumes `PurchaseCreated` and `PurchaseCancelled` (`growloop.purchase.events.v1`), and `LoyaltyAwarded` / `LoyaltyReversed` (`growloop.loyalty.events.v1`);
  - stores **facts** by source ID (`visit_purchases`, `loyalty_earnings`);
  - **recomputes** progress, streaks and badges from the facts on every event, never "+1", so duplicates and out-of-order events cannot double-count;
  - one local transaction per event: facts, progress, completions, achievements, outbox rows and the inbox row;
  - the customer's row is locked, so events for one customer are serialized;
  - poison messages go to `<topic>.dlt`; a missing customer link is transient.
- **Exactly once:** unique `(mission, customer)` and `(challenge, customer)` participations; a completed participation is final (trigger); achievements are append-only with unique `(kind, source_key)` and one unlock per badge and customer; streak milestones are unique per run.
- **Time zone:** a visit is a café-local calendar day (from `purchasedAt`) with at least one qualifying purchase.
- **Cancellation (E7):** unfinished progress and current streaks are recomputed. Completions, badges, milestones and bonuses are never revoked; such cases are audited (`ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION`) and counted in the business summary.
- **Outcomes worker:** grants PENDING bonuses through Loyalty with `bonusId = completionId`. On an unknown answer, it reads the bonus first, then retries with backoff. A definitive rejection becomes FAILED, with an audit entry.
- **Jobs:** re-evaluation requests (settings changes, resumed missions), the end job (missions and challenges end 24 hours after `endsAt`), and reconciliation at startup and hourly. Reconciliation corrects derived values only, audited as `ENGAGEMENT_RECONCILED`.
- **Customer API:** dashboard, missions (available and completed, join), mission detail, challenges (join), streak, badge collection with progress, achievement history. It has no endpoint that writes progress.
- **Events published** (outbox, `growloop.engagement.events.v1`, key customerId): `MissionStarted`, `MissionProgressUpdated`, `MissionCompleted`, `ChallengeCompleted`, `StreakUpdated`, `StreakMilestoneReached`, `BadgeUnlocked` v1.
- **Operations:**
  - metrics on this port only: `growloop.engagement.events`, `.missions.completed`, `.challenges.completed`, `.streak.updates`, `.badges.unlocked`, `.outcomes`, `.dead_letters`, `.reconciliation.corrections`;
  - `make engagement-events`, `make engagement-dead-letters`.

## Running locally
```bash
make env               # adds ENGAGEMENT_DB_PASSWORD and ENGAGEMENT_SERVICE_CLIENT_SECRET(+_SHA256)
make infra-ensure-dbs  # creates engagement_db in an existing volume
make run-identity      # restart Identity (new engagement-service client), then the other services
make run-engagement
```
The Gateway routes `/api/v1/engagement/**` here (`ENGAGEMENT_URI`, default `http://localhost:8087`).

## Tests
`./mvnw -pl services/engagement-service -am verify` runs:
- `StreaksTest`, `GoalsTest` (unit);
- `ProgressIT`, `StreakBadgeIT`, `OutcomeAndSecurityIT` (Testcontainers PostgreSQL and Kafka, with a fake Loyalty).

Manual guide: [`docs/testing/PHASE_6_MANUAL_TESTING_GUIDE.md`](../../docs/testing/PHASE_6_MANUAL_TESTING_GUIDE.md).
