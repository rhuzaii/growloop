# ADR-003 — Customer OTP authentication and customer identity

- **ADR ID:** ADR-003
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Identity: Person A; Customer: Person B)
- **Decision covered:** A4 (approved as recommended)
- **Areas:** authentication, database ownership, inter-service communication

## Context

D-04 assigns customer OTP verification to Identity, but the original API contract has no endpoint to send or verify an OTP. `POST /customers/register` carries an `otp` field and returns no token, so the new customer is not logged in. There is also no login for returning customers.

PRD §6.1 and §12.1 define the order: OTP verification → Identity creates the account → Customer Service creates the profile → association with the business. PRD §8.1 forbids duplicate customer identities.

## Options considered

1. **OTP in Identity first; authenticated registration in Customer (chosen).**
2. Customer Service coordinates: it takes the OTP and calls Identity internally.
3. Password-based customer login.

## Decision

### Identity (Person A)
- `POST /api/v1/auth/customer/otp/request` `{mobileNumber}`
  - Returns `202 {otpRequestId, expiresAt, resendAvailableAt}`.
  - The response is identical whether or not the number is already registered, so it cannot be used to discover accounts.
- `POST /api/v1/auth/customer/otp/verify` `{otpRequestId, mobileNumber, otp}`
  - Returns `200` with the token response (ADR-004) and sets the customer refresh cookie (ADR-005).
  - **Find-or-create:** exactly one customer identity exists per normalized mobile number (unique index), so customers are never duplicated (PRD §8.1).
- The same two calls are the login for returning customers.

OTP rules:

| Setting | Value |
|---|---|
| Format | 6 digits |
| Validity | 5 minutes |
| Stored as | HMAC-SHA256 hash in Redis |
| Verify attempts per request | 5 |
| Resend cooldown | 30 s |
| Requests per number | 5 per hour |
| Per-IP limit | applied at Gateway (ADR-005) |

- Mobile numbers are validated and stored in E.164 format, for example `+919876543210`. The UI defaults the region to India.
- **Sender adapter:** an interface `OtpSender` with a `dev-fixed-code` adapter for local use.
  - The dev adapter sends nothing. It accepts the code configured in `GROWLOOP_DEV_OTP` and never logs it.
  - Identity **refuses to start** if the dev adapter is enabled with the `prod` profile.
  - The production SMS provider is chosen before Phase 8 (decision log D-05). Until then, the dev adapter is clearly labelled as non-production.
- OTP values, tokens and phone numbers are never logged.

### Customer Service (Person B)
- **Customer ID = the Identity subject (`sub`) of the customer identity.** `customers.id` holds that UUID. There is no second customer ID and no mapping table.
- `POST /api/v1/customers/register` now **requires** a customer access token.
  - Request: `{joinSlug, fullName, email?, dateOfBirth?, termsAccepted: true, termsVersion, marketingConsent}`.
  - The `otp` field is **removed**.
  - Customer Service resolves `joinSlug` with Business's public endpoint `GET /api/v1/businesses/public/{joinSlug}`: one REST call, 1 s connect / 2 s read timeout, at most one retry (safe because it is a GET).
  - In one transaction it creates the profile if absent, creates the membership `(customerId, businessId)` (unique), stores consent records, and writes `CustomerRegistered` to the outbox (ADR-006).
  - Returns `201`, or `200` if this membership already exists (idempotent).
  - An inactive business returns `422 BUSINESS_NOT_ACCEPTING_MEMBERS`.
- The backend allows one customer to belong to several businesses (PRD §8.1 future-ready). The MVP UI always works in the context of the café whose QR route was opened.
- `GET /api/v1/customers/me` returns the profile and memberships, or `404 CUSTOMER_PROFILE_NOT_FOUND` before first registration. After OTP verification, the Customer Portal uses this to choose between the registration form and the dashboard.
- **Verified mobile number (resolved OI-1, 2026-11-28: internal lookup).**
  - Customer Service obtains the verified number from Identity with `GET /internal/v1/customer-identities/{customerId}/contact`, using a service token with scope `identity.customer-contact` (ADR-005 §8).
  - It is called only when a profile is first created. It is never taken from the request body, and never carried in tokens.
  - It runs before the local transaction; on failure the response is `503 IDENTITY_UNAVAILABLE` (`retryable`) and nothing is written. Erased identities return `410`.
  - Identity stays a leaf: it is only the callee.
  - The option of a signed `phoneVerificationToken` in the OTP response was considered and not chosen.
- Customer Service never stores credentials or OTPs. The phone number is kept in the profile as contact data, copied once from Identity. Identity holds it as the login identifier.

## Consequences

- Credentials are owned only by Identity, and the flow follows PRD §12.1 exactly.
- Identity gains OTP state in Redis (ADR-005) and a provider abstraction.
- Two synchronous dependencies at first registration: Customer → Business public slug lookup (permitted by `03` §5) and Customer → Identity contact lookup. Both are read-only, have timeouts, and are safe to retry. Neither creates a cycle, because Identity and Business never call Customer.
- `04` §6 changes: authenticated registration with no `otp` field. New Identity endpoints are added.

## Contract updates required
- [x] API contract (`04` §4, §6)
- [x] Event schema (ADR-006: `CustomerRegistered`)
- [x] Data ownership (`06`)
- [x] Security contract (`06`)
