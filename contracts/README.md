# GrowLoop contracts

Machine-readable API and event contracts. They are the **transcription** of the frozen v1 contracts in
`docs/product/04_API_CONTRACTS.md` and `docs/product/05_EVENT_CONTRACTS.md`. If they ever disagree, that is a
contract change and needs the project owner's approval.

**When contracts are written (OI-5, resolved):**
- `shared/` is written in Phase 1.
- Each service's OpenAPI document and its event schemas are written **at the start of the phase that implements
  them, before any code**.

## Layout and ownership

| Path | Contents | Owner |
|---|---|---|
| `shared/` | Problem Details schema, event-envelope schema, common OpenAPI components, examples | Project owner approval (joint) |
| `identity/openapi.yaml`, `business/openapi.yaml` | Phase 2 | Person A |
| `customer/`, `purchase/`, `loyalty/`, `rewards/` `openapi.yaml` | Phases 2–5 | Person B |
| `events/<topic-domain>/<EventType>.v<N>.schema.json` + `events/<topic-domain>/examples/<EventType>.v<N>/{valid,invalid}/` | Per-event payload schemas, from the phase that first produces each event | Producer's owner |
| `scripts/` | Validation tooling | Project owner |

## Naming and versioning conventions

- **REST:** base path `/api/v1`. Internal APIs use `/internal/v1` and are never routed by Gateway. A breaking change needs `/api/v2` or an approved migration. Additive, optional fields are preferred.
- **OpenAPI:** OpenAPI 3.1. Each service document references `shared/common.openapi.yaml` for errors, headers, pagination and money. `info.version` follows SemVer: the MAJOR equals the URL version, MINOR is for additive changes, PATCH is for documentation.
- **JSON Schema:** draft 2020-12, one schema per file, named `<name>.schema.json`, with `$id` under `https://contracts.growloop.example/`.
- **Topics:** `growloop.<domain>.events.v<N>`, lowercase and dot-separated. Every topic has a dead-letter topic named `<topic>.dlt`.
- **Events:** `eventType` is PascalCase (for example `PurchaseCreated`). `eventVersion` is an integer that increases only for incompatible payload changes. A schema file is named `<EventType>.v<N>.schema.json`.
- **Consumers** must tolerate unknown optional payload fields. They send unknown `eventVersion`s to the DLT instead of guessing.
- **Error codes** are `UPPER_SNAKE_CASE`, stable and documented per endpoint in `04`.

## Correlation ID conventions

- HTTP header: `X-Correlation-Id`, holding a UUID.
- Gateway generates one when it is missing or not a valid UUID. Every service also generates one if it is called without one, for example by an internal client.
- Every service:
  - echoes it in the response header;
  - puts it in the logging MDC under the key `correlationId`;
  - forwards it on outgoing HTTP calls;
  - copies it into the `correlationId` field of every event it publishes.
- A consumer handling an event uses the event's `correlationId` for its logs and for any events it emits. The `causationId` of those events is the consumed `eventId`.
- Problem Details responses always include `correlationId`.

## Event metadata conventions (envelope, `shared/event-envelope.schema.json`)

| Field | Rule |
|---|---|
| `eventId` | UUID, globally unique; equals the outbox row ID; the consumer inbox key |
| `eventType` / `eventVersion` | as above |
| `occurredAt` | UTC ISO-8601 ending with `Z` |
| `producer` | producing service ID, for example `purchase-service` |
| `aggregateType` / `aggregateId` | the aggregate whose change produced the event |
| `businessId` | required for business-scoped events; `null` only for customer-wide events. Consumers verify it equals `payload.businessId` |
| `correlationId` / `causationId` | see above; `causationId` is `null` for events caused directly by an HTTP request |
| Kafka key | `customerId` for all MVP domain topics (ADR-011 §5) |
| `payload` | IDs, statuses and amounts only. **Never** passwords, OTPs, tokens, redemption or verification codes, names, phone numbers, emails or dates of birth. The validator rejects examples that contain these field names. |

## Validation

```bash
pnpm contracts:validate        # from the repository root (also: make contracts-validate)
```

The command runs:
1. `scripts/validate-contracts.mjs`, which:
   - compiles every `*.schema.json` in strict 2020-12 mode;
   - requires `examples/<schema>/valid` examples to pass and `examples/<schema>/invalid` examples to fail;
   - rejects forbidden sensitive fields in event payload examples.
2. `redocly lint`, which checks every OpenAPI document listed in `redocly.yaml`.

CI runs this command on every push and pull request.
