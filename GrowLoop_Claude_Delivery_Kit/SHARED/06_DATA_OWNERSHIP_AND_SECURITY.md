# 06 — Data Ownership, Identity and Security Contract

## 1. Data ownership matrix

| Service | Owns tables/entities | Must not own |
|---|---|---|
| Identity | users, credentials, refresh_sessions, roles/authorities | Business profile, customer profile, purchases |
| Business | businesses, business_settings, staff_memberships, public_join_slugs | Credentials, customer profiles, loyalty ledger |
| Customer | customers, customer_businesses, communication_preferences, consent_records | Credentials, purchases, loyalty balances |
| Purchase | purchases, purchase_items, idempotency_records, outbox | Customer profile, loyalty account |
| Loyalty | loyalty_programs, earning_rules, loyalty_accounts, loyalty_ledger, inbox, outbox | Purchase records, reward catalogue |
| Rewards | rewards, reward_redemptions, redemption_code_hashes, idempotency_records | Loyalty balance as an authoritative copy |

## 2. IDs and references

- Use UUID primary keys.
- Cross-service references are UUID columns with no cross-database foreign keys.
- Every business-owned record carries `business_id`.
- Never use email/phone as a cross-service primary key.
- Avoid copying personal data into events. Prefer IDs and only the minimum required event attributes.

## 3. Tenant/business isolation

Even with one initial café, implement the business boundary consistently:
- Every business-owned row includes `business_id`.
- Authenticated staff's permitted business IDs come from trusted membership data/claims, not request body.
- Every query for business-owned data includes the authorized business scope.
- Customers can access only their own profile, purchases, loyalty data, and redemptions.
- A customer-business association must be validated server-side.
- Background events carry `businessId` and consumers validate it.
- Never trust a client-supplied `businessId` without verifying membership/association.

Add integration tests that deliberately attempt cross-business and cross-customer access.

## 4. JWT contract

Required claims:
- `iss`: trusted Identity Service issuer.
- `aud`: intended GrowLoop API audience.
- `sub`: user identity UUID.
- `iat`, `exp`: issue/expiry.
- `jti`: unique token ID.
- `authorities`: roles/permissions such as `ROLE_OWNER`, `ROLE_MANAGER`, `ROLE_STAFF`, `ROLE_CUSTOMER`.
- Optional `business_ids`: only if the claim size and membership freshness are acceptable; otherwise resolve membership via Business API/cache.

Do not put passwords, phone numbers, email addresses, OTP, or other sensitive personal data in JWT claims.

Services validate signature, issuer, audience, and expiry. Gateway authentication alone is insufficient; each service must enforce authorization.

## 5. Role baseline

| Capability | Owner | Manager | Staff | Customer |
|---|---:|---:|---:|---:|
| Manage business profile | Yes | Limited | No | No |
| Manage staff | Yes | Limited | No | No |
| View customers | Yes | Yes | Limited | No |
| Record purchases | Yes | Yes | Yes | No |
| Configure loyalty | Yes | Yes | No | No |
| Manage rewards | Yes | Yes | No | No |
| Verify redemption | Yes | Yes | Yes | No |
| View own loyalty/purchases | No | No | No | Yes |
| Request own reward redemption | No | No | No | Yes |

Enforce permissions in backend services, not only by hiding frontend buttons.

## 6. Security baseline

- BCrypt/Argon2 password hashing through Spring Security.
- TLS in deployed environments.
- Validate all input at API boundaries.
- Use parameterized queries/JPA safely.
- Restrict CORS to known frontend origins.
- Rate-limit login, OTP, and public onboarding endpoints.
- Do not log secrets, raw OTPs, raw access tokens, or raw redemption codes.
- Store secrets in environment/secret manager, never commit them.
- Use secure, short-lived redemption codes with expiry and one-time use.
- Audit sensitive actions with actor ID, business ID, action, target ID, timestamp, and reason where applicable.
- Keep marketing consent distinct from transactional notification preferences.
- Apply account deletion/retention rules deliberately; do not casually cascade-delete financial/loyalty audit history.

## 7. Transactional integrity

- Purchase creation: database transaction + idempotency record + outbox event.
- Loyalty awarding: consumer inbox + ledger entry + balance update in one local transaction.
- Loyalty adjustment: compensating ledger entry, reason required.
- Redemption: atomic state transition and unique constraints to prevent reuse.
- Purchase cancellation: never erase prior loyalty ledger entries; create reversal/compensation.
- Monetary arithmetic: `BigDecimal`, currency validation, scale rules.

## 8. Audit fields

For mutable records, standard fields where appropriate:
- `id`
- `created_at`
- `created_by`
- `updated_at`
- `updated_by`
- `version` for optimistic locking
- `business_id` for business-owned records

For ledger/audit records, prefer append-only semantics.
