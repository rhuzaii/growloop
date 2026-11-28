# Claude Phase Handoff — Phase 3 (Purchase management)

- **Project:** GrowLoop
- **Owner:** Joint.
  - **Person B:** Purchase Service, customer search (Customer Service), Customer Portal history.
  - **Person A:** Business Portal purchase UI, Makefile helper.
  - One developer and approver (ADR-001).
- **Phase and task:** Phase 3 (`07` Phase 3, "Purchase vertical slice")
- **Branch / commit:** `main`.
  - Contracts committed in `95111e8` (not pushed).
  - Implementation is **uncommitted**, awaiting approval.
- **Contract version:** v1. Phase 3 transcription approved, with decisions D1–D9 (decision log OI-9).
  - Two representation-only fixes were made after that commit (listed below).

## Implemented
- **Purchase Service (B):**
  - **Recording purchases:** `POST /api/v1/purchases`.
    - Business and staff come from the token only; `purchasedAt` is set by the server.
    - INR, two decimals, never rounded; `0 < amount ≤ PURCHASE_MAX_AMOUNT`.
    - A description or items is required; items must add up exactly.
    - The customer must have an ACTIVE link in the local projection (missing: retryable `409 CUSTOMER_LINK_PENDING`; inactive: `422`).
  - **Reading purchases:**
    - `GET /api/v1/purchases`: filters for customer, status and `from`/`to`; paging; sort by date or amount; STAFF see today in Asia/Kolkata or one customer's history.
    - `GET /api/v1/purchases/{id}`: same business, or the purchasing customer.
    - `GET /api/v1/customers/me/purchases`: café selection checked against the caller's links; `BUSINESS_CONTEXT_REQUIRED` when the customer has several cafés and names none.
  - **Cancellation:** `POST /api/v1/purchases/{id}/cancel`.
    - OWNER/MANAGER only (STAFF `403`, checked both in the security rules and in the service).
    - The reason code is required, and `OTHER` needs a note of 5–500 characters.
    - One-way `COMPLETED → CANCELLED` under a row lock; a second cancellation gets `409 PURCHASE_ALREADY_CANCELLED`.
    - The original row is kept, and a trigger forbids deleting purchases.
  - **Idempotency (ADR-011 §1):**
    - scoped by business and route; the fingerprint is SHA-256 of the canonical body plus path parameters;
    - the record is written in the same transaction as the purchase; an advisory lock gives `409 IDEMPOTENCY_KEY_IN_PROGRESS`;
    - replays carry `Idempotent-Replayed: true`; a different body gets `422 IDEMPOTENCY_KEY_REUSED`;
    - retryable outcomes are not stored; final 4xx outcomes are stored; records are purged after 24 hours.
  - **Events:** `PurchaseCreated` v1 and `PurchaseCancelled` v1 (approved names; D1).
    - Written through the transactional outbox on `growloop.purchase.events.v1` (plus its `.dlt`), key = customerId.
    - The relay retries with exponential backoff and marks rows `FAILED` after 10 attempts; rows are never dropped.
    - IDs, amounts and statuses only: no descriptions, item names, notes or personal data.
  - **Audit and errors:** append-only `audit_log`. Problem Details for every error, `Retry-After` on retryable `409`s, and unknown fields (such as `businessId`) rejected with `400`.
- **Customer Service (B):** `GET /api/v1/customers` and `GET /api/v1/customers/{id}`.
  - FULL view for OWNER/MANAGER; LIMITED view for STAFF, with the number masked and a search of at least 3 characters required.
  - Search by name, phone digits or ID, plus an `ids` lookup (D4).
  - Customers outside the token's business are never visible. Summary fields are `null` until Phase 4 (D3).
- **Business Portal (A):**
  - **Purchases:** filters for status, date range (Asia/Kolkata) and customer; purchase-ID search; sort; paging; mobile cards on small screens and a table on desktop.
  - **Record purchase:**
    - customer search, amount, description, items with a live total in paise, and a review step;
    - one Idempotency-Key per reviewed purchase, reused on retry;
    - automatic `CUSTOMER_LINK_PENDING` retry (5 × 2 s), then "Customer not found in this café".
  - **Purchase details:** shows who recorded and who cancelled each purchase.
  - **Cancellation:** a confirmation dialog for owners and managers only, with a reason and a note required for "Other".
  - **Customers:** staff search; owners and managers can also browse. A customer's page shows purchase history and a "Record purchase" shortcut.
  - **States and navigation:** loading, empty, error and success states throughout; "Purchases" and "Customers" in the menu for every role.
- **Customer Portal (B):**
  - **Purchases page:** read-only, with a café picker for customers of several cafés, paging, and status, amount and time on each purchase.
  - **Pending membership:** treated as loading and retried (ADR-006).
  - **Navigation:** linked from the bottom menu and from each café card.
- **Developer experience:**
  - `PURCHASE_MAX_AMOUNT` in `.env.example`; `make run-purchase` now passes `JWT_ISSUER` and `PURCHASE_MAX_AMOUNT`;
  - `make purchase-events` (read-only);
  - `docs/testing/PHASE_3_MANUAL_TESTING_GUIDE.md`.

