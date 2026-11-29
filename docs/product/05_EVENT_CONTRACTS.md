# 05 — Kafka Event Contracts — v1, frozen at Phase 0

> **Revision:** Phase 0 approved revision (2026-11-28). The original text is in commit `4108192`.
> Changes are marked **[Changed: ADR-xxx]** or **[New: ADR-xxx]**. JSON Schemas and example payloads are transcribed into `contracts/events/` before the phase that first produces each event.

## 1. Event envelope (unchanged)

All domain events use one envelope. Payload fields are versioned and owned by the producer.

```json
{
  "eventId": "uuid",
  "eventType": "PurchaseCreated",
  "eventVersion": 1,
  "occurredAt": "2026-11-23T12:00:00Z",
  "producer": "purchase-service",
  "aggregateType": "Purchase",
  "aggregateId": "uuid",
  "businessId": "uuid",
  "correlationId": "uuid",
  "causationId": null,
  "payload": {}
}
```

Rules:
- `eventId` is globally unique. It is the outbox row ID and the consumers' inbox key.
- `eventType` is stable and PascalCase.
- `eventVersion` increments for incompatible payload changes. Consumers send unknown versions to the DLT; they never guess.
- `occurredAt` is UTC.
- `businessId` is required for business-scoped events. Consumers verify that it equals `payload.businessId` **[New: ADR-006]**.
- Never include passwords, OTPs, access/refresh tokens, raw redemption codes, verification tokens, or personal data (name, phone, email, date of birth). Payloads carry IDs, statuses and amounts only **[Changed: ADR-006, ADR-012]**.
- **Kafka key = `customerId`** for all MVP domain topics, which preserves per-customer ordering **[Changed: ADR-011 §5]**.
- Consumers must tolerate additional optional payload fields.

## 2. Topics and event ownership **[Changed: ADR-006, ADR-007, ADR-008, ADR-011, ADR-012]**

| Topic | Producer | Events | Consumers (group ID) |
|---|---|---|---|
| `growloop.customer.events.v1` **[New]** | Customer | `CustomerRegistered`, `CustomerMembershipStatusChanged`, `CustomerErasureRequested` | Purchase (`purchase-service-v1`), Loyalty (`loyalty-service-v1`), Rewards (`rewards-service-v1`); Identity (`identity-service-v1`) for `CustomerErasureRequested`; later Campaign, Notification, Analytics |
| `growloop.purchase.events.v1` | Purchase | `PurchaseCreated`, `PurchaseCancelled` | Loyalty; Customer summary (`customer-service-v1`, Phase 4); Engagement (`engagement-service-v1`, Phase 6); later Analytics |
| `growloop.loyalty.events.v1` | Loyalty | `LoyaltyAwarded`, `LoyaltyReversed` **[New]**, `LoyaltyAdjusted` **[New]**, `LoyaltyRedeemed` **[New]**, `LoyaltyBonusAwarded` **[New: Phase 6, ADR-015]** | **Rewards** (unlock detection, ADR-007); Customer summary (Phase 4); Engagement (`engagement-service-v1`, EARN/REVERSAL of purchases only, Phase 6); later Notification, Analytics |
| `growloop.reward.events.v1` | Rewards | `RewardUnlocked` **[Changed producer: Rewards]**, `RewardRedemptionRequested` (informational), `RewardRedeemed` | **No MVP consumer.** Loyalty is **removed** as a consumer (ADR-008). Later Notification, Analytics |
| `growloop.engagement.events.v1` **[New: Phase 6, ADR-015]** | Engagement | `MissionStarted`, `MissionProgressUpdated`, `MissionCompleted`, `ChallengeCompleted`, `StreakUpdated`, `StreakMilestoneReached`, `BadgeUnlocked` | **No MVP consumer.** Later Notification, Analytics |
| `growloop.privacy.erasure-confirmations.v1` **[New, Phase 6]** | Identity, Customer, Purchase, Loyalty, Rewards (later Campaign, Notification, Analytics) | `CustomerErasureCompleted` | Customer (`customer-service-v1`) |
| Later `growloop.notification.commands.v1` | Domain services | `NotificationRequested` | Notification |

- Every topic has a dead-letter topic `<topic>.dlt`.
- Retention: `growloop.customer.events.v1` is unbounded in the MVP (projection rebuild, ADR-006); other topics default to 14 days.
- Partitions: 6 in deployed environments, 1 locally. Replication factor: 3 in deployed environments, 1 locally.
- The privacy confirmation topic is the one documented exception to "one producer per topic". Customer Service owns its schema (ADR-012).

## 3. Event payload contracts

### Customer events **[New: ADR-006, ADR-012]**

#### `CustomerRegistered` v1 (aggregate `CustomerMembership`)
```json
{ "membershipId": "uuid", "customerId": "uuid", "businessId": "uuid", "membershipStatus": "ACTIVE", "membershipVersion": 1, "joinedAt": "2026-11-23T12:00:00Z" }
```
Emitted once per new customer–business membership. This is the PRD event name (§9.5). **[Phase 2 C4]** `membershipId` was added; it is also the envelope `aggregateId`. Schema: `contracts/events/customer/CustomerRegistered.v1.schema.json`.

