# Data Model: Inscrições (S3)

Mesmo banco `registrations`, mesmo usuário (ADR-002). Uma migração nova, roll-forward (constituição): `V3__waitlist.sql` (a `V2` é a da outbox, `V2__outbox_next_attempt.sql`). Nenhuma tabela nova, nenhum dado pessoal: o participante continua sendo só o `sub` do token. As tabelas `activity_capacity`, `organization_member`, `outbox` e `processed_events` não mudam de estrutura.

## registration (mudanças)

| Coluna | Tipo | Regra |
|---|---|---|
| `waitlist_seq` | bigint, nula | **nova.** Posição na fila: `nextval('registration_waitlist_seq')`, atribuída quando a inscrição vira `WAITLISTED` e depois do bloqueio da atividade (research R1, R2); nula em qualquer outro estado |

O resto da tabela é o da S2 (`id`, `activity_id`, `participant_id`, `idempotency_key`, `status`, `version`, `correlation_id`, `created_at`, `updated_at`). O `CHECK` de `status` já lista os seis estados do PRD §8.1; a S3 passa a gravar `WAITLISTED` e `CANCELLED`, além de `CONFIRMED`.

### Migração `V3__waitlist.sql`

```sql
CREATE SEQUENCE registration_waitlist_seq;
ALTER TABLE registration ADD COLUMN waitlist_seq bigint;
ALTER TABLE registration ADD CONSTRAINT registration_waitlist_seq_ck
    CHECK ((status = 'WAITLISTED') = (waitlist_seq IS NOT NULL));
CREATE UNIQUE INDEX registration_waitlist_fifo_uk ON registration (activity_id, waitlist_seq)
    WHERE status = 'WAITLISTED';
```

- Nenhuma linha existente é `WAITLISTED` (a S2 não a produz), então a restrição vale para os dados já gravados e a migração não precisa preencher nada.
- O índice parcial serve a fila (`ORDER BY waitlist_seq LIMIT :n` por atividade) e garante ordem sem empate (FR-012).
- Os índices da S2 não mudam: o único `(participant_id, idempotency_key)` e o único parcial de inscrição ativa `(participant_id, activity_id) WHERE status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED')`, que já conta `WAITLISTED` como ativa e deixa `CANCELLED` de fora (por isso o participante cancelado pode se inscrever de novo, FR-007).

## activity_capacity (sem mudança de estrutura, regras novas)

Os campos são os da S2. O que muda é quem os escreve e as regras que valem depois de cada commit:

| Invariante | Quem a mantém |
|---|---|
| **I1.** `reserved` = número de inscrições da atividade que ocupam vaga (`PENDING_PAYMENT` + `CONFIRMED`) | reserva (S2), liberação e promoção (S3), sempre na mesma transação da mudança de estado |
| **I2.** `capacity = GREATEST(requested_capacity, reserved)` | upsert da réplica (S2); liberação (S3) recalcula; reserva e promoção não a alteram (`reserved <= capacity` por construção) |
| **I3.** fila não vazia implica `reserved >= capacity` (ou `agora >= starts_at`) | bloqueio da linha da atividade em toda mudança de fila ou de vagas, mais a promoção na mesma transação (research R1, R3) |
| **I4.** `CHECK (reserved >= 0 AND reserved <= capacity)` | rede de segurança do ADR-007; falha só se o código errar |

I1 e I3 não têm constraint possível; são o que o teste de concorrência de fila confere (research R10).

## Transições (PRD §8.1, recorte da S3)

