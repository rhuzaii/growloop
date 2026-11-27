# ADR-011 — Cross-cutting conventions: idempotency, audit, role permissions, customer summary, Kafka keys, event names, businessCode, purchase time, basic dashboard

- **ADR ID:** ADR-011
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (all services, Person A and Person B)
- **Decision covered:** A12 (approved, except account deletion, which is covered by ADR-012)
- **Areas:** tenant isolation, authorization, database ownership, transaction consistency

## Decision

### 1. Idempotency (`Idempotency-Key`)
- **Required on:**
  - `POST /businesses/register`, `POST /staff`;
  - `POST /purchases`, `POST /purchases/{id}/cancel`;
  - `POST /loyalty/adjustments`;
  - `POST /rewards/{id}/redemptions`, `POST /rewards/redemptions/{id}/redeem`.
- Optional on other mutating endpoints. A missing key on a required endpoint returns `400 IDEMPOTENCY_KEY_REQUIRED`.
- **Format:** 16–64 characters from `[A-Za-z0-9_-]`. Clients use UUIDv4.
- **Scope:** `(service, principal scope, method + route template, key)`. Principal scope is the token's `business_id` for staff, `sub` for customers, and none for public endpoints.
- **Storage:** table `idempotency_records(scope, key, request_fingerprint, status, response_status, response_body, created_at, expires_at)`. The fingerprint is SHA-256 of the canonical JSON body plus path parameters. The record is written **in the same transaction** as the domain change.
- **Retention:** 24 hours, then purged.
- **Behaviour:**

| Situation | Response |
|---|---|
| Same key, same fingerprint, completed | Replay the stored status and body, with `Idempotent-Replayed: true` |
| Same key, still in progress | `409 IDEMPOTENCY_KEY_IN_PROGRESS` (`retryable: true`) |
| Same key, different fingerprint | `422 IDEMPOTENCY_KEY_REUSED` |
| Retryable outcome (`5xx`, `409 CUSTOMER_LINK_PENDING`, `429`) | **Not stored**; a retry with the same key runs again |
| Final outcome (`2xx`, non-retryable `4xx`) | Stored |

### 2. Audit trail
- Each service has its own **append-only** `audit_log` table, with no `UPDATE`/`DELETE` privilege. There is no central audit service in the MVP.
- Columns: `id, occurred_at, actor_type (STAFF|CUSTOMER|SERVICE|SYSTEM), actor_id, business_id, action, target_type, target_id, reason, correlation_id, metadata (jsonb, IDs only — no secrets or personal data)`.
- Written in the **same transaction** as the action.
- **Required actions** (PRD §8.5):

| Service | Actions |
|---|---|
| Identity | login success/failure (no password), lockout, refresh reuse detected, grant created/changed/suspended, session revoked, staff activated, customer identity erased |
| Business | registration state changes, profile changed, slug/status changed, staff added/role changed/suspended/reactivated |
| Customer | registration/membership created, profile changed, consent changed, erasure requested/completed |
| Purchase | purchase created, purchase cancelled |
| Loyalty | program created/versioned/activated/deactivated, adjustment posted, reconciliation mismatch |
| Rewards | reward created/changed/activated/deactivated, redemption issued/redeemed/expired/cancelled/needs-review, verification brute-force |

- Audit records are kept through account erasure (ADR-012), because they hold IDs only.
- An audit-viewing UI is outside the MVP. Records are queryable by operators and shown in the final demo.

### 3. Role permissions ("Limited" defined; PRD §11.2, `06` §5)

