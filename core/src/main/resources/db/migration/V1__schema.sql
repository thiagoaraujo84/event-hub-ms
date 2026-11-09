CREATE TABLE organization (
    id          uuid PRIMARY KEY,
    name        varchar(120) NOT NULL CHECK (length(btrim(name)) > 0),
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE organization_member (
    organization_id uuid NOT NULL REFERENCES organization (id),
    user_id         uuid NOT NULL,
    version         bigint NOT NULL DEFAULT 1,
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, user_id)
);
CREATE INDEX organization_member_user_id_idx ON organization_member (user_id);

CREATE TABLE event (
    id              uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization (id),
    title           varchar(200) NOT NULL CHECK (char_length(title) BETWEEN 1 AND 200),
    description     varchar(5000) NOT NULL CHECK (char_length(description) BETWEEN 1 AND 5000),
    starts_at       timestamptz NOT NULL,
    ends_at         timestamptz NOT NULL,
    status          varchar(20) NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'CANCELLED')),
    published_at    timestamptz,
    version         bigint NOT NULL DEFAULT 1,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (ends_at > starts_at)
);

CREATE TABLE activity (
    id                      uuid PRIMARY KEY,
    event_id                uuid NOT NULL REFERENCES event (id),
    title                   varchar(200) NOT NULL CHECK (char_length(title) BETWEEN 1 AND 200),
    starts_at               timestamptz NOT NULL,
    ends_at                 timestamptz NOT NULL,
    price                   numeric(9, 2) NOT NULL CHECK (price >= 0),
    capacity                integer NOT NULL CHECK (capacity >= 1),
    registration_opens_at   timestamptz NOT NULL,
    registration_closes_at  timestamptz NOT NULL,
    waitlist_enabled        boolean NOT NULL,
    status                  varchar(20) NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'CANCELLED')),
    published_at            timestamptz,
    version                 bigint NOT NULL DEFAULT 1,
    created_at              timestamptz NOT NULL DEFAULT now(),
    updated_at              timestamptz NOT NULL DEFAULT now(),
    CHECK (ends_at > starts_at),
    CHECK (registration_opens_at < registration_closes_at AND registration_closes_at <= starts_at)
);
CREATE INDEX activity_event_starts_idx ON activity (event_id, starts_at);

CREATE TABLE outbox (
    id                bigserial PRIMARY KEY,
    message_id        uuid NOT NULL UNIQUE,
    type              varchar(100) NOT NULL,
    aggregate_id      varchar(100) NOT NULL,
    aggregate_version bigint NOT NULL,
    payload           jsonb NOT NULL,
    correlation_id    uuid NOT NULL,
    occurred_at       timestamptz NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    published_at      timestamptz
);
CREATE INDEX outbox_pending_idx ON outbox (id) WHERE published_at IS NULL;

CREATE TABLE idempotency_key (
    user_id        uuid NOT NULL,
    key            varchar(100) NOT NULL CHECK (key ~ '^[\x21-\x7E]{1,100}$'),
    request_hash   char(64) NOT NULL,
    resource_id    uuid,
    response_body  jsonb,
    created_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, key)
);
