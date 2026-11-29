-- Phase 6: missions, challenges, streaks, badges and achievements (ADR-015; contracts/engagement, E1–E12).
-- IDs, amounts, dates and statuses only: no personal data. Duplicates are prevented by constraints, not only by code.

-- ---------------------------------------------------------------- settings (E1)
create table engagement_settings (
    business_id             uuid primary key,
    time_zone               varchar(64)   not null,
    streak_enabled          boolean       not null,
    allowed_gap_days        integer       not null check (allowed_gap_days between 0 and 3),
    milestones              integer[]     not null,
    streak_minimum_amount   numeric(10, 2) not null check (streak_minimum_amount >= 0),
    etag_version            bigint        not null default 1,
    updated_by              uuid,
    updated_at              timestamptz   not null
);

-- ---------------------------------------------------------------- trusted facts (G7, E2, E4)
-- One row per purchase (PK = purchaseId): a duplicate or re-published event cannot add a second fact. A cancellation that
-- arrives first leaves a row with purchased_at null (known = false), so the purchase never counts (E7).
create table visit_purchases (
    purchase_id  uuid primary key,
    customer_id  uuid           not null,
    business_id  uuid           not null,
    purchased_at timestamptz,
    amount       numeric(12, 2),
    known        boolean        not null,
    cancelled    boolean        not null default false,
    cancelled_at timestamptz,
    recorded_at  timestamptz    not null,
    constraint ck_visit_known check (known = (purchased_at is not null and amount is not null))
);
create index ix_visit_customer on visit_purchases (business_id, customer_id, purchased_at);

create table loyalty_earnings (
    ledger_entry_id uuid primary key,
    purchase_id     uuid        not null,
    customer_id     uuid        not null,
    business_id     uuid        not null,
    delta           bigint      not null check (delta <> 0),
    posted_at       timestamptz not null
);
create index ix_earnings_customer on loyalty_earnings (business_id, customer_id);

-- Per customer and business: the lock row for serialized evaluation, and the streak (E8).
create table customer_engagement (
    customer_id     uuid        not null,
    business_id     uuid        not null,
    streak_current  integer     not null default 0,
    streak_longest  integer     not null default 0,
    last_visit_date date,
    streak_started  date,
    streak_status   varchar(8)  not null default 'NONE' check (streak_status in ('ACTIVE', 'BROKEN', 'NONE')),
    updated_at      timestamptz not null,
    primary key (customer_id, business_id)
);
create index ix_engagement_streaks on customer_engagement (business_id, streak_current desc);

create table streak_milestones (
    id             uuid primary key,
    customer_id    uuid        not null,
    business_id    uuid        not null,
    milestone      integer     not null check (milestone >= 2),
    run_started_on date        not null,
    reached_on     date        not null,
    reached_at     timestamptz not null,
    unique (customer_id, business_id, milestone, run_started_on)
);

-- ---------------------------------------------------------------- missions (E3, E5)
create table missions (
    id                   uuid primary key,
    business_id          uuid          not null,
    name                 varchar(80)   not null,
    description          varchar(500),
    category             varchar(40),
    type                 varchar(24)   not null check (type in ('VISIT_COUNT', 'PURCHASE_COUNT', 'CONSECUTIVE_VISIT_DAYS', 'LOYALTY_EARNED', 'COMBINATION')),
    goals                jsonb         not null,
    minimum_amount       numeric(10, 2) not null check (minimum_amount >= 0),
    starts_at            timestamptz   not null,
    ends_at              timestamptz,
    participation        varchar(16)   not null check (participation in ('AUTO', 'JOIN_REQUIRED')),
    max_participants     integer check (max_participants >= 1),
    outcome_kind         varchar(16)   not null check (outcome_kind in ('NONE', 'LOYALTY_BONUS')),
    outcome_amount       integer check (outcome_amount between 1 and 10000),
    -- The café's program type, checked with Loyalty at activation (E11).
    outcome_loyalty_type varchar(8) check (outcome_loyalty_type in ('STAMPS', 'POINTS')),
    status               varchar(10)   not null check (status in ('DRAFT', 'ACTIVE', 'PAUSED', 'ENDED', 'ARCHIVED')),
    ever_activated       boolean       not null default false,
    etag_version         bigint        not null default 1,
    created_by           uuid          not null,
    created_at           timestamptz   not null,
    updated_at           timestamptz   not null,
    constraint ck_mission_window check (ends_at is null or ends_at > starts_at),
    constraint ck_mission_outcome check ((outcome_kind = 'LOYALTY_BONUS') = (outcome_amount is not null))
);
create index ix_missions_business on missions (business_id, created_at desc);