## Database migrations
| Service | Migration | Tables / changes |
|---|---|---|
| purchase | `V2__purchases.sql` | `purchases` (`NUMERIC(12,2)`, check constraints tying cancellation fields to status, indexes on (business, time) and (business, customer, time)), `purchase_items`, `idempotency_records`, `outbox_events`, `audit_log` (append-only trigger), no-delete triggers on purchases and items |
| customer | `V2__customer_search.sql` | index `customer_memberships (business_id, status, joined_at desc)` |

## API/event contract changes
- Implemented as `contracts/purchase/openapi.yaml`, `contracts/customer/openapi.yaml` (business-customers) and `contracts/events/purchase/*` (approved D1–D9, committed in `95111e8`).
- **Representation-only fixes after `95111e8`; behaviour unchanged.** Found when the portals generated TypeScript types:
  1. `BusinessCustomer` discriminator: added the explicit `mapping` (`FULL`/`LIMITED`); without it the generator produced impossible (`never`) types.
  2. `CreatePurchaseRequest`: removed the JSON Schema `anyOf` (required description, or required items); it generated `| unknown`. The "description or items" rule (ADR-010 §1, D9) stays in the schema description and is enforced by the server.

## Tests and exact results (2026-11-28)
| Command | Result |
|---|---|
| `./mvnw -pl services/purchase-service -am verify` | **77 tests, 0 failures**: 35 unit (money rules, validation, transitions, key format), 42 integration (creation 10, cancellation 8, query 8, security 7, concurrency 3, events 2, projection 4) |
| `./mvnw -pl services/customer-service -am verify` | 15 integration (search 8, registration 7) + 1 unit (masking), 0 failures |
| Business Portal Vitest | 29 passed (15 new: record purchase, customer selection, retry with the same key, validation, history, filters, staff view, loading and error states, cancellation, role-based UI) |
| Customer Portal Vitest | 18 passed (6 new: history, café switch, empty state, pending retry, read-only) |
| Playwright against the real stack | 5/5: Phase 3 journey (`purchases.spec.ts`), Phase 2 onboarding, join and both smoke tests |
| `make ci` (contracts, lint, typecheck, Vitest, builds, `./mvnw verify` for all modules) | **exit 0**: 171 backend tests (platform-common 16, gateway 11, identity 27, business 16, customer 16, purchase 77, loyalty 4, rewards 4), 47 frontend tests, contracts valid |

## Security and failure cases checked (automated)
- **Tenant isolation:**
  - Business A cannot read, list or cancel Business B's purchases (`404`, empty list).
  - Staff cannot record a purchase for another café's customer (`409 CUSTOMER_LINK_PENDING`, nothing stored).
  - A client-supplied `businessId` or `recordedBy` in the body is `400`; a `businessId` query parameter is ignored.
- **Roles:**
  - STAFF cancellation is `403` (also through the API); OWNER and MANAGER can cancel.
  - Customers cannot list, create or cancel purchases; they read only their own (`404` for others); staff tokens cannot use the customer history endpoint.
- **Tokens:** a foreign signing key, `HS256`, expired tokens, wrong issuer, wrong audience, `SERVICE` principal type and malformed tokens are all `401`. A staff token without a business is `403`.
- **Concurrency:**
  - 8 simultaneous requests with the same key create exactly one purchase and one event.
  - 8 racing cancellations succeed exactly once, with one event and one audit row.
  - 8 different keys create 8 purchases.
- **Reliability:**
  - A simulated outbox failure rolls back the purchase, items, audit and idempotency record; the same key then succeeds.
  - An oversized event is retried with backoff and becomes `FAILED` after 10 attempts.
  - Duplicate and stale `CustomerRegistered` deliveries are skipped; poison messages go to the DLT.

## Known limitations / follow-up
- Customer summary fields (`totalPurchases`, `loyaltyBalance`, …) are `null` until the Phase 4 summary projection (D3).
- `GET /purchases/summary` and `GET /customers/summary` move to Phase 6 with the dashboard (D7).
- **Names in the portal:**
  - Purchases carry IDs only, so the Business Portal resolves names with `GET /customers?ids=` (D4).
  - Staff see "You" or "Another team member" for recorders, because they cannot read the staff directory.
  - The Customer Portal shows café names only for cafés joined on that device (Phase 2 limitation).
- Customer search uses `LIKE` matching without a trigram index. That suits MVP data volumes; revisit with real data (Phase 8).
- "Today" for staff uses a fixed time zone, Asia/Kolkata (D2); a per-café time zone is a later addition.
- **Stored errors:** a replayed final error returns the same code and message but has no `Idempotent-Replayed` header (headers are only added to replayed successes).
- CI does not run the Playwright tests yet (planned for Phase 6).
- Repeated manual runs can hit the Gateway's development rate limits (10 logins/min, 5 café registrations/hour per IP); wait for the window to reset.

**READY_FOR_INTEGRATION:** YES, for Loyalty (Phase 4) to consume `growloop.purchase.events.v1`. **Phase 4 has not started.**
