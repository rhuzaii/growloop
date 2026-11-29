# Claude Phase Handoff — Phase 4 (Loyalty engine)

- **Project:** GrowLoop
- **Owner:** Joint. Person B: Loyalty Service, Customer summary projection, Customer Portal loyalty. Person A: Business Portal loyalty UI, Makefile helpers. One developer and approver (ADR-001).
- **Phase / task:** Phase 4 (`07` Phase 4)
- **Branch / commit:** `main`. Contracts committed in `3fa0226` (not pushed). Implementation **uncommitted**, awaiting approval.
- **Contract version:** v1. Phase 4 transcription approved, with L1–L12 (decision log OI-10).

## Implemented
- **Loyalty Service (B):**
  - **Programs:**
    - DRAFT → ACTIVE ⇄ INACTIVE; at most one ACTIVE program per café and one ever-activated program per café (partial unique indexes);
    - **immutable versions** (L8): a DRAFT is edited in place; an activated program gets a new version effective now, with the previous version closed by `effective_to`;
    - a database trigger forbids any change to an effective version;
    - a **status history**, so a purchase is evaluated with the program status, version and window in force at its `purchasedAt`;
    - the type is locked after activation; `If-Match`/ETag on edits; validation before activation;
    - delete is allowed for drafts only;
    - a server-side **preview**.
  - **Earning rules (`EarningRules`, the only calculation):**
    - eligible when `amount ≥ minimumPurchaseAmount` (inclusive);
    - STAMPS: 1 stamp per eligible purchase;
    - POINTS: `floor(amount ÷ amountStep) × pointsPerStep`;
    - nothing is hardcoded; INR only; money with two decimals.
  - **Consumer of `growloop.purchase.events.v1`** (group `loyalty-service-v1`):
    - strict validation: version, schema, tenant match, Kafka key = customerId; poison goes to the DLT;
    - inbox deduplication;
    - in **one transaction**: purchase outcome, ledger entry, balance, `LoyaltyAwarded`/`LoyaltyReversed` outbox event and inbox row;
    - the offset is committed after the transaction;
    - a missing customer link is transient (bounded retries, then DLT).
  - **Cancellation:** a REVERSAL of exactly `−EARN.delta` on the same account and program version (ADR-010 §5). The balance may go negative.
    - Repeated cancellations are skipped.
    - A cancellation that arrives **before** the purchase is recorded first, so the purchase never earns (`CANCELLED_BEFORE_AWARD`).
    - Ineligible purchases record `NO_AWARD_TO_REVERSE`.
  - **Append-only ledger:**
    - a trigger plus `REVOKE UPDATE, DELETE, TRUNCATE` (verified: the real `loyalty_svc` role gets *permission denied*);
    - one EARN and one REVERSAL per purchase, enforced by unique indexes;
    - `(account, sequence)` is unique;
    - `balance = Σ delta`, kept in the same transaction.
  - **APIs:**
    - programs (CRUD, activate, deactivate, preview, active);
    - accounts list; a customer's account (staff: balance + last 10 entries);
    - a customer's transactions; business activity ledger; summary;
    - **adjustments** (Idempotency-Key, never negative, audited);
    - customer: `/loyalty/me` (balance and server-computed progress) and `/loyalty/me/transactions`.
  - **Operations:**
    - Micrometer metrics on the service port only (the Gateway returns `404` for `/actuator`): events by type and outcome, dead letters, reconciliation mismatches, Kafka consumer lag;
    - structured logs with `eventId`, `correlationId` and outcome;
    - an hourly and startup **reconciliation** (`balance = Σ delta`, sequence continuity) that logs, counts and audits mismatches and **never repairs** them;
    - `make loyalty-events`, `make loyalty-dead-letters`.
- **Customer Service (B):** the customer summary projection (L3). It consumes purchase and loyalty events (`customer-service-v1`, inbox, DLT) and fills `totalPurchases`, `lastPurchaseAt`, `loyaltyType` and `loyaltyBalance` in customer search and details. Stale loyalty sequences are ignored.
- **Business Portal (A):**
  - **Loyalty dashboard:** metrics, the program card with its rule summary, version history, and recent activity.
  - **Program actions:**
    - create and edit forms for stamps or points, with validation and the server preview;
    - activate, deactivate and delete-draft, each behind a confirmation;
    - after activation, a change is saved as a new version, with If-Match.
  - **Activity and accounts:** a business activity page (filters, paging) and an accounts page (sort, paging).
  - **Customer page:** a loyalty card (balance, progress, recent entries) with an owner/manager adjustment form.
  - **Navigation:** Loyalty appears only for owners and managers.
- **Customer Portal (B):**
  - **Home:** each café card shows its loyalty: a stamp card with circles, or a points balance with a progress bar, plus the next milestone.
  - **Loyalty page:**
    - the program ("How you earn", terms);
    - full activity, including reversals and adjustments, with paging;
    - a café picker.
  - **Other states:** paused programs, negative balances, no program, and a pending membership (shown as loading, with retries).

## Database migrations
| Service | Migration | Tables / changes |
|---|---|---|
| loyalty | `V2__loyalty.sql` | `loyalty_programs` (partial unique: one ACTIVE, one ever-activated), `program_versions` (immutability trigger), `program_status_history`, `loyalty_accounts` (unique business+customer+program), `loyalty_ledger` (append-only trigger + REVOKE, one-EARN/one-REVERSAL/one-ADJUSTMENT unique indexes, unique sequence, entry/delta/source check), `purchase_outcomes`, `idempotency_records`, `outbox_events`, `audit_log` |
| customer | `V3__customer_summary.sql` | `processed_events`, `customer_business_summaries` |