-- Goals and the counting rules are locked once a mission has been activated (E5): only presentation fields, the end date
-- and the participant limit may change.
create function guard_mission_goals() returns trigger language plpgsql as $$
begin
    if old.ever_activated and (new.type <> old.type or new.goals <> old.goals or new.minimum_amount <> old.minimum_amount
        or new.starts_at <> old.starts_at or new.participation <> old.participation or new.outcome_kind <> old.outcome_kind
        or new.outcome_amount is distinct from old.outcome_amount or new.business_id <> old.business_id) then
        raise exception 'mission % goals are locked after activation', old.id;
    end if;
    return new;
end;
$$;
create trigger missions_goals_locked before update on missions for each row execute function guard_mission_goals();

create table mission_participations (
    id               uuid primary key,
    mission_id       uuid        not null references missions (id),
    customer_id      uuid        not null,
    business_id      uuid        not null,
    joined_at        timestamptz,
    status           varchar(12) not null check (status in ('IN_PROGRESS', 'COMPLETED')),
    progress         jsonb       not null,
    percent          integer     not null check (percent between 0 and 100),
    last_progress_at timestamptz,
    last_source_type varchar(24),
    last_source_id   uuid,
    completion_id    uuid unique,
    completed_at     timestamptz,
    created_at       timestamptz not null,
    unique (mission_id, customer_id),
    constraint ck_participation_completed check ((status = 'COMPLETED') = (completion_id is not null and completed_at is not null))
);
create index ix_participations_customer on mission_participations (business_id, customer_id);

-- Completion is final (E7): once COMPLETED a participation never goes back.
create function guard_completion() returns trigger language plpgsql as $$
begin
    if old.status = 'COMPLETED' and (new.status <> 'COMPLETED' or new.completion_id <> old.completion_id
        or new.completed_at <> old.completed_at) then
        raise exception 'completed participation % cannot change', old.id;
    end if;
    return new;
end;
$$;
create trigger mission_completion_final before update on mission_participations for each row execute function guard_completion();

-- ---------------------------------------------------------------- challenges (G13)
create table challenges (
    id               uuid primary key,
    business_id      uuid        not null,
    name             varchar(80) not null,
    description      varchar(500),
    starts_at        timestamptz not null,
    ends_at          timestamptz,
    participation    varchar(16) not null check (participation in ('AUTO', 'JOIN_REQUIRED')),
    outcome_kind     varchar(16) not null check (outcome_kind in ('NONE', 'LOYALTY_BONUS')),
    outcome_amount   integer check (outcome_amount between 1 and 10000),
    outcome_loyalty_type varchar(8) check (outcome_loyalty_type in ('STAMPS', 'POINTS')),
    status           varchar(10) not null check (status in ('DRAFT', 'ACTIVE', 'ENDED', 'ARCHIVED')),
    ever_activated   boolean     not null default false,
    etag_version     bigint      not null default 1,
    created_by       uuid        not null,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    constraint ck_challenge_window check (ends_at is null or ends_at > starts_at),
    constraint ck_challenge_outcome check ((outcome_kind = 'LOYALTY_BONUS') = (outcome_amount is not null))
);
create index ix_challenges_business on challenges (business_id, created_at desc);

create table challenge_missions (
    challenge_id uuid    not null references challenges (id),
    mission_id   uuid    not null references missions (id),
    position     integer not null,
    primary key (challenge_id, mission_id)
);

create table challenge_participations (
    id            uuid primary key,
    challenge_id  uuid        not null references challenges (id),
    customer_id   uuid        not null,
    business_id   uuid        not null,
    joined_at     timestamptz,
    status        varchar(12) not null check (status in ('IN_PROGRESS', 'COMPLETED')),
    completion_id uuid unique,
    completed_at  timestamptz,
    created_at    timestamptz not null,
    unique (challenge_id, customer_id),
    constraint ck_challenge_participation_completed check ((status = 'COMPLETED') = (completion_id is not null and completed_at is not null))
);
create trigger challenge_completion_final before update on challenge_participations for each row execute function guard_completion();

