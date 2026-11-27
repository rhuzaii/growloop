# ADR-004 — JWT claims and active-business selection

- **ADR ID:** ADR-004
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Identity: Person A; enforced by every service)
- **Decision covered:** A5 (approved with modification: explicit active-business selection and switching)
- **Areas:** authentication, authorization, tenant isolation

## Context

Every business-scoped request must be authorized against the caller's café and role without asking another service on each request. `06` leaves `business_ids` optional.

The project owner requires:
- staff tokens that carry the **active** business and the role for that business,
- customer tokens with no business ID,
- an explicit way for a staff member who belongs to several businesses to select and switch the active business,
- client-supplied business IDs never trusted for authorization.

## Options considered

1. **One active business per token, selected and switched through Identity (chosen).**
2. A `business_ids` list claim, with the business chosen per request.
3. No business claim; every service asks Business for membership on each request.

## Decision

### Claims (all user tokens)

| Claim | Value |
|---|---|
| `iss` | configured issuer (`JWT_ISSUER`), validated by every service |
| `aud` | `growloop-api` |
| `sub` | identity UUID. For customers this **is** the customerId (ADR-003). |
| `iat`, `exp` | access token lifetime **15 minutes** |
| `nbf` | equal to `iat` |
| `jti` | unique token ID |
| `auth_time` | time of the last interactive authentication (password or OTP); needed for sensitive actions (ADR-012) |
| `principal_type` | `STAFF` or `CUSTOMER` (`SERVICE` for service tokens, ADR-005) |
| `authorities` | see below |
| `business_id` | staff business-scoped tokens only |

The following never appear in tokens: email, phone number, name, OTP, password or refresh token.

### Token kinds

| Kind | `authorities` | `business_id` | Allowed endpoints |
|---|---|---|---|
| **Staff, business-scoped** | exactly one of `ROLE_OWNER`, `ROLE_MANAGER`, `ROLE_STAFF` | the active business | all endpoints the role permits within that business |
| **Staff, unscoped** (no active business) | `[]` | absent | only `GET /auth/me`, `POST /auth/session/active-business`, `POST /auth/logout` |
| **Customer** | `ROLE_CUSTOMER` | absent | customer endpoints; business context is resolved per ADR-006 |

### Selecting the active business
1. `POST /api/v1/auth/login` `{email, password}`:
   - **exactly one** `ACTIVE` grant → a business-scoped token for that grant;
   - **more than one** `ACTIVE` grant → an unscoped token plus `requiresBusinessSelection: true` and `memberships: [{businessId, businessLabel, role}]`;
   - **no** `ACTIVE` grant → `403 NO_ACTIVE_BUSINESS_MEMBERSHIP` (or `403 REGISTRATION_INCOMPLETE` while an owner's registration is pending).
2. `POST /api/v1/auth/session/active-business` `{businessId}` (bearer token of the same user):
   - Identity checks **its own** grant table for an `ACTIVE` grant `(sub, businessId)`; otherwise `403 BUSINESS_ACCESS_DENIED`.
   - On success it issues a business-scoped access token, **rotates** the refresh token, and stores `active_business_id` on the refresh session.
   - **Switching** uses the same call. The `businessId` in the body is a *selection request* that is checked against trusted grants; it is never used directly for authorization.
3. **Refresh** re-reads the current grant for the session's active business:
   - unchanged → a scoped token with the current role;
   - grant suspended or removed → an unscoped token with `requiresBusinessSelection: true` (or `403` if no grants remain).
4. `GET /api/v1/auth/me` → `{userId, principalType, activeBusinessId, role, memberships[]}`.
5. `businessLabel` is a display copy maintained by Business through `PUT /internal/v1/business-labels/{businessId}` (ADR-002), so Identity never needs to call Business.

### Enforcement rules for every resource service
- Business-scoped staff operations take `businessId` **only** from the `business_id` claim. Any `businessId` in a path, query or body must equal the claim, or the response is `403 BUSINESS_ACCESS_DENIED`.
- Customer operations take `customerId` **only** from `sub`. A customer can never address another customer's ID.
- Every repository query for business-owned data includes the authorized `business_id` (or `customer_id` for customer self-service).
- Role checks happen in the service (method security). Hiding a button in the UI is never the control.
- A technical helper in `platform-common` extracts the principal (type, sub, business_id, role). It contains no domain logic.
- Required integration tests in every service:
  - a token for business X accessing business Y data → rejected;
  - customer A accessing customer B data → rejected;
  - an unscoped staff token on a scoped endpoint → rejected.

### Freshness trade-off
A role change, suspension or grant removal takes effect within the 15-minute access-token lifetime. Suspension also revokes that user's refresh sessions for that business immediately. This is accepted for the MVP.

## Consequences

- Authorization is stateless and scales horizontally, with no per-request membership calls.
- Multi-business staff are supported from day one, without a claim list and the ambiguity it brings.
- If a staff identity and a customer identity belong to the same person, they are separate identities (email/password vs mobile/OTP). Linking them is out of MVP scope.
- `04` §4 adds `session/active-business` and expands `auth/me`; `06` §4 claims are updated.

## Contract updates required
- [x] API contract (`04` §4)
- [x] Security contract (`06` §4)
- [ ] Event schema: n/a
