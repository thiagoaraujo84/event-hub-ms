-- Pagamentos (S4): um pagamento por inscrição, o vínculo com o cliente do Asaas, a deduplicação do webhook, a outbox
-- e a deduplicação do consumo. Nenhum dado pessoal: o participante é só o `sub` (PRD §5.2, constituição VI).

CREATE TABLE payment (
    id                uuid PRIMARY KEY,
    registration_id   uuid NOT NULL UNIQUE,
    participant_id    uuid NOT NULL,
    amount            numeric(9, 2) CHECK (amount > 0),
    expires_at        timestamptz,
    status            varchar(20) NOT NULL
        CHECK (status IN ('PENDING_CREATION', 'CHARGE_CREATED', 'APPROVED', 'REJECTED', 'EXPIRED', 'FAILED', 'CANCELLED')),
    asaas_payment_id  varchar(100) UNIQUE,
    invoice_url       varchar(500),
    version           bigint NOT NULL,
    correlation_id    uuid NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    -- só o CANCELLED registrado antes do pedido de cobrança não tem valor nem prazo
    CHECK (status = 'CANCELLED' OR (amount IS NOT NULL AND expires_at IS NOT NULL)),
    CHECK (status NOT IN ('CHARGE_CREATED', 'APPROVED') OR (asaas_payment_id IS NOT NULL AND invoice_url IS NOT NULL))
);

-- Vínculo participante -> cliente do Asaas; nenhum dado de cadastro (PRD §5.2).
CREATE TABLE asaas_customer (
    participant_id    uuid PRIMARY KEY,
    asaas_customer_id varchar(100) NOT NULL UNIQUE,
    created_at        timestamptz NOT NULL DEFAULT now()
);

-- Deduplicação do webhook pelo id do evento do Asaas, com o resultado do processamento.
CREATE TABLE webhook_event (
    event_id    varchar(200) PRIMARY KEY,
    event_type  varchar(100) NOT NULL,
    result      varchar(20) NOT NULL CHECK (result IN ('APPROVED', 'IGNORED', 'UNKNOWN_CHARGE', 'NO_EFFECT', 'NOT_CONFIRMED')),
    received_at timestamptz NOT NULL DEFAULT now()
);

-- Transactional Outbox (ADR-006), mesma estrutura de Inscrições.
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
    published_at      timestamptz,
    -- linha devolvida como não roteável só é tentada de novo depois deste instante
    next_attempt_at   timestamptz
);
CREATE INDEX outbox_pending_idx ON outbox (id) WHERE published_at IS NULL;

-- Deduplicação do consumo por messageId (ADR-008).
CREATE TABLE processed_events (
    message_id   uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL DEFAULT now()
);
