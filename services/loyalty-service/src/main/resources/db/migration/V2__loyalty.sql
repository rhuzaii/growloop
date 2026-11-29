-- loyalty-service Phase 4 schema (ADR-010, ADR-007, ADR-011; contracts/loyalty). Owned exclusively by loyalty-service.

-- Programs. One ACTIVE program per business; in the MVP only one program per business may ever be activated (ADR-010 §3).
create table loyalty_programs (
    id                 uuid primary key,
    business_id        uuid        not null,
    type               varchar(8)  not null check (type in ('STAMPS', 'POINTS')),
    status             varchar(8)  not null check (status in ('DRAFT', 'ACTIVE', 'INACTIVE')),
    ever_activated     boolean     not null default false,
    current_version_id uuid,
    version_count      integer     not null,
    etag_version       bigint      not null,
    created_at         timestamptz not null,
    updated_at         timestamptz not null,
    check (status = 'DRAFT' or ever_activated)
);
create unique index ux_programs_one_active on loyalty_programs (business_id) where status = 'ACTIVE';
create unique index ux_programs_one_ever_activated on loyalty_programs (business_id) where ever_activated;
create index ix_programs_business on loyalty_programs (business_id);

-- Immutable versions once effective. effective_from is null only for a DRAFT's version.
create table program_versions (
    id                      uuid primary key,
    program_id              uuid          not null references loyalty_programs (id),
    version_number          integer       not null,
    name                    varchar(80)   not null,
    description             varchar(500),
    rule_kind               varchar(40)   not null check (rule_kind in ('ONE_STAMP_PER_ELIGIBLE_PURCHASE', 'POINTS_PER_AMOUNT_SPENT')),
    minimum_purchase_amount numeric(12,2) not null check (minimum_purchase_amount >= 0),
    amount_step             numeric(12,2) check (amount_step > 0),
    points_per_step         integer       check (points_per_step between 1 and 10000),
    reward_threshold        integer       not null check (reward_threshold between 1 and 100000),
    terms_and_conditions    varchar(5000),
    starts_at               timestamptz,
    ends_at                 timestamptz,
    effective_from          timestamptz,
    effective_to            timestamptz,
    created_by              uuid          not null,
    created_at              timestamptz   not null,
    unique (program_id, version_number),
    check ((rule_kind = 'POINTS_PER_AMOUNT_SPENT') = (amount_step is not null and points_per_step is not null)),
    check (ends_at is null or starts_at is null or ends_at > starts_at),
    check (effective_to is null or (effective_from is not null and effective_to >= effective_from))
);

-- Rules of an effective version can never change: only effective_from (null -> value, at first activation) and
-- effective_to (null -> value, when superseded) may be set, once. Effective versions are never deleted.
create function guard_program_versions() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        if old.effective_from is not null then raise exception 'effective program versions are immutable'; end if;
        return old;
    end if;
    if old.effective_from is not null then
        if (new.name, new.description, new.rule_kind, new.minimum_purchase_amount, new.amount_step, new.points_per_step,
            new.reward_threshold, new.terms_and_conditions, new.starts_at, new.ends_at, new.effective_from, new.version_number,
            new.program_id)
           is distinct from
           (old.name, old.description, old.rule_kind, old.minimum_purchase_amount, old.amount_step, old.points_per_step,
            old.reward_threshold, old.terms_and_conditions, old.starts_at, old.ends_at, old.effective_from, old.version_number,
            old.program_id)
           or (old.effective_to is not null and new.effective_to is distinct from old.effective_to) then
            raise exception 'effective program versions are immutable';
        end if;
    end if;
    return new;
end;
$$;
create trigger program_versions_immutable before update or delete on program_versions
    for each row execute function guard_program_versions();

-- Status history: which program was ACTIVE at any instant (purchases are evaluated at purchasedAt, ADR-010 §2).
create table program_status_history (
    id         uuid primary key,
    program_id uuid        not null references loyalty_programs (id),
    status     varchar(8)  not null check (status in ('DRAFT', 'ACTIVE', 'INACTIVE')),
    changed_at timestamptz not null,
    changed_by uuid        not null
);
create index ix_status_history_program on program_status_history (program_id, changed_at);

-- Accounts: one per (business, customer, program). balance = Σ ledger delta, always, in the same transaction.
create table loyalty_accounts (
    id               uuid primary key,
    business_id      uuid        not null,
    customer_id      uuid        not null,
    program_id       uuid        not null references loyalty_programs (id),
    loyalty_type     varchar(8)  not null check (loyalty_type in ('STAMPS', 'POINTS')),
    balance          bigint      not null default 0,
    held_total       bigint      not null default 0 check (held_total >= 0),
    last_sequence    bigint      not null default 0,
    last_activity_at timestamptz,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    unique (business_id, customer_id, program_id)
);
create index ix_accounts_business_activity on loyalty_accounts (business_id, last_activity_at desc);

