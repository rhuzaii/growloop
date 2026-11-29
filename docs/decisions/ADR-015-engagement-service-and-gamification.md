# ADR-015 — Engagement Service for missions, challenges, streaks and badges (gamification)

- **ADR ID:** ADR-015
- **Status:** Accepted (2026-11-29, by the project owner: Option A, a new Engagement Service; engagement now, hardening later; outcomes as Loyalty BONUS entries). Phase 6 contract details E1–E12 are pending approval in `contracts/engagement/README.md`.
- **Date:** 2026-11-29
- **Owners:** Project owner. Proposed: Person B for Engagement Service and Customer Portal; Person A for Business Portal engagement UI, Gateway route and infrastructure baseline.
- **Decisions requested:** G1–G16 (below)
- **Areas:** product scope, phase plan, new service boundary, inter-service communication, data ownership

## Context

The Phase 6 brief asks for missions, challenges, visit streaks, badges and achievements, for both portals. Three approved documents conflict with it:

1. **Product scope.** The original PRD §1.4, "What GrowLoop is NOT", lists "A gamification platform". CLAUDE.md §1 forbids silently expanding scope, so adding gamification is a **scope addition** that needs the project owner's explicit decision and a PRD change register entry.
2. **Phase plan.** The approved `07` Phase 6 is end-to-end hardening and core MVP acceptance:
   - the customer erasure workflow (ADR-012);
   - the basic business dashboard from summary endpoints (ADR-011 §8; deferred there by D7 and R12).

   Phase 7 is campaigns, notifications and analytics. The brief replaces Phase 6 and names Phase 7 "Campaigns and Notifications".
3. **Architecture.** `03` §3 lists seven MVP services. None owns gamification, and the brief forbids creating one without an approved ADR.

Existing ownership that must not be duplicated:
- Purchase owns purchases.
- Loyalty owns balances and the append-only ledger (ADR-010).
- Rewards owns reward eligibility, unlocks and redemption (ADR-007/008/009).

## Options considered

| Option | For | Against |
|---|---|---|
| **A. New Engagement Service (recommended)** | Clear owner for engagement state. Consumes trusted events; never writes another service's data. Loyalty (financial ledger) and Rewards (redemption) stay small and focused. | One more service, database, topic and Gateway route. |
| B. Inside Loyalty | Loyalty already consumes purchase events. | Mixes engagement state into the financial ledger service. Larger blast radius for the most integrity-critical service. |
| C. Inside Rewards | Rewards already has a customer wallet. | Mixes unrelated domains into redemption, and Rewards would consume purchase events too. |
| D. Not now | Keeps the PRD as written. | Does not meet the brief. |

## Decision (Option A, accepted)

### G1 — Scope and PRD
- Gamification is **added** to the MVP as an engagement capability.
- PRD change register entry **P-29** (type: Addition) records that it reverses PRD §1.4's exclusion at the project owner's request.
- Kept modest and non-manipulative:
  - no loot boxes, random rewards or pay-to-progress;
  - no countdown pressure beyond a mission's real end date;
  - no hidden rules.

### G2 — Phase plan (ADR-001 / `07` amended)
- **Phase 6:** Engagement and gamification (this ADR).
- **Phase 7:** Campaigns and notifications (as the brief names it). Analytics moves with it or to Phase 8, as decided then.
- **The approved Phase 6 content moves to a "core MVP acceptance and hardening" phase before production readiness.** That content is the end-to-end hardening, the erasure workflow (ADR-012, which Engagement must join because it stores customer IDs), and the summary dashboard.
- **Alternative:** do that hardening phase first, before engagement. This lowers risk, because erasure gets harder with every service that stores customer IDs.

### G3 — Service boundary
- **New service:** `engagement-service`, port **8087**, database **`engagement_db`** owned by role `engagement_svc`, package `com.growloop.engagement`.
- **Proposed owner:** Person B.
- **It owns:** missions, challenges, participation and progress, visit facts, streaks, badges, achievements, engagement configuration.
- **It never owns:** purchases, balances, ledger entries, reward eligibility, unlocks or redemptions.

