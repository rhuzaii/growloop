# Loyalty event contracts (v1): consumption, publication and recovery

- **Owner:** Person B.
- **Sources:** 05 §3–§4, ADR-006, ADR-007, ADR-010, ADR-011 §5.
- **API:** `openapi.yaml`.
- **Event payload schemas:** `contracts/events/loyalty/` and `contracts/events/purchase/`.

## 1. Consumed: `growloop.purchase.events.v1` (group `loyalty-service-v1`)

| Event | Schema | Handled since |
|---|---|---|
| `PurchaseCreated` v1 | `events/purchase/PurchaseCreated.v1.schema.json` | Phase 4 |
| `PurchaseCancelled` v1 | `events/purchase/PurchaseCancelled.v1.schema.json` | Phase 4 |

There is no `PurchaseCompleted` event. `PurchaseCreated` is the event for a completed, committed purchase (Phase 3 D1).

### 1.1 Validation (poison → `<topic>.dlt`, no retries)
These are poison messages, sent to `<topic>.dlt` with no retries:
- the envelope is not valid JSON, or a required field is missing (`EnvelopeParser`);
- `eventVersion` is not 1;
- the payload does not match the schema: a required field is missing, an ID is not a UUID, `currency` is not `INR`, the amount is not a two-decimal string greater than 0, or a time is not UTC;
- the envelope `businessId` differs from the payload `businessId`, or the Kafka key differs from the payload `customerId`.

Other event types on the topic are recorded in the inbox as `IGNORED`.

### 1.2 Processing steps (one Loyalty database transaction)
For `PurchaseCreated`, in **one local transaction**:
1. **Inbox:** insert `processed_events(eventId)`. If the row already exists, the event is a duplicate: acknowledge it and stop.
2. **Customer link:** require a `customer_business_links` row for `(customerId, businessId)`. If it is missing, that is a **transient** error (ADR-006): retry, then DLT and alert.
3. **Outcome row:** lock or create `purchase_outcomes(purchase_id)`.
   - If it already records a cancellation, the cancellation arrived first: record `CANCELLED_BEFORE_AWARD` and award nothing (ADR-010 §5).
4. **Find what was in force at `purchasedAt`:**
   - the program status: the business's program that was ACTIVE at that instant (from the status history);
   - the version effective at that instant;
   - the program window `[startsAt, endsAt)`.
   - Delayed events are therefore never evaluated with newer rules.
5. **Evaluate the rule** in `EarningRules`. The result is one of these outcomes:

   | Outcome | When | Ledger |
   |---|---|---|
   | `AWARDED` | eligible, award ≥ 1 | `EARN` entry, `delta` = award |
   | `BELOW_MINIMUM` | `amount < minimumPurchaseAmount` | none |
   | `NOTHING_TO_AWARD` | points rule gives 0, e.g. ₹99.99 with step ₹100 | none |
   | `NO_ACTIVE_PROGRAM` | no program ACTIVE at `purchasedAt` | none |
   | `OUTSIDE_PROGRAM_WINDOW` | `purchasedAt` outside `[startsAt, endsAt)` | none |
   | `CANCELLED_BEFORE_AWARD` | the cancellation was processed first | none |

6. **Award (if any):**
   - lock or create the account `(business_id, customer_id, program_id)` (unique; concurrent creation is resolved by `INSERT … ON CONFLICT DO NOTHING`, then `SELECT … FOR UPDATE`);
   - append the `EARN` entry with `account_sequence = last_sequence + 1`;
   - update `balance` and `last_sequence`;
   - write `LoyaltyAwarded` to the outbox.
7. Store the outcome (`purchase_outcomes`: outcome, program version, ledger entry) and commit.

The Kafka offset is committed **only after** the transaction commits (manual acknowledgement, `enable.auto.commit=false`). A crash before commit redelivers the event, and the inbox makes redelivery harmless.

For `PurchaseCancelled`, in **one local transaction**:
1. **Inbox and link:** the same as steps 1–2 above.
2. **Lock** `purchase_outcomes(purchase_id)`, creating it when missing.
3. **Decide:**
   - **An `EARN` exists:** post a `REVERSAL` with `delta = −EARN.delta` exactly, on the same account and the same program version (no recalculation). Store outcome `REVERSED`; write `LoyaltyReversed` to the outbox. The balance may go negative (ADR-010 §5).
   - **The outcome exists without an `EARN`** (ineligible): store `NO_AWARD_TO_REVERSE`.
   - **No outcome yet** (the cancellation arrived before the purchase): store a cancellation marker, `CANCELLATION_RECORDED_BEFORE_PURCHASE`. A later `PurchaseCreated` then awards nothing, so the final balance is correct either way.
4. Commit.

### 1.3 Invariants (enforced by the database, not only by code)
- One `EARN` per purchase and one `REVERSAL` per purchase: partial unique indexes on `loyalty_ledger(source_type, source_id, entry_type)`.
- `(account_id, account_sequence)` is unique, so a sequence can never fork.
- `loyalty_ledger` is append-only:
  - a trigger rejects `UPDATE` and `DELETE`;
  - the service's database role has `UPDATE` and `DELETE` revoked by migration.
- `balance` is changed only in the same transaction as a ledger insert, and always equals `Σ delta` for the account. A scheduled reconciliation checks this (§4).

### 1.4 Retries and dead letters (05 §4)
- **Transient errors** (database unavailable, customer link not yet projected) use exponential backoff from 1 s to 60 s, for 10 attempts, then go to `<topic>.dlt`.
- **Dead-letter records** keep the original key and value, plus headers with the exception class and message, the original topic, partition and offset.
- **Replaying:** after the cause is fixed, an operator republishes the record to the source topic. The inbox makes replay safe.

