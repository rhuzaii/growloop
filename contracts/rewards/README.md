# Rewards contracts (v1): eligibility, unlocks, redemption, verification and recovery

Owner: Person B (Rewards Service). Business Portal reward and verification screens: Person A.
HTTP API: `contracts/rewards/openapi.yaml`. Events: `contracts/events/reward/`. Loyalty hold API: `contracts/loyalty/openapi.yaml`
(tag `internal`) and `contracts/loyalty/README.md` §5. Binding decisions: ADR-007, ADR-008, ADR-009, ADR-011, ADR-013 and
the Phase 5 decisions R1–R16 below (approved 2026-11-29, decision log OI-11).

## 0. Phase 5 decisions (R1–R16)

| # | Decision | Why / source |
|---|---|---|
| R1 | Reward fields added to 04 §9 (additive): `rewardType` (`FREE_ITEM`, `FREE_ADD_ON`, `PERCENT_DISCOUNT`, `FIXED_DISCOUNT`), `discountPercent` (1–100, only for percent), `discountAmount` (INR, only for fixed), `category` (free text ≤ 40), `redemptionInstructions` (≤ 500). The type is **descriptive**: staff apply a discount at the till; GrowLoop never calculates a price. **No image** in the MVP (no file storage exists; a third-party image URL would let another host track customers and needs a CSP change). | The brief lists the types; the PRD examples are "Free Cappuccino", "₹50 Discount", "Free Brownie". PRD-silent → change register entry. |
| R2 | Reward status `DRAFT → ACTIVE ⇄ INACTIVE`, and `DRAFT`/`INACTIVE → ARCHIVED` (terminal, hidden from customers). Rewards are never deleted. | Brief: "archive where supported"; history must be kept. |
| R3 | **Immutable reward versions.** A DRAFT is edited in place; once activated, every edit adds a version. Unlocks, redemptions and events record `rewardVersionId`. `loyaltyType` is locked after first activation. An open redemption keeps the amount already held. | Brief: "preserve the configuration/version used"; same rule as ADR-010 programs. Events gain `rewardVersionId` (additive); `RewardRedeemed` also gains `loyaltyType` and `amount`. |
| R4 | **Wallet = unlocked reward instances** (`reward_unlocks`, ADR-007) with a server-derived status: `AVAILABLE`, `IN_REDEMPTION`, `REDEEMED`, `LAPSED` (balance fell below the requirement before use), `EXPIRED` (reward expired or archived). At most one `AVAILABLE`/`IN_REDEMPTION` unlock per customer and reward. A redemption **links** the customer's `AVAILABLE` unlock if there is one; the right to redeem is still Loyalty's hold, so a customer who crossed the threshold before the reward existed (P-20) can redeem without an unlock. New endpoint `GET /api/v1/rewards/me/unlocks`. | Brief: wallet of unlocked instances; ADR-007 keeps the hold authoritative. |
| R5 | Every reward costs `requiredBalance ≥ 1`, debited on redemption. **No zero-cost rewards** in the MVP, so the "no loyalty debit" path is not built. | PRD §5.5/§5.6 define only rewards that cost stamps or points ("after redemption, the customer begins earning toward the next reward"). |
| R6 | Customer catalogue shows ACTIVE, in-window rewards with an `eligibility` hint: `ELIGIBLE`, `NEEDS_MORE_BALANCE`, `REDEMPTION_OPEN`, `LIMIT_REACHED`, plus `projectedBalance` and `remaining`. | 04 §9 "eligible hint"; PRD §6.5 "check eligibility". |
| R7 | Loyalty hold API exactly as ADR-008, with these details: responses carry `accountId`, `availableBalanceAfter`, `ledgerEntryId` (on consume); `GET` returns `status NONE` for an unknown holdId; `LoyaltyRedeemed` v1 schema; accounts get `held_total`; stale holds (> 24 h) alert only. | ADR-008; L2 deferred holds to Phase 5. |
| R8 | **Service client `rewards-service`** added to Identity's configuration (scopes `loyalty.holds`, `loyalty.programs.read`; secret hash only). New env vars: `REWARDS_SERVICE_CLIENT_SECRET`, `REWARDS_SERVICE_CLIENT_SECRET_SHA256`, `LOYALTY_INTERNAL_URI`, `REDEMPTION_CODE_PEPPER`. **Configuration-only change in Person A's Identity Service.** | ADR-005 §8; names reserved in `.env.example`. |
| R9 | Verify: a code that is not 8 Crockford characters after normalization → `400 VALIDATION_ERROR`. Every failed verify (400/404/409) counts toward the business limit (> 20 in 5 min → `429 VERIFICATION_RATE_LIMITED` for 5 min). The proof is 256-bit, base64url (43 characters), stored as SHA-256. | ADR-009. |
| R10 | **New internal Loyalty read** `GET /internal/v1/loyalty/programs/activated?businessId=` (scope `loyalty.programs.read`), so Rewards can check `loyaltyType` when a reward is created, edited or activated, before any loyalty event exists. Activation requires an activated program of the same type. | ADR-007 requires the check; without this read, a café could not activate rewards before its first purchase. Not an ADR change: same Rewards → Loyalty direction. |
| R11 | **In-app reward notifications (ADR-013) are built in Phase 5**, inside Rewards: unlocked, redeemed, expired. No Notification Service, no email or SMS. | **Conflicts with the brief** ("do not implement Notification functionality"). ADR-013 and `07` Phase 5 put them here; the PRD requires them (P-02). Alternative: defer to Phase 7 and amend ADR-013, `07` and P-02. |
| R12 | `GET /api/v1/rewards/summary` stays in Phase 6 (ADR-011 §8 dashboard). | Same as D7 for purchases. |
| R13 | Business redemption list (filters `status`, `rewardId`, `customerId`, `from`, `to`) and detail with lifecycle `history` for OWNER/MANAGER (STAFF get status only). Every transition is stored in `redemption_transitions` and never deleted. | Brief: search, details, traceability. |
| R14 | New error codes: `REWARD_NOT_FOUND`, `REWARD_INVALID_STATE`, `REWARD_TYPE_LOCKED`, `REWARD_CONFIGURATION_INVALID`, `REDEMPTION_NOT_FOUND`, `NOTIFICATION_NOT_FOUND`; Loyalty `HOLD_NOT_FOUND`, `HOLD_RELEASED`, `HOLD_CONSUMED`, `LOYALTY_ACCOUNT_NOT_FOUND`, `INSUFFICIENT_AVAILABLE_BALANCE`, `IDEMPOTENCY_MISMATCH`. Existing codes reused: `CUSTOMER_LINK_PENDING`, `CUSTOMER_MEMBERSHIP_NOT_ACTIVE`, `NO_LOYALTY_PROGRAM`, `LOYALTY_TYPE_MISMATCH`, `SERVICE_UNAVAILABLE`. | 04 §9 lists the redemption codes; these cover the catalogue and holds. |
| R15 | The Customer Portal shows the code as `XXXX-XXXX` **and as a QR code** containing only the code, using one small library (`qrcode`). | ADR-009. |
| R16 | Requesting a redemption requires an ACTIVE membership at the reward's café (`CUSTOMER_MEMBERSHIP_NOT_ACTIVE`, D5). | PRD §8.3 "customer eligibility". |

