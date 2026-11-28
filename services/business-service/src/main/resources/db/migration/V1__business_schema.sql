-- business-service schema (ADR-002, ADR-011). Owned exclusively by business-service in business_db.

create sequence business_code_seq start with 10001;

create table businesses (
    id              uuid primary key,
    business_code   varchar(20)  not null unique,
    name            varchar(120) not null,
    description     varchar(500),
    phone           varchar(16),
    address_line1   varchar(200),
    address_line2   varchar(200),
    address_city    varchar(100),
    address_state   varchar(100),
    address_postal  varchar(20),
    address_country varchar(2),
    logo_url        varchar(500),
    operating_hours varchar(300),
    join_slug       varchar(60)  not null,
    status          varchar(24)  not null check (status in ('PENDING_ACTIVATION', 'ACTIVE', 'INACTIVE', 'REGISTRATION_FAILED')),
    created_at      timestamptz  not null,
    updated_at      timestamptz  not null,
    version         bigint       not null default 1
);
-- A failed registration releases its slug (ADR-002 §3 compensation).
create unique index ux_businesses_join_slug on businesses (join_slug) where status <> 'REGISTRATION_FAILED';

-- Durable owner-registration workflow (ADR-002 §3).
create table business_registrations (
    id                  uuid primary key,
    idempotency_key     varchar(64) not null unique,
    request_fingerprint varchar(64) not null,
    business_id         uuid        not null references businesses (id),
    ticket_ciphertext   text,
    state               varchar(16) not null check (state in ('PENDING_IDENTITY', 'COMPLETED', 'COMPENSATING', 'FAILED', 'STUCK')),
    owner_user_id       uuid,
    attempts            integer     not null default 0,
    next_attempt_at     timestamptz,
    last_error_code     varchar(80),
    failure_code        varchar(80),
    created_at          timestamptz not null,
    updated_at          timestamptz not null,
    version             bigint      not null default 0
);
create index ix_registrations_due on business_registrations (state, next_attempt_at);

create table staff_directory (
    id            uuid primary key,
    business_id   uuid         not null references businesses (id),
    user_id       uuid,
    email         varchar(254) not null,
    display_name  varchar(120) not null,
    role          varchar(16)  not null check (role in ('OWNER', 'MANAGER', 'STAFF')),
    status        varchar(24)  not null check (status in ('PENDING_PROVISIONING', 'PENDING_ACTIVATION', 'ACTIVE', 'SUSPENDED', 'PROVISIONING_FAILED')),
    role_pending  varchar(16),
    status_pending varchar(16),
    grant_version bigint,
    created_at    timestamptz  not null,
    updated_at    timestamptz  not null,
    version       bigint       not null default 1
);
create unique index ux_staff_business_email on staff_directory (business_id, lower(email));
create index ix_staff_user on staff_directory (user_id);

-- Durable command log for Identity changes (ADR-002 §4); the operation id is the Identity idempotency key.
create table identity_operations (
    id              uuid primary key,
    type            varchar(40) not null check (type in ('PROVISION_STAFF', 'CHANGE_ROLE', 'CHANGE_STATUS', 'UPDATE_LABEL')),
    business_id     uuid        not null references businesses (id),
    staff_id        uuid references staff_directory (id),
    payload         jsonb       not null,
    state           varchar(16) not null check (state in ('PENDING', 'SUCCEEDED', 'FAILED', 'STUCK')),
    attempts        integer     not null default 0,
    next_attempt_at timestamptz not null,
    last_error_code varchar(80),
    created_at      timestamptz not null,
    updated_at      timestamptz not null
);
create index ix_identity_operations_due on identity_operations (state, next_attempt_at);

-- Idempotency-Key records (ADR-011 §1).
create table idempotency_records (
    scope               varchar(100) not null,
    idem_key            varchar(64)  not null,
    request_fingerprint varchar(64)  not null,
    resource_id         uuid         not null,
    created_at          timestamptz  not null,
    expires_at          timestamptz  not null,
    primary key (scope, idem_key)
);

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