| Capability | Owner | Manager | Staff | Customer |
|---|:-:|:-:|:-:|:-:|
| View business profile and QR / join link | Yes | Yes | Yes | Public fields via slug |
| Edit profile (name, description, contact, address, logo, operating info) | Yes | Yes | No | No |
| Change join slug, business status | Yes | No | No | No |
| View staff directory | Yes | Yes | No | No |
| Add / suspend / reactivate **STAFF** | Yes | Yes | No | No |
| Add / suspend / reactivate **MANAGER**; change roles | Yes | No | No | No |
| Transfer ownership | Out of MVP | | | |
| Search customers (name, phone, customer ID; minimum 3 characters) | Yes | Yes | Yes | No |
| Browse/filter full customer list | Yes | Yes | No | No |
| Customer profile: full (name, phone, email, DOB, registration date, consents summary) | Yes | Yes | No | No |
| Customer profile: limited (name, phone masked to last 4 digits, registration date, balance, last purchase) | Yes | Yes | **Yes (limited only)** | No |
| Record purchase | Yes | Yes | Yes | No |
| View business purchase history | Yes (all) | Yes (all) | Limited: today's purchases, plus the history of a customer opened via search | No |
| Cancel purchase | Yes | Yes | No | No |
| Configure loyalty program | Yes | Yes | No | No |
| Loyalty adjustment | Yes | Yes | No | No |
| View customer loyalty balance and ledger | Yes | Yes | Balance + last 10 entries | No |
| Create/edit/activate/deactivate rewards | Yes | Yes | No | No |
| View reward catalogue | Yes | Yes | Yes | Active, public rewards only |
| Verify and redeem redemption code | Yes | Yes | Yes | No |
| Business dashboard | Full | Full | Limited: today's purchases and redemptions recorded by self | No |
| Own profile, preferences, purchases, loyalty, redemptions, notifications | No | No | No | Yes |
| Request own reward redemption; cancel own issued redemption | No | No | No | Yes |
| Request own account erasure | No | No | No | Yes (ADR-012) |

Every service enforces its rows. Each "Limited" row is implemented as a separate response projection, never by hiding fields in the UI only.

### 4. Customer summary projection (PRD §5.3 list fields)
- Customer Service consumes `growloop.purchase.events.v1` and `growloop.loyalty.events.v1` (group `customer-service-v1`, inbox pattern).
- It maintains `customer_business_summaries(customer_id, business_id, total_purchases, last_purchase_at, loyalty_type, loyalty_balance, loyalty_sequence)` for search and list screens.
- Non-authoritative: detail screens call the owning services. Built in Phase 4.
- Customer becomes a consumer of the purchase and loyalty topics; this is reflected in `05`.

### 5. Kafka keys, partitions and event names
- Message key = **`customerId`** on `growloop.customer.events.v1`, `growloop.purchase.events.v1`, `growloop.loyalty.events.v1` and `growloop.reward.events.v1`. This preserves per-customer ordering, for example a purchase's create before its cancel.
- Partitions: 6 per topic in deployed environments, 1 locally. Replication factor 3 in deployed environments, 1 locally.
- Event names follow `05`. `PurchaseReversed` (mentioned in `03`) is **not** used; `PurchaseCancelled` is the single cancellation event. The PRD names `LoyaltyPointsAwarded`/`StampAwarded`/`LoyaltyUpdated` are represented by `LoyaltyAwarded` with a `loyaltyType` field (recorded in the PRD change register).
- The `eligibleForLoyalty` field is **removed** from `PurchaseCreated`; eligibility is decided only by Loyalty (ADR-010).

### 6. `businessCode`
- A human-readable, immutable display identifier in the form `CAF-<5+ digits>` (PRD §5.1 example `CAF-10001`). It comes from a Business-owned sequence starting at 10001, with a unique index.
- **Display and support only.** It is never used for authorization, never used as a cross-service reference (UUIDs are), and never put in the QR code (the QR uses the join slug).

### 7. Purchase time
`purchasedAt` is set by the server at creation. Backdating is out of MVP scope, which prevents retroactive loyalty fraud.

### 8. Basic business dashboard (`01` "basic dashboards", before full analytics)
- Phase 6 delivers a dashboard built **only from existing APIs**. Each count is served by its owning service as a `GET .../summary` endpoint:

| Metric | Source |
|---|---|
| Total customers; new customers in the last 7 / 30 days | Customer |
| Purchases today / 7 days / 30 days and their total value | Purchase |
| Active program and total outstanding balance | Loyalty |
| Redemptions today / 7 days / 30 days | Rewards |

- Staff see only their own counts for today. Charts, trends and date filters belong to the Analytics phase (7).

### 9. Correlation and errors
- `X-Correlation-Id` (UUID): Gateway generates it if missing, every service propagates it to logs and outgoing calls, and events carry it as `correlationId`.
- Errors use the Problem Details shape of `04` §3, extended with the optional `retryable` (boolean) field.

## Consequences

- One consistent pattern in all seven services for idempotency, audit, error and principal handling. Only technical helpers may go in `platform-common`.
- Customer Service becomes a consumer of purchase and loyalty events (Phase 4).

## Contract updates required
- [x] API contract (`04`)
- [x] Event schema (`05`)
- [x] Data ownership and security (`06`)