## 1. Consumed: `growloop.loyalty.events.v1` (group `rewards-service-v1`)
Events: `LoyaltyAwarded`, `LoyaltyReversed`, `LoyaltyAdjusted`, `LoyaltyRedeemed` (one shape, `events/loyalty/*`).

### 1.1 Validation (poison → `growloop.loyalty.events.v1.dlt`, no retries)
- Envelope valid; `eventVersion == 1`; payload matches the schema of its `eventType`; unknown event types are skipped.
- `envelope.businessId == payload.businessId`; Kafka key `== payload.customerId`.

### 1.2 Processing (one Rewards transaction)
1. **Inbox:** insert `processed_events(event_id)`; a duplicate is skipped (outcome `DUPLICATE`).
2. **Projection** `loyalty_balance_projection(customer_id, business_id, account_id, loyalty_type, balance, account_sequence)`,
   row locked:
   - `accountSequence ≤ stored` → stale, ignored (outcome `STALE`);
   - `accountSequence > stored + 1` → gap → **transient** retry until the missing event arrives (ADR-007);
   - otherwise `previousBalance = stored balance` (0 if none), store `balanceAfter` and the sequence.
   The projection stores the **posted** balance. Holds are invisible to it, so hints may show `ELIGIBLE` while a hold
   is open; the hint then reports `REDEMPTION_OPEN` from Rewards' own redemptions.
