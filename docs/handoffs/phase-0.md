# Claude Phase Handoff — Phase 0 (Contract alignment)

- **Project:** GrowLoop
- **Owner:** Joint (Person A + Person B workstreams; single developer)
- **Phase and task:** Phase 0 — contract alignment; documentation only
- **Branch / commit:** `main`. Baseline `4108192` (kit as delivered). Phase 0 changes are **uncommitted**, awaiting review.
- **Contract version:** v1 (Phase 0 revision, 2026-11-28)

## Implemented
- Committed the delivery kit exactly as delivered (`4108192`).
- Consolidated documentation: root `CLAUDE.md`, `docs/product/` (PRD unchanged, verified by SHA-256), `docs/product/person-a|b/`. Duplicate copies removed after a byte-for-byte check.
- 14 ADRs in `docs/decisions/` covering A1–A14 as approved, with the project owner's modifications.
- Decision log `09` completed (D-01…D-15 final answers, A1–A14 outcomes, ports/names/env vars, open items).
- API contract `04` and event contract `05` revised and frozen as v1.
- Data ownership/security `06` revised; `01`, `02`, `03`, `07`, `08`, `11`, `README_FIRST` and the person work plans updated.
- `PRD_CHANGE_REGISTER.md`: every difference from the PRD, with its justification.
- Spring Boot / Spring Cloud compatibility verified from official sources (ADR-014).

## Files and services changed
- Documentation only. No service, frontend, build, infrastructure or `contracts/` files were created (the Phase 1 skeleton is not started).

## API/event contract changes
- See the `[Changed]`/`[New]` markers in `04` and `05`, and the summary in `PRD_CHANGE_REGISTER.md` §2.

## Database migrations
- None (no code).

## Tests and exact results
| Command | Result |
|---|---|
| `shasum -a 256 docs/product/00_ORIGINAL_GROWLOOP_PRD.md` | `a6eb4b51…c4`, identical to the delivered PRD |
| `cmp` of every removed kit copy against its retained file | all identical |

No application tests exist yet (no code).

## Known limitations / follow-up
- **OI-1: resolved** (2026-11-28). Customer Service fetches the verified mobile number through Identity's internal contact endpoint (ADR-003, `04` §11).
- **OI-5: resolved** (2026-11-28). Machine-readable contracts are written per phase: `contracts/shared/*` first in Phase 1, then each service's OpenAPI and event schemas at the start of its implementing phase.
- OI-2, OI-3, OI-4, OI-6, OI-7: see `09` §4.

## Security and failure cases checked
- Designed (not implemented): cross-tenant access, token forgery and replay, refresh reuse, CSRF, OTP brute force, code brute force, double redemption/debit, partial failure in registration and redemption, eventual-consistency windows, erasure integrity.

## Integration notes
- Person A Phase 2 scope grew: customer OTP, service tokens, durable registration (ADR-002, ADR-003, ADR-005).
- Person B Phase 2 now includes the Customer outbox and Kafka (ADR-006).

**READY_FOR_INTEGRATION:** NO — Phase 0 is documentation. **READY_FOR_PHASE_1:** YES once the project owner approves this handoff. All Phase 0 open items blocking Phase 1 or 2 are resolved.
