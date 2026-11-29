# PRD Change Register

The original PRD (`00_ORIGINAL_GROWLOOP_PRD.md`) is **unchanged**: its SHA-256 is `a6eb4b512f2411331d5cb6c96c5b960caaae6b797a1cde5a823fc4ca94f408c4`, identical to the delivered kit. This register lists every place where the approved implementation **differs from, narrows, defers or adds detail to** the PRD, and why.

**Type key:**
- **Deferral:** a PRD capability postponed beyond the core MVP.
- **Narrowing:** an MVP limit that is stricter than the PRD.
- **Refinement:** detail the PRD leaves open, now decided.
- **Re-sequencing:** same scope, different phase.

New entries require the project owner's approval.

## 1. Product behaviour

| # | PRD reference | PRD says | Approved implementation | Type | Justification | ADR |
|---|---|---|---|---|---|---|
| P-01 | §15 Phases 1–7 | Seven delivery phases | Execution follows `07` Phases 0–8; every PRD item is mapped, nothing dropped | Re-sequencing | `07` has exit gates and completes the core loop first (PRD §20) | ADR-001 |
| P-02 | §15 Phase 4 "Reward notifications"; §5.8; §6.8 | Reward notifications in the rewards phase | **In-app** reward notifications (unlocked, redeemed, expired) in Phase 5; email/SMS channel in Phase 7 | Re-sequencing (channel) | No notification provider or service exists before Phase 7, and the requirement must not be dropped | ADR-013 |
| P-03 | §5.2 dashboard metrics, visualizations, date filters | Full dashboard with charts and filters | Phase 6: basic counts only; charts, trends and date filters in Phase 7 (Analytics) | Re-sequencing | PRD itself places analytics after campaigns (§15 Phase 6) | ADR-011 §8 |
| P-04 | §6.2 dashboard "Active offers", §6.7 offers | Offers in the customer dashboard | Offers appear when campaigns exist (Phase 7) | Re-sequencing | Campaigns are PRD Phase 5 / execution Phase 7 | ADR-001 |
| P-05 | §5.5 "Eligible products or categories (where configured)" | Configurable product/category eligibility | **Deferred.** Eligibility is by purchase amount only | Deferral | Items are free text and there is no product catalogue; building one moves toward POS scope (§1.4) | ADR-010 §9 |
| P-06 | §6.4 "points or stamps expiry where applicable" | Expiry visible where applicable | **Deferred.** Balances do not expire in the MVP | Deferral | "Where applicable"; keeps the ledger model simple until a business needs it | ADR-010 §9 |
| P-07 | §5.4 / §8.1 cancellation or reversal | Cancellation or reversal through controlled operations | Full cancellation with exact loyalty reversal. **Partial refunds are not supported**; correct by cancel and re-record | Narrowing | The PRD does not require partial refunds; a future design is recorded | ADR-010 §5, §7 |
| P-08 | §5.5, §19 one active program | One active primary program; multiple later | One active program; **type immutable after activation; only one program ever activated per business in the MVP** | Narrowing | Avoids balance conversion between programs, which the PRD does not specify | ADR-010 §3 |
| P-09 | §8.2 rule changes must not alter history | — | Immutable program versions; ledger references the version; rules taken from the version effective at `purchasedAt` | Refinement | Direct implementation of §8.2 | ADR-010 |
| P-10 | §5.5 points example ("Every ₹100 = 10 points") | Rounding unspecified | `floor(amount ÷ step) × points` (₹250 → 20); integer balances; INR only; amounts with 2 decimals, never rounded silently | Refinement | Deterministic and auditable | ADR-010 §1–2 |
| P-11 | §5.4 "Record purchase date and time" | Date and time recorded | Server sets `purchasedAt`; **no backdating** in the MVP | Narrowing | Prevents retroactive loyalty fraud | ADR-011 §7 |
| P-12 | §11.2 role matrix ("Limited") | "Limited" undefined; cancellation unspecified | "Limited" defined per capability; **purchase cancellation by Owner/Manager only** | Refinement | §11.2 requires role-based control; this makes it testable | ADR-011 §3 |
| P-13 | §5.6 / §12.3 redemption workflow | Code generated, staff verify, mark redeemed | 8-character code, 15 minutes; two steps (verify → redeem) with a 2-minute proof bound to staff and business; `REDEEMED` only after the loyalty debit is confirmed | Refinement | Implements "atomic and protected against duplicate usage" across two services | ADR-008, ADR-009 |
| P-14 | §5.6 limits, availability, expiry | Required | `perCustomerLimit`, `totalLimit`, `validFrom`, `expiresAt` | Refinement | Fields were missing from the original contract | ADR-009 |
| P-15 | §6.3 account deletion "subject to retention requirements" | Customer may request deletion | **Kept.** Erasure anonymizes personal data in every service; ledger, purchase, redemption and audit records retained with pseudonymous IDs; built in Phase 6, production gate in Phase 8; retention period to be decided (OI-2) | Refinement | Preserves ledger integrity (§8.5, §13) while honouring §6.3 | ADR-012 |
| P-16 | §6.1, §12.1 customer registration | OTP → Identity account → Customer profile → association | Same order. **customerId = Identity subject ID**; one identity per mobile number; same flow is the returning-customer login | Refinement | Implements §8.1 "identity should not be duplicated" | ADR-003 |
| P-17 | §5.1 business registration | Owner registers business | Two calls: create pending owner identity → durable business registration workflow (may complete asynchronously); owner then logs in | Refinement | Password never passes through Business; no orphan records on failure | ADR-002 |
| P-18 | §9.2 "Staff authentication", §15 "Staff management" | Staff can log in | Owner/Manager add staff; staff set their own password with a one-time activation code (no email channel in MVP); staff in several businesses select an active business | Refinement | No email channel exists before Phase 7; supports future multi-business staff (§2) | ADR-002, ADR-004 |
| P-19 | §9.5 example events | `LoyaltyPointsAwarded`, `StampAwarded`, `LoyaltyUpdated`, `RewardUnlocked`, … | `LoyaltyAwarded` (with `loyaltyType`) plus `LoyaltyReversed` / `LoyaltyAdjusted` / `LoyaltyRedeemed`; `RewardUnlocked` produced by **Rewards** with a `rewardId`; `CustomerRegistered` used as named | Refinement | The PRD lists examples; ownership follows §9.2 (Rewards owns eligibility) | ADR-007, ADR-011 §5 |
| P-20 | — (PRD silent) | — | A reward unlocked by a new reward definition does not emit a retroactive `RewardUnlocked`; the customer still sees eligibility in the catalogue | Refinement | Avoids mass events on catalogue edits | ADR-007 |
| P-21 | — (PRD silent) | — | Cancelling an already-spent purchase can make the balance **negative**; redemptions are blocked until positive | Refinement | Keeps the ledger reconcilable instead of losing the reversal | ADR-010 §5 |
| P-22 | — (PRD silent) | — | When a program is deactivated, earning stops, balances remain visible and redeemable, and there is no retroactive earning on reactivation | Refinement | Customers keep earned value; the business controls rewards | ADR-010 §8 |
| P-23 | §6.3 "Update permitted personal details" | — | Mobile number cannot be changed in the MVP (it is the login identity) | Narrowing | Changing it needs a re-verification flow; can be added later | ADR-003 |
| P-24 | §5.1 "Business ID: CAF-10001" | Human-readable business ID | `businessCode` (`CAF-10001`) for display; UUID remains the system identifier | Refinement | UUIDs are required for cross-service references (PRD §13) | ADR-011 §6 |
| P-25 | §5.6 Rewards management | Names, descriptions, points/stamps required, availability, limits, expiry | Adds a descriptive `rewardType` (free item, free add-on, percent or fixed discount), `category` and `redemptionInstructions`; GrowLoop never calculates a price (staff apply discounts at the till). No reward image in the MVP | Refinement | Gives staff and customers clear reward meaning without POS or pricing logic; no file storage exists for images | OI-11 R1 |
| P-26 | §5.6 "Activate and deactivate rewards"; §5.6 history | — | Rewards can also be ARCHIVED and are never deleted; every edit after activation creates an immutable version | Refinement | Keeps redemption history and the configuration each redemption used | OI-11 R2, R3 |
| P-27 | §5.6 redemption workflow step 8 | "Balance updated according to the applicable program rules" | Every reward costs at least 1 stamp or point, debited on redemption; zero-cost rewards are not supported in the MVP | Narrowing | The PRD defines only rewards that cost balance | OI-11 R5 |
| P-29 | §1.4 "GrowLoop is not … a gamification platform"; §15 phases | — | Missions, challenges, visit streaks, badges and achievements are added (Engagement Service); the approved hardening phase moves after Campaigns and Notifications | Addition | Requested by the project owner for repeat visits and retention; kept non-manipulative (no random rewards, no hidden rules), with progress only from trusted events | ADR-015, OI-12 |
| P-28 | §6.5 "Check eligibility", "View previously redeemed rewards" | — | Customer wallet of unlocked reward instances with statuses available / in redemption / redeemed / lapsed / expired; eligibility shown as a hint, decided by Loyalty's hold | Refinement | One clear view of unlocked and used rewards, without trusting a non-authoritative projection | OI-11 R4, R6 |