3. **Unlocks** (ADR-007), for each reward of the business that is `ACTIVE`, inside its window, of the event's
   `loyaltyType`, and whose `perCustomerLimit` is not exhausted, evaluated independently:
   - `previousBalance < requiredBalance ≤ balanceAfter` → insert `reward_unlocks` (`AVAILABLE`, current
     `rewardVersionId`, unique `(customer_id, reward_id, account_sequence)`), write `RewardUnlocked` to the outbox, and
     create a `REWARD_UNLOCKED` notification (R11) — **one of each per reward**;
   - skipped if the customer already has an `AVAILABLE` or `IN_REDEMPTION` unlock of that reward.
4. **Lapses (R4):** for each `AVAILABLE` unlock of this customer and business whose reward's `requiredBalance >
   balanceAfter` → `LAPSED`. Unlocks linked to a redemption are never lapsed.
5. Outcome logged with `eventId`, `correlationId`, `accountSequence`, number of unlocks. The offset is committed after
   the transaction.

Eligibility values are never taken from a client: only from this projection (hints) and Loyalty's hold (authority).
Thresholds come only from reward configuration.

### 1.3 Retries and dead letters
Transient (database unavailable, sequence gap): backoff 1 s → 60 s, 10 attempts, then DLT. Poison: DLT immediately.
`make rewards-dead-letters` prints the DLT (read-only). Counter `growloop.rewards.dead_letters`.

### 1.4 Also consumed: `growloop.customer.events.v1` (customer-link projection, ADR-006; built in Phase 2).

## 2. Published: `growloop.reward.events.v1` (key = customerId, transactional outbox)
| Event | When | Aggregate |
|---|---|---|
| `RewardUnlocked` v1 | an unlock is recorded (§1.2 step 3), one per reward | `Reward` / rewardId |
| `RewardRedemptionRequested` v1 | a redemption reaches `ISSUED` (informational, never a command) | `Redemption` / redemptionId |
| `RewardRedeemed` v1 | a redemption reaches `REDEEMED` (after Loyalty confirmed the debit) | `Redemption` / redemptionId |

Payloads hold IDs, integers and timestamps only: never a code, its HMAC, a verification token or personal data. No MVP
consumer. Rewards creates the topic and its DLT; retention 14 days.

## 3. Redemption protocol (ADR-008) and states

```text
RESERVING ──hold ok──► ISSUED ──staff redeem──► REDEEMING ──consume ok──► REDEEMED
    │ definitive reject     │ expiry / cancel         │ consume definitively rejected
    ▼                       ▼                          ▼
  FAILED ◄─(gave up:     RELEASING ──release ok──► EXPIRED | CANCELLED     NEEDS_REVIEW (alert)
           release first)
```

- **holdId = redemptionId** in every Loyalty call. Loyalty timeouts: 1 s connect, 3 s read, one inline retry.
- **Request (customer):** T1 validates (§API) and inserts `RESERVING` (locking the reward row to count `totalLimit`
  atomically) → create hold → T2 `ISSUED`, code HMAC stored, `expiresAt = now + 15 min`, outbox
  `RewardRedemptionRequested`, unlock linked (`IN_REDEMPTION`). Definitive rejection → `FAILED` with `failureCode`.
  Unknown → stays `RESERVING`, `202`.
- **Redeem (staff):** T1 revalidates everything (ADR-009 step 2), consumes the proof, `ISSUED → REDEEMING` by a
  conditional update → consume hold → T2 `REDEEMED`, `ledgerEntryId` stored, outbox `RewardRedeemed`, unlock
  `REDEEMED`, notification. Unknown → stays `REDEEMING`, `202`. `HOLD_RELEASED`/`HOLD_NOT_FOUND` → `NEEDS_REVIEW`.
- **Expiry / cancel:** `ISSUED` past `expiresAt` (scheduled job, every 30 s) or customer cancel → `RELEASING` →
  release → `EXPIRED` (+ `REDEMPTION_EXPIRED` notification) or `CANCELLED`; the linked unlock returns to `AVAILABLE`
  (or `LAPSED`/`EXPIRED` if that now applies). Expiry never applies once `REDEEMING`.
- **REDEEMED is set only after Loyalty confirmed the debit.** No API sets a status directly.

### 3.1 Database guarantees (Rewards)
- Partial unique index: one open (`RESERVING`, `ISSUED`, `REDEEMING`) redemption per `(customer_id, reward_id)`.
- Unique `(business_id, code_lookup)` over live codes; re-issue replaces `code_lookup` (the old code becomes invalid).
- `redemption_verifications`: proof hash unique; `consumed_at` set once by a conditional update.
- Every state change is a conditional update on `(status, version)` plus a row in `redemption_transitions`
  (`from, to, actor_type, actor_id, reason, at`), in the same transaction. Redemptions and transitions are never deleted.
- Limits count `ISSUED`, `REDEEMING`, `REDEEMED`.

## 4. Codes and verification (ADR-009)
- Code: 8 characters from `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (`SecureRandom`, 40 bits); stored only as
  `HMAC-SHA256(REDEMPTION_CODE_PEPPER, businessId + ":" + code)`; compared by indexed lookup of the HMAC (no
  plaintext comparison exists). Collision on insert → generate again.
