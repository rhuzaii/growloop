# Claude Phase Handoff — Phase 8 (customer erasure backend, Person B services)

- **Project:** GrowLoop
- **Owner:** Person B (Customer, Purchase, Loyalty, Rewards, Engagement). Person A: the Identity participant (see below).
- **Phase / task:** Phase 8, customer account erasure (ADR-012, ADR-015), backend only.
- **Branch / commit:** `feat/phase8-customer-erasure` (pull request to `main`, not merged).
- **Contract version:** v1, additive only.

## Implemented

**Customer Service (coordinator)**
- `POST /api/v1/customers/me/erasure-requests` (customer token, body `{confirm: true}`) and `GET /api/v1/customers/me/erasure-requests/{id}`.
- **Re-authentication:** the token `auth_time` must be within 10 minutes (`CUSTOMER_REAUTH_WINDOW`), otherwise `403 REAUTHENTICATION_REQUIRED`. A token without `auth_time` is treated as not recent. Read in Customer from the JWT, because `GrowLoopPrincipal` is in Person A's `platform-common`.
- **One transaction:** the `erasure_requests` row, the profile anonymized (name "Deleted customer"; mobile number, email and date of birth cleared; communication preferences deleted; consent history kept, it has no contact data), every membership set to `ERASED` with its version increased, and the outbox rows `CustomerMembershipStatusChanged` (one per membership) and `CustomerErasureRequested`.
- **Idempotent:** one request per customer. A repeat returns the same request and sends nothing again, even with an old sign-in (it only reads the existing request).
- **State machine:** `REQUESTED` → `COMPLETED`. `required_participants` is fixed on the row when it is created: `identity-service`, `purchase-service`, `loyalty-service`, `rewards-service`, `engagement-service`. `erasure_confirmations` has one row per (request, service).
- **Completion rule:** `COMPLETED` once every required participant has confirmed, exactly once. A repeated confirmation changes nothing. An unknown request, a customer that does not match the request, or a service that is not required is a poison message and goes to the DLT.
- **Stall alert:** an hourly job finds requests still `REQUESTED` after 7 days (`CUSTOMER_ERASURE_STALL_AFTER`), logs a WARN naming the missing participants, increments `growloop.customer.erasure.stalled`, and alerts once per request.
- **Topic:** Customer creates `growloop.privacy.erasure-confirmations.v1` and its `.dlt` at startup with `NewTopic` beans, like the other topics. No infra or Compose change was needed.

**Participants** (each handles the events in its existing customer-topic listener, with the inbox, and confirms through its own outbox)
- **All four:** `CustomerMembershipStatusChanged` now updates the customer-link projection (version-guarded, like `CustomerRegistered`), so an `ERASED` link blocks new purchases and redemptions. Before this change the consumers ignored that event, so ADR-012 would not have worked.
- **Purchase:** no personal data; every row kept; confirms.
- **Loyalty:** no personal data; the append-only ledger is untouched and the balance still equals the sum of the ledger; confirms.
- **Rewards:** deletes the customer's in-app notifications; every `ISSUED` redemption goes to `RELEASING` (target `CANCELLED`, reason `CUSTOMER_ERASED`) so the recovery worker releases the Loyalty hold (ADR-008); redemptions, wallet entries and history are kept; confirms. `RESERVING` and `REDEEMING` redemptions are not cancelled; they finish through the normal recovery worker.
- **Engagement:** keeps every row (approved decision); confirms.

## Files and services changed
- `contracts/events/customer/` (`CustomerMembershipStatusChanged`, `CustomerErasureRequested`) and `contracts/events/privacy/` (`CustomerErasureCompleted`), each with valid and invalid examples. The privacy schema is under a new `privacy` folder, because Customer owns it (ADR-012).
- `contracts/customer/openapi.yaml`: the two erasure paths and their schemas.
- `services/customer-service`: migration `V4__erasure.sql`, the `erasure` package, `ErasureMessagingConfig`, `CustomerProperties`, `SecurityConfig`, `application.yml`.
- `services/{purchase,loyalty,rewards,engagement}-service`: `customerlink/CustomerLinkConsumer.java` and `ErasureParticipantIT`.
- Service READMEs. `Stubs` in the Customer tests now accepts an `auth_time`.
- Not touched: identity, gateway, business, business portal, `contracts/shared`, infra, CI, root build, `platform-common`.

