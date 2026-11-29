-- Phase 5: reward catalogue, balance projection, unlocks (wallet), redemptions, verification, recovery and
-- notifications (ADR-007, ADR-008, ADR-009, ADR-013; contracts/rewards). IDs and integers only: no personal data.
-- Redemption codes are never stored: only HMAC-SHA256(pepper, businessId:code). Verification proofs only as SHA-256.

-- ---------------------------------------------------------------- catalogue (R1–R3)
create table rewards (
    id                 uuid primary key,
    business_id        uuid        not null,
    status             varchar(10) not null check (status in ('DRAFT', 'ACTIVE', 'INACTIVE', 'ARCHIVED')),
    ever_activated     boolean     not null default false,
    loyalty_type       varchar(8)  not null check (loyalty_type in ('STAMPS', 'POINTS')),
    current_version_id uuid        not null,
    version_count      integer     not null default 1,
    etag_version       bigint      not null default 1,
    created_at         timestamptz not null,
    updated_at         timestamptz not null
);
create index ix_rewards_business on rewards (business_id, created_at desc);

create table reward_versions (
    id                      uuid primary key,
    reward_id               uuid          not null references rewards (id),
    version_number          integer       not null,
    name                    varchar(80)   not null,
    description             varchar(500),
    category                varchar(40),
    reward_type             varchar(20)   not null check (reward_type in ('FREE_ITEM', 'FREE_ADD_ON', 'PERCENT_DISCOUNT', 'FIXED_DISCOUNT')),
    discount_percent        integer check (discount_percent between 1 and 100),
    discount_amount         numeric(8, 2) check (discount_amount > 0),
    loyalty_type            varchar(8)    not null check (loyalty_type in ('STAMPS', 'POINTS')),
    required_balance        integer       not null check (required_balance between 1 and 100000),
    per_customer_limit      integer check (per_customer_limit >= 1),
    total_limit             integer check (total_limit >= 1),
    valid_from              timestamptz,
    expires_at              timestamptz,
    redemption_instructions varchar(500),
    effective_from          timestamptz,
    effective_to            timestamptz,
    created_by              uuid          not null,
    created_at              timestamptz   not null,
    unique (reward_id, version_number),
    constraint ck_reward_discount check (
        (reward_type = 'PERCENT_DISCOUNT' and discount_percent is not null and discount_amount is null)
        or (reward_type = 'FIXED_DISCOUNT' and discount_amount is not null and discount_percent is null)
        or (reward_type in ('FREE_ITEM', 'FREE_ADD_ON') and discount_percent is null and discount_amount is null)),
    constraint ck_reward_window check (valid_from is null or expires_at is null or valid_from < expires_at)
);
alter table rewards add constraint fk_rewards_current_version foreign key (current_version_id) references reward_versions (id)
    deferrable initially deferred;

-- R3: a version that has been in force is immutable; only closing it (setting effective_to once) is allowed. DRAFT
-- versions (effective_from null) are edited in place. Versions are never deleted.
create function guard_reward_versions() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'reward_versions rows are never deleted';
    end if;
    if old.effective_from is null then
        return new;
    end if;
    if old.effective_to is null and new.effective_to is not null
        and (to_jsonb(new) - 'effective_to') = (to_jsonb(old) - 'effective_to') then
        return new;
    end if;
    raise exception 'reward version % is immutable once in force', old.id;
end;
$$;
create trigger reward_versions_immutable before update or delete on reward_versions
    for each row execute function guard_reward_versions();

-- ---------------------------------------------------------------- loyalty projection (ADR-007, non-authoritative)
create table loyalty_balance_projection (
    customer_id      uuid        not null,
    business_id      uuid        not null,
    account_id       uuid        not null,
    loyalty_type     varchar(8)  not null,
    balance          bigint      not null,
    account_sequence bigint      not null,
    updated_at       timestamptz not null,
    primary key (customer_id, business_id)
);

-- ---------------------------------------------------------------- unlocks = wallet entries (ADR-007, R4)
create table reward_unlocks (
    id                         uuid primary key,
    customer_id                uuid        not null,
    business_id                uuid        not null,
    reward_id                  uuid        not null references rewards (id),
    reward_version_id          uuid        not null references reward_versions (id),
    account_sequence           bigint      not null,
    balance_at_unlock          bigint      not null,
    triggering_ledger_entry_id uuid        not null,
    status                     varchar(14) not null check (status in ('AVAILABLE', 'IN_REDEMPTION', 'REDEEMED', 'LAPSED', 'EXPIRED')),
    redemption_id              uuid,
    unlocked_at                timestamptz not null,
    resolved_at                timestamptz,
    unique (customer_id, reward_id, account_sequence)
);
create unique index ux_unlocks_one_open on reward_unlocks (customer_id, reward_id) where status in ('AVAILABLE', 'IN_REDEMPTION');
create index ix_unlocks_customer on reward_unlocks (customer_id, business_id, unlocked_at desc);

