# 04 — REST API Contracts (MVP)

## 1. Contract rules

- Base path: `/api/v1`.
- JSON request/response.
- UUID identifiers.
- ISO-8601 UTC timestamps.
- Monetary values are decimal strings or JSON numbers mapped to `BigDecimal`; include `currency` (initial default `INR`).
- Pagination: `page` (0-based), `size` (default 20, max 100), optional `sort`.
- Mutating requests accept `Idempotency-Key` where duplicate execution would be harmful.
- Authenticated requests use `Authorization: Bearer <access-token>`.
- Business-scoped operations derive business membership from authenticated identity; never trust a body-supplied business ID without server-side authorization.
- Every endpoint must be documented in the owning service's OpenAPI file before implementation.

## 2. Standard headers

| Header | Purpose |
|---|---|
| `Authorization` | Bearer JWT |
| `Content-Type` | `application/json` |
| `X-Correlation-Id` | Trace one request across services |
| `Idempotency-Key` | Safe retry for write operations |
| `If-Match` | Optional optimistic concurrency for updates |

## 3. Standard error response

Use RFC 7807-style Problem Details:

```json
{
  "type": "https://growloop.example/problems/validation-error",
  "title": "Validation failed",
  "status": 400,
  "detail": "One or more fields are invalid.",
  "instance": "/api/v1/purchases",
  "code": "VALIDATION_ERROR",
  "correlationId": "uuid",
  "fieldErrors": [
    { "field": "amount", "message": "must be greater than zero" }
  ]
}
```

Do not leak stack traces, SQL, secrets, or internal hostnames.

## 4. Identity Service — Person A

### `POST /api/v1/auth/business/register`
Request:
```json
{
  "businessName": "Coffee House",
  "ownerName": "Owner Name",
  "email": "owner@example.com",
  "password": "example-only-not-a-real-secret"
}
```
Response `201`:
```json
{
  "userId": "uuid",
  "businessId": "uuid",
  "accessToken": "jwt",
  "refreshToken": "opaque-token",
  "tokenType": "Bearer",
  "expiresIn": 900
}
```
Registration orchestration must be explicit and failure-safe. Do not create an orphan identity/business silently. The team must decide whether registration is orchestrated by Identity or a dedicated onboarding flow; document compensation behaviour.

### `POST /api/v1/auth/login`
Request: `{ "email": "owner@example.com", "password": "..." }`
Response: same token response shape.

### `POST /api/v1/auth/refresh`
Request: `{ "refreshToken": "..." }`
Response: rotated token response.

### `POST /api/v1/auth/logout`
Revokes the refresh token/session if refresh tokens are enabled. `204`.

### `GET /api/v1/auth/me`
Returns authenticated user ID, role list, and authorized business memberships.

## 5. Business Service — Person A

### `GET /api/v1/businesses/me`
Returns current user's business profile.

### `PUT /api/v1/businesses/me`
Request:
```json
{
  "name": "Coffee House",
  "description": "Neighbourhood café",
  "address": {
    "line1": "12 Example Road",
    "city": "Bengaluru",
    "state": "Karnataka",
    "postalCode": "560000",
    "country": "IN"
  },
  "phone": "+91XXXXXXXXXX",
  "logoUrl": null
}
```

### `GET /api/v1/businesses/public/{joinSlug}`
Public, limited response:
```json
{
  "businessId": "uuid",
  "name": "Coffee House",
  "logoUrl": null,
  "joinSlug": "coffee-house",
  "status": "ACTIVE"
}
```
Never expose owner email, staff list, private settings, or internal secrets.

### `GET /api/v1/businesses/me/qr`
Returns a join URL and optionally QR image metadata. The QR payload is the public join URL only.

### `GET /api/v1/staff`
Owner/manager authorized list.

### `POST /api/v1/staff`
Creates/invites a staff member with an allowed role.

### `PATCH /api/v1/staff/{staffId}/role`
Changes staff role with owner/manager authorization rules.

## 6. Customer Service — Person B

