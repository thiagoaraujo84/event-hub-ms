# Data Model: Inscrições (S2)

Banco `registrations`, usuário `registrations` (ADR-002). Migrações Flyway em SQL puro, roll-forward (constituição): uma `V1__schema.sql`, sem seed. Instantes em `timestamptz` (UTC); identificadores `uuid`. Nenhum dado pessoal: o participante é só o `sub` do token.

## activity_capacity (réplica da atividade)

| Coluna | Tipo | Regra |
|---|---|---|
| `activity_id` | uuid PK | `activityId` do Núcleo |
| `event_id` | uuid | do evento `activity.*` |
| `organization_id` | uuid | do evento; usado a partir da S8 (check-in) |
| `requested_capacity` | integer | a capacidade do evento do Núcleo, sempre gravada como veio (R3) |
| `capacity` | integer | a capacidade **efetiva**: `GREATEST(requested_capacity, reserved)`, recalculada a cada evento; é a que a reserva e a disponibilidade usam |
| `reserved` | integer | **do serviço**; vagas ocupadas (`PENDING_PAYMENT` + `CONFIRMED`); começa em 0 |
| `price` | numeric(9,2) | `0.00` = gratuita |
| `starts_at`, `ends_at` | timestamptz | do evento |
| `registration_opens_at`, `registration_closes_at` | timestamptz | janela `[abertura, encerramento)` |
| `waitlist_enabled` | boolean | replicado; sem efeito na S2 |
| `version` | bigint | `aggregateVersion` do último evento aplicado |
| `updated_at` | timestamptz | |

`CHECK (reserved >= 0 AND reserved <= capacity)` (ADR-007, rede de segurança), mais as regras do Núcleo como defesa em profundidade: `CHECK (requested_capacity >= 1)`, `CHECK (capacity >= requested_capacity)`, `CHECK (price >= 0)`, `CHECK (ends_at > starts_at)` e `CHECK (registration_opens_at < registration_closes_at AND registration_closes_at <= starts_at)`. Um evento que viole alguma delas é falha de consumo (retry e DLQ, FR-016a), nunca aplicado parcialmente. Sem coluna de estado nem tombstone: a S2 não recebe `activity.cancelled.v1` (S7).

**Aplicação de evento:** upsert com `WHERE a.version < EXCLUDED.version` e, a cada evento, `requested_capacity = EXCLUDED.requested_capacity` e `capacity = GREATEST(EXCLUDED.requested_capacity, a.reserved)` (research R3). Guardar a capacidade pedida permite que a S3 recalcule a efetiva quando liberar vagas. `reserved` nunca é tocado por evento.

## organization_member (réplica do vínculo)

| Coluna | Tipo | Regra |
|---|---|---|
| `organization_id` | uuid | |
| `user_id` | uuid | `sub` do Keycloak |
| `version` | bigint | `aggregateVersion` do último evento aplicado |
| `removed` | boolean | marcador: `true` depois de `member-removed` |

PK (`organization_id`, `user_id`). `aggregateId` do evento é `"<organizationId>:<userId>"` (ADR-008). Upsert com `WHERE version < :version`. Nenhuma operação da S2 lê a tabela; ela existe para o T28 e para a S8 e a S10.

## registration

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | uuid PK | `registrationId` |
| `activity_id` | uuid FK → activity_capacity | |
| `participant_id` | uuid | `sub` do token |
| `idempotency_key` | varchar(100) | `CHECK (key ~ '^[\x21-\x7E]{1,100}$')` |
| `status` | varchar(20) | `CHECK IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED','PAYMENT_REJECTED','EXPIRED','CANCELLED')` (PRD §8.1); a S2 só grava `CONFIRMED` |
| `version` | bigint | `aggregateVersion`; a S2 grava 2 (criada = 1, confirmada = 2) |
| `correlation_id` | uuid | do pedido HTTP (RQ06) |
| `created_at`, `updated_at` | timestamptz | |

Índices:

- Único `(participant_id, idempotency_key)`: idempotência do `POST` (FR-009, FR-010).
- Único parcial `(participant_id, activity_id) WHERE status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED')`: uma inscrição ativa por atividade (FR-005).
- `(participant_id, created_at DESC)`: `GET /api/registrations`.

**Invariante** (sem constraint possível; coberta pelo T08): `activity_capacity.reserved` = número de inscrições da atividade em `PENDING_PAYMENT` ou `CONFIRMED`.

### Transições (PRD §8.1, recorte da S2)

| De | Para | Condição | Efeito |
|---|---|---|---|
| (nova) | `CONFIRMED` | atividade gratuita, janela aberta, sem inscrição ativa do participante, há vaga | `reserved` + 1; `registration.created.v1` (v1) e `registration.confirmed.v1` (v2) |

Qualquer outra transição não é oferecida na S2 (cancelar e fila são da S3; pagamento, da S4).

## outbox

Idêntica à do Núcleo: `id bigserial PK`, `message_id uuid UNIQUE`, `type`, `aggregate_id`, `aggregate_version`, `payload jsonb`, `correlation_id uuid`, `occurred_at`, `created_at`, `published_at`, `next_attempt_at` (nula; adiada em V2 pelo backoff das linhas não roteáveis); índice parcial `(id) WHERE published_at IS NULL`.

## processed_events

| Coluna | Tipo | Regra |
|---|---|---|
| `message_id` | uuid PK | `messageId` do envelope |
| `processed_at` | timestamptz | |

Inserida na transação do efeito, com `ON CONFLICT DO NOTHING`; zero linhas = duplicata. Sem expiração (`ponytail:` job de limpeza se a tabela crescer).

## Eventos produzidos

| Evento | `aggregateId` | `aggregateVersion` | Payload |
|---|---|---|---|
| `registration.created.v1` | `registrationId` | 1 | `registrationId`, `activityId`, `participantId`, `status` (`CONFIRMED`) |
| `registration.confirmed.v1` | `registrationId` | 2 | `registrationId`, `activityId`, `participantId` |
| `activity.capacity-conflict.v1` | `activityId` | versão do evento do Núcleo que causou o conflito | `activityId`, `requestedCapacity`, `appliedCapacity`, `reserved` |

Exchange `registrations.events` (topic, durável), chave de roteamento = `type`. Schemas em `contracts/events/`.

## Eventos consumidos

| Evento | Fila | Efeito |
|---|---|---|
| `activity.published.v1`, `activity.updated.v1` | `registrations.core` | upsert em `activity_capacity` (FR-014a, FR-015, FR-017) |
| `organization.member-added.v1` | `registrations.core` | upsert em `organization_member` com `removed = false` |
| `organization.member-removed.v1` | `registrations.core` | upsert em `organization_member` com `removed = true` |

Retry em `registrations.core.retry.{1,2,3}` e DLQ em `registrations.core.dlq` (ADR-003, research R7).
