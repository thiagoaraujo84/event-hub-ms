# Data Model: Inscrição paga (S4)

Dois bancos, cada um com o próprio usuário (ADR-002): `registrations` (uma migração nova) e `payments` (primeiro schema; banco e usuário já criados por `infra/postgres/init/01-databases.sh`). Migrações roll-forward (constituição). Nenhum dado pessoal em nenhum dos dois: o participante é só o `sub`, e Pagamentos guarda só o vínculo com o cliente do Asaas.

## Inscrições

### registration (mudanças)

| Coluna | Tipo | Regra |
|---|---|---|
| `expires_at` | timestamptz, nula | **nova.** Prazo da reserva paga, `min(agora + REGISTRATION_TTL, registration_closes_at)`, gravado ao entrar em `PENDING_PAYMENT` (criação ou promoção). Obrigatória em `PENDING_PAYMENT`; mantida depois (histórico), mas só exposta na API em `PENDING_PAYMENT` |

### Migração `V4__paid_registration.sql`

```sql
ALTER TABLE registration ADD COLUMN expires_at timestamptz;
ALTER TABLE registration ADD CONSTRAINT registration_pending_expires_ck
    CHECK (status <> 'PENDING_PAYMENT' OR expires_at IS NOT NULL);
```

- Nenhuma linha existente é `PENDING_PAYMENT` (a S2 recusava a paga), então a restrição vale para os dados gravados.
- Sem índice novo: o job de expiração que vai varrer `expires_at` é da S5, que cria o índice que precisar.

`activity_capacity`, `organization_member`, `outbox` e `processed_events` não mudam. As invariantes da S3 (`data-model.md` da S3) continuam, com I3 ajustada:

| Invariante | Regra na S4 |
|---|---|
| I1 | `reserved` = `PENDING_PAYMENT` + `CONFIRMED` da atividade (já era a definição; a S4 passa a produzir `PENDING_PAYMENT`) |
| I3 | fila não vazia implica `reserved >= capacity`, **exceto** com `agora >= starts_at` ou com atividade paga e `agora >= registration_closes_at` (FR-013) |

### Transições (PRD §8.1, recorte da S4)

| De | Para | Condição | Vaga | Eventos (`aggregateVersion`) |
|---|---|---|---|---|
| (nova) | `PENDING_PAYMENT` | paga, janela aberta, sem inscrição ativa, há vaga | `reserved` + 1 | `created` (1, `PENDING_PAYMENT`), `payment.requested` (1) |
| (nova) | `WAITLISTED` / 409 | paga sem vaga, com ou sem fila (como a gratuita) | nenhum | `created` (1, `WAITLISTED`) / nenhum |
| `WAITLISTED` | `PENDING_PAYMENT` | vaga liberada ou criada, primeiro da fila, atividade paga, `agora < registration_closes_at` | `reserved` + 1 | `promoted` (v+1, `PENDING_PAYMENT`), `payment.requested` (v+1) |
| `WAITLISTED` | `CONFIRMED` | idem, atividade gratuita, `agora < starts_at` (S3) | `reserved` + 1 | `promoted` (v+1), `confirmed` (v+2) |
| `PENDING_PAYMENT` | `CONFIRMED` | `payment.approved.v1` com `agora < expires_at` | mantém | `confirmed` (v+1) |
| `PENDING_PAYMENT` | `CANCELLED` | cancelamento pelo dono, `agora < starts_at` | `reserved` − 1, capacidade recalculada, promoção | `cancelled` (v+1), depois os da promoção |
| `CONFIRMED`, `WAITLISTED` | `CANCELLED` | como na S3 | como na S3 | como na S3 |

`payment.approved.v1` para inscrição em outro estado, ou com `agora >= expires_at`: nenhuma transição, WARN `late_payment_ignored`. `PAYMENT_REJECTED` e `EXPIRED` são da S5.

### Consultas novas ou alteradas (JdbcClient)

| Operação | Consulta |
|---|---|
| Ler a atividade | a de hoje (já traz `price` e `registration_closes_at`) |
| Marcar pendente | `UPDATE registration SET status = 'PENDING_PAYMENT', expires_at = :e, version = 1, updated_at = now() WHERE id = :id` |
| Vagas na promoção | `SELECT capacity - reserved AS free, starts_at, price, registration_closes_at FROM activity_capacity WHERE activity_id = :id FOR NO KEY UPDATE` |
| Promover paga | `UPDATE registration SET status = 'PENDING_PAYMENT', waitlist_seq = NULL, expires_at = :e, version = version + 1, updated_at = now() WHERE id IN (:ids)` |
| Aprovar | `SELECT id, activity_id, participant_id, status, expires_at, version FROM registration WHERE id = :id FOR UPDATE` e `UPDATE registration SET status = 'CONFIRMED', version = version + 1, updated_at = now() WHERE id = :id` |
| Respostas | as três consultas de `Registration` passam a ler `expires_at` |

## Pagamentos

### Migração `V1__schema.sql`

```sql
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

-- outbox e processed_events: mesma estrutura de Inscrições (V1 + V2 de lá), já com next_attempt_at.
CREATE TABLE outbox ( ... );
CREATE TABLE processed_events ( ... );
```

