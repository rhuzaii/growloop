-- ADR-012: customer account erasure. Customer Service coordinates; each participant erases its own data and confirms.

-- A customer's mobile number is cleared on erasure (the customer ID and its history stay).
alter table customers alter column mobile_number drop not null;

-- One request per customer, ever: the customer ID is never reused, so a repeated request returns the same row.
create table erasure_requests (
    id                    uuid primary key,
    customer_id           uuid        not null unique references customers (id),
    status                varchar(12) not null check (status in ('REQUESTED', 'COMPLETED')),
    -- Fixed when the request is made, so adding a participant later never changes an earlier request.
    required_participants text[]      not null,
    requested_at          timestamptz not null,
    completed_at          timestamptz,
    stall_alerted_at      timestamptz,
    constraint ck_erasure_completed check ((status = 'COMPLETED') = (completed_at is not null))
);
create index ix_erasure_requests_open on erasure_requests (requested_at) where status = 'REQUESTED';

-- One row per confirming participant; the primary key makes a repeated confirmation a no-op.
create table erasure_confirmations (
    erasure_request_id uuid        not null references erasure_requests (id),
    service            varchar(40) not null,
    confirmed_at       timestamptz not null,
    primary key (erasure_request_id, service)
);