-- Append-only ledger (ADR-010 §4). Duplicates are impossible by constraint, not only by code.
create table loyalty_ledger (
    id                 uuid primary key,
    account_id         uuid         not null references loyalty_accounts (id),
    business_id        uuid         not null,
    customer_id        uuid         not null,
    program_id         uuid         not null,
    program_version_id uuid         not null references program_versions (id),
    loyalty_type       varchar(8)   not null,
    entry_type         varchar(12)  not null check (entry_type in ('EARN', 'REVERSAL', 'ADJUSTMENT', 'REDEEM')),
    delta              bigint       not null check (delta <> 0),
    balance_after      bigint       not null,
    account_sequence   bigint       not null check (account_sequence >= 1),
    source_type        varchar(20)  not null check (source_type in ('PURCHASE', 'ADJUSTMENT', 'REDEMPTION_HOLD')),
    source_id          uuid         not null,
    reason             varchar(500),
    actor_id           uuid,
    event_id           uuid,
    correlation_id     varchar(36),
    created_at         timestamptz  not null,
    unique (account_id, account_sequence),
    check ((entry_type = 'EARN' and delta > 0 and source_type = 'PURCHASE')
        or (entry_type = 'REVERSAL' and delta < 0 and source_type = 'PURCHASE')
        or (entry_type = 'ADJUSTMENT' and source_type = 'ADJUSTMENT')
        or (entry_type = 'REDEEM' and delta < 0 and source_type = 'REDEMPTION_HOLD'))
);
create unique index ux_ledger_one_earn_per_purchase on loyalty_ledger (source_id) where entry_type = 'EARN';
create unique index ux_ledger_one_reversal_per_purchase on loyalty_ledger (source_id) where entry_type = 'REVERSAL';
create unique index ux_ledger_one_entry_per_adjustment on loyalty_ledger (source_id) where entry_type = 'ADJUSTMENT';
create index ix_ledger_business_time on loyalty_ledger (business_id, created_at desc);
create index ix_ledger_account_time on loyalty_ledger (account_id, created_at desc);

create function forbid_ledger_changes() returns trigger language plpgsql as $$
begin
    raise exception 'loyalty_ledger is append-only';
end;
$$;
create trigger loyalty_ledger_append_only before update or delete on loyalty_ledger
    for each row execute function forbid_ledger_changes();
-- Defence in depth (ADR-010 §4): the application role cannot modify or remove ledger rows at all.
revoke update, delete, truncate on loyalty_ledger from current_user;

-- One outcome per purchase (ADR-010 §2 and §5), for audit, support and out-of-order cancellations.
create table purchase_outcomes (
    purchase_id        uuid primary key,
    business_id        uuid        not null,
    customer_id        uuid        not null,
    outcome            varchar(40) not null,
    cancel_outcome     varchar(40),
    program_id         uuid,
    program_version_id uuid,
    earn_entry_id      uuid,
    reversal_entry_id  uuid,
    purchased_at       timestamptz,
    created_at         timestamptz not null,
    updated_at         timestamptz not null
);

-- Idempotency-Key records for adjustments (ADR-011 §1).
create table idempotency_records (
    scope               varchar(200) not null,
    idem_key            varchar(64)  not null,
    request_fingerprint char(64)     not null,
    response_status     integer      not null,
    response_body       jsonb        not null,
    created_at          timestamptz  not null,
    expires_at          timestamptz  not null,
    primary key (scope, idem_key)
);
create index ix_idempotency_expires on idempotency_records (expires_at);

create table outbox_events (
    id              uuid primary key,
    topic           varchar(200) not null,
    partition_key   varchar(200) not null,
    event_type      varchar(100) not null,
    event_version   integer      not null,
    producer        varchar(100) not null,
    aggregate_type  varchar(100) not null,
    aggregate_id    uuid         not null,
    business_id     uuid,
    correlation_id  uuid         not null,
    causation_id    uuid,
    occurred_at     timestamptz  not null,
    payload         jsonb        not null,
    status          varchar(16)  not null default 'PENDING' check (status in ('PENDING', 'PUBLISHED', 'FAILED')),
    attempts        integer      not null default 0,
    next_attempt_at timestamptz  not null,
    published_at    timestamptz,
    last_error      varchar(500)
);
create index ix_outbox_pending on outbox_events (status, next_attempt_at, occurred_at);

create table audit_log (
    id             uuid primary key,
    occurred_at    timestamptz  not null,
    actor_type     varchar(16)  not null check (actor_type in ('STAFF', 'CUSTOMER', 'SERVICE', 'SYSTEM', 'ANONYMOUS')),
    actor_id       varchar(100),
    business_id    uuid,
    action         varchar(80)  not null,
    target_type    varchar(40),
    target_id      varchar(100),
    reason         varchar(500),
    correlation_id varchar(36),
    metadata       jsonb
);
create function forbid_audit_log_changes() returns trigger language plpgsql as $$
begin
    raise exception 'audit_log is append-only';
end;
$$;
create trigger audit_log_append_only before update or delete on audit_log
    for each row execute function forbid_audit_log_changes();