- Step 1 verify: lookup scoped to the token's business; creates a proof (2 min, single use, bound to redemption,
  staff `sub` and `business_id`), invalidating earlier unconsumed proofs. No state change.
- Step 2 redeem: §3 above. A proof created by another staff member or business → `409 VERIFICATION_PROOF_INVALID`.
- Rate limits: Gateway 30/min per staff `sub` (route 17); Rewards > 20 failures per business in 5 min → `429` for 5 min
  and audit `SECURITY_VERIFY_BRUTE_FORCE`. Failure counting stores no code values.
- Logs never contain a code, a code HMAC or a proof: only `redemptionId` and outcome.

## 5. Recovery worker (Rewards)
Polls `RESERVING`, `REDEEMING`, `RELEASING` with `next_attempt_at ≤ now` using `FOR UPDATE SKIP LOCKED`, so concurrent
workers (or instances) never process one redemption twice. Backoff 5 s × 2ⁿ with jitter, capped at 5 min. Every
attempt is recorded (`recovery_attempts`: redemptionId, state, action, result, at) and logged with redemptionId.

| Situation | Action |
|---|---|
| `RESERVING`, Loyalty answer unknown | `GET` hold first. `HELD` → `ISSUED` (code via `/code`). `NONE` → retry create (idempotent). `RELEASED` → `FAILED`. After 15 min without success → release (tombstone) → `FAILED`. |
| `REDEEMING` (consume failed or response lost) | `GET` hold. `CONSUMED` → `REDEEMED` with its `ledgerEntryId` (no second debit). `HELD` → retry consume (idempotent), indefinitely; alert after 15 min. `RELEASED`/`NONE` → `NEEDS_REVIEW`. |
| `RELEASING` (expiry, cancel, or release failed) | Retry release until `200`. `HOLD_CONSUMED` → `NEEDS_REVIEW`. |
| Verification abandoned (`ISSUED`, never redeemed) | Expiry job → `RELEASING` → as above. |
| Expired proof / duplicate verify | Nothing to recover: proofs expire by time; a new verify supersedes old proofs. |
| Loyalty unavailable | Rows stay in their state with growing backoff; nothing is assumed. A timeout is never treated as failure. |

Metrics: `growloop.rewards.redemptions.open` (tag `status`), `growloop.rewards.redemptions.oldest_age_seconds` (tag
`status`), `growloop.rewards.recovery.attempts` (tags `action`, `result`), `growloop.rewards.events`,
`growloop.rewards.verify.failures`. Alert conditions (logged at ERROR and counted): any `NEEDS_REVIEW`; `REDEEMING` or
`RELEASING` older than 15 minutes.

## 6. Idempotency summary
| Operation | Mechanism |
|---|---|
| Request redemption | `Idempotency-Key` (ADR-011 §1); one open redemption per customer and reward (unique index); Loyalty hold idempotent on holdId |
| Redeem | `Idempotency-Key`; single-use proof; conditional `ISSUED → REDEEMING`; Loyalty consume idempotent; unique REDEEM entry per holdId |
| Cancel, re-issue code | State-checked; cancel is idempotent |
| Loyalty events | Inbox + `accountSequence`; unique unlock per `(customer, reward, accountSequence)` |
| Recovery | `SKIP LOCKED`; every Loyalty call idempotent; reads hold state before acting |

## 7. Security
- JWT validated in Rewards (issuer, audience, signature, expiry); roles and tenant from the token only.
- Business users act on their `business_id`; another business's reward or redemption answers `404`.
- Customers act on `sub`; café selection via the customer-link projection (ADR-006).
- Rewards → Loyalty uses a service token (`aud loyalty-service`, scopes above), fetched from Identity and cached until
  shortly before expiry. Loyalty checks on every hold call that a replayed holdId has the same customer, business,
  type and amount (`IDEMPOTENCY_MISMATCH`), so a hold can only be consumed or released by the redemption that owns it.
- Audit (ADR-011 §7): reward created/changed/activated/deactivated/archived; redemption
  issued/redeemed/expired/cancelled/failed/needs-review; verification brute force.
