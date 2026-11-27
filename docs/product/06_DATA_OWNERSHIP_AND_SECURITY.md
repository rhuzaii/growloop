# 06 — Data Ownership, Identity and Security Contract

> **Revision:** Phase 0 approved revision (2026-11-28). The original text is in commit `4108192`. Changes are marked **[ADR-xxx]**.

## 1. Data ownership matrix **[Changed: ADR-002, ADR-005, ADR-006, ADR-007, ADR-008, ADR-009, ADR-010, ADR-011, ADR-012, ADR-013]**

Every service also owns its own `audit_log` (append-only), `idempotency_records`, and, where it produces or consumes events, `outbox_events` and `processed_events`.

| Service | Owns tables/entities | Must not own |
|---|---|---|
| Identity | identities (staff/owner and customer), credentials (password hashes), **role_grants** (user, business, role, status, version, business_label), refresh_sessions, owner registration tickets, staff activation codes, service_clients; OTP state in Redis | Business profile, staff directory, customer profile, purchases |
| Business | businesses (incl. `business_code`, join slug), business_settings, **staff_directory** (formerly `staff_memberships`; display copy of role), **business_registrations**, **identity_operations** | Credentials, **authoritative role grants**, customer profiles, loyalty ledger |
| Customer | customers (`id` = identity `sub`), customer_memberships (formerly `customer_businesses`), communication_preferences, consent_records, **erasure_requests**, **customer_business_summaries** (projection) | Credentials, purchases, loyalty balances (authoritative) |
| Purchase | purchases, purchase_items, **customer_business_links** (projection) | Customer profile, loyalty account |
| Loyalty | loyalty_programs, **program_versions**, loyalty_accounts, loyalty_ledger (append-only), **loyalty_holds**, **purchase_outcomes**, **customer_business_links** (projection) | Purchase records, reward catalogue |
| Rewards | rewards, reward_redemptions (state machine), **redemption_verifications**, **reward_unlocks**, **customer_reward_notifications**, **loyalty_balance_projection** (non-authoritative), **customer_business_links** (projection) | Loyalty balance as an authoritative copy; customer personal data |

- **Projections** are local, read-only copies built from another service's events. They hold IDs, statuses and numbers only, never personal data. They are never authoritative, and are never written by anything except their event consumer.
- Redis is not a store of domain data (ADR-005 §7).

## 2. IDs and references

- Use UUID primary keys.
- Cross-service references are UUID columns with no cross-database foreign keys.
- **The customer ID is the Identity subject (`sub`) of the customer identity [ADR-003].**
- Every business-owned record carries `business_id`.
- Never use email or phone as a cross-service key. `businessCode` is a display identifier only [ADR-011].
- Never copy personal data into events or projections. Use IDs and the minimum required attributes.

## 3. Tenant/business isolation

Even with one initial café, implement the business boundary consistently:
- Every business-owned row includes `business_id`.
- An authenticated staff member's business comes **only** from the `business_id` claim in a business-scoped token. Identity mints that claim from its trusted role grants after an explicit active-business selection [ADR-004].
- A business ID supplied by the client (path, query or body) is at most a **selection**. It is verified against trusted data (Identity grants for active-business selection; the customer-link projection for customer context) and must never be used directly for authorization [ADR-004, ADR-006].
- Every query for business-owned data includes the authorized business scope.
- Customers can access only their own profile, purchases, loyalty data, redemptions and notifications (`customerId = sub`).
- Customer–business association is validated server-side through the owning service (Customer) or the local projection [ADR-006].
- Background events carry `businessId`, and consumers validate it against the payload.
- A missing projection row returns `409 CUSTOMER_LINK_PENDING`, never data and never a distinguishing `404` [ADR-006].

Every service adds integration tests that deliberately attempt cross-business and cross-customer access, and access with an unscoped staff token.

## 4. JWT contract **[Changed: ADR-004, ADR-005]**

User access tokens (RS256, 15 minutes):

| Claim | Notes |
|---|---|
| `iss` | trusted Identity issuer |
| `aud` | `growloop-api` |
| `sub` | identity UUID (for customers, = customerId) |
| `iat`, `nbf`, `exp` | issue / not-before / expiry |
| `jti` | unique token ID |
| `auth_time` | last interactive authentication [ADR-012] |
| `principal_type` | `STAFF` or `CUSTOMER` |
| `authorities` | staff scoped: exactly one of `ROLE_OWNER`, `ROLE_MANAGER`, `ROLE_STAFF`; staff unscoped: `[]`; customer: `ROLE_CUSTOMER` |
| `business_id` | **active business**, staff business-scoped tokens only. Never present on customer tokens. |

