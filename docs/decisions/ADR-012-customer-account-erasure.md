# ADR-012 — Customer account deletion (erasure and anonymization) with ledger integrity

- **ADR ID:** ADR-012
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Customer: coordinator; Identity, Purchase, Loyalty, Rewards: participants; later Campaign, Notification, Analytics)
- **Decision covered:** A12 modification. Account deletion stays a documented requirement for production readiness, with an anonymization/deletion workflow that preserves ledger integrity and required audit records.
- **Areas:** database ownership, inter-service communication, transaction consistency, security/privacy

## Context

PRD §6.3: customers can "request account deletion subject to applicable retention requirements". `06` §6: "do not casually cascade-delete financial/loyalty audit history". The requirement must not be dropped from scope.

## Decision

### Request
- `POST /api/v1/customers/me/erasure-requests` (customer token).
  - Requires a **recent authentication**: the token's `auth_time` must be within the last 10 minutes, otherwise `403 REAUTHENTICATION_REQUIRED`. The portal then repeats OTP verification.
  - Body: `{confirm: true}`. Returns `202 {erasureRequestId, status}`.
- `GET /api/v1/customers/me/erasure-requests/{id}` returns the status until the identity is erased. After that, the customer can no longer authenticate.
- Erasure is **irreversible**, and the portal says so before the request is submitted.

### Workflow (Customer Service coordinates; each service erases its own data)
1. Customer Service, in one transaction:
   - creates `erasure_requests(id, customer_id, status=REQUESTED, required_participants, confirmed_participants, created_at)`;
   - sets every membership to `ERASED`, which blocks new purchases and redemptions through the projections;
   - writes `CustomerMembershipStatusChanged` (status `ERASED`) for each membership, plus `CustomerErasureRequested {erasureRequestId, customerId}` to the outbox.
2. Each participant consumes `CustomerErasureRequested` (inbox, idempotent), erases or anonymizes **its own** data in a local transaction, and publishes `CustomerErasureCompleted {erasureRequestId, customerId, service}` through its outbox to `growloop.privacy.erasure-confirmations.v1`.

   This topic is the single exception to "one producer per topic": **Customer Service owns the schema**, and every participant produces to it. (Identity consuming an event is inbound only, so it stays a leaf under ADR-002.)
3. Customer Service consumes the confirmations. When every required participant has confirmed, the status becomes `COMPLETED`. If confirmations are still missing after 7 days, an alert fires and operators resolve it. The target is completion within 30 days.

### What each service does

| Service | Erased / anonymized | Retained (pseudonymous IDs only) |
|---|---|---|
| Identity | mobile number, credential, OTP state; all sessions revoked; identity marked `ERASED` and can never authenticate | identity UUID (`sub`) in `ERASED` state, audit entries |
| Customer | full name → `"Deleted customer"`; phone, email, date of birth set to null; communication preferences deleted | customer UUID, membership rows (`ERASED`), consent **event history** with timestamps but no contact data, audit |
| Purchase | nothing personal is stored (IDs only). Free-text `description`/item names are retained as business records, and staff are told not to enter personal data there | purchases, items, amounts, statuses |
| Loyalty | nothing personal | accounts, **all ledger entries** (append-only, untouched), holds |
| Rewards | in-app notifications for the customer deleted; open `ISSUED` redemptions cancelled (hold released per ADR-008) | redemptions and their history |
| Campaign / Notification / Analytics (Phase 7) | contact data, delivery addresses, per-customer targeting rows | aggregates; IDs where a financial or audit record requires them |

- **Ledger integrity:** no ledger, purchase or redemption row is deleted or changed. Those rows keep the customer UUID, which is pseudonymous once the Identity and Customer personal data is gone. Balances stay reconcilable.
- **Retention period:** the time that financial, loyalty and audit records must be kept is **an open item the product owner must confirm**, with legal input as needed, before Phase 8. Until then, records are retained indefinitely and a purge job is **not** built.
- **Re-registration:** the same mobile number can register again later. It creates a **new** identity and customer ID with a zero balance; the old account is never linked.

### Phasing
- **Phase 0:** design (this ADR) and event contracts in `05`.
- **Phase 6:** built and tested end to end for Identity, Customer, Purchase, Loyalty and Rewards.
- **Phase 7:** Campaign, Notification and Analytics join as required participants.
- **Phase 8 exit gate:** a verified erasure test in a deployed-like environment, and the retention period confirmed.

## Consequences

- The PRD §6.3 requirement stays in scope, with a concrete design and release gate.
- Adds two events on the customer topic (`CustomerMembershipStatusChanged`, `CustomerErasureRequested`) and one confirmation topic. No new microservice.
- Adds the `auth_time` claim (ADR-004).

## Contract updates required
- [x] API contract (`04` §6)
- [x] Event schema (`05`)
- [x] Data ownership and security (`06`)
- [x] Phase plan (`07` Phases 6 and 8)
