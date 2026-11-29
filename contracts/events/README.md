# Event contracts

Per-event payload schemas: `<domain>/<EventType>.v<N>.schema.json`, with examples in
`<domain>/examples/<EventType>.v<N>/{valid,invalid}/`. Every event is wrapped in `shared/event-envelope.schema.json`.

## Topics defined so far

| Topic | Producer (owns topic + DLT) | Key | Partitions (local / deployed) | Retention | Events | Consumers |
|---|---|---|---|---|---|---|
| `growloop.customer.events.v1` | customer-service | `customerId` | 1 / 6 | **unbounded** (`retention.ms=-1`, ADR-006 projection rebuild) | `CustomerRegistered` v1 (Phase 2) | purchase-service-v1, loyalty-service-v1, rewards-service-v1, engagement-service-v1 (customer-link projections) |
| `growloop.customer.events.v1.dlt` | customer-service | as source | 1 / 6 | 14 days | poison messages from any consumer group, with failure headers | operators |
| `growloop.purchase.events.v1` | purchase-service | `customerId` | 1 / 6 | 14 days | `PurchaseCreated` v1, `PurchaseCancelled` v1 (Phase 3) | loyalty-service-v1 (Phase 4; `contracts/loyalty/README.md`), customer-service-v1 (customer summary, Phase 4), engagement-service-v1 (Phase 6) |
| `growloop.purchase.events.v1.dlt` | purchase-service | as source | 1 / 6 | 14 days | poison messages from any consumer group, with failure headers | operators |
| `growloop.loyalty.events.v1` | loyalty-service | `customerId` | 1 / 6 | 14 days | `LoyaltyAwarded` v1, `LoyaltyReversed` v1, `LoyaltyAdjusted` v1 (Phase 4); `LoyaltyRedeemed` v1 (Phase 5); `LoyaltyBonusAwarded` v1 (Phase 6) | customer-service-v1 (customer summary, Phase 4); rewards-service-v1 (Phase 5); engagement-service-v1 (Phase 6) |
| `growloop.loyalty.events.v1.dlt` | loyalty-service | as source | 1 / 6 | 14 days | poison messages from any consumer group, with failure headers | operators |
| `growloop.reward.events.v1` | rewards-service | `customerId` | 1 / 6 | 14 days | `RewardUnlocked` v1, `RewardRedemptionRequested` v1 (informational), `RewardRedeemed` v1 (Phase 5; `contracts/rewards/README.md`) | none in the MVP (Loyalty is not a consumer, ADR-008); later Notification, Analytics |
| `growloop.reward.events.v1.dlt` | rewards-service | as source | 1 / 6 | 14 days | poison messages from any consumer group, with failure headers | operators |
| `growloop.engagement.events.v1` | engagement-service | `customerId` | 1 / 6 | 14 days | `MissionStarted`, `MissionProgressUpdated`, `MissionCompleted`, `ChallengeCompleted`, `StreakUpdated`, `StreakMilestoneReached`, `BadgeUnlocked` v1 (Phase 6; `contracts/engagement/README.md`) | none in the MVP |
| `growloop.engagement.events.v1.dlt` | engagement-service | as source | 1 / 6 | 14 days | poison messages from any consumer group, with failure headers | operators |

**Topic ownership.** The producing service declares its topic and DLT, and the topics are created idempotently at startup by Spring Kafka `KafkaAdmin`. Broker-side auto-creation is disabled. The topic is never created by a consumer.

**Producer rules.**
- Publishing goes through the transactional outbox only. The `eventId` is the outbox row ID.
- Kafka settings: `acks=all`, idempotent producer.

**Consumer rules.**
- Inbox table `processed_events(event_id PK, …)`. The inbox row and the projection update are written in one transaction, so duplicates are skipped.
- A consumer verifies that `envelope.businessId == payload.businessId`.
- Error handling:
  - transient errors: bounded backoff, 1 s → 60 s, 10 attempts;
  - poison messages, unknown `eventVersion` and schema failures: sent to `<topic>.dlt`.
- Projection updates are applied only when `membershipVersion` is newer than the stored one.