### `POST /api/v1/customers/register`
Request:
```json
{
  "joinSlug": "coffee-house",
  "fullName": "Customer Name",
  "mobileNumber": "+91XXXXXXXXXX",
  "email": null,
  "dateOfBirth": null,
  "termsAccepted": true,
  "marketingConsent": false,
  "otp": "development-or-provider-code"
}
```
Response `201`:
```json
{
  "customerId": "uuid",
  "businessId": "uuid",
  "fullName": "Customer Name",
  "status": "ACTIVE"
}
```
Identity credential/OTP ownership must be agreed with Identity service before implementation. Do not duplicate password/OTP credential logic in Customer Service.

### `GET /api/v1/customers/me`
Returns own profile and associated business membership(s).

### `PATCH /api/v1/customers/me`
Updates allowed profile fields only.

### `GET /api/v1/customers`
Business-user-only customer search; supports `q`, `status`, `page`, `size`.

### `GET /api/v1/customers/{customerId}`
Business-user access requires membership and role check.

## 7. Purchase Service — Person B

### `POST /api/v1/purchases`
Requires authorized staff role and `Idempotency-Key`.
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
  "status": "COMPLETED",
  "createdAt": "2026-11-23T12:00:00Z"
}
```
Server validates customer-business association, amount, item totals (if items are supplied), and caller's business membership.

### `GET /api/v1/purchases/{purchaseId}`
Authorized business user or owning customer.

### `GET /api/v1/purchases`
Business history with filters and pagination.

### `GET /api/v1/customers/me/purchases`
Customer's own history (may be routed to Purchase Service).

### `POST /api/v1/purchases/{purchaseId}/cancel`
Requires authorized role, reason, idempotency protection, and audit record. Cancellation must publish a reversal event if loyalty was already awarded.

## 8. Loyalty Service — Person B

### `POST /api/v1/loyalty/programs`
Owner/manager only. Creates or updates a program configuration.
Example stamp request:
```json
{
  "name": "Coffee Club",
  "type": "STAMPS",
  "earningRule": {
    "kind": "ONE_STAMP_PER_ELIGIBLE_PURCHASE",
    "minimumPurchaseAmount": "100.00",
    "currency": "INR"
  },
  "rewardThreshold": 5,
  "active": true
}
```
Example points request:
```json
{
  "name": "Coffee Club",
  "type": "POINTS",
  "earningRule": {
    "kind": "POINTS_PER_AMOUNT_SPENT",
    "amountStep": "100.00",
    "pointsPerStep": 10
  },
  "rewardThreshold": 100,
  "active": true
}
```

### `GET /api/v1/loyalty/programs/active`
Returns active program for the caller's business or customer association.

### `GET /api/v1/loyalty/accounts/{customerId}`
Authorized business user only.

### `GET /api/v1/loyalty/me`
Customer's own balance/progress.

### `GET /api/v1/loyalty/me/transactions`
Customer ledger history with pagination.

### `POST /api/v1/loyalty/adjustments`
Owner/manager only, reason required, creates a compensating ledger entry; never directly overwrites balance.

## 9. Rewards Service — Person B

### `POST /api/v1/rewards`
Owner/manager creates reward:
```json
{
  "name": "Free Cappuccino",
  "description": "One regular cappuccino",
  "loyaltyType": "STAMPS",
  "requiredBalance": 5,
  "active": true,
  "expiresAt": null
}
```

### `GET /api/v1/rewards`
Business reward catalogue; customer sees only public active rewards.

### `POST /api/v1/rewards/{rewardId}/redemptions`
Customer requests redemption. Server checks eligibility and creates a pending/issued redemption code.

### `POST /api/v1/rewards/redemptions/verify`
Staff submits code for verification/redemption. Request:
```json
{ "code": "one-time-code" }
```
Use an atomic state transition. Return `409` for already redeemed/expired/invalid state without disclosing sensitive customer data.

### `GET /api/v1/rewards/me/redemptions`
Customer redemption history.

## 10. Cross-service API rules

- The endpoint owner publishes OpenAPI YAML and example payloads.
- UI owners use generated TypeScript types/client or a typed API adapter; do not hand-maintain duplicate shapes.
- Breaking changes require `/api/v2` or a coordinated migration.
- Additive optional fields are preferred.
- Never return JPA entities directly.
- DTOs are service-owned.
- Do not expose internal service URLs to browsers; browser traffic goes through Gateway.
- Before implementation, Person A and B must resolve the customer registration/OTP boundary and the redemption-to-loyalty debit boundary. Document the selected sequence and failure compensation.
