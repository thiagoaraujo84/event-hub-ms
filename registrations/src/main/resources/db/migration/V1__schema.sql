-- Réplica da atividade: estado completo do evento do Núcleo mais a ocupação (do serviço).
-- requested_capacity é a capacidade do evento; capacity é a efetiva, GREATEST(requested_capacity, reserved).
CREATE TABLE activity_capacity (
    activity_id            uuid PRIMARY KEY,
    event_id               uuid NOT NULL,
    organization_id        uuid NOT NULL,
    requested_capacity     integer NOT NULL CHECK (requested_capacity >= 1),
    capacity               integer NOT NULL,
    reserved               integer NOT NULL DEFAULT 0,
    price                  numeric(9, 2) NOT NULL CHECK (price >= 0),
    starts_at              timestamptz NOT NULL,
    ends_at                timestamptz NOT NULL,
    registration_opens_at  timestamptz NOT NULL,
    registration_closes_at timestamptz NOT NULL,
    waitlist_enabled       boolean NOT NULL,
    version                bigint NOT NULL,
    updated_at             timestamptz NOT NULL DEFAULT now(),
    CHECK (reserved >= 0 AND reserved <= capacity),
    CHECK (capacity >= requested_capacity),
    CHECK (ends_at > starts_at),
    CHECK (registration_opens_at < registration_closes_at AND registration_closes_at <= starts_at)
);

-- Réplica do vínculo organizador↔organização; removed é o marcador de remoção (ADR-008).
CREATE TABLE organization_member (
    organization_id uuid NOT NULL,
    user_id         uuid NOT NULL,
    version         bigint NOT NULL,
    removed         boolean NOT NULL,
    PRIMARY KEY (organization_id, user_id)
);

CREATE TABLE registration (
    id              uuid PRIMARY KEY,
    activity_id     uuid NOT NULL REFERENCES activity_capacity (activity_id),
    participant_id  uuid NOT NULL,
    idempotency_key varchar(100) NOT NULL CHECK (idempotency_key ~ '^[\x21-\x7E]{1,100}$'),
    status          varchar(20) NOT NULL
        CHECK (status IN ('WAITLISTED', 'PENDING_PAYMENT', 'CONFIRMED', 'PAYMENT_REJECTED', 'EXPIRED', 'CANCELLED')),
    version         bigint NOT NULL,
    correlation_id  uuid NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX registration_participant_key_uk ON registration (participant_id, idempotency_key);
CREATE UNIQUE INDEX registration_one_active_per_activity_uk ON registration (participant_id, activity_id)
    WHERE status IN ('WAITLISTED', 'PENDING_PAYMENT', 'CONFIRMED');
CREATE INDEX registration_participant_created_idx ON registration (participant_id, created_at DESC);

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

CREATE TABLE processed_events (
    message_id   uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL DEFAULT now()
);