### G4 — Trusted inputs (Kafka, group `engagement-service-v1`; never frontend progress)
| Topic | Events | Use |
|---|---|---|
| `growloop.purchase.events.v1` | `PurchaseCreated` (the brief's "PurchaseCompleted", D1), `PurchaseCancelled` | Visits, purchase counts, streaks, cancellation corrections |
| `growloop.loyalty.events.v1` | `LoyaltyAwarded`, `LoyaltyReversed` (and the other types, ignored for progress) | "Earn N stamps/points" missions |
| `growloop.customer.events.v1` | `CustomerRegistered` | Customer-link projection (ADR-006): membership checks for joining |

- The consumer follows the existing pattern: envelope and schema validation; tenant check and Kafka key check; inbox deduplication; one local transaction per event; outbox for published events; bounded retries, then DLT.
- Rewards events are **not** consumed in the MVP. No mission type needs them.

### G5 — What a "visit" is
- GrowLoop has no check-in feature.
- **A visit is a business-local calendar day with at least one qualifying purchase** (status COMPLETED and amount at least the configured minimum).
- Several purchases on one day are one visit.

### G6 — Business time zone
- Business has no time-zone field, and Phase 3 (D2) fixed "today" to Asia/Kolkata.
- **Proposal:** a per-business engagement setting `timeZone` (an IANA name, default `Asia/Kolkata`), stored by Engagement and editable by owners and managers.
- **The day is computed from the purchase's `purchasedAt`** (not the event's arrival time) in that zone. Server time zone is never used. All timestamps are stored in UTC.
- **Alternative:** add `timeZone` to the Business profile (Person A, Business contract change), with Engagement receiving it. That needs a Business event or an internal read; it is heavier, so it is deferred.

### G7 — Progress is derived from stored facts (duplicate-, late- and out-of-order-safe)
- Engagement stores **activity facts**, idempotently keyed by source ID:
  - `visit_purchases(purchase_id PK, customer, business, purchased_at, local_date, amount, cancelled)`;
  - `loyalty_earnings(ledger_entry_id PK, …)`.
- **On each event**, progress for the affected customer's open participations is **recomputed** from the facts inside each mission's window and after the join time. It is never incremented blindly.
- **Why this works:**
  - a duplicate changes nothing;
  - a late event lands on its own day;
  - a cancellation removes its fact.
- **Completion** is stored **exactly once**:
  - one completion row per `(mission, customer)`, unique;
  - `MissionCompleted` is written to the outbox in the same transaction;
  - the outcome (G12) is idempotent on the completion ID.

### G8 — Mission types (MVP, configurable)
| Type | Goal | Example |
|---|---|---|
| `VISIT_COUNT` | N distinct visit days | Visit 3 times |
| `PURCHASE_COUNT` | N qualifying purchases (optional `withinDays` rolling window) | 2 purchases within 7 days; 10 purchases |
| `CONSECUTIVE_VISIT_DAYS` | N consecutive visit days | 3 days in a row |
| `LOYALTY_EARNED` | Earn N stamps/points (EARN minus REVERSAL of the same purchases) | Earn 50 points |
| `COMBINATION` | All of 2–3 of the goals above (AND) | 3 visits and 2 purchases of ₹200+ |

- **Common settings:** minimum purchase amount, start and end, participation `AUTO` (everyone eligible counts from start) or `JOIN_REQUIRED` (progress counts from join), `maxParticipants` (joins rejected when full), and the outcome.
- **Statuses:** DRAFT → ACTIVE ⇄ PAUSED → ENDED / ARCHIVED.
  - Goals are locked once a mission has been activated; name, description and end date stay editable.
  - While a mission is PAUSED, progress is recorded but completion waits until it is active again.

### G9 — Cancellation policy (explicit)
- A cancelled purchase is marked cancelled in the facts. Progress of **incomplete** missions and the **current** streak are recomputed without it.
- **Completed missions, challenges and unlocked badges are never revoked.** Achievement history is not rewritten.
  - A cancellation after completion is recorded as an audit entry (`ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION`) and shown to the business.
  - A loyalty bonus already granted (G12) is **not** reversed automatically; owners can post a manual adjustment.
- **Alternative:** reverse the bonus through a compensating Loyalty entry.

### G10 — Streaks
- Per-business configuration:
  - `enabled`;
  - `allowedGapDays` (0 means strict consecutive days; 1 allows one missed day);
  - `milestones` (for example 3, 7, 14).
- **Stored per customer and business:** current streak, longest streak, last visit date, status (ACTIVE or BROKEN, evaluated against "today" in the business time zone), and the streak start date. All are recomputed from visit days, so late and cancelled events stay consistent.
- `StreakMilestoneReached` fires once per `(customer, business, milestone, streak start)`.
- `longestStreak` is not reduced by a cancellation that happens after a milestone was reached. Milestones and badges are history; the current streak is recomputed.

### G11 — Badges and achievements
- **Scope:** badges are business-scoped. There are no platform-level badges in the MVP; that needs a platform admin, which is future work in the PRD.
- **Unlock conditions** (one per badge, configurable threshold):

  | Condition | Example |
  |---|---|
  | `VISIT_COUNT` ≥ N | First Visit: N = 1 |
  | `PURCHASE_COUNT` ≥ N | |
  | `LONGEST_STREAK` ≥ N | Week Warrior: N = 7 |
  | `MISSIONS_COMPLETED` ≥ N | Mission Master |
  | `LOYALTY_EARNED` ≥ N | |

