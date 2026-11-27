# 05 — Kafka Event Contracts

## 1. Event envelope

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
- `eventId` is globally unique.
- `eventType` is stable and PascalCase.
- `eventVersion` increments for incompatible payload changes.
- `occurredAt` is UTC.
- `businessId` is required for business-scoped events.
- Do not include passwords, OTPs, access tokens, raw redemption codes, or unnecessary personal data.
- Use aggregate/customer/business ID as Kafka key to preserve ordering where needed.

## 2. MVP topics and event ownership

| Topic | Producer | Consumer | Event |
|---|---|---|---|
| `growloop.purchase.events.v1` | Purchase | Loyalty | `PurchaseCreated`, `PurchaseCancelled` |
| `growloop.loyalty.events.v1` | Loyalty | Rewards (if needed), later Notification/Analytics | `LoyaltyAwarded`, `RewardUnlocked` |
| `growloop.reward.events.v1` | Rewards | Loyalty (debit/consume workflow), later Notification/Analytics | `RewardRedemptionRequested`, `RewardRedeemed` |
| Later `growloop.notification.commands.v1` | Domain services | Notification | `NotificationRequested` |

Do not create a separate topic for every event unless operational needs justify it. Use event type in the envelope to distinguish events on a domain topic.

## 3. Event payload contracts

### `PurchaseCreated` v1
```json
{
  "purchaseId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "amount": "250.00",
  "currency": "INR",
  "status": "COMPLETED",
  "eligibleForLoyalty": true
}
```

Producer: Purchase Service.  
Consumer: Loyalty Service.  
Semantics: emitted only after purchase transaction is committed. The event is a fact, not a command.

### `PurchaseCancelled` v1
```json
{
  "purchaseId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "reasonCode": "STAFF_CANCELLATION"
}
```
Consumer: Loyalty Service. It must create a compensating ledger transaction if the purchase previously earned benefits. Do not delete historical ledger rows.

### `LoyaltyAwarded` v1
```json
{
  "customerId": "uuid",
  "businessId": "uuid",
  "purchaseId": "uuid",
  "loyaltyType": "STAMPS",
  "amountAwarded": 1,
  "newBalance": 3
}
```
Producer: Loyalty Service. Consumers may update read models or request transactional notifications.

### `RewardUnlocked` v1
```json
{
  "customerId": "uuid",
  "businessId": "uuid",
  "rewardId": "uuid",
  "loyaltyAccountId": "uuid"
}
```

### `RewardRedemptionRequested` v1
```json
{
  "redemptionId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "rewardId": "uuid",
  "loyaltyType": "STAMPS",
  "requiredBalance": 5
}
```
This is a workflow boundary that must be designed carefully. The team must choose one consistent approach:
- **Option A (recommended for MVP):** Rewards calls Loyalty synchronously to reserve/debit eligibility using an idempotent operation; Rewards then commits redemption. If final redemption creation fails, a compensating release is required.
- **Option B:** Loyalty maintains a reservation workflow and Rewards consumes an approved reservation event.
Do not let Rewards and Loyalty independently decrement balances.

### `RewardRedeemed` v1
```json
{
  "redemptionId": "uuid",
  "rewardId": "uuid",
  "customerId": "uuid",
  "businessId": "uuid",
  "redeemedAt": "2026-11-23T12:00:00Z"
}
```

## 4. Reliability contract

Every producer that writes data and publishes an event must use the **transactional outbox**:
1. Begin database transaction.
2. Write domain record.
3. Write outbox record in same transaction.
4. Commit.
5. Outbox publisher sends to Kafka.
6. Mark outbox record published/retry later.

Every consumer must:
- Maintain an inbox/processed-event table keyed by `eventId`.
- Process event and record consumption atomically in its own database transaction.
- Ignore already processed event IDs.
- Retry transient errors with bounded backoff.
- Send poison messages to a dead-letter topic after configured attempts.
- Log event ID, correlation ID, aggregate ID, and failure reason without sensitive data.

## 5. Kafka naming and local configuration

- Topic names lowercase dot-separated.
- Include domain and version.
- Use explicit consumer group IDs such as `loyalty-service-v1`.
- Configure local Kafka in Docker Compose.
- Do not hardcode broker addresses in source.
- Provide sample event JSON fixtures in `contracts/events/examples/`.

## 6. Do not overbuild

For MVP, implement only Purchase → Loyalty and the minimum reward/loyalty interaction needed for correct redemption. Do not introduce event sourcing, Kafka Streams, schema registry, CQRS frameworks, or saga orchestration libraries unless the team demonstrates a concrete need. A simple outbox/inbox implementation is sufficient.
