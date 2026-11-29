-- Phase 5: redemption holds (ADR-008, contracts/loyalty/README.md §5).
-- hold_id is always the Rewards redemptionId. A hold reduces available balance (loyalty_accounts.held_total) without
-- posting a ledger entry; consuming it posts exactly one REDEEM entry; releasing it restores available balance.
create table loyalty_holds (
    hold_id         uuid primary key,
    account_id      uuid references loyalty_accounts (id),
    business_id     uuid,
    customer_id     uuid,
    loyalty_type    varchar(8) check (loyalty_type in ('STAMPS', 'POINTS')),
    amount          bigint check (amount >= 1),
    status          varchar(10) not null check (status in ('HELD', 'CONSUMED', 'RELEASED')),
    -- A release of an unknown holdId leaves a tombstone, so a delayed create for it can never succeed.
    tombstone       boolean     not null default false,
    ledger_entry_id uuid references loyalty_ledger (id),
    created_at      timestamptz not null,
    resolved_at     timestamptz,
    constraint ck_holds_shape check (
        (tombstone and status = 'RELEASED' and account_id is null and amount is null)
        or (not tombstone and account_id is not null and business_id is not null and customer_id is not null
            and loyalty_type is not null and amount is not null)),
    constraint ck_holds_consumed check ((status = 'CONSUMED') = (ledger_entry_id is not null)),
    constraint ck_holds_resolved check ((status = 'HELD') = (resolved_at is null))
);
create index ix_holds_account_held on loyalty_holds (account_id) where status = 'HELD';
create index ix_holds_held_age on loyalty_holds (created_at) where status = 'HELD';

-- One REDEEM entry per hold, by constraint (ADR-008 "no double debit").
create unique index ux_ledger_one_redeem_per_hold on loyalty_ledger (source_id) where entry_type = 'REDEEM';

-- Holds only move HELD → CONSUMED or HELD → RELEASED, and are never deleted.
create function guard_hold_transitions() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'loyalty_holds rows are never deleted';
    end if;
    if old.status <> 'HELD' then
        raise exception 'hold % is already % and cannot change', old.hold_id, old.status;
    end if;
    if new.hold_id <> old.hold_id or new.account_id is distinct from old.account_id or new.amount is distinct from old.amount
        or new.customer_id is distinct from old.customer_id or new.business_id is distinct from old.business_id
        or new.loyalty_type is distinct from old.loyalty_type then
        raise exception 'hold % parameters are immutable', old.hold_id;
    end if;
    return new;
end;
$$;
create trigger loyalty_holds_transitions before update or delete on loyalty_holds
    for each row execute function guard_hold_transitions();
