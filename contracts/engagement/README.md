# Engagement contracts (v1): missions, challenges, streaks, badges

Owner: Person B (Engagement Service). Business Portal engagement screens: Person A.
- HTTP API: `contracts/engagement/openapi.yaml`.
- Events: `contracts/events/engagement/`.
- Bonus integration: `contracts/loyalty/openapi.yaml` (`/internal/v1/loyalty/bonuses`) and `contracts/events/loyalty/LoyaltyBonusAwarded.v1`.

Binding decisions: ADR-015 (G1–G16) and the Phase 6 decisions E1–E12 below (approved 2026-11-29, decision log OI-12).

## 0. Phase 6 decisions (E1–E12)

| # | Decision |
|---|---|
| E1 | **Business time zone:** per-business setting `timeZone` (IANA, default `Asia/Kolkata`, matching D2), stored by Engagement and changed by owners and managers. Calendar days are computed from `purchasedAt` in that zone, never the server zone or the arrival time. Timestamps are stored in UTC; local dates are stored as `date`. |
| E2 | **Qualifying purchase:** a `PurchaseCreated` (status COMPLETED) with `amount ≥` the mission's (or the streak's) `minimumPurchaseAmount`. A **visit** is a business-local day with at least one qualifying purchase; several purchases on one day are one visit. |
| E3 | **Mission types and metrics:** `VISIT_COUNT`, `PURCHASE_COUNT` (optional rolling `withinDays`), `CONSECUTIVE_VISIT_DAYS` (longest run of consecutive visit days inside the window), `LOYALTY_EARNED` (EARN minus REVERSAL of the same purchases), and `COMBINATION` (2–3 different goals, all required). Only purchases with `startsAt ≤ purchasedAt < endsAt` count, and for JOIN_REQUIRED only from `joinedAt`. |
| E4 | **Derived progress:** facts are stored per source ID (purchase, ledger entry). Progress is **recomputed** from the facts on every relevant event: never `+1`. Duplicates, re-publications and out-of-order events therefore cannot double-count. Each change records its `sourceType` and `sourceId`. |
| E5 | **Completion exactly once:** unique `(mission, customer)` completion, written with the `MissionCompleted` outbox row in one transaction. While a mission is PAUSED, progress is recorded but it does not complete; on resume, everyone who meets the goal completes. **AUTO missions** create a participation at the first counted activity, unless `maxParticipants` is reached. **JOIN_REQUIRED missions:** the join is idempotent and unique, and the limit is checked under a lock on the mission row. |
| E6 | **Late events:** an event whose `purchasedAt` is inside the window still counts while the mission is ACTIVE or PAUSED. A scheduled job ends missions 24 hours after `endsAt` (a grace period for late delivery). After ENDED nothing changes. |
| E7 | **Cancellation correction:** `PurchaseCancelled` marks the fact cancelled. Progress of **incomplete** participations and **current** streaks are recomputed (`MissionProgressUpdated` / `StreakUpdated` with `sourceType PURCHASE_CANCELLATION`). Completed missions and challenges, unlocked badges, reached milestones and granted bonuses are **never revoked**: an audit entry `ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION` is written and counted in the business summary. A cancellation that arrives before its purchase is remembered, so the purchase never counts (as in Loyalty). |
| E8 | **Streak algorithm:** see §3. Visit days form runs. Two visit days are in the same run when they are at most `allowedGapDays + 1` days apart. `current` is the number of visit days in the run that ends at the last visit, if `today − lastVisit ≤ allowedGapDays + 1`; otherwise 0 and BROKEN. `longest` is the maximum ever, never reduced. Milestones fire once per `(milestone, run start)`. |
| E9 | **Badges:** after each applied event the customer's ACTIVE badges are evaluated against the current metric values: visits, purchases, longest streak, missions completed, loyalty earned. Unlocks are unique `(badge, customer)`, never repeated and never revoked. A badge activated later unlocks at the customer's next applied event; there is no mass back-fill. |
| E10 | **Achievement history:** one append-only table with entries of kind `BADGE_UNLOCKED`, `MISSION_COMPLETED`, `CHALLENGE_COMPLETED` and `STREAK_MILESTONE`. Each entry stores its source reference and an idempotency key. A trigger forbids updates and deletes. |
| E11 | **Outcomes (bonus):** on completion the outcome status is `PENDING`. A worker calls Loyalty `POST /internal/v1/loyalty/bonuses` with `bonusId = completionId`. **Success** → `GRANTED`. **Unknown answer** (timeout or 5xx) → read `GET …/bonuses/{id}` first, then retry with backoff. **Definitive rejection** → `FAILED` with an audit entry, shown to the business. The bonus type must match the café's program, checked at activation. |
| E12 | **Security:** roles as in the OpenAPI table. Customers see only their own café's items, through the customer-link projection (ADR-006); joining needs an ACTIVE membership. There is no endpoint that writes progress, streaks, completions or achievements. Owners and managers see participants by customer ID; names come from Customer Service. |

## 1. Consumed events (group `engagement-service-v1`)

| Topic | Event | Effect |
|---|---|---|
| `growloop.purchase.events.v1` | `PurchaseCreated` | Upsert the fact `visit_purchases(purchase_id PK, customer, business, purchased_at, local_date, amount, cancelled=false)`, then re-evaluate (§2). |
| `growloop.purchase.events.v1` | `PurchaseCancelled` | Mark the fact cancelled (or record a cancellation tombstone if the purchase is not known yet), then re-evaluate. |
| `growloop.loyalty.events.v1` | `LoyaltyAwarded`, `LoyaltyReversed` with `sourceType PURCHASE` | Upsert `loyalty_earnings(ledger_entry_id PK, purchase_id, delta, posted_at)`, then re-evaluate LOYALTY_EARNED goals and badges. |
| `growloop.loyalty.events.v1` | other types (Adjusted, Redeemed, BonusAwarded) | Inbox only (ignored for progress; a bonus never earns progress). |
| `growloop.customer.events.v1` | `CustomerRegistered` | Customer-link projection (ADR-006). |