## API/event contract changes
- New events (all v1): `CustomerMembershipStatusChanged`, `CustomerErasureRequested` (topic `growloop.customer.events.v1`), `CustomerErasureCompleted` (topic `growloop.privacy.erasure-confirmations.v1`).
- New endpoints: the two erasure paths above. Existing contracts are unchanged.

## Database migrations
| Service | Migration | Changes |
|---|---|---|
| customer | `V4__erasure.sql` | `customers.mobile_number` becomes nullable; new `erasure_requests` (unique per customer) and `erasure_confirmations` |

## Retention default (OI-2)
Approved default, recorded here: **ledger, purchase, redemption and audit rows are kept indefinitely and there is no purge job.** They hold only the pseudonymous customer ID once the personal data is erased. The product owner still has to confirm the real retention period before Phase 9.

## Identity participant contract for Person A
Identity must build this; the Customer coordinator already waits for it, and its tests simulate it.

- **Consumes:** `CustomerErasureRequested` v1 from `growloop.customer.events.v1`, consumer group `identity-service-v1`. Payload `{erasureRequestId, customerId, requestedAt}`; the envelope `businessId` is `null`; Kafka key `customerId`. Schema: `contracts/events/customer/CustomerErasureRequested.v1.schema.json`. Use the inbox, and send a poison message to `growloop.customer.events.v1.dlt`. Ignore (mark processed) the other customer event types, or handle them as you see fit.
- **Must erase or revoke, in one local transaction** (the identity UUID is `customerId`, equal to `sub`):
  - the mobile number (and any copy of it), the credential and all OTP state;
  - revoke every refresh session and token family of that identity;
  - mark the identity `ERASED`, so it can never authenticate again (login and OTP verify must refuse it). Identity already returns `410 CUSTOMER_IDENTITY_ERASED` from the internal contact endpoint;
  - keep the identity UUID, the `ERASED` state and the audit entries;
  - the same mobile number may register again later; that creates a new identity and a new customer ID, and the old account is never linked.
- **Confirms:** one `CustomerErasureCompleted` v1 through Identity's outbox to **`growloop.privacy.erasure-confirmations.v1`**, key `customerId`, `aggregateType` `ErasureRequest`, `aggregateId` = `erasureRequestId`, envelope `businessId` `null`, `causationId` = the request event ID. Payload:
  `{"erasureRequestId": "<uuid>", "customerId": "<uuid>", "service": "identity-service", "completedAt": "<UTC ISO-8601 ending in Z>"}`.
  Schema: `contracts/events/privacy/CustomerErasureCompleted.v1.schema.json`. The `service` value must be exactly `identity-service`; any other value is dead-lettered by Customer.
- **Topic:** Customer creates the topic and its `.dlt`; Identity only produces to it. Sending the confirmation again is harmless.
- **Until it exists:** a request stays `REQUESTED` forever, and the 7-day stall alert fires once. Nothing else is blocked.
- **`auth_time`:** Customer reads the `auth_time` claim (epoch seconds) of the customer access token. Identity must set it to the time of the last OTP sign-in and must not renew it on token refresh, or the 10-minute check is meaningless.
- **Gateway:** `/api/v1/customers/**` already routes the new paths; a stricter rate limit for the erasure paths is optional.

