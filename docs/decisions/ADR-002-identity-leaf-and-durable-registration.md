# ADR-002 — Identity as a leaf service; durable owner registration and staff provisioning

- **ADR ID:** ADR-002
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Person A services; affects all services)
- **Decision covered:** A3 (approved with modification: durable, recoverable workflow)
- **Areas:** authentication, authorization, database ownership, inter-service communication, transaction consistency

## Context

The original pack gives "roles/authorities" to Identity (`06`) and "staff memberships and role assignment" to Business (`02`, `03`, `06`). As written, three flows would make the two services call each other:
- owner registration (Identity → Business),
- staff creation (Business → Identity),
- putting roles into tokens at login (Identity → Business).

That is a circular synchronous dependency, which `03` §9 forbids.

Owner registration also writes to two databases with no shared transaction. A failure partway through could leave an orphan record: a login with no café, or a café with no owner. The project owner requires registration to be a **durable, recoverable workflow** with explicit states, idempotency, retries and compensation, and not a best-effort rollback.

## Options considered

1. **Identity is a leaf; Business coordinates (chosen).**
2. Business is a leaf, Identity coordinates registration, and the staff/role APIs move to Identity.
3. As written: Identity calls Business at login. This keeps the cycle.

## Decision

### 1. Ownership
- **Identity** makes **no outbound synchronous calls** to other GrowLoop services. It may consume Kafka events (ADR-012); that is inbound only. Identity owns:
  - login identities and credentials (owner/staff email + password; customer mobile number),
  - **role grants** `(user_id, business_id, role, status, version, business_label)`,
  - refresh sessions, OTP state and service clients.

  The grant is the **authoritative** source for authorization, and tokens are minted from it (ADR-004). This matches PRD §9.2: Identity handles "role and permission management".
- **Business** owns:
  - the business profile and settings, join slug and `businessCode`,
  - the **staff directory** (display name, contact email, directory status, role as a display copy),
  - the workflows that coordinate registration and staff changes.

  Business is the only service that calls Identity's provisioning endpoints.
- The role shown in the staff directory is a copy. It is updated **only after** Identity confirms the grant change.

### 2. The password never passes through Business
Business never receives or stores a password. Registration therefore has two steps.

**Step 1 — Identity (public, rate-limited):** `POST /api/v1/auth/owner-registrations`
- Request: `{ownerName, email, password}`.
- Creates an identity in status `PENDING_ACTIVATION`, with no grants and no ability to log in.
- Returns `{registrationTicket, expiresAt}`. The ticket is opaque, 256-bit random, stored hashed, single-use, and valid for 60 minutes.
- If the email already exists as `PENDING_ACTIVATION`, the pending credential is replaced and a new ticket is issued; the old ticket is invalidated. This is safe because pending identities have no access.
- If the email belongs to an `ACTIVE` identity, the response is `409 EMAIL_ALREADY_REGISTERED`.
- Pending identities that are not activated within 24 hours are deleted by an Identity-local cleanup job.

**Step 2 — Business (public, rate-limited, `Idempotency-Key` required):** `POST /api/v1/businesses/register`
- Request: `{registrationTicket, businessName, description?, phone?, address?}`.
- Starts the durable workflow below.

### 3. Owner registration workflow (Business Service)

Table `business_registrations`:

| Column | Purpose |
|---|---|
| `id` | registrationId (UUID) |
| `idempotency_key` | unique with the request fingerprint (ADR-011) |
| `business_id` | the café created for this registration |
| `ticket_ref` | the ticket, stored **encrypted at rest** only until the workflow reaches a terminal state, then wiped |
| `state` | see states below |
| `attempts`, `next_attempt_at`, `last_error_code` | retry bookkeeping |
| `created_at`, `updated_at`, `version` | standard fields |

States:

```text
                     ┌──────────────► COMPLETED   (business ACTIVE, owner in staff directory)
PENDING_IDENTITY ────┤
                     ├──────────────► COMPENSATING ──► FAILED   (business REGISTRATION_FAILED, slug released)
                     └─(retries exhausted, outcome unknown)──► STUCK   (alert; operator action)
```

1. **Accept (one local transaction):**
   - validate the request,
   - insert the registration in `PENDING_IDENTITY`,
   - insert the business with status `PENDING_ACTIVATION`, reserving its slug and `businessCode`,
   - write an audit entry,
   - commit.
2. **Activate identity:** Business calls `POST /internal/v1/owner-activations` with `{registrationId, registrationTicket, businessId, businessLabel}`.
   - The call is **idempotent by `registrationId`**.
   - In one transaction, Identity consumes the ticket, activates the identity and creates the `OWNER` grant for `businessId`, then returns `{userId}`.
   - A repeated call with the same `registrationId` returns the same `userId`, even after the ticket would have expired.
3. **Complete (one local transaction):** business → `ACTIVE`, add the owner to the staff directory, registration → `COMPLETED`, write an audit entry.
4. **Respond to the caller:**
   - if steps 2–3 finish within the request (one inline attempt with a 3 s read timeout), return `201 {registrationId, businessId, status: "COMPLETED"}`;
   - otherwise return `202 {registrationId, status: "IN_PROGRESS"}`.
   - The portal polls `GET /api/v1/businesses/registrations/{registrationId}`. It is public; the unguessable UUID is the lookup key and the response holds status plus businessId only.
   - Registration does **not** return tokens. On `COMPLETED`, the portal logs in with `POST /api/v1/auth/login`.