| De | Para | Condição | Efeito na vaga | Eventos (`aggregateVersion`) |
|---|---|---|---|---|
| (nova) | `CONFIRMED` | gratuita, janela aberta, sem inscrição ativa, há vaga (S2) | `reserved` + 1 | `created` (1), `confirmed` (2) |
| (nova) | `WAITLISTED` | gratuita, janela aberta, sem inscrição ativa, sem vaga e `waitlist_enabled` | nenhum | `created` (1, `status` `WAITLISTED`) |
| (nova) | rejeitada (409) | sem vaga e sem lista de espera (S2) | nenhum | nenhum |
| `WAITLISTED` | `CONFIRMED` | vaga liberada ou capacidade aumentada, primeiro da fila (FIFO), antes de `starts_at` | `reserved` + 1, `waitlist_seq` zerada | `promoted` (v+1, `CONFIRMED`), `confirmed` (v+2) |
| `WAITLISTED` | `CANCELLED` | cancelamento pelo participante, antes de `starts_at` | nenhum | `cancelled` (v+1) |
| `CONFIRMED` | `CANCELLED` | cancelamento pelo participante, antes de `starts_at` | `reserved` − 1; capacidade efetiva recalculada; promoção se sobrar vaga | `cancelled` (v+1), depois os da promoção |

`CANCELLED` é terminal. Cancelar uma inscrição já `CANCELLED` é 200 sem efeito. Qualquer outra transição não é oferecida na S3 (`PENDING_PAYMENT`, `PAYMENT_REJECTED` e `EXPIRED` são da S4 e da S5; o cancelamento em massa pela atividade é a S7).

`registration.version` é a última `aggregateVersion` emitida para a inscrição. A tabela acima fixa os valores: a inscrição confirmada na criação fica na versão 2 (S2), a que entra na fila fica na 1, e cada transição soma o número de eventos que emite (1 no cancelamento, 2 na promoção).

## Consultas novas (JdbcClient, SQL explícito)

| Operação | Consulta |
|---|---|
| Bloquear a atividade | `SELECT ... FROM activity_capacity WHERE activity_id = :id FOR NO KEY UPDATE` |
| Ler a inscrição do dono | `SELECT ... FROM registration WHERE id = :id AND participant_id = :sub` (sem bloqueio) e, depois do bloqueio da atividade, a mesma com `FOR UPDATE` |
| Entrar na fila | `UPDATE registration SET status = 'WAITLISTED', waitlist_seq = nextval('registration_waitlist_seq'), version = 1, updated_at = now() WHERE id = :id` |
| Liberar vaga | `UPDATE activity_capacity SET reserved = reserved - 1, capacity = GREATEST(requested_capacity, reserved - 1), updated_at = now() WHERE activity_id = :id` |
| Primeiros da fila | `SELECT id, participant_id, version FROM registration WHERE activity_id = :id AND status = 'WAITLISTED' ORDER BY waitlist_seq LIMIT :n` |
| Promover | `UPDATE registration SET status = 'CONFIRMED', waitlist_seq = NULL, version = version + 2, updated_at = now() WHERE id = ANY(:ids)` e `UPDATE activity_capacity SET reserved = reserved + :k WHERE activity_id = :id` |
| Cancelar | `UPDATE registration SET status = 'CANCELLED', waitlist_seq = NULL, version = version + 1, updated_at = now() WHERE id = :id` |

## Eventos produzidos (contratos em `contracts/events/`)

| `type` | `aggregateId` | Payload (`registrationId`, `activityId`, `participantId` e…) | Quando |
|---|---|---|---|
| `registration.created.v1` | `registrationId` | `status` (`CONFIRMED` ou `WAITLISTED`) | criação (S2 e S3) |
| `registration.confirmed.v1` | `registrationId` | nenhum campo a mais | criação direta (S2) e promoção (S3) |
| `registration.promoted.v1` | `registrationId` | `status` (`CONFIRMED` na S3) | promoção, antes do `confirmed` |
| `registration.cancelled.v1` | `registrationId` | `reason` (`PARTICIPANT_REQUEST`) | cancelamento pelo participante |
| `activity.capacity-conflict.v1` | `activityId` | os da S2 | redução abaixo da ocupação (S2, inalterado) |

Todos com o envelope do ADR-008, gravados na outbox na mesma transação da mudança de estado e validados contra o JSON Schema do repositório.