## Joint-document fixes for Person A (not edited here)
- `docs/product/04_API_CONTRACTS.md`: §6 says the erasure endpoints are "implemented in Phase 6"; it is Phase 8. Also the `/customers/summary` line, which was implemented in the previous Phase 8 package.
- `docs/decisions/ADR-012-customer-account-erasure.md`: the Phasing section says Phase 6 and lists only five services; add Engagement (ADR-015). Add the confirmation consumer group (`customer-service-erasure-v1`) and the rule that participants handle the event inside their existing customer-topic listener.
- `docs/product/05_EVENT_CONTRACTS.md`: the consumer of the privacy topic is `customer-service-erasure-v1`, not `customer-service-v1`; the three new schemas now exist; Engagement is a participant.
- `docs/product/11_INTEGRATION_CHECKLIST.md`: the "Account erasure" heading says Phase 6; it is Phase 8.
- `docs/product/07_PHASED_EXECUTION_PLAN.md`: Phase 8 already lists erasure; add that the Customer Portal re-authentication and erasure page is a separate package.
- `contracts/events/README.md`: topic table row for `growloop.privacy.erasure-confirmations.v1` and the new customer events.
- `ADR-001` and the older handoffs still say "one developer" (raised earlier).

## Tests and exact results

| Command | Result |
|---|---|
| `./mvnw -B -ntp verify` (all modules, Docker running) | **BUILD SUCCESS**, 389 tests, 0 failures, 0 errors (before: 366). Per module, before to after: customer 25 to 35, purchase 86 to 89, loyalty 68 to 71, rewards 70 to 74, engagement 45 to 48; platform-common 16, api-gateway 11, identity 29 and business 16 unchanged |
| Contract event schemas and examples (the repository validator script, run with Node 22 from a scratch copy) | passed: 23 schemas, 120 checks (was 20 and 105) |
| `npx @redocly/cli@2.84.0 lint --config contracts/redocly.yaml` | all 8 OpenAPI documents validated, no errors |
| `pnpm install --frozen-lockfile`, `pnpm contracts:validate`, `pnpm lint`, `pnpm typecheck`, `pnpm test`, `pnpm build` | **not run**: Node 24 is not installed on this machine. No frontend file changed. |

New tests: Customer `ErasureIT` (10), and `ErasureParticipantIT` in Purchase (3), Loyalty (3), Rewards (4) and Engagement (3).
They cover: re-authentication `403` (11 minutes, a day, no `auth_time`) with nothing changed; the confirm flag; anonymization with consent history kept and other customers untouched; one status event per membership and the request event, published; idempotent repeat; no completion until all five participants (Identity simulated) have confirmed; repeated and replayed confirmations as no-ops; poison messages to the DLT; ownership (`404` for another customer, `403` for staff, `401`); the stall alert (once, not for recent or completed requests); per participant: one confirmation, duplicate delivery skipped, data kept, `ERASED` blocks new activity, an older event cannot reactivate, and a poison request goes to the DLT.

## Manual verification
1. `make infra-up`, run identity, business, customer, purchase, loyalty, rewards, engagement and the gateway; register a customer, buy something and unlock a reward.
2. `POST /api/v1/customers/me/erasure-requests` with `{"confirm": true}` using a token from a fresh OTP sign-in. Expect `202 REQUESTED`.
3. Check: the profile shows "Deleted customer"; `make customer-events` shows the three events; the four participants write confirmations to the privacy topic; the request stays `REQUESTED` until Identity confirms.

## Known limitations / follow-up
- End-to-end completion needs Person A's Identity participant. Until then a request stays `REQUESTED` (the stall alert covers it).
- The Customer Portal re-authentication and erasure page is a separate package.
- Rewards: a Loyalty event that arrives after the erasure is processed and acknowledged, and the balance projection stays in sequence, but it unlocks nothing and no notification is created for an `ERASED` customer (guard added after the first merge; tests `ErasureParticipantIT`).
- Rewards cancels only `ISSUED` redemptions. `RESERVING` and `REDEEMING` finish through the recovery worker.
- Identity, Business and every other service holding no personal data are unaffected. Campaign, Notification and Analytics join in Phase 7.

## Security and failure cases checked
- Authorization is enforced in `SecurityConfig` and in the service: customer tokens only; the customer is always the token `sub`.
- No personal data in any event, and no personal data in logs.
- Failure cases: poison confirmations and poison requests (DLT), duplicate and replayed events, a stale membership event, a request repeated after an old sign-in.

**READY_FOR_INTEGRATION:** YES for the Person B services and contracts. End-to-end completion also needs the Identity participant from Person A.