**Validation (poison → `<topic>.dlt`):**
- envelope, `eventVersion 1` and payload fields;
- `envelope.businessId == payload.businessId` and Kafka key `== customerId`;
- money as two-decimal INR; `purchasedAt` in UTC.

**Inbox:** `processed_events`; a duplicate is skipped.

**Transient errors → bounded retries, then DLT:**
- the database is unavailable;
- no customer link yet (retried: the membership event arrives shortly).

**Transaction:** each event's facts, progress, completions, streak, milestones, achievements, the outbox rows and the inbox row commit in **one local transaction**. The offset is committed afterwards. The customer's engagement row is locked (`SELECT … FOR UPDATE`), so concurrent events for one customer are serialized.

## 2. Re-evaluation (per customer and business)
1. Load the customer's non-cancelled qualifying facts.
2. **Missions:** for every ACTIVE or PAUSED mission:
   - compute each goal from the facts inside the window (and after the join);
   - create an AUTO participation at the first counted activity, if there is room;
   - if the progress changed, update it and publish `MissionProgressUpdated`;
   - if all goals are met, the mission is ACTIVE and it is not completed yet: insert the completion, publish `MissionCompleted`, set the outcome `PENDING`, and write the achievement.
3. **Challenges:** complete when all their missions are completed inside the challenge window.
4. **Streak:** recompute it (§3). Publish `StreakUpdated` if it changed, and `StreakMilestoneReached` for each newly reached milestone.
5. **Badges:** evaluate (E9).

## 3. Streak examples (`allowedGapDays = 0`, time zone Asia/Kolkata)

| Visits (purchase times in IST) | Visit days | Today | current / longest | Status |
|---|---|---|---|---|
| 1 Dec 09:00, 1 Dec 18:00 | 1 Dec | 1 Dec | 1 / 1 | ACTIVE (same day counts once) |
| + 2 Dec 08:00, 3 Dec 23:50 | 1–3 Dec | 3 Dec | 3 / 3 | ACTIVE, milestone 3 |
| (no visit on 4 Dec) | 1–3 Dec | 4 Dec | 3 / 3 | ACTIVE (a visit today keeps it going) |
| (no visit on 4 Dec) | 1–3 Dec | 5 Dec | 0 / 3 | BROKEN |
| + 6 Dec 00:10 IST (= 5 Dec 18:40 UTC) | 1–3, 6 Dec | 6 Dec | 1 / 3 | ACTIVE: the day is 6 Dec in IST, not 5 Dec in UTC |
| Late event for 4 Dec arrives on 6 Dec | 1–4, 6 Dec | 6 Dec | 1 / 4 | 1–4 Dec is now a run of 4, so longest becomes 4. The 6 Dec run is still 1 (5 Dec missing) |
| The 2 Dec purchase is cancelled | 1, 3, 4, 6 Dec | 6 Dec | 1 / 4 | longest is never reduced (E8). Current is recomputed |

With `allowedGapDays = 1`, the visits 1, 3 and 5 Dec form one run (current 3), and the streak stays ACTIVE until 7 Dec.

## 4. Published events (`growloop.engagement.events.v1`, key customerId, outbox)
`MissionStarted`, `MissionProgressUpdated`, `MissionCompleted`, `ChallengeCompleted`, `StreakUpdated`, `StreakMilestoneReached`, `BadgeUnlocked` (all v1). There is no MVP consumer. Engagement creates the topic and its DLT; retention 14 days.

## 5. Database guarantees
- **Facts:** `visit_purchases(purchase_id)` and `loyalty_earnings(ledger_entry_id)` are primary keys, so a duplicate cannot add a fact.
- **Participation and completions:** `mission_participations` unique `(mission_id, customer_id)`; `mission_completions` unique `(mission_id, customer_id)`; `challenge_completions` unique `(challenge_id, customer_id)`.
- **Achievements:** `achievements` unique `(badge_id, customer_id)` for badges; unique `(kind, source_key)` for every entry; append-only by trigger.
- **Streak milestones:** unique `(customer_id, business_id, milestone, run_started_on)`.
- **Configuration locks:** mission goals are locked after activation, and badge conditions are locked after activation (triggers and checks).

## 6. Reconciliation and operations
- **Reconciliation** (hourly and at startup) recomputes IN_PROGRESS progress and current streaks from the facts.
  - Differences in **derived** values are corrected, logged and audited (`ENGAGEMENT_RECONCILED`).
  - Completions, achievements, milestones and bonuses are never changed.
- **Outcome worker:** retries PENDING bonuses as in E11; the age of the oldest PENDING bonus is a metric.
- **End job:** ends missions and challenges 24 hours after `endsAt` (E6).
- **Metrics:** `growloop.engagement.events` (type, outcome), `growloop.engagement.missions.completed`, `growloop.engagement.streak.updates`, `growloop.engagement.badges.unlocked`, `growloop.engagement.outcomes` (result), `growloop.engagement.dead_letters`, `growloop.engagement.reconciliation.corrections`, and Kafka consumer lag.
- **Commands:** `make engagement-events`, `make engagement-dead-letters`.
