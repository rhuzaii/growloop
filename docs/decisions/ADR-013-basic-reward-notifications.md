# ADR-013 — Basic reward notifications before the Notification Service

- **ADR ID:** ADR-013
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Rewards and Customer Portal: Person B; Business Portal: Person A)
- **Decision covered:** A2 modification ("ensure the basic reward notification requirements in the original PRD are not silently dropped")
- **Areas:** inter-service communication

## Context

The PRD includes "Reward notifications" in its Phase 4 (§15) and lists these notification categories:
- "Reward unlocked" and "Reward redemption confirmation" (§5.8);
- "Reward availability" and "Reward redemption" (§6.8).

The execution plan (`07`) has no Notification Service until Phase 7. No external delivery channel or provider has been chosen yet (D-12).

## Options considered

1. **In-app notifications owned by Rewards, delivered in Phase 5 (chosen).**
2. Move the Notification Service earlier, to Phase 5. That needs a channel and provider decision and widens the core-loop scope.
3. Defer everything to Phase 7. The project owner rejected this.

## Decision

- In Phase 5, the Customer Portal shows **in-app reward notifications**, stored and served by **Rewards Service**, which owns the events that trigger them:

| Type | Created when (same transaction as the change) |
|---|---|
| `REWARD_UNLOCKED` | Rewards records an unlock (ADR-007), one per reward |
| `REWARD_REDEEMED` | redemption reaches `REDEEMED` (ADR-008) |
| `REDEMPTION_EXPIRED` | redemption reaches `EXPIRED` |

- Table `customer_reward_notifications(id, customer_id, business_id, type, reward_id, redemption_id?, created_at, read_at)`. It holds no personal data; the reward name is shown by joining to the catalogue.
- **Endpoints (customer):**
  - `GET /api/v1/rewards/me/notifications?unreadOnly=&page=&size=`
  - `POST /api/v1/rewards/me/notifications/{id}/read`
  - `POST /api/v1/rewards/me/notifications/read-all`
- The Customer Portal shows an unread badge and a notification list. Unlocked rewards are also highlighted in the reward catalogue.
- **Staff-side redemption confirmation** is shown in the Business Portal by the synchronous redeem response (ADR-008).
- These are **transactional** notifications. They do not depend on marketing consent, and they are kept separate from promotional communication (PRD §5.8, `06` §6).
- **Phase 7:**
  - the Notification Service adds the external channel (email/SMS, per D-12) by consuming `RewardUnlocked` and `RewardRedeemed`;
  - at that point the project owner decides whether the in-app feed stays in Rewards or moves to the Notification Service;
  - loyalty-balance and purchase-confirmation notifications, and campaign notifications, are delivered then.

## Consequences

- PRD reward-notification requirements are met in the core MVP without a new service or provider.
- Adds a small table and three endpoints to Rewards; the Customer Portal gains a notification view.
- The in-app feed is erased with the account (ADR-012).

## Contract updates required
- [x] API contract (`04` §9)
- [x] Phase plan (`07` Phase 5)
- [x] Data ownership (`06`)