-- ---------------------------------------------------------------- outcomes (E11): one per completion, retried by a worker
create table outcomes (
    completion_id     uuid primary key,
    kind              varchar(10) not null check (kind in ('MISSION', 'CHALLENGE')),
    ref_id            uuid        not null,
    customer_id       uuid        not null,
    business_id       uuid        not null,
    loyalty_type      varchar(8)  not null check (loyalty_type in ('STAMPS', 'POINTS')),
    amount            integer     not null check (amount >= 1),
    reason            varchar(200) not null,
    status            varchar(8)  not null check (status in ('PENDING', 'GRANTED', 'FAILED')),
    attempts          integer     not null default 0,
    next_attempt_at   timestamptz,
    ledger_entry_id   uuid,
    failure_code      varchar(60),
    created_at        timestamptz not null,
    resolved_at       timestamptz,
    constraint ck_outcome_granted check ((status = 'GRANTED') = (ledger_entry_id is not null))
);
create index ix_outcomes_due on outcomes (next_attempt_at) where status = 'PENDING';

-- ---------------------------------------------------------------- badges and achievements (E9, E10)
create table badges (
    id             uuid primary key,
    business_id    uuid        not null,
    name           varchar(60) not null,
    description    varchar(300),
    category       varchar(40),
    icon           varchar(10) not null check (icon in ('CUP', 'STAR', 'FLAME', 'COMPASS', 'CROWN', 'HEART', 'MEDAL', 'LEAF')),
    metric         varchar(20) not null check (metric in ('VISIT_COUNT', 'PURCHASE_COUNT', 'LONGEST_STREAK', 'MISSIONS_COMPLETED', 'LOYALTY_EARNED')),
    threshold      integer     not null check (threshold between 1 and 10000),
    status         varchar(10) not null check (status in ('DRAFT', 'ACTIVE', 'INACTIVE')),
    ever_activated boolean     not null default false,
    etag_version   bigint      not null default 1,
    created_by     uuid        not null,
    created_at     timestamptz not null,
    updated_at     timestamptz not null
);
create index ix_badges_business on badges (business_id);

create function guard_badge_condition() returns trigger language plpgsql as $$
begin
    if old.ever_activated and (new.metric <> old.metric or new.threshold <> old.threshold or new.business_id <> old.business_id) then
        raise exception 'badge % condition is locked after activation', old.id;
    end if;
    return new;
end;
$$;
create trigger badges_condition_locked before update on badges for each row execute function guard_badge_condition();

-- Append-only history of everything a customer achieved (E10). One badge per customer; one entry per source key.
create table achievements (
    id           uuid primary key,
    customer_id  uuid        not null,
    business_id  uuid        not null,
    kind         varchar(20) not null check (kind in ('BADGE_UNLOCKED', 'MISSION_COMPLETED', 'CHALLENGE_COMPLETED', 'STREAK_MILESTONE')),
    title        varchar(80) not null,
    badge_id     uuid references badges (id),
    mission_id   uuid references missions (id),
    challenge_id uuid references challenges (id),
    milestone    integer,
    source_type  varchar(24),
    source_id    uuid,
    source_key   varchar(120) not null,
    unlocked_at  timestamptz not null,
    unique (kind, source_key)
);
create unique index ux_achievements_one_badge on achievements (badge_id, customer_id) where kind = 'BADGE_UNLOCKED';
create index ix_achievements_customer on achievements (business_id, customer_id, unlocked_at desc);

create function forbid_achievement_changes() returns trigger language plpgsql as $$
begin
    raise exception 'achievements are append-only';
end;
$$;
create trigger achievements_append_only before update or delete on achievements for each row execute function forbid_achievement_changes();

-- Settings changes and mission resumes queue a re-evaluation of the business's customers, done by the jobs worker.
create table reevaluation_requests (
    business_id  uuid primary key,
    source_type  varchar(24) not null,
    requested_at timestamptz not null
);

-- ---------------------------------------------------------------- shared plumbing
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
create trigger audit_log_append_only before update or delete on audit_log for each row execute function forbid_audit_log_changes();
