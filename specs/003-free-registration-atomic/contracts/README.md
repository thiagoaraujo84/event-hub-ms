# Contratos da S2

Os contratos ficam na raiz do repositório, não nesta pasta. Eles são compartilhados entre specs e linguagens (ADR-008, PRD §9.1).

## HTTP: `contracts/http/registrations.openapi.yaml` (v0.1.0)

| Operação | Rota | Notas |
|---|---|---|
| `createRegistration` | `POST /api/registrations` | Papel `PARTICIPANT`; `Idempotency-Key` obrigatória; corpo `{ "activityId" }`; 201 (também na repetição) |
| `listMyRegistrations` | `GET /api/registrations` | As do usuário, da mais recente para a mais antiga; sem paginação |
| `getRegistration` | `GET /api/registrations/{registrationId}` | Só do dono; de outro usuário (qualquer papel) é 404 |
| `getActivityAvailability` | `GET /api/activities/{activityId}/availability` | `capacity`, `reserved` e janela de inscrição; qualquer um dos três papéis |

Erros do `createRegistration`, na ordem em que são decididos para um pedido novo e bem formado:

| Situação | Status | `type` (`https://eventhub.local/problems/...`) |
|---|---|---|
| Cabeçalho ou corpo inválido | 400 | `validation` |
| Sem token, token inválido, expirado, de outro realm ou com `sub` que não é UUID | 401 | |
| Sem o papel `PARTICIPANT` | 403 | `forbidden` |
| `Content-Type` diferente de JSON | 415 | `unsupported-media-type` |
| Atividade desconhecida | 404 | `not-found` |
| Atividade paga | 422 | `paid-activity-not-supported` |
| Antes da abertura | 422 | `registration-not-open` |
| A partir do encerramento | 422 | `registration-closed` |
| Inscrição ativa já existente | 409 | `already-registered` |
| Sem vaga | 409 | `activity-full` |
| Mesma chave, outra atividade | 422 | `idempotency-key-reuse` |

A repetição de um pedido já atendido (mesma chave e mesma atividade) é decidida antes de todas as checagens de estado e devolve 201 com a mesma inscrição (mesmo identificador e mesma atividade, com o estado atual).

## Eventos: `contracts/events/*.json` (JSON Schema 2020-12)

| Arquivo | Papel de Inscrições | Quando |
|---|---|---|
| `registration.created.v1.json` | produz | Inscrição criada (versão 1; `status` `CONFIRMED` na S2) |
| `registration.confirmed.v1.json` | produz | Inscrição confirmada (versão 2) |
| `activity.capacity-conflict.v1.json` | produz | Capacidade replicada menor que as vagas ocupadas (ADR-007) |
| `organization.member-removed.v1.json` | consome | Vínculo removido (nenhum serviço o produz no protótipo; o T28 o injeta) |
| `activity.published.v1.json`, `activity.updated.v1.json`, `organization.member-added.v1.json` | consome | Contratos da S1, sem mudança |

**Exchanges e filas:** os eventos de Inscrições saem em `registrations.events` (topic, durável), com chave de roteamento igual ao `type`. Inscrições consome `core.events` pela fila `registrations.core` (chaves `activity.published.v1`, `activity.updated.v1`, `organization.member-added.v1` e `organization.member-removed.v1`), com retry em `registrations.core.retry.{1,2,3}` e DLQ em `registrations.core.dlq` (ADR-003).

**Schemas que ficam para outras specs:** `registration.cancelled.v1`, `registration.promoted.v1` (S3); `registration.expired.v1`, `payment.requested.v1` (S4, S5); `registration.checked-in.v1` (S8).
