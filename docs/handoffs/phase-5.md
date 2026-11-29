# Claude Phase Handoff — Phase 5 (Rewards management and redemption)

- **Project:** GrowLoop
- **Owner:** Joint. Person B: Rewards Service, Loyalty holds, Customer Portal rewards. Person A: Business Portal reward and
  verification screens, Identity client configuration (configuration only), Makefile helpers. One developer and approver (ADR-001).
- **Phase / task:** Phase 5 (`07` Phase 5)
- **Branch / commit:** `main`. Contracts committed in `c529dd0` (not pushed). Implementation **uncommitted**, awaiting approval.
- **Contract version:** v1. Phase 5 transcription approved with R1–R16 (decision log OI-11; PRD change register P-25–P-28).

## Implemented
- **Rewards Service (B):**
  - **Catalogue:**
    - fields: name, description, category, descriptive type (free item, free add-on, percent or fixed discount; GrowLoop never prices), loyalty cost, limits per customer and in total, validity window, redemption instructions;
    - lifecycle: DRAFT → ACTIVE ⇄ INACTIVE → ARCHIVED, never deleted;
    - immutable versions after activation, guarded by a trigger; `If-Match` on edits;
    - the loyalty type must match the café's program, checked with Loyalty (R10); activation needs an activated program and a future expiry.
  - **Eligibility (Rewards owns it):** the consumer of `growloop.loyalty.events.v1` (inbox, schema checks, key and tenant checks, DLT) keeps a non-authoritative balance projection, applied strictly in `accountSequence` order (a gap is transient).
    - Every upward crossing of an active, in-window reward's requirement (when the customer is under the limit) creates one wallet entry, one `RewardUnlocked` (with `rewardId` and `rewardVersionId`) and one in-app notification, in one transaction.
    - Duplicates and stale events never unlock twice (inbox + unique `(customer, reward, accountSequence)` + one open entry per reward).
    - A drop below the requirement marks unused entries LAPSED; a later crossing unlocks again.
    - Rewards activated later do not unlock retroactively (P-20); the catalogue shows them as eligible.
  - **Wallet (R4):** AVAILABLE / IN_REDEMPTION / REDEEMED / LAPSED / EXPIRED, derived by the server only.
  - **Redemption (ADR-008):**
    - request → `RESERVING` → Loyalty hold → `ISSUED` + code → staff verify → redeem → `REDEEMING` → Loyalty consume → `REDEEMED`;
    - expiry and cancel go `ISSUED` → `RELEASING` → `EXPIRED` / `CANCELLED`;
    - REDEEMED is set only after Loyalty confirmed the debit;
    - an unknown Loyalty outcome (timeout, 5xx) leaves the redemption in its state, answered with `202`;
    - every transition is a conditional update plus an append-only `redemption_transitions` row.
  - **Codes and verification (ADR-009):**
    - 8 Crockford Base32 characters from `SecureRandom`, valid 15 minutes;
    - only `HMAC-SHA256(pepper, businessId:code)` is stored; codes are never logged, put in events or stored in idempotency records (a replay re-issues a new code);
    - verify gives a 256-bit, 2-minute, single-use proof bound to the staff member and business (only its SHA-256 is stored);
    - redeem revalidates everything in the transaction that moves `ISSUED` → `REDEEMING`;
    - more than 20 failed verifications per café in 5 minutes give `429` for 5 minutes, plus an audit record.
  - **Recovery worker:**
    - leases rows with `FOR UPDATE SKIP LOCKED` and reads the hold state before acting (a lost consume response is found as CONSUMED, never debited twice);
    - backoff from 5 s, doubling, up to 5 min with jitter; every attempt is stored in `recovery_attempts`;
    - after 15 minutes it gives up a reservation: release (tombstone) → FAILED;
    - impossible answers go to NEEDS_REVIEW with an alert;
    - an expiry job runs every 30 s.
  - **Notifications (ADR-013, R11):** in-app unlocked, redeemed and expired, independent of marketing consent.
  - **Operations:** metrics on the service port (open redemptions and oldest age by status, recovery attempts, events, unlocks, verify failures, alerts, dead letters), `make rewards-events`, `make rewards-dead-letters`.
- **Loyalty Service (B):**
  - internal hold API (create, get, consume, release; idempotent on holdId; account row locked; one REDEEM per hold; release tombstones);
  - `LoyaltyRedeemed` v1;
  - program-type read;
  - service-token-only security chain (`aud loyalty-service`, scopes);
  - reconciliation of `held_total` and stale holds (alert only).
- **Identity (A, configuration only):** service client `rewards-service` with scopes `loyalty.holds`, `loyalty.programs.read` (secret hash from the environment). New `.env` keys via `make env`.
- **Business Portal (A):**
  - **Rewards** (owners and managers): catalogue with search, status filter and paging; a program-target warning; create and edit forms with validation; activate, deactivate and archive behind confirmations; configuration history; redemption history with filters, ID lookup, customer names and lifecycle detail.
  - **Redeem** (all roles):
    - enter the code (formatted as typed), check it, see the customer and reward, a 2-minute countdown, then confirm;
    - one Idempotency-Key per check, so repeated clicks replay;
    - "processing — do not hand over" with polling on `202`; success and failure states.
- **Customer Portal (B):**
  - **Rewards:** catalogue with requirements and eligibility hints, wallet with filters, redemption history.
  - **Reward detail:** cost, balance, limit, window, instructions, progress bar and a Redeem button.
  - **Redemption page:**
    - the code with a QR (`qrcode-generator`, the library the Business Portal already uses), a 15-minute countdown, instructions and cancel;
    - live status;
    - when the code is not in memory (after a reload or recovery): a **Show my code** button.
  - **Alerts:** notifications with an unread badge.

