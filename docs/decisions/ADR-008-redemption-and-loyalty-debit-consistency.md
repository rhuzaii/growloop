# ADR-008 — Redemption and loyalty debit consistency (hold → consume → release, REDEEMING state)

- **ADR ID:** ADR-008
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Loyalty and Rewards, Person B; Business Portal verification UI, Person A)
- **Decision covered:** A8 (approved with modification: intermediate `REDEEMING` state, `REDEEMED` only after Loyalty confirms the permanent debit, retry and recovery handling)
- **Areas:** inter-service communication, transaction consistency

## Context

The balance lives in Loyalty's database and the redemption lives in Rewards' database, with no shared transaction. Each must change **exactly once**.

The original `05` recommends a synchronous Option A, but its topic table also lists Loyalty as a consumer of reward events "for debit/consume", which contradicts Option A. D-09 proposes idempotent reserve, consume and release.

## Decision

### Loyalty: internal hold API (scope `loyalty.holds`, service token only; ADR-005)
`holdId` is always the Rewards `redemptionId`, and every call is idempotent on it.

| Call | Effect | Idempotency and conflicts |
|---|---|---|
| `POST /internal/v1/loyalty/holds` `{holdId, customerId, businessId, loyaltyType, amount}` | Creates hold `HELD` if `availableBalance ≥ amount`. Returns `201 {holdId, status, availableBalanceAfter}`. | Same `holdId` and same parameters → same result (`200`). Different parameters → `422 IDEMPOTENCY_MISMATCH`. Insufficient balance → `409 INSUFFICIENT_AVAILABLE_BALANCE`. No account → `409 LOYALTY_ACCOUNT_NOT_FOUND`. Type mismatch → `422 LOYALTY_TYPE_MISMATCH`. `holdId` already released → `409 HOLD_RELEASED`. |
| `POST /internal/v1/loyalty/holds/{holdId}/consume` | Posts the permanent `REDEEM` ledger entry (`delta = −amount`), marks the hold `CONSUMED`, emits `LoyaltyRedeemed`. | Already consumed → `200` with the same entry. Released → `409 HOLD_RELEASED`. Unknown → `404 HOLD_NOT_FOUND`. |
| `POST /internal/v1/loyalty/holds/{holdId}/release` | Marks the hold `RELEASED`, restoring available balance. | Already released → `200`. Consumed → `409 HOLD_CONSUMED`. **Unknown `holdId` → records a `RELEASED` tombstone and returns `200`**, so a delayed create for that `holdId` can never succeed afterwards. |
| `GET /internal/v1/loyalty/holds/{holdId}` | Returns `{status: HELD \| CONSUMED \| RELEASED \| NONE}`. | Used for reconciliation. |

- `availableBalance = balance − heldTotal`.
- Hold creation, consume and release lock the account row (`SELECT … FOR UPDATE`) and update `balance` / `held_total` together with the ledger and hold rows **in one local transaction**. Concurrent requests therefore cannot over-commit the balance.
- **Loyalty never expires or releases holds by itself.** Rewards owns the hold lifecycle. A Loyalty reconciliation job only **alerts** on holds that have stayed `HELD` for more than 24 hours.
- Loyalty **does not consume reward events** in the MVP.

### Rewards: redemption state machine

```text
                   reserve ok                 staff redeem (ADR-009)        consume ok
RESERVING ───────────────────────► ISSUED ──────────────────────► REDEEMING ───────────────► REDEEMED
    │ definitive reject                │  expiry job / customer cancel     │ consume definitively rejected
    ▼                                  ▼                                   ▼
  FAILED ◄─(recovery gives up:     RELEASING ──release ok──► EXPIRED | CANCELLED     NEEDS_REVIEW (alert)
           release first)
```

| State | Meaning | Hold in Loyalty |
|---|---|---|
| `RESERVING` | redemption row exists; hold being created | unknown → resolved by recovery |
| `ISSUED` | hold confirmed; code issued (expires in 15 min) | `HELD` |
| `REDEEMING` | staff confirmed; permanent debit in progress | `HELD` → `CONSUMED` |
| `REDEEMED` | **Loyalty confirmed the debit** | `CONSUMED` |
| `RELEASING` | expired or cancelled; hold being released | `HELD` → `RELEASED` |
| `EXPIRED` / `CANCELLED` | hold released | `RELEASED` |
| `FAILED` | could not reserve (no hold, or hold released) | `NONE` / `RELEASED` |
| `NEEDS_REVIEW` | consume definitively rejected; should be impossible; operator action | investigate |