## 2. Consumed: `growloop.customer.events.v1` (group `loyalty-service-v1`)
The customer-link projection, unchanged from Phase 2 (Q1, ADR-006).

## 3. Published: `growloop.loyalty.events.v1` (producer loyalty-service, key = customerId)
| Event | Ledger entry | Schema |
|---|---|---|
| `LoyaltyAwarded` v1 | `EARN` | `events/loyalty/LoyaltyAwarded.v1.schema.json` |
| `LoyaltyReversed` v1 | `REVERSAL` | `events/loyalty/LoyaltyReversed.v1.schema.json` |
| `LoyaltyAdjusted` v1 | `ADJUSTMENT` | `events/loyalty/LoyaltyAdjusted.v1.schema.json` |
| `LoyaltyRedeemed` v1 **[Phase 5]** | `REDEEM` | `events/loyalty/LoyaltyRedeemed.v1.schema.json` |

- **One event per ledger entry**, written to the outbox in the same transaction as the entry.
- **Envelope:** aggregate `LoyaltyAccount` (`aggregateId` = accountId). `causationId` is the purchase event's `eventId` for EARN and REVERSAL, and null for adjustments and REDEEM.
- **Ordering:** `accountSequence` lets consumers apply events in order (ADR-007).
- **Topics:** Loyalty creates the topic and its DLT. Retention is 14 days.
- **[Phase 5]** `LoyaltyRedeemed` is written when Rewards consumes a hold (§5). Creating or releasing a hold emits nothing.

## 5. Redemption holds (Phase 5, ADR-008) — internal API for rewards-service
Endpoints, idempotency and errors: `contracts/loyalty/openapi.yaml`, tag `internal` (`/internal/v1/loyalty/holds…`).
- **Authentication:** service token from Identity with `aud = loyalty-service` and scope `loyalty.holds`
  (client `rewards-service`, ADR-005 §8). User tokens are refused (`403`). Never routed by the Gateway.
- **Table `loyalty_holds`:** `hold_id` (PK, = redemptionId), `account_id`, `customer_id`, `business_id`, `loyalty_type`,
  `amount`, `status` (`HELD | CONSUMED | RELEASED`), `ledger_entry_id`, `tombstone` (release of an unknown holdId),
  `created_at`, `resolved_at`. Unique REDEEM ledger entry per `source_id = hold_id`.
- **Account:** new column `held_total ≥ 0`; `heldBalance = held_total`; `availableBalance = balance − held_total`.
  A hold requires `availableBalance ≥ amount`; a later reversal may still make `availableBalance` negative (ADR-010 §5),
  which only blocks new holds.
- **One transaction per call**, account row locked `FOR UPDATE`:
  - create: insert hold `HELD`, `held_total += amount`;
  - consume: post `REDEEM` (`delta = −amount`, next `account_sequence`), `balance −= amount`, `held_total −= amount`,
    hold `CONSUMED` with `ledger_entry_id`, outbox `LoyaltyRedeemed`;
  - release: hold `RELEASED`, `held_total −= amount` (tombstone for an unknown holdId).
- **Transitions:** `HELD → CONSUMED` and `HELD → RELEASED` only. Replays return the current state (see the OpenAPI table).
- **Loyalty never releases or expires holds itself.** Reconciliation additionally checks `held_total = Σ amount of HELD
  holds` and alerts (log, counter `growloop.loyalty.holds.stale`, audit) on holds `HELD` for more than 24 hours.
- **Internal program read (R10):** `GET /internal/v1/loyalty/programs/activated?businessId=` (scope
  `loyalty.programs.read`) returns the activated program's `loyaltyType`, so Rewards can validate rewards.

## 4. Operations
- **Metrics** (Micrometer, at `/actuator/metrics` on the service port; never routed by the Gateway):
  - `growloop.loyalty.events` (tags: `type`, `outcome`);
  - `growloop.loyalty.dead_letters`;
  - `growloop.loyalty.reconciliation.mismatches`;
  - Kafka consumer metrics, including `kafka.consumer.fetch.manager.records.lag.max` (lag).
- **Logs:** every processed event is logged with `eventId`, `correlationId`, `purchaseId` and `outcome`. No personal data is logged.
- **Reconciliation:** a scheduled job, hourly and also at startup. For every account it checks:
  - `balance = Σ delta`;
  - `last_sequence = max(account_sequence)`;
  - sequences have no gaps.
  - A mismatch is logged at ERROR, counted, and recorded in `audit_log` (`RECONCILIATION_MISMATCH`). **It is never auto-repaired** by editing history.
  - Recovery: an OWNER or MANAGER posts an `ADJUSTMENT` (`POST /api/v1/loyalty/adjustments`), or an operator fixes the root cause and replays dead-lettered events.
- **Failed events** are visible in:
  - `<topic>.dlt` (`make loyalty-dead-letters`);
  - the counters above;
  - `purchase_outcomes` (outcome per purchase).

## 6. Bonuses (Phase 6, ADR-015 G12) — internal API for engagement-service
- `POST /internal/v1/loyalty/bonuses` and `GET /internal/v1/loyalty/bonuses/{bonusId}` (scope `loyalty.bonuses`, client `engagement-service`).
- Idempotent on `bonusId` (the Engagement completionId); a different body for the same bonusId → `422 IDEMPOTENCY_MISMATCH`.
- Posts one append-only `BONUS` entry (`sourceType ENGAGEMENT`) on the business's activated program, creating the account if needed, with `LoyaltyBonusAwarded` v1 in the outbox, in one transaction. Unique BONUS entry per `source_id`.
- Errors: `422 NO_LOYALTY_PROGRAM`, `422 LOYALTY_TYPE_MISMATCH`. A bonus is never reversed automatically; owners can post an ADJUSTMENT.