- `registration_id UNIQUE` é o "um pagamento por inscrição" (FR-014) e a chave do `INSERT ... ON CONFLICT DO NOTHING` do consumo.
- `asaas_payment_id UNIQUE` serve à busca do webhook e impede duas linhas para a mesma cobrança.
- `event_id` é `varchar(200)`: o `id` do Asaas não é UUID (ex.: `evt_05b7...&368604920`).
- `correlation_id` é o do envelope que criou a linha (`payment.requested.v1` ou `registration.cancelled.v1`).
- `amount > 0`: a atividade gratuita nunca gera pedido de cobrança.

### Estados (PRD §8.2, recorte da S4)

| De | Para | Condição | Efeito no provedor | Evento (`aggregateVersion`) |
|---|---|---|---|---|
| (novo) | `PENDING_CREATION` | `payment.requested.v1` | nenhum ainda | nenhum (1) |
| `PENDING_CREATION` | `CHARGE_CREATED` | agora < `expires_at`, cliente garantido e cobrança achada ou criada, na mesma transação (research R7) | cria cliente (se preciso) e cobrança | nenhum (2) |
| `CHARGE_CREATED` | `APPROVED` | webhook `PAYMENT_CONFIRMED` ou `PAYMENT_RECEIVED` autenticado e novo, e a cobrança consultada no provedor está `CONFIRMED`/`RECEIVED` com valor igual a `amount` | nenhum | `payment.approved` (3) |
| `PENDING_CREATION` | `CANCELLED` | `registration.cancelled.v1` | nenhum, nem depois | nenhum (v+1) |
| `CHARGE_CREATED` | `CANCELLED` | `registration.cancelled.v1` | `DELETE /payments/{id}` | nenhum (v+1) |
| (novo) | `CANCELLED` | `registration.cancelled.v1` de inscrição desconhecida | nenhum | nenhum (1) |

Sem efeito: `payment.requested.v1` processado com agora ≥ `expiresAt` (fica `PENDING_CREATION`, WARN `charge_skipped_expired`, sem chamar Keycloak nem provedor); `payment.requested.v1` para pagamento existente (qualquer estado); `registration.cancelled.v1` para `APPROVED` ou `CANCELLED`; webhook de aprovação fora de `CHARGE_CREATED`; webhook de aprovação cuja cobrança, consultada, não está paga, tem outro valor ou não existe no provedor (`webhook_event.result = 'NOT_CONFIRMED'`). `APPROVED` é definitivo. `REJECTED`, `EXPIRED`, `FAILED` e `CANCELLED` → `APPROVED` são da S5.

### Consultas (JdbcClient)

| Operação | Consulta |
|---|---|
| Registrar e bloquear | `INSERT INTO payment (...) VALUES (...) ON CONFLICT (registration_id) DO NOTHING` e `SELECT ... FROM payment WHERE registration_id = :r FOR UPDATE` |
| Cobrança criada | `UPDATE payment SET status = 'CHARGE_CREATED', asaas_payment_id = :p, invoice_url = :u, version = 2, updated_at = now() WHERE id = :id` |
| Cancelar | `UPDATE payment SET status = 'CANCELLED', version = version + 1, updated_at = now() WHERE id = :id` |
| Vínculo do cliente | `SELECT asaas_customer_id FROM asaas_customer WHERE participant_id = :p`; `INSERT ... ON CONFLICT (participant_id) DO NOTHING` |
| Webhook | `INSERT INTO webhook_event (event_id, event_type, result) ... ON CONFLICT DO NOTHING`; `SELECT ... FROM payment WHERE asaas_payment_id = :p FOR UPDATE`; `UPDATE payment SET status = 'APPROVED', version = version + 1 ...` |
| Consulta do dono | `SELECT registration_id, status, amount, expires_at, invoice_url FROM payment WHERE registration_id = :r AND participant_id = :sub`; `invoice_url` só vai na resposta em `CHARGE_CREATED` e `APPROVED` (a coluna fica gravada em `CANCELLED`, como histórico) |

## Eventos

| `type` | Produtor | `aggregateId` | Payload | Quando |
|---|---|---|---|---|
| `payment.requested.v1` | Inscrições | `registrationId` | `registrationId`, `participantId`, `amount`, `expiresAt` | criação paga com vaga e promoção paga |
| `payment.approved.v1` | Pagamentos | `paymentId` | `registrationId`, `paymentId`, `amount` | webhook de aprovação |
| `registration.created.v1` | Inscrições | `registrationId` | `status` agora também `PENDING_PAYMENT` (o enum já previa) | criação |
| `registration.promoted.v1` | Inscrições | `registrationId` | `status` agora também `PENDING_PAYMENT` (o enum já previa) | promoção paga |
| `registration.cancelled.v1` | Inscrições | `registrationId` | sem mudança; agora consumido por Pagamentos | cancelamento |

Topologia: Inscrições publica em `registrations.events` e consome `payment.approved.v1` de `payments.events` pela fila `registrations.core`; Pagamentos publica em `payments.events` e consome `payment.requested.v1` e `registration.cancelled.v1` de `registrations.events` pela fila `payments.registrations` (research R5, R6).
