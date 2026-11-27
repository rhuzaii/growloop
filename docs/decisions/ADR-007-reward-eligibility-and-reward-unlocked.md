# ADR-007 — Rewards owns reward eligibility and emits `RewardUnlocked` per reward

- **ADR ID:** ADR-007
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Loyalty and Rewards, Person B)
- **Decision covered:** A7 (recommendation changed by the project owner)
- **Areas:** inter-service communication, database ownership

## Context

The original `05` has Loyalty emit `RewardUnlocked` with a `rewardId`, but Loyalty must not own the reward catalogue (`06`). The program's `rewardThreshold` and each reward's `requiredBalance` also describe the same idea twice.

The project owner decided:
- Rewards owns eligibility.
- Rewards emits `RewardUnlocked` **with a `rewardId` for each specific reward unlocked**.
- A generic unlock event with no reward is not emitted.

## Decision

### Loyalty publishes balance changes (Loyalty never decides about rewards)
Loyalty emits one event for every posted ledger entry, on `growloop.loyalty.events.v1` with key = `customerId`:

| Event | Ledger entry type | Trigger |
|---|---|---|
| `LoyaltyAwarded` v1 | `EARN` | eligible purchase |
| `LoyaltyReversed` v1 | `REVERSAL` | purchase cancelled |
| `LoyaltyAdjusted` v1 | `ADJUSTMENT` | manual owner/manager adjustment |
| `LoyaltyRedeemed` v1 | `REDEEM` | a hold was consumed by a redemption (ADR-008) |

- All four share these fields: `ledgerEntryId, accountId, customerId, businessId, programId, programVersionId, loyaltyType, delta, balanceAfter, accountSequence, sourceType, sourceId, postedAt`.
- `accountSequence` increases by exactly 1 per ledger entry on the account.
- Creating or releasing a hold does not change the posted balance and emits no event.
- **Loyalty no longer emits `RewardUnlocked`.**

### Rewards maintains a non-authoritative balance projection
- Rewards consumes `growloop.loyalty.events.v1` (group `rewards-service-v1`) with the inbox pattern (ADR-006).
- Table `loyalty_balance_projection(customer_id, business_id, account_id, loyalty_type, balance, account_sequence)`. An event is applied only if its `accountSequence` is newer than the stored one.
- If the sequence has a gap (for example, the stored value is 5 and the event is 7), the event is retried as transient until the missing one arrives, because per-customer ordering is guaranteed by the key.
- This projection is used **only** to detect unlocks and to show eligibility hints. **It is never used to approve a redemption**; that always uses Loyalty's authoritative hold (ADR-008). This keeps `06` intact: Rewards must not own an authoritative copy of the loyalty balance.

### Unlock rule (Rewards)
- On each applied balance event, for every reward of the business that is `ACTIVE`, inside its validity window, of matching `loyaltyType`, and whose per-customer limit is not exhausted:
  - **if** `previousBalance < requiredBalance ≤ newBalance`,
  - **then** insert `reward_unlocks(customer_id, reward_id, account_sequence, unlocked_at)` (unique on `(customer_id, reward_id, account_sequence)`),
  - **and**, in the same transaction, write `RewardUnlocked` v1 to the outbox and create an in-app notification (ADR-013).
- **One event per reward unlocked.** If one purchase crosses two thresholds, two events are emitted, each with its own `rewardId`.
- **Re-locking:** if the balance later drops below `requiredBalance` (reversal, redemption or adjustment), a later upward crossing emits a new `RewardUnlocked`.
- **Rewards created or activated while a customer is already above the threshold** do not emit a retroactive event in the MVP. The customer still sees the reward as eligible in the catalogue. (This is documented in the PRD change register as a refinement of a detail the PRD does not specify.)

### Eligibility
- The authority is **`availableBalance ≥ reward.requiredBalance`** at the moment Loyalty creates the hold (ADR-008), together with the reward's active state, validity and limits checked by Rewards.
- The program's `rewardThreshold` is kept, as the PRD lists "Reward threshold" in program configuration (§5.5). It is a **display progress target only**, for example "4 / 5 stamps", and is never used for eligibility.
  - The Business Portal warns when no active reward has `requiredBalance` equal to the program's `rewardThreshold`.
- A reward's `loyaltyType` must equal the business's program type. This is validated when the reward is created or updated. Rewards learns the type from the `loyaltyType` field on loyalty events, or from the authoritative hold response.

## Consequences

- Clean ownership: Loyalty owns balances and the ledger; Rewards owns the catalogue, eligibility and unlocks.
- Notifications (in-app now, external channel in Phase 7) can say exactly which reward was unlocked.
- Adds one consumer (Rewards ← loyalty events) and three new Loyalty event types.
- Loyalty → Rewards is asynchronous and Rewards → Loyalty is synchronous (ADR-008). There is no synchronous cycle.

## Contract updates required
- [x] Event schema (`05`: Loyalty events, `RewardUnlocked` producer and payload)
- [x] API contract (`04` §8 `rewardThreshold` semantics)
- [x] Data ownership (`06`)