#### `CustomerMembershipStatusChanged` v1
```json
{ "customerId": "uuid", "businessId": "uuid", "membershipStatus": "SUSPENDED|LEFT|ERASED|ACTIVE", "membershipVersion": 2, "changedAt": "..." }
```

#### `CustomerErasureRequested` v1 (aggregate `ErasureRequest`; envelope `businessId` is null, because the event is customer-wide)
```json
{ "erasureRequestId": "uuid", "customerId": "uuid", "requestedAt": "..." }
```

#### `CustomerErasureCompleted` v1 (topic `growloop.privacy.erasure-confirmations.v1`)
```json
{ "erasureRequestId": "uuid", "customerId": "uuid", "service": "loyalty-service", "completedAt": "..." }
```

### `PurchaseCreated` v1 **[Changed: ADR-010, ADR-011]**
```json
{
  "purchaseId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "amount": "250.00",
  "currency": "INR",
  "status": "COMPLETED",
  "purchasedAt": "2026-11-23T12:00:00Z",
  "recordedBy": "uuid"
}
```
Producer: Purchase. Consumers: Loyalty, Customer summary.
- Emitted only after the purchase transaction commits (outbox). The event is a fact, not a command.
- **`eligibleForLoyalty` is removed.** Loyalty alone decides eligibility, using the program version effective at `purchasedAt` (ADR-010).
- **[Phase 3 D1]** This is the event emitted when a purchase is recorded ("purchase completed"); no `PurchaseCompleted` event exists. Schema: `contracts/events/purchase/PurchaseCreated.v1.schema.json`.

### `PurchaseCancelled` v1 **[Changed: ADR-010]**
```json
{
  "purchaseId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "reasonCode": "ENTERED_IN_ERROR",
  "cancelledAt": "2026-11-23T13:00:00Z",
  "cancelledBy": "uuid"
}
```
- Consumer: Loyalty. If the purchase earned benefits, Loyalty creates a compensating `REVERSAL` entry equal to `−EARN.delta`. Historical ledger rows are never deleted.
- `PurchaseReversed` (mentioned in the original `03`) is **not** used; this is the single cancellation event.
- The free-text cancellation `note` is never included. Schema: `contracts/events/purchase/PurchaseCancelled.v1.schema.json`.

### Loyalty balance events **[Changed/New: ADR-007, ADR-008, ADR-010]**
`LoyaltyAwarded` (`EARN`), `LoyaltyReversed` (`REVERSAL`), `LoyaltyAdjusted` (`ADJUSTMENT`) and `LoyaltyRedeemed` (`REDEEM`) share one payload shape (aggregate `LoyaltyAccount`):
```json
{
  "ledgerEntryId": "uuid",
  "accountId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "programId": "uuid",
  "programVersionId": "uuid",
  "loyaltyType": "STAMPS",
  "entryType": "EARN",
  "delta": 1,
  "balanceAfter": 3,
  "accountSequence": 7,
  "sourceType": "PURCHASE",
  "sourceId": "uuid",
  "postedAt": "2026-11-23T12:00:01Z"
}
```
- `sourceType` is `PURCHASE`, `ADJUSTMENT` or `REDEMPTION_HOLD`, and `sourceId` is the purchaseId, adjustmentId or holdId (= redemptionId).
- `accountSequence` increases by exactly 1 per entry on the account. Consumers apply events in sequence order and treat gaps as transient.
- The original `LoyaltyAwarded` fields (`purchaseId`, `amountAwarded`, `newBalance`) are replaced by `sourceId`, `delta` and `balanceAfter`. This is acceptable because nothing had been implemented yet.
- PRD names `LoyaltyPointsAwarded`, `StampAwarded` and `LoyaltyUpdated` are represented by `LoyaltyAwarded` plus `loyaltyType`.
- **[Phase 4]** Schemas: `contracts/events/loyalty/LoyaltyAwarded|LoyaltyReversed|LoyaltyAdjusted.v1.schema.json`. **[Phase 4 L2]** `LoyaltyRedeemed` is transcribed with holds in Phase 5. Envelope `causationId` = the purchase event's `eventId` for EARN/REVERSAL.
- **[Phase 5 R7]** `LoyaltyRedeemed` v1: `contracts/events/loyalty/LoyaltyRedeemed.v1.schema.json` (`entryType REDEEM`, `delta = −amount`, `sourceType REDEMPTION_HOLD`, `sourceId = holdId = redemptionId`).
- **[Phase 4 L7]** Purchase outcomes recorded by Loyalty: `AWARDED`, `BELOW_MINIMUM`, `NOTHING_TO_AWARD` (replaces `NOT_ELIGIBLE`), `NO_ACTIVE_PROGRAM`, `OUTSIDE_PROGRAM_WINDOW`, `CANCELLED_BEFORE_AWARD`; cancellation outcomes `REVERSED`, `NO_AWARD_TO_REVERSE`, `CANCELLATION_RECORDED_BEFORE_PURCHASE` (`contracts/loyalty/README.md` §1).

