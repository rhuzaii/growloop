# 04 — REST API Contracts (MVP) — v1, frozen at Phase 0

> **Revision:** Phase 0 approved revision (2026-11-28). The original text is in commit `4108192`.
> Changes from the original are marked **[Changed: ADR-xxx]** or **[New: ADR-xxx]**.
> Before a phase is implemented, its endpoints are transcribed into `contracts/<service>/openapi.yaml`. The OpenAPI file must not contradict this document, and any contradiction is a contract change that needs approval.
>
> **Phase 2 transcription (approved 2026-11-28):** `contracts/identity`, `contracts/business`, `contracts/customer` and `contracts/gateway` are authoritative for field-level detail. The approved changes C1–C12 are marked **[Phase 2 C#]** below.
>
> **Phase 3 transcription (approved 2026-11-28):** `contracts/purchase/openapi.yaml` and the Phase 3 additions to `contracts/customer/openapi.yaml` are authoritative for field-level detail. The approved decisions D1–D9 are marked **[Phase 3 D#]** below.
>
> **Phase 4 transcription (approved 2026-11-28):** `contracts/loyalty/openapi.yaml` and `contracts/loyalty/README.md` are authoritative for field-level detail. The approved decisions L1–L12 are marked **[Phase 4 L#]** below.
>
> **Phase 5 transcription (approved 2026-11-29):** `contracts/rewards/openapi.yaml`, `contracts/rewards/README.md` and the `internal` tag of `contracts/loyalty/openapi.yaml` are authoritative for field-level detail. The approved decisions R1–R16 are marked **[Phase 5 R#]** below.
>
> **Phase 6 transcription (approved 2026-11-29):** `contracts/engagement/openapi.yaml` and `contracts/engagement/README.md` (decisions E1–E12) are authoritative for the new Engagement Service (ADR-015). Loyalty gains the internal bonus API (§11) and the `BONUS` ledger entry type.

## 1. Contract rules

- Base path: `/api/v1` for browser-facing APIs. Internal service-to-service APIs use `/internal/v1` and are **never routed by Gateway** **[New: ADR-005]**.
- JSON request/response.
- UUID identifiers.
- ISO-8601 UTC timestamps (`2026-11-23T12:00:00Z`).
- Money: a JSON **string** with exactly two decimals (e.g. `"250.00"`), mapped to `BigDecimal`. Always paired with `currency`. MVP accepts `INR` only **[Changed: ADR-010]**.
- Pagination: `page` (0-based), `size` (default 20, max 100), optional `sort`. Paged responses use `{ "items": [...], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 }`.
- Mutating requests accept `Idempotency-Key`. It is **required** on the endpoints listed in ADR-011 §1 **[Changed: ADR-011]**.
- Authenticated requests use `Authorization: Bearer <access-token>`.
- Business-scoped staff operations take the business **only** from the token's `business_id` claim. A business ID in a path, query or body must match it, or the response is `403 BUSINESS_ACCESS_DENIED`. Customer operations take the customer **only** from `sub` **[Changed: ADR-004]**.
- Every endpoint must be documented in the owning service's OpenAPI file before implementation.

## 2. Standard headers

| Header | Purpose |
|---|---|
| `Authorization` | Bearer JWT (user token, or service token on `/internal/**`) |
| `Content-Type` | `application/json` |
| `X-Correlation-Id` | Trace one request across services; Gateway generates it if missing |
| `Idempotency-Key` | Safe retry for write operations (ADR-011) |
| `If-Match` | Optimistic concurrency for updates (`ETag` = resource version) |
| `X-CSRF-Token` | **[New: ADR-005]** Required on cookie-authenticated endpoints (refresh, logout) |
| `X-GrowLoop-App` | **[New: ADR-005]** `business-portal` or `customer-portal`; informational, used for logs and metrics |

Response headers: `X-Correlation-Id`, `ETag` (versioned resources), `Location` (created resources), `Retry-After` (`429` and retryable `409`/`503`), `Idempotent-Replayed: true` (replayed idempotent responses).

## 3. Standard error response

RFC 7807-style Problem Details:

```json
{
  "type": "https://growloop.example/problems/validation-error",
  "title": "Validation failed",
  "status": 400,
  "detail": "One or more fields are invalid.",
  "instance": "/api/v1/purchases",
  "code": "VALIDATION_ERROR",
  "correlationId": "uuid",
  "retryable": false,
  "fieldErrors": [
    { "field": "amount", "message": "must be greater than zero" }
  ]
}
```

- `retryable` is **[New: ADR-006, ADR-011]**. It is `true` only when retrying the same request (with the same `Idempotency-Key`) may succeed.
- Common codes: `VALIDATION_ERROR`, `UNAUTHENTICATED`, `ACCESS_DENIED`, `BUSINESS_ACCESS_DENIED`, `NOT_FOUND`, `CONFLICT`, `IDEMPOTENCY_KEY_REQUIRED`, `IDEMPOTENCY_KEY_IN_PROGRESS`, `IDEMPOTENCY_KEY_REUSED`, `CUSTOMER_LINK_PENDING`, `BUSINESS_CONTEXT_REQUIRED`, `RATE_LIMITED`, `INTERNAL_ERROR`. Service-specific codes are listed with each endpoint.
- Never leak stack traces, SQL, secrets, internal hostnames, or whether an account exists (on login, OTP and verify endpoints).

## 4. Identity Service — Person A

### 4.1 Token response (shared shape) **[Changed: ADR-004, ADR-005]**
```json
{
  "accessToken": "jwt",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "csrfToken": "opaque",
  "principalType": "STAFF",
  "activeBusinessId": "uuid-or-null",
  "role": "OWNER",
  "requiresBusinessSelection": false,
  "memberships": [ { "businessId": "uuid", "businessLabel": "Coffee House", "role": "OWNER" } ]
}
```
- The refresh token is **not** in the body. It is set as cookie `__Secure-gl_rt_staff` or `__Secure-gl_rt_cust` (HttpOnly, Secure, SameSite=Strict, Path=/api/v1/auth).
- `memberships` is present for staff. For customers, `role` is `CUSTOMER` and `activeBusinessId` is null.

### 4.2 Owner and staff authentication

#### `POST /api/v1/auth/owner-registrations` — public, rate-limited **[New: ADR-002; replaces `POST /auth/business/register`]**
Request: `{ "ownerName": "Owner Name", "email": "owner@example.com", "password": "example-only-not-a-real-secret" }`

Response `201`: `{ "registrationTicket": "opaque", "expiresAt": "..." }`

Password policy: 12–128 characters, checked against a common-password list. Errors: `409 EMAIL_ALREADY_REGISTERED`, `400 VALIDATION_ERROR`.

The ticket is used once, in `POST /api/v1/businesses/register` (§5).

#### `POST /api/v1/auth/login` — public, rate-limited
Request: `{ "email": "owner@example.com", "password": "..." }`
Response `200`: token response. With several active memberships, the token is **unscoped** and `requiresBusinessSelection: true` (ADR-004).
Errors: `401 INVALID_CREDENTIALS` (generic, including locked accounts), `403 NO_ACTIVE_BUSINESS_MEMBERSHIP`, `403 REGISTRATION_INCOMPLETE`.

#### `POST /api/v1/auth/session/active-business` — staff bearer **[New: ADR-004]**
Request: `{ "businessId": "uuid" }`
Response `200`: business-scoped token response. Rotates the refresh cookie.
Errors: `403 BUSINESS_ACCESS_DENIED`. The business ID is checked against Identity's grants and is never trusted directly.

#### `POST /api/v1/auth/staff-activations` — public, rate-limited **[New: ADR-002]**
Request: `{ "email": "...", "activationCode": "...", "password": "..." }`
Response `204`. Errors: `400 ACTIVATION_CODE_INVALID` (generic: unknown, used or expired).

#### `POST /api/v1/auth/refresh` — staff cookie + `X-CSRF-Token` + allowed `Origin` **[Changed: ADR-005]**
No body. Response `200`: rotated token response with a new `csrfToken`. The current grant is re-read for the session's active business.
Errors: `401 SESSION_EXPIRED`, `401 SESSION_REVOKED` (including reuse detection), `403 CSRF_ORIGIN_REJECTED`, `403 CSRF_TOKEN_INVALID`.

#### `POST /api/v1/auth/logout` — staff cookie + `X-CSRF-Token`
Revokes the session family and clears the cookie. Response `204`.

### 4.3 Customer authentication **[New: ADR-003]**

#### `POST /api/v1/auth/customer/otp/request` — public, rate-limited
Request: `{ "mobileNumber": "+919876543210" }` (E.164)
Response `202`: `{ "otpRequestId": "uuid", "expiresAt": "...", "resendAvailableAt": "..." }`. The response is identical whether or not the number is known.
Errors: `400 VALIDATION_ERROR`, `429 RATE_LIMITED`.

#### `POST /api/v1/auth/customer/otp/verify` — public, rate-limited
Request: `{ "otpRequestId": "uuid", "mobileNumber": "+919876543210", "otp": "123456" }`
Response `200`: customer token response, and sets `__Secure-gl_rt_cust`. Creates the customer identity on first verification (one per mobile number).
Errors: `400 OTP_INVALID` (generic: wrong, expired or too many attempts).

#### `POST /api/v1/auth/customer/refresh` and `POST /api/v1/auth/customer/logout`
Same rules as the staff endpoints, using the customer cookie.

### 4.4 `GET /api/v1/auth/me` — any user bearer **[Changed: ADR-004]**
```json
{ "userId": "uuid", "principalType": "STAFF", "activeBusinessId": "uuid", "role": "MANAGER",
  "memberships": [ { "businessId": "uuid", "businessLabel": "Coffee House", "role": "MANAGER" } ] }
```

## 5. Business Service — Person A

### `POST /api/v1/businesses/register` — public, rate-limited, `Idempotency-Key` required **[New: ADR-002]**
Request:
```json
{
  "registrationTicket": "opaque",
  "businessName": "Coffee House",
  "description": "Neighbourhood café",
  "phone": "+91XXXXXXXXXX",
  "address": { "line1": "12 Example Road", "city": "Bengaluru", "state": "Karnataka", "postalCode": "560000", "country": "IN" }
}
```
Responses:
- `201`: `{ "registrationId": "uuid", "businessId": "uuid", "status": "COMPLETED" }`
- `202`: `{ "registrationId": "uuid", "status": "IN_PROGRESS" }`

After `COMPLETED`, the portal calls `POST /api/v1/auth/login`. No tokens are returned here.
Errors: `422 REGISTRATION_TICKET_INVALID`, `409 EMAIL_ALREADY_REGISTERED`.

### `GET /api/v1/businesses/registrations/{registrationId}` — public, rate-limited **[New: ADR-002]**
`{ "registrationId": "uuid", "status": "IN_PROGRESS|COMPLETED|FAILED", "businessId": "uuid-or-null", "failureCode": null }`

### `GET /api/v1/businesses/me` — staff (any role)
Returns the active business's profile: `businessId`, `businessCode` **[New: ADR-011]**, name, description, address, phone, logoUrl, operating information, joinSlug, status, `version`, with an `ETag` header.

### `PUT /api/v1/businesses/me` — OWNER, MANAGER; `If-Match` required
Request: name, description, address, phone, logoUrl, operatingHours (free-form text for the MVP). The slug and status are not editable here.

### `PATCH /api/v1/businesses/me/join-slug` — OWNER **[New: ADR-011 permission split]**
`{ "joinSlug": "coffee-house" }`. Lowercase `[a-z0-9-]`, 3–60 characters, unique. Errors: `409 JOIN_SLUG_TAKEN`. The old QR stops working, and the portal warns about this.

### `GET /api/v1/businesses/public/{joinSlug}` — public, rate-limited
```json
{ "businessId": "uuid", "name": "Coffee House", "logoUrl": null, "joinSlug": "coffee-house", "status": "ACTIVE" }
```
Never exposes owner email, staff, private settings, `businessCode` or internal data. Unknown slugs and non-active businesses return `404 BUSINESS_NOT_FOUND`.

### `PATCH /api/v1/businesses/me/status` — OWNER; `If-Match` required **[Phase 2 C1]**
`{ "status": "ACTIVE|INACTIVE" }`. An INACTIVE business no longer resolves publicly and accepts no new customer memberships.

### `If-Match` on business updates **[Phase 2 C9]**
`PUT /businesses/me`, `PATCH /businesses/me/join-slug` and `PATCH /businesses/me/status` require `If-Match`. A stale version returns `412 PRECONDITION_FAILED`.

### `GET /api/v1/businesses/me/qr` — staff (any role)
`{ "joinUrl": "https://<customer-portal-origin>/join/coffee-house" }`. The QR payload is the public join URL only. The QR image is rendered and downloaded in the Business Portal.

### `GET /api/v1/businesses/me/summary` — OWNER, MANAGER (full); STAFF (limited) **[New: ADR-011 §8]**
Business-side counts used by the basic dashboard (Phase 6).

### Staff directory **[Changed: ADR-002, ADR-011]**
| Endpoint | Roles | Notes |
|---|---|---|
| `GET /api/v1/staff` | OWNER, MANAGER | Paged; `{staffId, userId, displayName, email, role, status, rolePending}` |
| `POST /api/v1/staff` | OWNER (any role except OWNER), MANAGER (STAFF only) | `Idempotency-Key` required. `{email, displayName, role}` → `202 {staffId, status: PENDING_PROVISIONING}` |
| `GET /api/v1/staff/{staffId}` | OWNER, MANAGER | Status polling |
| `POST /api/v1/staff/{staffId}/activation-code` | OWNER, MANAGER (STAFF targets) | `200 {activationCode, expiresAt}`. Shown once. Only while `PENDING_ACTIVATION`. **[Phase 2 C3]** 10 Crockford Base32 characters (`XXXXX-XXXXX`), 72 h, single use, invalid after 5 failed attempts. |
| `PATCH /api/v1/staff/{staffId}/role` | OWNER | `If-Match`; `{role: MANAGER\|STAFF}` → `202` |
| `POST /api/v1/staff/{staffId}/suspend`, `/reactivate` | OWNER; MANAGER for STAFF targets | `202` |

## 6. Customer Service — Person B

### `POST /api/v1/customers/register` — **customer bearer required** **[Changed: ADR-003, ADR-006]**
Request:
```json
{
  "joinSlug": "coffee-house",
  "fullName": "Customer Name",
  "email": null,
  "dateOfBirth": null,
  "termsAccepted": true,
  "termsVersion": "2026-11",
  "marketingConsent": false
}
```
- The `otp` field is **removed**.
- `customerId` equals the token's `sub`.
- **Verified mobile number [Resolved OI-1: internal lookup, ADR-003].** The request carries **no** mobile number. When it creates the profile, Customer Service fetches the verified number from Identity with `GET /internal/v1/customer-identities/{sub}/contact` (§11), using the access token's `sub`. Identity is only the callee, so it stays a leaf.
  - The lookup and the slug resolution run **before** the local transaction. On timeout or `5xx` the response is `503 IDENTITY_UNAVAILABLE` (`retryable: true`), and nothing is written.
  - If the identity is not an `ACTIVE` customer identity, the response is `403 CUSTOMER_IDENTITY_NOT_ACTIVE`.
  - For an existing profile that is only joining another business, the lookup is skipped. The mobile number is immutable in the MVP.

Responses:
- `201`, or `200` if this membership already exists: `{ "customerId": "uuid", "businessId": "uuid", "fullName": "Customer Name", "membershipStatus": "ACTIVE" }`
- Errors: `404 BUSINESS_NOT_FOUND`, `422 BUSINESS_NOT_ACCEPTING_MEMBERS`, `422 TERMS_NOT_ACCEPTED`.

### `GET /api/v1/customers/me` — customer
Returns the profile and `memberships: [{businessId, membershipStatus, joinedAt}]`, or `404 CUSTOMER_PROFILE_NOT_FOUND` before first registration.

### `PATCH /api/v1/customers/me` — customer
Allowed fields only: `fullName`, `email`, `dateOfBirth`. The mobile number is not changeable in the MVP.

### `GET /api/v1/customers/me/preferences`, `PUT /api/v1/customers/me/preferences` — customer
`{ "marketingConsent": false }` (the response adds `updatedAt`). Marketing consent is kept separate from transactional preferences, and every change is stored as a consent record. **[Phase 2 C5]** `transactionalChannels` is added in Phase 7, together with the Notification Service (additive).

### `POST /api/v1/customers/me/erasure-requests` — customer, recent authentication **[New: ADR-012]**
`{ "confirm": true }` → `202 { "erasureRequestId": "uuid", "status": "REQUESTED" }`. Errors: `403 REAUTHENTICATION_REQUIRED`.

### `GET /api/v1/customers/me/erasure-requests/{id}` — customer **[New: ADR-012]**

> **[Phase 2 C6]** `GET /api/v1/customers` and `GET /api/v1/customers/{customerId}` are implemented in Phase 3 (`07` Phase 3 "Customer search"). **[Phase 3 D7]** `GET /api/v1/customers/summary` moves to Phase 6 with the basic dashboard (ADR-011 §8). The erasure endpoints above are implemented in Phase 6 (ADR-012).
>
> **[Phase 2 C7]** `POST /customers/register` also returns `503 IDENTITY_UNAVAILABLE` / `503 BUSINESS_UNAVAILABLE` (retryable; nothing written) and `422 TERMS_VERSION_OUTDATED` (`termsVersion` must equal the current terms version).

### `GET /api/v1/customers` — OWNER, MANAGER (browse/filter); STAFF (search only) **[Changed: ADR-011 §3]**
Query: `q` (name, phone or customer ID; STAFF must send at least 3 characters), `status`, `page`, `size`, `sort`.
- OWNER/MANAGER items: `{customerId, fullName, mobileNumber, email, registeredAt, totalPurchases, loyaltyBalance, loyaltyType, lastPurchaseAt}`. Summary fields come from the summary projection (ADR-011 §4).
- STAFF items: `{customerId, fullName, mobileNumberMasked, registeredAt, loyaltyBalance, lastPurchaseAt}`.
- **[Phase 3 D3]** `totalPurchases`, `lastPurchaseAt`, `loyaltyType` and `loyaltyBalance` come from the summary projection built in Phase 4 and are `null` until then. Items carry `view: FULL | LIMITED`.
- **[Phase 3 D4]** Optional `ids` (comma-separated, at most 100) returns those customers of the business, so the Business Portal can show names next to purchases. Other businesses' IDs are silently omitted.
- **[Phase 3 D5]** STAFF without a `q` of at least 3 characters (and without `ids`) get `400 SEARCH_TERM_TOO_SHORT`.

### `GET /api/v1/customers/{customerId}` — OWNER, MANAGER (full), STAFF (limited)
Requires an active membership with the token's business; otherwise `404 CUSTOMER_NOT_FOUND`.

### `GET /api/v1/customers/summary` — OWNER, MANAGER **[New: ADR-011 §8]**
Counts for the basic dashboard.

## 7. Purchase Service — Person B

### `POST /api/v1/purchases` — OWNER, MANAGER, STAFF; `Idempotency-Key` required
Request:
```json
{
  "customerId": "uuid",
  "currency": "INR",
  "amount": "250.00",
  "description": "Cappuccino and brownie",
  "items": [
    { "name": "Cappuccino", "quantity": 1, "unitPrice": "150.00" },
    { "name": "Brownie", "quantity": 1, "unitPrice": "100.00" }
  ]
}
```
Response `201`:
```json
{
  "purchaseId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "amount": "250.00",
  "currency": "INR",
  "description": "Cappuccino and brownie",
  "items": [ { "name": "Cappuccino", "quantity": 1, "unitPrice": "150.00", "lineTotal": "150.00" } ],
  "status": "COMPLETED",
  "purchasedAt": "2026-11-23T12:00:00Z",
  "recordedBy": "uuid"
}
```
- Validation follows ADR-010 §1: `0 < amount ≤ max`, two decimals, INR only, at least one of `items` or `description`, and the items must sum exactly to `amount`.
- The customer must have an `ACTIVE` link to the token's business in Purchase's projection (ADR-006).
- `purchasedAt` is set by the server **[Changed: ADR-011 §7]**.
- Errors: `409 CUSTOMER_LINK_PENDING` (retryable, not stored for idempotency), `422 ITEM_TOTAL_MISMATCH`, `422 UNSUPPORTED_CURRENCY`, `422 AMOUNT_TOO_LARGE`.
- **[Phase 3 D5]** `422 CUSTOMER_MEMBERSHIP_NOT_ACTIVE` when the link exists but is not `ACTIVE`.
- **[Phase 3 D9]** At least one of `description` or `items` is required (ADR-010 §1); both may be sent.
- **[Phase 3 D6]** The response also carries `cancelledAt`, `cancelledBy`, `cancelReasonCode` and `cancelNote` (all `null` while `COMPLETED`).

### `GET /api/v1/purchases/{purchaseId}`
Authorized business user of the same business, or the owning customer.

### `GET /api/v1/purchases`
- OWNER/MANAGER: all purchases of the business. STAFF: today's purchases, or one customer's purchases when `customerId` is given **[Changed: ADR-011 §3]**.
- Filters: `customerId`, `status`, `from` (inclusive), `to` (exclusive), `page`, `size`, `sort` (`purchasedAt` or `amount`, `asc|desc`; default `purchasedAt,desc`).
- **[Phase 3 D2]** "Today" for STAFF is the current calendar day in **Asia/Kolkata**, computed by the server and intersected with any requested range.

### `GET /api/v1/customers/me/purchases` — customer
Routed by Gateway to **Purchase Service** through an explicit route ordered before `/api/v1/customers/**` **[Changed: ADR-011]**. Optional `businessId` selection (ADR-006). Items: `purchaseId, purchasedAt, description, items, amount, currency, status`. Loyalty earned per purchase is shown by the portal from Loyalty transactions (`sourceId` = purchaseId). **[Phase 3 D6]** Items also carry `cancelledAt`; the page carries the resolved `businessId`.

### `POST /api/v1/purchases/{purchaseId}/cancel` — OWNER, MANAGER; `Idempotency-Key` required **[Changed: ADR-010 §5]**
Request: `{ "reasonCode": "ENTERED_IN_ERROR|CUSTOMER_RETURNED|DUPLICATE|OTHER", "note": "..." }` (`note` is required for `OTHER`).
Response `200`: the purchase with `status: CANCELLED`, `cancelledAt`, `cancelReasonCode` (**[Phase 3 D6]** plus `cancelledBy`, `cancelNote`). Writes an audit entry and `PurchaseCancelled` to the outbox. Errors: `409 PURCHASE_ALREADY_CANCELLED`.
- **[Phase 3 D8]** Any `COMPLETED` purchase may be cancelled, in full, with no time limit. Concurrent cancellations: exactly one succeeds.

### `GET /api/v1/purchases/summary` — OWNER, MANAGER; STAFF limited to own today **[New: ADR-011 §8]**
**[Phase 3 D7]** Implemented in Phase 6 with the basic dashboard.

## 8. Loyalty Service — Person B **[Changed: ADR-007, ADR-010]**

### Program management — OWNER, MANAGER
| Endpoint | Purpose |
|---|---|
| `POST /api/v1/loyalty/programs` | Create a `DRAFT` program |
| `GET /api/v1/loyalty/programs` | List the business's programs, with their current version |
| `GET /api/v1/loyalty/programs/{programId}` | Detail, including version history |
| `PUT /api/v1/loyalty/programs/{programId}` | `If-Match`. Edits a DRAFT in place; for ACTIVE/INACTIVE programs, creates a **new immutable version**. `type` cannot change after first activation. |
| `POST /api/v1/loyalty/programs/{programId}/activate` | Enforces one ACTIVE program per business (`409 ACTIVE_PROGRAM_EXISTS`). Only one program may ever be activated in the MVP (`422 PROGRAM_REPLACEMENT_NOT_SUPPORTED`). |
| `POST /api/v1/loyalty/programs/{programId}/deactivate` | Stops earning; balances are kept and remain redeemable |
| `DELETE /api/v1/loyalty/programs/{programId}` | DRAFT only |

Stamp program request:
```json
{
  "name": "Coffee Club",
  "description": "Buy 5 coffees, get the 6th free",
  "type": "STAMPS",
  "earningRule": { "kind": "ONE_STAMP_PER_ELIGIBLE_PURCHASE", "minimumPurchaseAmount": "100.00", "currency": "INR" },
  "rewardThreshold": 5,
  "termsAndConditions": "...",
  "startsAt": null,
  "endsAt": null
}
```
Points program request:
```json
{
  "name": "Coffee Club",
  "type": "POINTS",
  "earningRule": { "kind": "POINTS_PER_AMOUNT_SPENT", "amountStep": "100.00", "pointsPerStep": 10, "minimumPurchaseAmount": "0.00", "currency": "INR" },
  "rewardThreshold": 100,
  "termsAndConditions": "...",
  "startsAt": null,
  "endsAt": null
}
```
- `rewardThreshold` is a **display progress target only**. Eligibility is per reward (ADR-007).
- The original `active` flag in the request is replaced by the activate/deactivate endpoints.
- Points are calculated as `floor(amount ÷ amountStep) × pointsPerStep` (ADR-010).

**[Phase 4 L4]** Additional endpoints (additive): `POST /api/v1/loyalty/programs/preview` (server-side award preview), `GET /api/v1/loyalty/accounts` (accounts of the business), `GET /api/v1/loyalty/accounts/{customerId}/transactions` (paged ledger), `GET /api/v1/loyalty/ledger` (business activity). `GET /api/v1/loyalty/summary` is implemented in Phase 4 (not Phase 6).
**[Phase 4 L6]** Error codes: `RULE_TYPE_MISMATCH`, `INVALID_PROGRAM_WINDOW`, `PROGRAM_TYPE_LOCKED`, `PROGRAM_INVALID`, `PROGRAM_NOT_DRAFT`, `PROGRAM_NOT_ACTIVATED`, `PROGRAM_NOT_FOUND`, `NO_LOYALTY_PROGRAM`.
**[Phase 4 L8]** A DRAFT is edited in place; editing an ACTIVE/INACTIVE program creates a version effective immediately (no future dating); the status history is recorded so each purchase is evaluated with the status, version and window in force at its `purchasedAt`. Activation never awards earlier purchases.
**[Phase 4 L2]** Holds (`/internal/v1/loyalty/holds`, ADR-008) and `heldBalance > 0` arrive in Phase 5; until then `heldBalance = 0` and `availableBalance = balance`.
**[Phase 5 R7]** Holds implemented: `heldBalance = Σ HELD holds`, `availableBalance = balance − heldBalance`; hold responses carry `accountId`, `availableBalanceAfter` and (on consume) `ledgerEntryId`; `GET` answers `status NONE` for an unknown holdId.

### `GET /api/v1/loyalty/programs/active`
Staff: the token's business. Customer: the selected business (ADR-006). Returns the public program view (name, type, rule summary, threshold, terms, window), or `404 NO_ACTIVE_PROGRAM`.

### `GET /api/v1/loyalty/accounts/{customerId}` — OWNER, MANAGER; STAFF (balance + last 10 entries)
`{ customerId, loyaltyType, balance, heldBalance, availableBalance, ledger: [...] }`

### `GET /api/v1/loyalty/me` — customer
`{ businessId, programName, loyaltyType, balance, availableBalance, rewardThreshold, progress }`. Returns a zero balance if no account exists yet.
Errors: `409 CUSTOMER_LINK_PENDING`, `400 BUSINESS_CONTEXT_REQUIRED`.

### `GET /api/v1/loyalty/me/transactions` — customer
Paged ledger: `{ entryId, entryType (EARN|REVERSAL|ADJUSTMENT|REDEEM), delta, balanceAfter, sourceType, sourceId, reason?, createdAt }`.

### `POST /api/v1/loyalty/adjustments` — OWNER, MANAGER; `Idempotency-Key` required
`{ "customerId": "uuid", "delta": -2, "reason": "Stamp added in error" }`. Creates a compensating `ADJUSTMENT` entry and never overwrites the balance. Errors: `422 ADJUSTMENT_WOULD_MAKE_BALANCE_NEGATIVE`.

### `GET /api/v1/loyalty/summary` — OWNER, MANAGER **[New: ADR-011 §8]**

## 9. Rewards Service — Person B **[Changed: ADR-007, ADR-008, ADR-009, ADR-013]**

### Catalogue
| Endpoint | Roles |
|---|---|
| `POST /api/v1/rewards` | OWNER, MANAGER |
| `PUT /api/v1/rewards/{rewardId}` | OWNER, MANAGER (`If-Match`) |
| `POST /api/v1/rewards/{rewardId}/activate`, `/deactivate` | OWNER, MANAGER |
| `GET /api/v1/rewards` | Staff: full catalogue of the token's business. Customer: active, in-window rewards of the selected business, each with an `eligible` hint taken from the non-authoritative projection. |
| `GET /api/v1/rewards/{rewardId}` | as above |

Create/update request:
```json
{
  "name": "Free Cappuccino",
  "description": "One regular cappuccino",
  "loyaltyType": "STAMPS",
  "requiredBalance": 5,
  "perCustomerLimit": null,
  "totalLimit": null,
  "validFrom": null,
  "expiresAt": null
}
```
`loyaltyType` must match the business's program type (`422 LOYALTY_TYPE_MISMATCH`). Activation state is controlled through the activate/deactivate endpoints.

**[Phase 5 R1]** Additive fields: `rewardType` (`FREE_ITEM`, `FREE_ADD_ON`, `PERCENT_DISCOUNT`, `FIXED_DISCOUNT`; descriptive only, no price calculation), `discountPercent`, `discountAmount` (INR), `category`, `redemptionInstructions`. No image in the MVP.
**[Phase 5 R2]** Status `DRAFT → ACTIVE ⇄ INACTIVE`, `DRAFT`/`INACTIVE → ARCHIVED` (`POST /api/v1/rewards/{rewardId}/archive`); never deleted.
**[Phase 5 R3]** Immutable reward versions after first activation (`GET /api/v1/rewards/{rewardId}/versions`); unlocks, redemptions and events record `rewardVersionId`; `loyaltyType` locked after activation.
**[Phase 5 R4]** Wallet: `GET /api/v1/rewards/me/unlocks` (statuses `AVAILABLE`, `IN_REDEMPTION`, `REDEEMED`, `LAPSED`, `EXPIRED`). The right to redeem stays Loyalty's hold.
**[Phase 5 R5]** `requiredBalance ≥ 1` for every reward; no zero-cost rewards.
**[Phase 5 R6]** Customer catalogue items carry `eligibility` (`ELIGIBLE`, `NEEDS_MORE_BALANCE`, `REDEMPTION_OPEN`, `LIMIT_REACHED`).
**[Phase 5 R9]** A code that is not 8 Crockford characters after normalization → `400 VALIDATION_ERROR`; every failed verify counts toward the per-business limit.
**[Phase 5 R13]** `GET /api/v1/rewards/redemptions` filters `status`, `rewardId`, `customerId`, `from`, `to`; detail includes lifecycle `history` for OWNER/MANAGER.
**[Phase 5 R14]** Error codes `REWARD_NOT_FOUND`, `REWARD_INVALID_STATE`, `REWARD_TYPE_LOCKED`, `REWARD_CONFIGURATION_INVALID`, `REDEMPTION_NOT_FOUND`, `NOTIFICATION_NOT_FOUND`; Loyalty `HOLD_NOT_FOUND`, `HOLD_RELEASED`, `HOLD_CONSUMED`, `LOYALTY_ACCOUNT_NOT_FOUND`, `INSUFFICIENT_AVAILABLE_BALANCE`, `IDEMPOTENCY_MISMATCH`.
**[Phase 5 R16]** Requesting a redemption requires an ACTIVE membership (`409 CUSTOMER_MEMBERSHIP_NOT_ACTIVE`).
**[Phase 5 R12]** `GET /api/v1/rewards/summary` remains Phase 6 (ADR-011 §8).

### Customer redemption
| Endpoint | Purpose |
|---|---|
| `POST /api/v1/rewards/{rewardId}/redemptions` | `Idempotency-Key` required. `201 {redemptionId, status: ISSUED, code: "ABCD-1234", expiresAt}` (the code appears **only** in this response), or `202 {redemptionId, status: RESERVING}`. Errors: `409 INSUFFICIENT_AVAILABLE_BALANCE`, `409 REDEMPTION_ALREADY_OPEN`, `409 REWARD_LIMIT_REACHED`, `422 REWARD_NOT_AVAILABLE`, `409 CUSTOMER_LINK_PENDING`. |
| `GET /api/v1/rewards/me/redemptions` | Paged history (all states) |
| `GET /api/v1/rewards/me/redemptions/{redemptionId}` | Status polling |
| `POST /api/v1/rewards/me/redemptions/{redemptionId}/code` | Re-issues the code for an `ISSUED` redemption, invalidating the previous one; the expiry does not change |
| `POST /api/v1/rewards/me/redemptions/{redemptionId}/cancel` | `ISSUED` → `RELEASING` → `CANCELLED` |

### Staff verification and redemption (two steps, ADR-009)
| Endpoint | Purpose |
|---|---|
| `POST /api/v1/rewards/redemptions/verify` | `{ "code": "ABCD-1234" }` → `200 {redemptionId, customerId, reward{...}, expiresAt, verificationToken, verificationExpiresAt}`. **No state change.** Errors: `404 REDEMPTION_CODE_INVALID`, `409 REDEMPTION_EXPIRED`, `409 REDEMPTION_ALREADY_REDEEMED`, `409 REDEMPTION_IN_PROGRESS`, `409 REDEMPTION_NOT_REDEEMABLE`, `429 VERIFICATION_RATE_LIMITED`. No customer data in errors. |
| `POST /api/v1/rewards/redemptions/{redemptionId}/redeem` | `Idempotency-Key` required. `{ "verificationToken": "opaque" }`. Revalidates everything. `200 {status: REDEEMED, redeemedAt}` or `202 {status: REDEEMING}`. Errors: `409 VERIFICATION_PROOF_INVALID` plus the verify errors. |
| `GET /api/v1/rewards/redemptions/{redemptionId}` | Staff of the same business: status polling (for `REDEEMING`) |
| `GET /api/v1/rewards/redemptions` | OWNER, MANAGER: business redemption history (filters `status`, `from`, `to`, `customerId`) |
| `GET /api/v1/rewards/summary` | OWNER, MANAGER; STAFF limited (ADR-011 §8) |

### In-app reward notifications — customer **[New: ADR-013]**
- `GET /api/v1/rewards/me/notifications?unreadOnly=false&page=0&size=20` → items `{notificationId, type (REWARD_UNLOCKED|REWARD_REDEEMED|REDEMPTION_EXPIRED), rewardId, rewardName, redemptionId?, createdAt, readAt}`
- `POST /api/v1/rewards/me/notifications/{notificationId}/read` → `204`
- `POST /api/v1/rewards/me/notifications/read-all` → `204`

## 10. Gateway routing table **[Changed: ADR-002, ADR-005, ADR-011]**

Routes are evaluated **in order**; the first match wins.

| # | Path | Target | Auth at Gateway |
|---|---|---|---|
| 1 | `/internal/**`, `/.well-known/**`, `/actuator/**` (except Gateway's own health) | **Not routed (404)** | n/a |
| 2 | `/api/v1/auth/**` | identity-service | Public (rate-limited per ADR-005 §7); bearer validated on `me` and `session/active-business` |
| 3 | `/api/v1/businesses/register`, `/api/v1/businesses/registrations/**`, `/api/v1/businesses/public/**` | business-service | Public, rate-limited |
| 4 | `/api/v1/businesses/**`, `/api/v1/staff/**` | business-service | Bearer |
| 5 | `/api/v1/customers/me/purchases/**` | **purchase-service** | Bearer |
| 6 | `/api/v1/customers/**` | customer-service | Bearer |
| 7 | `/api/v1/purchases/**` | purchase-service | Bearer |
| 8 | `/api/v1/loyalty/**` | loyalty-service | Bearer |
| 9 | `/api/v1/rewards/**` | rewards-service | Bearer |

**[Phase 2 C10]** The full Gateway policy (per-route rate limits, including refresh/logout 30/min per IP and other auth routes 60/min per IP; `503 SERVICE_UNAVAILABLE` when a service is unreachable; stripping inbound `Forwarded` / `X-Forwarded-*` / `X-Internal-*` / `X-User-*`) is in `contracts/gateway/README.md`.

## 11. Internal service-to-service APIs (service tokens only, never routed) **[New: ADR-002, ADR-005, ADR-008]**

| Service | Endpoint | Caller | Scope |
|---|---|---|---|
| Identity | `POST /internal/v1/oauth/token` (client credentials; form fields `grant_type`, `audience` (required), `scope`) **[Phase 2 C8]** | every service needing internal calls | n/a (client authentication) |
| Identity | `GET /internal/v1/grants?businessId=` → grants of one business, each with `identityStatus` (read-only; for staff-directory reconciliation) **[Phase 2 C2]** | business-service | `identity.grants` |
| Identity | `GET /.well-known/jwks.json` | Gateway and all services | none (public keys; internal network) |
| Identity | `POST /internal/v1/owner-activations` `{registrationId, registrationTicket, businessId, businessLabel}` → `{userId}` | business-service | `identity.provisioning` |
| Identity | `POST /internal/v1/staff-provisionings` `{operationId, businessId, businessLabel, email, displayName, role}` → `{userId, identityStatus}` | business-service | `identity.provisioning` |
| Identity | `POST /internal/v1/staff/{userId}/activation-codes` `{businessId}` → `{activationCode, expiresAt}` | business-service | `identity.provisioning` |
| Identity | `PUT /internal/v1/grants/{userId}/{businessId}` `{operationId, role, status, expectedVersion}` | business-service | `identity.grants` |
| Identity | `PUT /internal/v1/business-labels/{businessId}` `{operationId, label}` | business-service | `identity.grants` |
| Identity | `GET /internal/v1/customer-identities/{customerId}/contact` → `{customerId, mobileNumber, verifiedAt, status}` (`404` unknown, `410` erased) **[New: OI-1]** | customer-service | `identity.customer-contact` |
| Loyalty | `POST /internal/v1/loyalty/holds` `{holdId, customerId, businessId, loyaltyType, amount}` | rewards-service | `loyalty.holds` |
| Loyalty | `POST /internal/v1/loyalty/holds/{holdId}/consume` | rewards-service | `loyalty.holds` |
| Loyalty | `POST /internal/v1/loyalty/holds/{holdId}/release` | rewards-service | `loyalty.holds` |
| Loyalty | `GET /internal/v1/loyalty/holds/{holdId}` | rewards-service | `loyalty.holds` |
| Loyalty | `GET /internal/v1/loyalty/programs/activated?businessId=` → `{businessId, programId, loyaltyType, status, rewardThreshold}` **[Phase 5 R10]** | rewards-service, engagement-service **[Phase 6]** | `loyalty.programs.read` |
| Loyalty | `POST /internal/v1/loyalty/bonuses` `{bonusId, customerId, businessId, loyaltyType, amount, reason}` and `GET /internal/v1/loyalty/bonuses/{bonusId}`: idempotent BONUS ledger entry **[Phase 6, ADR-015 G12]** | engagement-service | `loyalty.bonuses` |

All internal endpoints are idempotent as defined in their ADRs, use Problem Details errors, and require connect/read timeouts on the caller (1 s / 3 s by default).

**[Phase 2 C11]** The OpenAPI documents list additional, more specific error codes, for example `GRANT_ALREADY_EXISTS`, `IDEMPOTENCY_MISMATCH`, `VERSION_CONFLICT`, `STAFF_ALREADY_EXISTS`, `ROLE_CHANGE_PENDING`, `INVALID_CLIENT`, `INVALID_SCOPE` and `PRECONDITION_FAILED`.

**[Phase 2 C12]** The internal owner-activation response (`POST /internal/v1/owner-activations`) also returns the owner's `email` and `displayName` (additive), so Business can create the owner's staff-directory row.

## 11a. Engagement Service — Person B **[New: ADR-015, Phase 6]**

Endpoints under `/api/v1/engagement/**` (Gateway route, bearer): settings, missions, challenges, badges, participants, streaks and summary for business users; `/api/v1/engagement/me/**` for customers (dashboard, missions with join, challenges, streak, badges, achievements). No endpoint writes progress, streaks, completions or achievements. Field-level detail: `contracts/engagement/openapi.yaml`.

## 12. Cross-service API rules

- The endpoint owner publishes OpenAPI YAML and example payloads.
- UI owners use types generated from OpenAPI (openapi-typescript) through a typed client module. Duplicate shapes are never maintained by hand.
- Breaking changes require `/api/v2` or a coordinated migration that the project owner approves.
- Additive optional fields are preferred.
- Never return JPA entities directly. DTOs belong to their service.
- Browsers never see internal service URLs; browser traffic goes through Gateway.
- **Resolved at Phase 0:**
  - the customer registration/OTP boundary (ADR-003);
  - the redemption-to-loyalty debit boundary (ADR-008);
  - business registration orchestration (ADR-002).
