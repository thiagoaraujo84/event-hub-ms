# Data Model: Núcleo (S1)

Banco `core`, usuário `core` (ADR-002). Migrações Flyway em SQL puro. Instantes em `timestamptz` (UTC); identificadores `uuid`.

## organization

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | uuid PK | |
| `name` | varchar(120) | não vazio |
| `created_at` | timestamptz | |

Só vem do seed (FR-018).

## organization_member

| Coluna | Tipo | Regra |
|---|---|---|
| `organization_id` | uuid FK → organization | |
| `user_id` | uuid | `sub` do Keycloak; sem FK (identidade fica no Keycloak) |
| `version` | bigint | `aggregateVersion` de `organization.member-added.v1`; começa em 1 |
| `created_at` | timestamptz | |

PK (`organization_id`, `user_id`). `aggregateId` do evento = `"<organizationId>:<userId>"` (ADR-008). Índice em `user_id` para `GET /me/organizations` e para a checagem de vínculo.

## event

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | uuid PK | `eventId` |
| `organization_id` | uuid FK → organization | imutável |
| `title` | varchar(200) | 1–200 |
| `description` | varchar(5000) | 1–5000 |
| `starts_at`, `ends_at` | timestamptz | `ends_at > starts_at` (CHECK) |
| `status` | varchar | `DRAFT` \| `PUBLISHED` \| `CANCELLED` (CHECK) |
| `published_at` | timestamptz null | preenchido na publicação |
| `version` | bigint | +1 a cada mudança |
| `created_at`, `updated_at` | timestamptz | |

Regra cruzada (aplicação, erro `event-period-conflict` por campo): alterar `starts_at`/`ends_at` NÃO PODE deixar atividades não canceladas fora do período.

## activity

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | uuid PK | `activityId` |
| `event_id` | uuid FK → event | imutável; `organization_id` vem do evento |
| `title` | varchar(200) | 1–200 |
| `starts_at`, `ends_at` | timestamptz | `ends_at > starts_at`; dentro do período do evento |
| `price` | numeric(9,2) | `>= 0`; 0 = gratuita |
| `capacity` | integer | `>= 1` |
| `registration_opens_at`, `registration_closes_at` | timestamptz | obrigatórios; `opens < closes <= starts_at` (CHECK) |
| `waitlist_enabled` | boolean | |
| `status` | varchar | `DRAFT` \| `PUBLISHED` \| `CANCELLED` |
| `published_at` | timestamptz null | |
| `version` | bigint | `aggregateVersion` de `activity.*` |
| `created_at`, `updated_at` | timestamptz | |

Índice em (`event_id`, `starts_at`).

## outbox

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | bigserial PK | ordem de publicação |
| `message_id` | uuid unique | `messageId` do envelope e `message_id` AMQP |
| `type` | varchar | ex. `activity.updated.v1`; também routing key |
| `aggregate_id` | varchar | `activityId`, `eventId` ou `orgId:userId` |
| `aggregate_version` | bigint | |
| `payload` | jsonb | payload do PRD §9 |
| `correlation_id` | uuid | do MDC na hora do comando (ADR-011) |
| `occurred_at` | timestamptz | |
| `created_at` | timestamptz | |
| `published_at` | timestamptz null | só após confirm sem *return* (ADR-006) |

Índice parcial em (`id`) `WHERE published_at IS NULL`.

## idempotency_key

Deduplica os `POST` de criação de evento e de atividade (FR-001, FR-006). Gravada na mesma transação do recurso criado.

| Coluna | Tipo | Regra |
|---|---|---|
| `user_id` | uuid | `sub` do chamador |
| `key` | varchar(100) | valor do `Idempotency-Key`; 1–100 ASCII imprimíveis sem espaço (0x21–0x7E) |
| `request_hash` | char(64) | SHA-256 de método + caminho + corpo JSON reserializado com chaves ordenadas |
| `resource_id` | uuid null | evento ou atividade criada; o `id` é gerado antes do insert e gravado por `UPDATE` na mesma transação |
| `response_body` | jsonb null | corpo do 201 original, repetido nas chamadas seguintes; gravado por `UPDATE` na mesma transação (nunca nulo depois do commit) |
| `created_at` | timestamptz | |

PK (`user_id`, `key`). Fluxo: `INSERT ... ON CONFLICT DO NOTHING` antes de criar o recurso; um pedido concorrente com a mesma chave espera a transação do primeiro no índice único e depois lê a linha. Mesmo `request_hash` → repete o 201 original; `request_hash` diferente → 422 `idempotency-key-reuse`. Falha de validação (400) desfaz a transação e não consome a chave. Sem expiração na S1.

## Máquina de estados (PRD §8.9)

```text
(novo) ──criar──▶ DRAFT ──publicar──▶ PUBLISHED
                     └──────(S7: cancelar)──────▶ CANCELLED (terminal)
```

- Publicar `PUBLISHED` → 200 sem novo evento. Publicar `CANCELLED` → 409. Atividade só publica com evento `PUBLISHED` → senão 409 `event-not-published`.
- Na S1 nenhuma operação produz `CANCELLED`; criar ou editar em recurso `CANCELLED` → 409 (`event-cancelled`, `activity-cancelled`), já previsto no contrato.

## Concorrência (research R5)

Cada comando abre a transação travando o agregado: `FOR UPDATE` no evento ou na atividade que altera e `FOR SHARE` no evento pai da atividade, sempre nessa ordem (evento antes de atividade). Isso serializa editar × publicar da mesma atividade e criar atividade × mudar o período do evento.

## Trava de edição da atividade (FR-008)

| Estado | `now < registration_opens_at` | `now >= registration_opens_at` |
|---|---|---|
| `DRAFT` | tudo editável | tudo editável |
| `PUBLISHED` | tudo editável | só `capacity` e `registration_closes_at`; outro campo diferente do atual → 409 `activity-registration-open` com `errors[]` listando os campos travados; nada é aplicado |

`PUT` envia o recurso inteiro; campo travado "alterado" = valor diferente do persistido.

## Mudança → evento de domínio

| Comando | Evento | `aggregateId` | Payload |
|---|---|---|---|
| publicar evento (DRAFT→PUBLISHED) | `event.published.v1` | `eventId` | `eventId`, `organizationId` |
| editar evento | nenhum (não há `event.updated` no catálogo) | — | — |
| publicar atividade | `activity.published.v1` | `activityId` | estado completo (PRD §9) |
| editar atividade `PUBLISHED` | `activity.updated.v1` | `activityId` | estado completo |
| editar atividade `DRAFT` | nenhum | — | — |
| seed de vínculo | `organization.member-added.v1` | `orgId:userId` | `organizationId`, `userId` |
