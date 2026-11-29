-- Phase 6 (ADR-015 G12; ADR-010 amended): BONUS ledger entries posted by Engagement through the internal bonus API.
-- Append-only like every entry; at most one per bonusId (= the Engagement completionId), by constraint.
alter table loyalty_ledger drop constraint loyalty_ledger_entry_type_check;
alter table loyalty_ledger add constraint loyalty_ledger_entry_type_check
    check (entry_type in ('EARN', 'REVERSAL', 'ADJUSTMENT', 'REDEEM', 'BONUS'));
alter table loyalty_ledger drop constraint loyalty_ledger_source_type_check;
alter table loyalty_ledger add constraint loyalty_ledger_source_type_check
    check (source_type in ('PURCHASE', 'ADJUSTMENT', 'REDEMPTION_HOLD', 'ENGAGEMENT'));
alter table loyalty_ledger drop constraint loyalty_ledger_check;
alter table loyalty_ledger add constraint loyalty_ledger_check check (
    (entry_type = 'EARN' and delta > 0 and source_type = 'PURCHASE')
    or (entry_type = 'REVERSAL' and delta < 0 and source_type = 'PURCHASE')
    or (entry_type = 'ADJUSTMENT' and source_type = 'ADJUSTMENT')
    or (entry_type = 'REDEEM' and delta < 0 and source_type = 'REDEMPTION_HOLD')
    or (entry_type = 'BONUS' and delta > 0 and source_type = 'ENGAGEMENT'));
create unique index ux_ledger_one_bonus_per_completion on loyalty_ledger (source_id) where entry_type = 'BONUS';
