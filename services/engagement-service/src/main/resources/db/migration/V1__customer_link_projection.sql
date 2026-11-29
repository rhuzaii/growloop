-- engagement-service: customer-link projection (ADR-006, Phase 2 Q1). Local, read-only copy built ONLY from
-- growloop.customer.events.v1; IDs and statuses only, never personal data. Not authoritative.

create table processed_events (
    event_id     uuid primary key,
    event_type   varchar(100) not null,
    consumer     varchar(100) not null,
    processed_at timestamptz  not null,
    outcome      varchar(50)  not null
);

create table customer_business_links (
    customer_id        uuid        not null,
    business_id        uuid        not null,
    status             varchar(16) not null check (status in ('ACTIVE', 'SUSPENDED', 'LEFT', 'ERASED')),
    membership_version integer     not null,
    updated_at         timestamptz not null,
    primary key (customer_id, business_id)
);