-- ---------------------------------------------------------------- redemptions (ADR-008, ADR-009)
create table redemptions (
    id                uuid primary key,
    business_id       uuid        not null,
    customer_id       uuid        not null,
    reward_id         uuid        not null references rewards (id),
    reward_version_id uuid        not null references reward_versions (id),
    loyalty_type      varchar(8)  not null,
    amount            integer     not null check (amount >= 1),
    status            varchar(12) not null check (status in ('RESERVING', 'ISSUED', 'REDEEMING', 'REDEEMED', 'RELEASING', 'EXPIRED',
                                                             'CANCELLED', 'FAILED', 'NEEDS_REVIEW')),
    release_target    varchar(10) check (release_target in ('EXPIRED', 'CANCELLED', 'FAILED')),
    code_lookup       char(64),
    unlock_id         uuid references reward_unlocks (id),
    version           bigint      not null default 0,
    created_at        timestamptz not null,
    issued_at         timestamptz,
    expires_at        timestamptz,
    redeemed_at       timestamptz,
    closed_at         timestamptz,
    redeemed_by       uuid,
    ledger_entry_id   uuid,
    failure_code      varchar(60),
    next_attempt_at   timestamptz,
    attempts          integer     not null default 0,
    constraint ck_redemption_release check ((status = 'RELEASING') = (release_target is not null) or status in ('EXPIRED', 'CANCELLED', 'FAILED')),
    constraint ck_redemption_redeemed check ((status = 'REDEEMED') = (ledger_entry_id is not null and redeemed_at is not null))
);
-- ADR-009: at most one open redemption per customer and reward.
create unique index ux_redemptions_one_open on redemptions (customer_id, reward_id) where status in ('RESERVING', 'ISSUED', 'REDEEMING');
-- ADR-009: code lookup within a business. A re-issue replaces code_lookup, so the old code stops matching.
create unique index ux_redemptions_code on redemptions (business_id, code_lookup) where code_lookup is not null;
create index ix_redemptions_business on redemptions (business_id, created_at desc);
create index ix_redemptions_customer on redemptions (customer_id, created_at desc);
create index ix_redemptions_recovery on redemptions (next_attempt_at) where status in ('RESERVING', 'REDEEMING', 'RELEASING');
create index ix_redemptions_expiry on redemptions (expires_at) where status = 'ISSUED';

create function forbid_redemption_delete() returns trigger language plpgsql as $$
begin
    raise exception 'redemptions are never deleted';
end;
$$;
create trigger redemptions_never_deleted before delete on redemptions for each row execute function forbid_redemption_delete();

-- R13: every state change, append-only.
create table redemption_transitions (
    id            uuid primary key,
    redemption_id uuid        not null references redemptions (id),
    from_status   varchar(12),
    to_status     varchar(12) not null,
    actor_type    varchar(10) not null check (actor_type in ('CUSTOMER', 'STAFF', 'SYSTEM')),
    actor_id      uuid,
    reason        varchar(60),
    at            timestamptz not null
);
create index ix_transitions_redemption on redemption_transitions (redemption_id, at);

-- ADR-009: verification proofs (SHA-256 of the token only), bound to the redemption, staff member and business.
create table redemption_verifications (
    id            uuid primary key,
    redemption_id uuid        not null references redemptions (id),
    business_id   uuid        not null,
    staff_user_id uuid        not null,
    token_hash    char(64)    not null unique,
    created_at    timestamptz not null,
    expires_at    timestamptz not null,
    consumed_at   timestamptz,
    superseded_at timestamptz
);
create index ix_verifications_redemption on redemption_verifications (redemption_id) where consumed_at is null and superseded_at is null;

-- ADR-009 rate limiting: failed verify attempts per business (no code values) and lockouts.
create table verify_failures (
    id            uuid primary key,
    business_id   uuid        not null,
    staff_user_id uuid        not null,
    reason        varchar(40) not null,
    at            timestamptz not null
);
create index ix_verify_failures_business on verify_failures (business_id, at);

create table verify_lockouts (
    business_id  uuid primary key,
    locked_until timestamptz not null
);

-- ADR-008 recovery history.
create table recovery_attempts (
    id            uuid primary key,
    redemption_id uuid        not null references redemptions (id),
    status        varchar(12) not null,
    action        varchar(20) not null,
    result        varchar(60) not null,
    at            timestamptz not null
);
create index ix_recovery_redemption on recovery_attempts (redemption_id, at);

-- ---------------------------------------------------------------- notifications (ADR-013, R11)
create table customer_reward_notifications (
    id            uuid primary key,
    customer_id   uuid        not null,
    business_id   uuid        not null,
    type          varchar(20) not null check (type in ('REWARD_UNLOCKED', 'REWARD_REDEEMED', 'REDEMPTION_EXPIRED')),
    reward_id     uuid        not null references rewards (id),
    redemption_id uuid,
    created_at    timestamptz not null,
    read_at       timestamptz
);
create index ix_notifications_customer on customer_reward_notifications (customer_id, created_at desc);

-- ---------------------------------------------------------------- shared plumbing
-- Idempotency-Key records (ADR-011 §1). Rewards' flows span a Loyalty call, so a record is PENDING while the request
-- runs and holds the resource it creates (redemptionId); the final response never contains a code.
create table idempotency_records (
    scope               varchar(200) not null,
    idem_key            varchar(64)  not null,
    request_fingerprint char(64)     not null,
    state               varchar(10)  not null check (state in ('PENDING', 'COMPLETE')),
    resource_id         uuid,
    response_status     integer,
    response_body       jsonb,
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

create function forbid_transition_changes() returns trigger language plpgsql as $$
begin
    raise exception 'redemption_transitions is append-only';
end;
$$;
create trigger redemption_transitions_append_only before update or delete on redemption_transitions
    for each row execute function forbid_transition_changes();
