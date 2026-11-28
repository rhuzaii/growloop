-- customer-service schema (ADR-003, ADR-006). Owned exclusively by customer-service in customer_db.

-- customers.id IS the Identity subject (sub) of the customer identity (ADR-003); no second customer identifier.
create table customers (
    id            uuid primary key,
    full_name     varchar(120) not null,
    mobile_number varchar(16)  not null,
    email         varchar(254),
    date_of_birth date,
    created_at    timestamptz  not null,
    updated_at    timestamptz  not null,
    version       bigint       not null default 0
);

create table customer_memberships (
    id                 uuid primary key,
    customer_id        uuid        not null references customers (id),
    business_id        uuid        not null,
    status             varchar(16) not null check (status in ('ACTIVE', 'SUSPENDED', 'LEFT', 'ERASED')),
    membership_version integer     not null,
    joined_at          timestamptz not null,
    updated_at         timestamptz not null,
    constraint ux_membership_customer_business unique (customer_id, business_id)
);
create index ix_memberships_business on customer_memberships (business_id);

-- Marketing consent is separate from transactional messaging (PRD 5.8, 06 §6).
create table communication_preferences (
    customer_id       uuid primary key references customers (id),
    marketing_consent boolean     not null,
    updated_at        timestamptz not null
);

-- Append-only consent history: every grant/withdrawal is a new row.
create table consent_records (
    id            uuid primary key,
    customer_id   uuid        not null references customers (id),
    business_id   uuid,
    consent_type  varchar(16) not null check (consent_type in ('TERMS', 'MARKETING')),
    granted       boolean     not null,
    terms_version varchar(20),
    recorded_at   timestamptz not null
);
create index ix_consent_records_customer on consent_records (customer_id);

-- Transactional outbox (05 §4, ADR-006).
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