### Flows
1. **Customer requests a reward:** `POST /api/v1/rewards/{rewardId}/redemptions` + `Idempotency-Key`.
   - Transaction 1: validate the reward (active, in window, type) and the limits (ADR-009), insert redemption `RESERVING`, commit.
   - Call create-hold with a 1 s connect / 3 s read timeout, retrying once inline.
   - **ok** → transaction 2: generate the code, store its HMAC, set `ISSUED` and `expiresAt`, write `RewardRedemptionRequested` to the outbox, commit. Return `201` with the code. The plain code is returned **only in this response**.
   - **definitive rejection** (`409` / `422`) → `FAILED`, and the error is returned to the customer.
   - **unknown outcome** (timeout or `5xx`) → stays `RESERVING`, returns `202 {redemptionId, status: RESERVING}`. The portal polls `GET /api/v1/rewards/me/redemptions/{id}`.
     - Recovery retries create-hold, which is idempotent.
     - If it still fails after 15 minutes, recovery calls **release** (creating a tombstone if needed), then sets `FAILED`.
     - A code is never shown for a redemption that is not `ISSUED`.
     - Because the plain code is not stored, a redemption that becomes `ISSUED` through recovery gets its code through `POST /api/v1/rewards/me/redemptions/{id}/code`. That endpoint is available only to the owning customer while the redemption is `ISSUED`; it generates a new code, invalidates the old one and keeps the original expiry.
2. **Staff redeems:** ADR-009 verification, then `POST /api/v1/rewards/redemptions/{id}/redeem` + `Idempotency-Key`.
   - Transaction 1: re-check all conditions, then a conditional update `ISSUED → REDEEMING` (`WHERE state='ISSUED' AND expires_at > now() AND version = :v`), consume the verification proof, write an audit entry, commit.
   - Call consume (1 s / 3 s, one inline retry).
   - **ok** → transaction 2: `REDEEMED`, write `RewardRedeemed` to the outbox, create the in-app notification (ADR-013), write an audit entry, commit. Return `200 {status: REDEEMED}`.
   - **unknown** → stays `REDEEMING`; return `202 {status: REDEEMING}`. Recovery retries consume (idempotent) with backoff indefinitely, alerting after 15 minutes.
     - The Business Portal shows "Redemption processing — do not hand over the reward yet" and polls `GET /api/v1/rewards/redemptions/{id}` (staff, same business).
   - **definitive rejection** (`HOLD_RELEASED` / `HOLD_NOT_FOUND`) → `NEEDS_REVIEW` with an alert. The state machine is designed to make this unreachable.
3. **Expiry and cancellation:**
   - A scheduled job moves `ISSUED` redemptions past `expiresAt` to `RELEASING`.
   - A customer may cancel an `ISSUED` redemption: `POST /api/v1/rewards/me/redemptions/{id}/cancel` → `RELEASING`.
   - Recovery calls release until it succeeds, then sets `EXPIRED` or `CANCELLED`. A release that returns `HOLD_CONSUMED` is impossible from these states and goes to `NEEDS_REVIEW`.
   - Once a redemption is `REDEEMING`, expiry no longer applies.

### Recovery worker (Rewards)
- Polls `RESERVING`, `REDEEMING` and `RELEASING` rows with `next_attempt_at ≤ now`, using `FOR UPDATE SKIP LOCKED`.
- Backoff is exponential with jitter, from 5 s up to a 5-minute cap.
- Every attempt is logged with redemptionId and correlation ID; codes are never logged.
- Metrics: count of redemptions per non-terminal state and the age of the oldest one. An alert fires when any `REDEEMING` or `RELEASING` redemption is older than 15 minutes, or on any `NEEDS_REVIEW`.

### Guarantees
- **No double debit:** consume is idempotent per `holdId`, and the ledger has a unique `REDEEM` entry per `holdId`.
- **No double redemption:** the conditional state update allows only one transition from `ISSUED`, the verification proof is single-use (ADR-009), and the database has unique constraints.
- **No overspend:** holds reduce available balance at request time.
- **No silent loss:** every non-terminal state is retried until it is resolved or flagged for review.
- **No distributed transaction is claimed.** Consistency between Rewards and Loyalty is eventual and recoverable, as `CLAUDE.md` §7 requires.

## Consequences

- Rewards → Loyalty is a synchronous dependency. If Loyalty is down, rewards cannot be requested or completed: requests answer `202` or fail safely, and nothing is double-spent.
- The staff UI must handle `REDEEMING`.
- `05` changes: Loyalty is removed as a consumer of `growloop.reward.events.v1`, `RewardRedemptionRequested` becomes informational, and `LoyaltyRedeemed` is added.

## Contract updates required
- [x] API contract (`04` §8, §9, §11)
- [x] Event schema (`05`)
- [x] Data ownership (`06`: holds table)
- [x] Phase plan (`07` Phases 4–5)