### `RewardUnlocked` v1 **[Changed: ADR-007 — producer is Rewards, one event per specific reward]**
```json
{
  "unlockId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "rewardId": "uuid",
  "loyaltyType": "STAMPS",
  "requiredBalance": 5,
  "balanceAtUnlock": 5,
  "triggeringLedgerEntryId": "uuid",
  "accountSequence": 7,
  "unlockedAt": "2026-11-23T12:00:02Z"
}
```
- Producer: Rewards. It is emitted when a customer's projected balance crosses an active reward's `requiredBalance` upwards.
- If one balance change crosses several rewards, one event is emitted per reward. A generic unlock event without a `rewardId` is never emitted.
- The original payload's `loyaltyAccountId` is replaced by `triggeringLedgerEntryId` and `accountSequence`.
- **[Phase 5 R3]** Additive `rewardVersionId` on `RewardUnlocked`, `RewardRedemptionRequested` and `RewardRedeemed`; `RewardRedeemed` also carries `loyaltyType` and `amount`. Schemas: `contracts/events/reward/*.v1.schema.json`; consumer and publication rules: `contracts/rewards/README.md`.

### `RewardRedemptionRequested` v1 **[Changed: ADR-008 — informational only]**
```json
{
  "redemptionId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "rewardId": "uuid",
  "loyaltyType": "STAMPS",
  "requiredBalance": 5,
  "issuedAt": "...",
  "expiresAt": "..."
}
```
- Emitted when a redemption reaches `ISSUED` (the hold is already confirmed).
- **It is not a command.** Loyalty does not consume it. The debit uses the synchronous hold/consume API (ADR-008).

### `RewardRedeemed` v1 **[Changed: ADR-008]**
```json
{
  "redemptionId": "uuid",
  "rewardId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "redeemedBy": "uuid",
  "ledgerEntryId": "uuid",
  "redeemedAt": "2026-11-23T12:00:00Z"
}
```
Emitted only when the redemption reaches `REDEEMED`, that is, after Loyalty has confirmed the permanent debit.

### Redemption–loyalty consistency (resolved)
- The original document offered Option A (synchronous) and Option B (events). **Option A is selected**, refined as idempotent hold → consume → release keyed by `redemptionId`, with a `REDEEMING` state in Rewards (ADR-008).
- Rewards and Loyalty never independently decrement balances; only Loyalty posts ledger entries.

### Engagement events and `LoyaltyBonusAwarded` **[New: Phase 6, ADR-015]**
- Schemas: `contracts/events/engagement/*.v1.schema.json` and `contracts/events/loyalty/LoyaltyBonusAwarded.v1.schema.json`; rules in `contracts/engagement/README.md`.
- `LoyaltyBonusAwarded` has the shape of the other loyalty events with `entryType BONUS`, `sourceType ENGAGEMENT` and `sourceId` = the Engagement completionId. Rewards and Customer apply it like any balance change (amends ADR-010 entry types).

## 4. Reliability contract

Every producer that writes data and publishes an event must use the **transactional outbox** (ADR-006 §Outbox):
1. Begin the database transaction.
2. Write the domain record.
3. Write the outbox record in the same transaction.
4. Commit.
5. The outbox publisher sends to Kafka (`acks=all`, idempotent producer).
6. Mark the outbox record published, or retry later with backoff. After 10 attempts it becomes `FAILED` with an alert; records are never dropped.

Every consumer must:
- maintain an inbox table `processed_events` keyed by `eventId`;
- process the event and record consumption atomically in its own database transaction;
- ignore already-processed event IDs;
- treat a missing projection dependency (for example a customer link not yet received) as **transient** **[New: ADR-006]**;
- retry transient errors with bounded exponential backoff (1 s → 60 s, 10 attempts);
- send poison messages (schema-invalid, unknown version, `businessId` mismatch) to `<topic>.dlt` with the failure reason;
- log event ID, correlation ID, aggregate ID and failure reason, with no sensitive data.

Producers in the MVP: Customer (Phase 2), Purchase (3), Loyalty (4), Rewards (5), and erasure confirmations from all core services (6).

## 5. Kafka naming and local configuration

- Topic names are lowercase and dot-separated, and include the domain and version.
- Explicit consumer group IDs such as `loyalty-service-v1`.
- Local Kafka runs in Docker Compose (KRaft mode).
- Broker addresses are never hardcoded in source (`KAFKA_BOOTSTRAP_SERVERS`).
- Sample event JSON fixtures go in `contracts/events/examples/`.

## 6. Do not overbuild

For the MVP, implement only the events listed above. Do not introduce event sourcing, Kafka Streams, a schema registry, CQRS frameworks or saga-orchestration libraries unless a concrete need is shown and approved. A simple outbox/inbox implementation plus small, explicit recovery workers (ADR-002, ADR-008) is sufficient.
