# ADR-010 — Loyalty programs, ledger, monetary precision, rounding, reversals, refunds and deactivation

- **ADR ID:** ADR-010
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Purchase and Loyalty: Person B; Business Portal loyalty UI: Person A)
- **Decision covered:** A11 (approved with modification: exact precision, rounding, reversal, partial-refund and deactivated-program behaviour documented before the ledger is implemented; deferrals recorded as explicit MVP scope decisions)
- **Areas:** database ownership, transaction consistency

## Context

PRD §8.2:
- loyalty is calculated on the backend from the active configuration;
- only eligible purchases earn;
- duplicate processing never awards twice;
- every change is in a ledger;
- **rule changes must not silently alter historical transactions.**

PRD §5.5 lists configuration fields missing from the original contract. The original contract had a single "create or update" endpoint and no rounding, reversal or deactivation rules.

## Decision

### 1. Money (Purchase Service, and every amount in APIs and events)

| Rule | Value |
|---|---|
| Currency | MVP accepts **`INR` only**. The field is required; any other value returns `422 UNSUPPORTED_CURRENCY`. The model keeps an explicit currency so others can be added later. |
| API representation | JSON **string** with exactly two decimals, for example `"250.00"`. Requests may send at most two fraction digits; more is rejected with `400 VALIDATION_ERROR` and **never rounded silently**. |
| Java | `BigDecimal`, normalized with `setScale(2, RoundingMode.UNNECESSARY)`. `float`/`double` are forbidden. |
| Database | `NUMERIC(12,2)` |
| Purchase amount | must be `> 0.00` and `≤ 1,000,000.00` (configurable `PURCHASE_MAX_AMOUNT`). |
| Items (optional) | `quantity` integer 1–1000; `unitPrice` `≥ 0.00`, two decimals; `lineTotal = quantity × unitPrice` (exact). If items are present, `Σ lineTotal` **must equal** `amount` exactly, else `422 ITEM_TOTAL_MISMATCH`. |
| Description | At least one of `items` or `description` (1–500 characters) is required (PRD §5.4: "items or a basic purchase description"). |
| Frontend | Sends strings. Any preview arithmetic uses integer paise. Display uses `Intl.NumberFormat('en-IN', {style: 'currency', currency: 'INR'})`. The browser is never authoritative. |
| Purchase time | Set by the server (`purchasedAt = now`, UTC). Backdating is out of scope (ADR-011). |

### 2. Loyalty units and calculation (Loyalty Service)
- Points and stamps are **integers** (`BIGINT`). Fractional points do not exist.
- **STAMPS**, rule `ONE_STAMP_PER_ELIGIBLE_PURCHASE`: a purchase is eligible when `amount ≥ minimumPurchaseAmount` (inclusive; default `0.00`). It earns **+1** stamp.
- **POINTS**, rule `POINTS_PER_AMOUNT_SPENT`: a purchase is eligible when `amount ≥ minimumPurchaseAmount`.
  - `points = floor(amount ÷ amountStep) × pointsPerStep`, computed with `BigDecimal.divideToIntegralValue` (truncation, always rounding down).
  - `amountStep > 0.00` (two decimals); `pointsPerStep` is an integer `≥ 1`.
  - Examples with step 100, 10 points per step:

| Amount | Points |
|---|---|
| ₹250.00 | 20 |
| ₹99.99 | 0 |
| ₹100.00 | 10 |

- An award of **0 creates no ledger entry**. The outcome (`NOT_ELIGIBLE`, `BELOW_MINIMUM`, `NO_ACTIVE_PROGRAM` or `OUTSIDE_PROGRAM_WINDOW`) is stored in the Loyalty table `purchase_outcomes(purchase_id PK, outcome, program_version_id?, ledger_entry_id?)` for audit and support.
- **Which rules apply:** the program version **effective at the purchase's `purchasedAt`**, not at the time the event is processed. A delayed event is therefore never evaluated with newer rules.

### 3. Programs and immutable versions
- Program states: `DRAFT → ACTIVE ⇄ INACTIVE`. `DRAFT` programs may be edited or deleted. Active and inactive programs are never deleted.
- **One `ACTIVE` program per business**, enforced by a partial unique index.
- Every change to rules, threshold, terms or window creates a new **immutable** `program_versions` row with `effective_from`. The previous version gets `effective_to`. Ledger entries reference `program_version_id`.
- **Fields** (PRD §5.5):
  - `name`, `description`, `type` (`STAMPS | POINTS`), `earningRule`, `minimumPurchaseAmount`;
  - `rewardThreshold` (display progress target only; ADR-007);
  - `termsAndConditions`, `startsAt`, `endsAt` (optional, UTC);
  - activation state.
- **The type cannot change** after the program is first activated.
- In the MVP a business can have only one program that has ever been activated. Creating a second program after one was activated is out of scope; migrating or converting balances is a future feature.