## Found and fixed during real-stack testing
**Ledger foreign keys versus the append-only privilege.**
- **What failed:** V2 (Phase 4) revokes UPDATE on `loyalty_ledger` from the service role. A foreign-key check that touches the ledger takes a row lock on it, which needs that privilege. For the real `loyalty_svc` role this made two things fail with "permission denied":
  1. consuming a hold (new in Phase 5);
  2. deleting a draft loyalty program (**latent since Phase 4**).
- **Why tests missed it:** the integration tests ran as a superuser, which skips privilege checks.
- **Safety:** the redemption protocol worked as designed. The real redemption stayed REDEEMING, the staff screen said "do not hand over", and no debit was posted.
- **Fix:**
  - `V4__ledger_references_without_row_locks.sql` drops the two foreign keys. The references stay enforced by unique indexes and check constraints, and by a new reconciliation check.
  - The Loyalty integration tests now run as a non-superuser role that owns its database, like production. The append-only test now requires "permission denied".
- **After the restart:** the recovery worker completed the stuck redemption on its own, with exactly one REDEEM entry (−5).

## Database migrations
| Service | Migration | Tables / changes |
|---|---|---|
| loyalty | `V3__redemption_holds.sql` | `loyalty_holds` (HELD → CONSUMED / RELEASED only, by trigger; tombstones), one REDEEM per hold |
| loyalty | `V4__ledger_references_without_row_locks.sql` | drops the ledger-referencing foreign keys (see above) |
| rewards | `V2__rewards.sql` | `rewards`, `reward_versions` (immutability trigger), `loyalty_balance_projection`, `reward_unlocks`, `redemptions` (one open per customer and reward, code lookup per business, never deleted), `redemption_transitions` (append-only), `redemption_verifications`, `verify_failures`, `verify_lockouts`, `recovery_attempts`, `customer_reward_notifications`, `idempotency_records` (PENDING/COMPLETE), `outbox_events`, `audit_log` |

## API / event contract changes
- **Implemented as approved:**
  - `contracts/rewards/openapi.yaml`, `contracts/rewards/README.md`;
  - the `internal` tag of `contracts/loyalty/openapi.yaml`;
  - `contracts/events/reward/*`, `contracts/events/loyalty/LoyaltyRedeemed.v1`.
- **Clarification during implementation:** a replayed request with the same Idempotency-Key returns a **new** code, because the original code is never stored (ADR-009 forbids it). The contract text said the stored response is replayed. Recorded here; no change to fields or status codes.
- **Example value:** the contract's example verification token was replaced with an obviously fake value. The original example is a reviewed false positive in `.gitleaksignore`.

## Tests and results (2026-11-29)
| Command | Result |
|---|---|
| `./mvnw -pl services/rewards-service -am verify` | **60 tests, 0 failures**. 14 unit (codes, eligibility, validation). 46 integration: catalogue 7, unlocks 8, redemption 9, verification security 9, recovery 9, customer link 4 |
| `./mvnw -pl services/loyalty-service -am verify` | **64 tests, 0 failures** (non-superuser database role); HoldIT 10 new |
| Identity `CustomerOtpAndInternalIT` | 9 passed (rewards-service client) |
| Business Portal Vitest | 52 passed (14 new) |
| Customer Portal Vitest | 33 passed (9 new) |
| `make ci` (contracts, lint, typecheck, Vitest, builds, `./mvnw verify` for all modules) | **exit 0**: 290 backend tests (platform-common 16, gateway 11, identity 28, business 16, customer 18, purchase 77, loyalty 64, rewards 60), 85 frontend tests, contracts valid (12 schemas, 71 checks) |
| Playwright `rewards.spec.ts`, real stack | **passed** (40 s): reward created and activated in the portal, unlock after 5 purchases, customer code, other café refused (`404`), staff verified and confirmed, one REDEEM entry (−5), duplicate code rejected, history shown. Two earlier runs stopped only because the Mac went to sleep mid-test |
| gitleaks (history and working tree) | no leaks (after the reviewed exception above) |

## Manual verification
[`docs/testing/PHASE_5_MANUAL_TESTING_GUIDE.md`](../testing/PHASE_5_MANUAL_TESTING_GUIDE.md) covers the 18 scenarios. Screenshots from the real-stack run: `docs/handoffs/phase-5-screenshots/`.

## Known limitations / follow-up
- **Development signing key:** without `JWT_PRIVATE_KEY_PATH`, restarting Identity requires restarting the other services (they keep the old key; same key ID). Documented in the guide.
- **Summary:** `GET /api/v1/rewards/summary` stays in Phase 6 (R12, ADR-011 §8).
- **Images:** no reward images (R1).
- **Notifications:** no email or SMS; Notification Service is Phase 7 (ADR-013).
- **Eligibility hints:** these come from the projection and may lag a purchase by a moment. The request itself is always decided by Loyalty's hold.
- **Limits:** they are checked at request and at redeem. Concurrent requests by different customers for a reward at its `totalLimit` are serialized by the reward row lock.
- **Recovery and expiry:** they run in every Rewards instance; leases and conditional updates make that safe. No leader election is needed at MVP scale.
- **Dead letters:** replaying dead-lettered loyalty events needs an operator command (documented pattern from Phase 4).
- **CI:** CI does not run the Playwright tests (Phase 6).
