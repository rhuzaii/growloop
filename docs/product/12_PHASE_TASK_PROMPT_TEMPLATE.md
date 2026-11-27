# Phase Task Prompt Template

We are implementing GrowLoop. Follow the root `CLAUDE.md`, original PRD, shared contracts, and the relevant person's work plan.

**Current phase:** [PHASE NUMBER — NAME]  
**Owner:** [PERSON A / PERSON B / JOINT]  
**Single task:** [ONE SMALL DELIVERABLE]  
**Do not implement:** [EXPLICIT OUT-OF-SCOPE ITEMS]

Before editing:
1. Inspect repository and existing code.
2. Confirm the relevant API/event/data/security contract.
3. List acceptance criteria.
4. List exact files you intend to change.
5. Identify cross-owner dependencies and risks.
6. If a contract is missing, stop and ask; do not invent it.

Implement only the task. Keep changes small. Add tests. Run build, tests, lint/typecheck as relevant. Do not skip or weaken tests.

After implementation, report:
- Implemented behaviour.
- Files changed.
- Database migrations.
- API/event changes.
- Commands run and exact test results.
- Manual verification steps.
- Known gaps.
- Integration instructions.
- `READY_FOR_INTEGRATION: YES/NO`.

Stop after the handoff. Do not automatically begin the next phase.