- **Icon:** chosen from a fixed set of built-in icon keys. No uploads, consistent with R1 (no images).
- **Not repeatable:** unique `(customer, badge)`. An achievement records its source (event and fact), the related mission or challenge, and an idempotency reference. Evaluation is automatic after each applied event.
- **Statuses:** DRAFT → ACTIVE ⇄ INACTIVE. A badge activated later unlocks for customers who already qualify at their next qualifying event (there is no mass back-fill job).

### G12 — Completion outcomes and integration (no duplicated eligibility)
- **Outcome per mission or challenge:** `NONE`, or `LOYALTY_BONUS(amount)` in the café's program type.
- **New Loyalty internal API** (Loyalty owns the ledger):
  - `POST /internal/v1/loyalty/bonuses` with `{bonusId = completionId, customerId, businessId, loyaltyType, amount, reason}`;
  - service token, scope `loyalty.bonuses`, client `engagement-service`;
  - idempotent on `bonusId`;
  - posts an append-only **`BONUS`** ledger entry and publishes **`LoyaltyBonusAwarded` v1** (same shape as the other loyalty events, `sourceType ENGAGEMENT`).
- **This amends ADR-010's entry types** and adds a consumer case:
  - Rewards' and Customer's loyalty consumers must apply `LoyaltyBonusAwarded`. Otherwise Rewards would treat its `accountSequence` as a gap.
  - A bonus can therefore unlock rewards **through Rewards' normal rules**.
- **Not offered:** directly granting a reward instance. It would bypass Rewards' eligibility, and R5 excludes free rewards. Engagement never creates redemptions.
- **Retries:** bonus calls run after the completion commits (outcome status PENDING → GRANTED), retried by an Engagement worker with Rewards' safe pattern: read the state first, idempotent calls.

### G13 — Challenges
- A challenge is a named set of 2–5 missions with its own validity window.
- It is **complete when all its missions are completed inside the window**.
- It has an optional outcome (G12), a participation rule (`AUTO` or `JOIN_REQUIRED`) and statuses DRAFT → ACTIVE → ENDED / ARCHIVED.

### G14 — Published events (`growloop.engagement.events.v1`, key customerId, outbox; no MVP consumer)

| Event | When |
|---|---|
| `MissionStarted` | join, or the first progress of an AUTO mission |
| `MissionProgressUpdated` | progress changed |
| `MissionCompleted` | once |
| `ChallengeCompleted` | once |
| `StreakUpdated` | current or longest streak changed |
| `StreakMilestoneReached` | once per milestone per streak |
| `BadgeUnlocked` | once |

All v1, with IDs and integers only: no personal data.

### G15 — Security
- JWT validation and roles:
  - **OWNER and MANAGER** manage missions, challenges, badges and settings, and see participants;
  - **STAFF** see read-only mission lists;
  - **customers** see and join only their own café's items, and read only their own progress, streaks and achievements.
- There are **no endpoints that set progress, streaks or achievements**.
- Join is idempotent and unique per `(mission, customer)`.
- Audit covers configuration changes, completions, unlocks, corrections and outcome grants.

### G16 — Operations and reconciliation
- **Metrics:** events processed, missions completed, streak updates, badges unlocked, outcome grants, dead letters, consumer lag.
- **Logs:** structured logs with correlation IDs.
- **Make targets:** `make engagement-events`, `make engagement-dead-letters`.
- **Reconciliation** recomputes incomplete progress and current streaks from facts and corrects stored **derived** values with an audit record. Completions, achievements and milestones are never removed.

## Consequences

- **New infrastructure** (Person A baseline): database and role in `infra/docker/postgres/init`, `.env` keys, Make targets, a CI module, Gateway route `/api/v1/engagement/**`, and an Identity client `engagement-service` (configuration only).
- **Contract changes:**
  - new `contracts/engagement/openapi.yaml`, `contracts/engagement/README.md` and `contracts/events/engagement/*`;
  - Loyalty bonus API and `LoyaltyBonusAwarded` v1;
  - the ADR-010 entry-type amendment;
  - consumer updates in Rewards and Customer.
- **Erasure:** Engagement stores customer IDs, so it must join the ADR-012 erasure workflow when that is built.
- **No change** to Purchase, or to Rewards' eligibility or redemption.

## Contract updates required (after approval)
- [ ] `contracts/engagement/*` (missions, challenges, participation, progress, streaks, badges, achievements, settings, dashboard)
- [ ] `contracts/events/engagement/*` (seven events above)
- [ ] `contracts/loyalty/openapi.yaml` (bonuses), `contracts/events/loyalty/LoyaltyBonusAwarded.v1`
- [ ] `03` (service table), `04`, `05`, `06`, `07`, ADR-001 and ADR-010 amendments, PRD change register P-29, decision log OI-12