## 2. Technology and architecture (relative to the PRD and the delivery kit)

| # | Reference | Original | Approved | Justification | ADR |
|---|---|---|---|---|---|
| T-01 | PRD §10 (Spring Boot, no version); kit `01` (Spring Boot 3.x) | Spring Boot 3.x | **Spring Boot 4.1.x + Spring Cloud 2025.1.x** | Avoid starting on a line near end of OSS support; compatibility verified from official sources | ADR-014 |
| T-02 | PRD §10 Redis; kit `01` "only when measured" | Optional | Required for OTP state and rate limiting only | A measured use case exists | ADR-005 |
| T-03 | PRD §9.1 service list | 10 services | Unchanged: 7 MVP services + Campaign / Notification / Analytics later. **No new microservice** | — | ADR-001 |
| T-04 | Kit `05` topics | 3 topics | + `growloop.customer.events.v1` (PRD event `CustomerRegistered`) and `growloop.privacy.erasure-confirmations.v1` (Phase 6) | Tenant isolation without synchronous chains; erasure confirmation | ADR-006, ADR-012 |

## 3. Documentation and process (not product changes)

- The delivery kit was committed unmodified in `4108192`. Identical copies under `PERSON_A/` and `PERSON_B/` were removed after a byte-for-byte check, and unique files were moved to `docs/product/` and `docs/product/person-a|b/`.
- `CLAUDE.md` moved to the repository root. Only its broken references (`docs/`, `contracts/`, `02_TWO_PERSON_WORK_SPLIT.md`, the "09" heading) were corrected, and the approved-decisions pointers (§0, §3) were added.
- Contract pack documents `01`–`09` and `11` were revised in place with `[ADR-xxx]` markers. The originals are in `4108192`.
- Delivery model: one developer and approver for both workstreams (ADR-001).