### 4. Ledger
- Entry types: `EARN`, `REVERSAL`, `ADJUSTMENT`, `REDEEM`.
- Columns: `id`, `account_id`, `business_id`, `customer_id`, `program_id`, `program_version_id`, `entry_type`, `delta` (signed integer), `balance_after`, `account_sequence`, `source_type` (`PURCHASE | ADJUSTMENT | REDEMPTION_HOLD`), `source_id`, `reason`, `actor_id`, `created_at`, `correlation_id`.
- **Append-only:** the Loyalty database role used by the application has no `UPDATE` or `DELETE` privilege on `loyalty_ledger`, granted through a Flyway migration. Corrections are always new entries.
- Unique constraints that make duplicates impossible:
  - one `EARN` per purchase;
  - one `REVERSAL` per purchase;
  - one `REDEEM` per hold;
  - adjustments are unique per `Idempotency-Key`.
- **Account:** one per `(business_id, customer_id, program_id)`, with `balance` (BIGINT), `held_total` (BIGINT), `last_sequence` and `version`. It is created lazily by the first ledger entry or hold. `GET /loyalty/me` returns a zero balance for a projected customer without an account.
- **Invariant:** `balance = Σ delta` for the account, always. This is enforced in the same transaction and checked by tests and by a scheduled reconciliation job that alerts on mismatch.

### 5. Purchase cancellation and reversal
- Purchase states: `COMPLETED → CANCELLED` (one-way). Cancelling requires `reasonCode` (`ENTERED_IN_ERROR | CUSTOMER_RETURNED | DUPLICATE | OTHER`) and a note of 5–500 characters when the reason is `OTHER`.
- Only `OWNER` and `MANAGER` may cancel (ADR-011). Cancellation is audited and emits `PurchaseCancelled`.
- On `PurchaseCancelled`, Loyalty:
  - if an `EARN` exists for the purchase, posts a `REVERSAL` with `delta = −(EARN.delta)` **exactly**. It is not recalculated, and it uses the same account and program version.
  - if there is no `EARN`, records the outcome `NO_AWARD_TO_REVERSE`.
  - if `PurchaseCancelled` arrives before `PurchaseCreated` (prevented by key ordering, but handled defensively), records a cancellation marker. A later `PurchaseCreated` for that purchase then awards nothing.
- **Negative balances are allowed** when a reversal hits points the customer has already redeemed. The balance is shown as is; `availableBalance ≤ 0` blocks new redemptions, and future earnings offset the deficit. Redemptions already completed are never reversed automatically.

### 6. Manual adjustments
- `POST /loyalty/adjustments` `{customerId, delta, reason}`:
  - `OWNER` / `MANAGER` only;
  - `Idempotency-Key` required;
  - `delta ≠ 0` with `|delta| ≤ 10,000`;
  - `reason` of 5–500 characters.
- An adjustment may not make `availableBalance` negative (`422 ADJUSTMENT_WOULD_MAKE_BALANCE_NEGATIVE`).
- It posts an `ADJUSTMENT` entry and emits `LoyaltyAdjusted` (PRD §5.3: "controlled adjustment operation and audit record").

### 7. Partial refunds — explicit MVP scope decision
- **Not supported in the MVP.** To correct a purchase, staff cancel it (full reversal) and record a new, correct purchase.
- **Future design**, recorded so the model does not block it:
  - a `PurchasePartiallyRefunded` event with `refundedAmount`;
  - Loyalty reverses `earn(originalAmount) − earn(originalAmount − totalRefunded)` using the **original** program version;
  - for stamps this changes the award only if the remaining amount falls below the minimum.

### 8. Deactivated or ended programs
- While a program is `INACTIVE`, or outside `[startsAt, endsAt)`, **no earning happens**. Purchases get the outcome `NO_ACTIVE_PROGRAM` or `OUTSIDE_PROGRAM_WINDOW` and are **not** awarded retroactively on reactivation.
- **Existing balances are kept, stay visible and stay redeemable** against active rewards of the same type. Customers keep what they earned; the business can stop redemptions by deactivating rewards.
- Reactivation resumes earning on the same accounts.

### 9. Explicit MVP deferrals (also in `PRD_CHANGE_REGISTER.md`)
- **Product/category eligibility** (PRD §5.5, "where configured"): deferred. Purchase items are free text, and there is no product catalogue, which would move GrowLoop toward POS scope.
- **Points/stamp expiry** (PRD §6.4, "where applicable"): deferred. Balances do not expire in the MVP, and the portal shows no expiry.
- **Partial refunds:** deferred (§7).

## Consequences

- Historical entries are never recalculated, which satisfies PRD §8.2.
- Fixed precision and truncation rules remove rounding ambiguity between Purchase, Loyalty and both portals.
- `04` §7–8 and `05` change: new program endpoints and fields, cancellation `reasonCode`, `purchasedAt` in events, and `eligibleForLoyalty` removed (ADR-011).

## Contract updates required
- [x] API contract (`04` §7, §8)
- [x] Event schema (`05`)
- [x] Data ownership (`06` §1, §7)

## Amendment (2026-11-29, ADR-015 G12)
A fifth ledger entry type, `BONUS` (`sourceType ENGAGEMENT`, `sourceId` = the Engagement completionId, `delta > 0`), is posted only through the internal bonus API, at most once per bonusId, and published as `LoyaltyBonusAwarded` v1. It is append-only like every entry and is never reversed automatically.