## API / event contract changes
- Implemented exactly as `contracts/loyalty/openapi.yaml`, `contracts/loyalty/README.md` and `contracts/events/loyalty/*` (approved L1–L12, committed `3fa0226`). No change after approval.
- Customer contract: unchanged. The summary fields that were `null` in Phase 3 are now filled, as D3 specified.

## Calculation examples
| Program | Purchase | Result |
|---|---|---|
| Stamps, minimum ₹100 | ₹150, ₹120, ₹99 | +1, +1, nothing (`BELOW_MINIMUM`) → 2 stamps |
| Stamps | cancel the ₹150 purchase | REVERSAL −1 → 1 stamp; the original EARN is unchanged |
| Points, 10 per ₹100, minimum ₹0 | ₹250 | 20 points |
| Points | ₹99.99 | 0 (`NOTHING_TO_AWARD`), no ledger entry |
| Points | ₹350 then cancel | +30 then −30 |
| Points, rule changed to 50 per ₹100 after a purchase at 10 per ₹100 | a delayed event for the earlier purchase | 20 points (version 1), never recalculated |

## Tests and results (2026-11-28)
| Command | Result |
|---|---|
| `./mvnw -pl services/loyalty-service -am verify` | **54 tests, 0 failures**. 17 unit (rules, progress, validation). 37 integration: programs 9, consumption 16, accounts and security 8, projection 4 |
| `./mvnw -pl services/customer-service -am verify` | 18 tests, 0 failures (2 new for the summary) |
| Business Portal Vitest | 38 passed (9 new) |
| Customer Portal Vitest | 24 passed (6 new) |
| Playwright `loyalty.spec.ts` against the real stack | passed (stamps, points, reversal, customer stamp card, isolation) |
| `make ci` (contracts, lint, typecheck, Vitest, builds, `./mvnw verify` for all modules) | **exit 0**: 223 backend tests (platform-common 16, gateway 11, identity 27, business 16, customer 18, purchase 77, loyalty 54, rewards 4), 62 frontend tests, contracts valid |
| All Playwright tests against the real stack | **6/6**: loyalty, purchases, onboarding, customer join, two smoke tests |

## Security and failure cases checked (automated)
- **Tenant isolation:** a café cannot read another café's program (`404`), customer account (`409 CUSTOMER_LINK_PENDING`, nothing revealed), ledger or accounts (empty), or post adjustments there.
- **Client-supplied IDs:** a `businessId` in a request body gets `400`.
- **Roles:**
  - Staff cannot manage programs, adjust, or read the ledger, accounts list or summary (`403`). Staff can read a customer's balance and its last 10 entries.
  - Customers cannot use business endpoints (`403`) and see only their own loyalty. A café they did not join returns `CUSTOMER_LINK_PENDING`.
- **Tokens:** a foreign signing key, `HS256`, the wrong audience and malformed tokens get `401`. A staff token without a business gets `403`.
- **Duplicates and concurrency:**
  - triple delivery, and re-publication under a new eventId, award once;
  - 12 concurrent events plus a duplicate for a new customer create one account, a balance of 12 and sequences 1–12;
  - 8 concurrent cancellations post one reversal.
- **Ledger integrity:**
  - updating or deleting the ledger is refused;
  - changing an effective version is refused;
  - a simulated outbox failure rolls back the ledger, balance, outcome and inbox, and the redelivery then succeeds once.
- **Rules over time:**
  - the version and status at purchase time are used for delayed events;
  - nothing is earned while inactive, before activation or outside the program window;
  - adjustments cannot make the balance negative.
- **Events and recovery:**
  - published events match the schema shape, with sequences 1 and 2 and a causationId;
  - poison events (wrong key, USD) go to the DLT;
  - unprojected customers are retried, then dead-lettered;
  - reconciliation reports a mismatch and does not repair it.

## Known limitations / follow-up
- **Holds:** redemption holds, `LoyaltyRedeemed` and `heldBalance > 0` arrive in Phase 5 (L2).
- **One program per café:** in the MVP a café can activate one program ever (ADR-010 §3), so a café cannot switch from stamps to points.
- **Clocks:** purchase-time evaluation compares Purchase's `purchasedAt` with Loyalty's activation and version times. Both services use server clocks, and clock skew across hosts is a deployment concern (Phase 8: NTP).
- **Reconciliation:** it scans all accounts each hour; fine at MVP scale, and should be batched for large tenants (Phase 8).
- **No earning caps:** none were added (L10), and product or category eligibility stays deferred (P-05).
- **Dead letters:** replaying them needs an operator command (documented); there is no admin UI.
- **Ledger privileges:** the test database user is a superuser, so the `REVOKE` is verified on the real stack, not in Testcontainers (where the trigger guards instead).
- **CI:** CI does not run the Playwright tests (Phase 6).
- **Local rate limits:** repeated local runs can hit the café-registration limit (5 per hour); wait for it to reset.

**READY_FOR_INTEGRATION:** YES, for Rewards (Phase 5) to consume `growloop.loyalty.events.v1` and to use holds once they are added. **Phase 5 has not started.**
