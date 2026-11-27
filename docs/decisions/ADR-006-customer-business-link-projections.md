# ADR-006 — Customer–business link propagation through events and local projections

- **ADR ID:** ADR-006
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Customer: producer; Purchase, Loyalty, Rewards: consumers; all Person B)
- **Decision covered:** A6 (approved with modification: transactional outbox, idempotent inbox consumers, projection readiness handling, retry-safe behaviour during eventual consistency)
- **Areas:** tenant isolation, database ownership, inter-service communication, transaction consistency

## Context

Purchase must verify that a customer belongs to the staff member's business (`04` §7). Loyalty and Rewards must resolve which business a customer request applies to. The link lives only in Customer Service's database, which no other service may read (`06`).

## Options considered

1. **`CustomerRegistered` events and local ID-only projections (chosen).**
2. A synchronous REST check against Customer on each request.
3. The business link carried in the customer's token.

## Decision

### Producer (Customer Service)
- New topic **`growloop.customer.events.v1`**, key = `customerId`, envelope per `05` §1.
- Events, written to the **transactional outbox** in the same database transaction as the change:
  - `CustomerRegistered` v1: a membership (customer ↔ business) was created.
  - `CustomerMembershipStatusChanged` v1: a membership became `SUSPENDED`, `LEFT` or `ERASED` (used by ADR-012).
  - `CustomerErasureRequested` v1 (ADR-012).
- Every membership carries `membershipVersion`, a number that starts at 1 and increases on each change, so consumers can ignore stale updates.
- Payloads contain **IDs and statuses only**: no name, phone, email or date of birth.

### Outbox (applies to every producer in GrowLoop)
- Table `outbox_events`: `id` = eventId, `aggregate_type`, `aggregate_id`, `event_type`, `event_version`, `partition_key`, `payload` (jsonb), `headers`, `occurred_at`, `status` (`PENDING | PUBLISHED | FAILED`), `attempts`, `next_attempt_at`, `published_at`.
- A publisher polls `PENDING` rows in `occurred_at` order per partition key (`FOR UPDATE SKIP LOCKED`), sends to Kafka with `acks=all` and an idempotent producer, then marks them `PUBLISHED`.
- Failures back off exponentially. After 10 attempts the row goes to `FAILED` and an alert fires; it is retried after the operator fixes the cause. Rows are never dropped.
- Published rows are purged after 7 days.

### Consumers (Purchase, Loyalty, Rewards)
- Consumer groups: `purchase-service-v1`, `loyalty-service-v1`, `rewards-service-v1`.
- **Inbox:** table `processed_events(event_id PK, event_type, consumer, processed_at, outcome)`. The projection update and the inbox insert happen in **one local transaction**. A duplicate `eventId` is acknowledged and skipped.
- **Projection:** table `customer_business_links(customer_id, business_id, status, membership_version, updated_at)` with PK `(customer_id, business_id)`.
  - An upsert is applied only if `membership_version` is newer than the stored one.
  - The projection is **not authoritative**. It is used only to authorize and scope requests.
- Each consumer validates that the envelope `businessId` equals the payload `businessId`. A mismatch is a poison message and goes to the dead-letter topic.
- **Errors:**
  - Transient errors (database unavailable, a dependency not yet projected) are retried with bounded exponential backoff: 1 s → 60 s, 10 attempts.
  - Poison messages (invalid schema, unknown `eventVersion`, validation failure) go to `<topic>.dlt` with the failure reason.
  - Event ID, correlation ID, aggregate ID and reason are logged. Personal data is not.

### Readiness handling (eventual consistency)
A newly registered customer may not yet appear in a consumer's projection, usually for less than a second.
- **API behaviour:**
  - When a staff or customer request references a `(customerId, businessId)` pair that is missing from the local projection, the service returns `409` Problem Details with `code: CUSTOMER_LINK_PENDING`, `retryable: true` and header `Retry-After: 2`.
  - The service **never** answers `404` from projection absence alone.
  - The response reveals nothing about whether the customer exists elsewhere, so it is also the answer for a customer of another business (no cross-tenant leakage).
- **Retry-safe writes:**
  - `POST /purchases` is idempotent (ADR-011). A `409 CUSTOMER_LINK_PENDING` result is **not** stored as the idempotent outcome, so the client retries with the **same** `Idempotency-Key`.
  - The Business Portal retries automatically up to 5 times over about 10 s, showing "Customer is being set up…". After that it shows "Customer not found in this café".
- **Customer reads:** the Customer Portal treats `CUSTOMER_LINK_PENDING` on `/loyalty/me`, `/rewards`, `/customers/me/purchases` and similar endpoints as a loading state and retries with backoff.
- **Event processing:** if Loyalty receives `PurchaseCreated` (or Rewards receives a loyalty event) before the link is projected, that is transient. It is retried per the error rules above, then sent to the DLT with an alert. In practice this cannot persist, because Purchase only accepts purchases for projected links.
- **Customer context for customer endpoints:** customer endpoints in Purchase, Loyalty and Rewards accept an optional `businessId` query parameter.
  - If it is absent and the customer has exactly one `ACTIVE` link, that link is used.
  - If several exist, the response is `400 BUSINESS_CONTEXT_REQUIRED`.
  - The supplied value is **always** checked against the projection for `sub`. It is a selection, never a trusted authorization input (`06` §3).

### Rebuild and replay
- `growloop.customer.events.v1` uses **unbounded retention** (`retention.ms=-1`) in the MVP, so a new consumer or a rebuilt projection can replay from the beginning. Inbox deduplication makes replays safe. Retention is revisited in Phase 8; options include a compacted snapshot topic keyed by `businessId:customerId`.
- Other domain topics keep 14 days of retention by default.
- Consumer lag is monitored per group, with an alert when lag stays above threshold for 5 minutes (Phase 6/8).

## Consequences

- Purchasing never depends on Customer Service being up.
- Kafka and the outbox pattern are needed from Phase 2. The Customer outbox is the first one implemented, and its outbox/inbox implementation is reused by later producers and consumers.
- A small, documented window of "pending" responses; both portals handle it.
- Adds one topic, which is justified because the PRD names `CustomerRegistered` (§9.5) and the topic is required for tenant isolation.

## Contract updates required
- [x] Event schema (`05`: new topic and three events)
- [x] API contract (`04`: `CUSTOMER_LINK_PENDING`, customer `businessId` selection)
- [x] Data ownership (`06`: projection tables)
- [x] Phase plan (`07` Phase 2)
