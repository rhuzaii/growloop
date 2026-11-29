-- Phase 5 fix. The ledger is append-only by privilege: V2 revokes UPDATE, DELETE and TRUNCATE on loyalty_ledger from the
-- service role. A foreign-key check that touches loyalty_ledger takes a row lock on it (SELECT … FOR KEY SHARE), which
-- needs exactly the UPDATE privilege that was revoked. For the real non-superuser role that made two operations fail
-- with "permission denied for table loyalty_ledger":
--   1. consuming a redemption hold (loyalty_holds.ledger_entry_id → loyalty_ledger.id), Phase 5;
--   2. deleting a DRAFT program, whose program_versions rows are referenced by loyalty_ledger.program_version_id (Phase 4).
-- Superusers bypass privileges, so neither showed up in tests until the tests ran as a non-superuser role.
-- Both references stay enforced without a foreign key:
--   * holds: ux_ledger_one_redeem_per_hold (one REDEEM per hold) and ck_holds_consumed; written in one transaction;
--   * versions: only DRAFT versions can be deleted and a DRAFT program can never have ledger entries (it was never
--     ACTIVE); the reconciliation job reports any ledger entry whose program version does not exist.
alter table loyalty_holds drop constraint loyalty_holds_ledger_entry_id_fkey;
alter table loyalty_ledger drop constraint loyalty_ledger_program_version_id_fkey;