5. **Retries and recovery:**
   - A Business recovery worker polls registrations in `PENDING_IDENTITY` whose `next_attempt_at ≤ now`, using `SELECT … FOR UPDATE SKIP LOCKED` so concurrent workers don't pick the same row.
   - **Transient failures** (timeout, connection error, `5xx`, `429`) are retried with exponential backoff and jitter (5 s → 5 min cap). The retry is safe because step 2 is idempotent.
   - After 20 attempts or 2 hours, the state becomes `STUCK` and an alert fires. Compensation is **not** attempted automatically, because Identity may already have activated the owner.
6. **Compensation (only for definitive rejections):**
   - Applies to `TICKET_INVALID`, `TICKET_EXPIRED`, `TICKET_ALREADY_USED_BY_OTHER_REGISTRATION` and `EMAIL_ALREADY_REGISTERED`.
   - State → `COMPENSATING`: business → `REGISTRATION_FAILED` (kept for audit, never hard-deleted), slug released → registration `FAILED` with the reason code.
   - Nothing needs undoing in Identity, because activation either happened atomically or did not happen.
7. **Forward-only rule:** once Identity has confirmed activation, the workflow only moves forward. It never compensates an activated owner.

### 4. Staff provisioning and role changes (Business Service)

Business keeps a durable command log `identity_operations`:
- columns: `id` = operationId, `type`, `business_id`, `target_user_id?`, non-secret payload, `state` (`PENDING | SUCCEEDED | FAILED | STUCK`), `attempts`, `next_attempt_at`, `last_error_code`;
- it is processed by the same recovery worker, with the same retry, STUCK and alert rules as registration.

| Operation | Business API (public) | Identity internal call (idempotent by operationId) |
|---|---|---|
| Add staff | `POST /api/v1/staff` `{email, displayName, role}` + `Idempotency-Key` → `202`; directory row `PENDING_PROVISIONING` | `POST /internal/v1/staff-provisionings` `{operationId, businessId, businessLabel, email, displayName, role}` → `{userId, identityStatus}`. Creates a `PENDING_ACTIVATION` identity if the email is new; otherwise adds a grant to the existing identity. |
| Show activation code | `POST /api/v1/staff/{staffId}/activation-code` (synchronous; shown once) | `POST /internal/v1/staff/{userId}/activation-codes` `{businessId}` → `{activationCode, expiresAt}`. Each call invalidates the previous code; codes are stored hashed and expire in 72 h. |
| Staff sets own password | `POST /api/v1/auth/staff-activations` `{email, activationCode, password}` (Identity, public, rate-limited) | n/a. The password goes **only** to Identity; the owner never learns it. |
| Change role | `PATCH /api/v1/staff/{staffId}/role` `{role}` + `If-Match` → `202`; directory shows `rolePending` | `PUT /internal/v1/grants/{userId}/{businessId}` `{operationId, role, status, expectedVersion}` |
| Suspend / reactivate | `POST /api/v1/staff/{staffId}/suspend`, `/reactivate` | same grant endpoint with `status` |
| Business rename | part of `PUT /api/v1/businesses/me` | `PUT /internal/v1/business-labels/{businessId}` `{operationId, label}` (label shown at business selection, ADR-004) |

Directory status flows `PENDING_PROVISIONING → PENDING_ACTIVATION → ACTIVE`. A row can also be `SUSPENDED` or `PROVISIONING_FAILED`.

Rules:
- Permission rules are checked by Business **before** the operation is queued (ADR-011 matrix):
  - one `OWNER` per business in the MVP,
  - the owner cannot be demoted,
  - ownership transfer is out of MVP scope,
  - managers may add, suspend and reactivate `STAFF` only.
- Effect timing: a role change or suspension takes effect at the user's next token refresh, which is at most 15 minutes away (ADR-004). Suspension also revokes the user's refresh sessions for that business in Identity.

### 5. Service-to-service authentication
- All `/internal/**` endpoints require a service token (ADR-005).
- Business uses client `business-service` with scopes `identity.provisioning` and `identity.grants`.
- Gateway never routes `/internal/**`.

## Consequences

- Login and refresh depend only on Identity, which gives the best availability for the most frequent security operation.
- Business-to-Identity is the only call direction; there is no cycle.
- Registration may complete asynchronously (`202`), so the Business Portal must poll the registration status.
- **API changes:**
  - `POST /auth/business/register` is replaced by `POST /auth/owner-registrations` plus `POST /businesses/register`;
  - staff creation is asynchronous;
  - staff activation codes are added.
- Data ownership in `06` is reworded: Identity owns `role_grants`; Business owns `staff_directory` (formerly `staff_memberships`).
- Adds two Business tables (`business_registrations`, `identity_operations`) and one recovery worker. No new microservice.

## Contract updates required
- [x] OpenAPI / API contract (`04` §4, §5, §11)
- [ ] Event schema: none
- [x] Data ownership (`06` §1)
- [x] Security contract (`06`)
- [x] Phase plan (`07` Phase 2)