- The original optional `business_ids` list is **not used**. Multi-business staff select or switch their active business through `POST /api/v1/auth/session/active-business` [ADR-004].
- Service tokens (client credentials, 5 minutes): `principal_type: SERVICE`, `sub` = client ID, `aud` = target service, `scope`, `authorities: ["ROLE_SERVICE"]` [ADR-005].
- Tokens never contain passwords, phone numbers, email addresses, names, OTPs or other sensitive personal data.
- Gateway validates tokens **and** every service validates signature (JWKS), issuer, audience, expiry/not-before and required claims, then authorizes. Gateway authentication alone is insufficient.
- Refresh tokens: opaque, sent only as an HttpOnly cookie, stored hashed, rotated on every use, with family-wide revocation on reuse [ADR-005].

## 5. Role baseline **[Changed: ADR-011 §3 — "Limited" defined]**

The complete, binding matrix is in **ADR-011 §3**. In summary:

| Capability | Owner | Manager | Staff | Customer |
|---|:-:|:-:|:-:|:-:|
| Manage business profile | Yes | Yes (not slug or status) | No | No |
| Manage staff | Yes | STAFF only | No | No |
| View customers | Yes | Yes | Search + limited profile | No |
| Record purchases | Yes | Yes | Yes | No |
| Cancel purchases | Yes | Yes | No | No |
| Configure loyalty / adjustments | Yes | Yes | No | No |
| Manage rewards | Yes | Yes | No | No |
| Verify and redeem redemption | Yes | Yes | Yes | No |
| Business dashboard | Full | Full | Own counts today | No |
| View own loyalty / purchases / redemptions / notifications | No | No | No | Yes |
| Request own reward redemption | No | No | No | Yes |
| Request own account erasure | No | No | No | Yes |

Permissions are enforced in backend services, never only by hiding frontend buttons.

## 6. Security baseline **[Changed: ADR-003, ADR-005, ADR-009, ADR-012]**

- Password hashing through Spring Security with BCrypt or Argon2; minimum 12 characters; common-password check.
- TLS in deployed environments; HSTS.
- Validate all input at API boundaries.
- Use parameterized queries and JPA safely.
- **CORS:** exact-origin allowlist at Gateway only, with credentials only for allowlisted origins (ADR-005 §5).
- **CSRF:** cookie-authenticated endpoints (refresh, logout) require `SameSite=Strict`, an exact `Origin` match and a session-bound `X-CSRF-Token` (ADR-005 §4).
- **Cookies:** `__Secure-` prefix, `HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/api/v1/auth`, host-only (ADR-005 §3).
- **Rate limits:** login, OTP request/verify, owner registration, staff activation, public slug lookup, registration status and redemption verify (ADR-005 §7). Account lockout on repeated failed logins.
- **OTP:** 6 digits, 5 minutes, HMAC-hashed in Redis, 5 attempts, resend cooldown. The dev adapter is forbidden under the `prod` profile (ADR-003).
- Never log secrets, raw OTPs, access or refresh tokens, CSRF tokens, verification tokens, raw redemption codes or passwords. Redact `Authorization` and `Cookie`.
- Store secrets in environment variables or a secret manager; never commit them.
- **Redemption codes:** 8-character Crockford Base32, HMAC-SHA256 with a pepper, 15-minute expiry, single use, per-business lookup, two-step verification with a 2-minute proof bound to staff and business, and revalidation at redeem (ADR-009).
- **Service-to-service:** client-credential service tokens with target `aud` and scopes. `/internal/**` is never routed by Gateway (ADR-005 §8).
- **Audit** sensitive actions with actor ID, business ID, action, target ID, timestamp, reason and correlation ID (ADR-011 §2).
- Keep marketing consent separate from transactional notification preferences. In-app reward notifications are transactional (ADR-013).
- **Account deletion/retention:** customer erasure anonymizes personal data across services and never deletes financial, loyalty or audit history. The retention period is to be confirmed before Phase 8 (ADR-012).

## 7. Transactional integrity **[Changed: ADR-002, ADR-006, ADR-008, ADR-010]**

- **Owner registration:** a durable workflow with explicit states, idempotent Identity activation, retries, a `STUCK` state with alerting, and compensation only for definitive rejections (ADR-002).
- **Purchase creation:** database transaction + idempotency record + outbox event; the customer link is checked against the projection.
- **Loyalty awarding:** consumer inbox + ledger entry + account balance update + outbox event in one local transaction.
- **Loyalty adjustment:** compensating ledger entry, reason required.
- **Redemption:** Loyalty hold → consume → release, keyed by `redemptionId`. Rewards state machine with `REDEEMING`; `REDEEMED` only after Loyalty confirms the debit; recovery worker for every non-terminal state (ADR-008).
- **Purchase cancellation:** never erase prior loyalty ledger entries; post an exact `REVERSAL` (ADR-010).
- **Monetary arithmetic:** `BigDecimal`, `NUMERIC(12,2)`, INR only in the MVP, no silent rounding of input; points use floor truncation (ADR-010).

## 8. Audit fields

For mutable records, standard fields where appropriate:
- `id`
- `created_at`
- `created_by`
- `updated_at`
- `updated_by`
- `version` for optimistic locking
- `business_id` for business-owned records

Ledger and audit records are append-only, enforced by database privileges (ADR-010, ADR-011).
