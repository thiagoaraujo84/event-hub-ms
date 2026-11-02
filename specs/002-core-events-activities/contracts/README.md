# Contratos da S1

Os contratos ficam na raiz do repositório, não nesta pasta. Eles são compartilhados entre specs e linguagens (ADR-008, PRD §9.1).

## HTTP: `contracts/http/core.openapi.yaml` (v0.3.0)

O ponto de partida é a v0.1.0 da S12 (research R1). A S1 acrescenta:

| Operação | Rota | Notas |
|---|---|---|
| `listPublishedEvents` | `GET /api/events` | Só `PUBLISHED` |
| `listPublishedActivities` | `GET /api/activities?eventId=` | Só `PUBLISHED`, de evento `PUBLISHED` (RF04) |
| `updateEvent` | `PUT /api/events/{eventId}` | 400 `event-period-conflict` se alguma atividade ficar fora do período |
| `updateActivity` | `PUT /api/activities/{activityId}` | 409 `activity-registration-open` (FR-008) |

`createEvent` e `createActivity` ganham o cabeçalho opcional `Idempotency-Key` e a resposta 422 `idempotency-key-reuse` (research R12). As descrições de 403 e 404 passam a refletir a regra (FR-015): em escrita sobre recurso existente, a visibilidade vem antes do papel. Rascunho que o usuário não pode ver é 404 para qualquer papel (`PARTICIPANT`, `ADMIN`, `ORGANIZER` de outra organização); recurso publicado sem papel ou de organização alheia é 403. Em `createActivity` o recurso alterado é o evento pai (pai rascunho invisível → 404; pai publicado → 403). Em `createEvent`, sem `ORGANIZER` ou sem vínculo com a organização existente → 403, organização inexistente → 404.

Também acrescenta a regra `registrationOpensAt < registrationClosesAt <= startsAt` na descrição do `ActivityInput`.

As operações da S12 continuam como estão (`listMyOrganizations`, `listOrganizationEvents`, `createEvent`, `getEvent`, `publishEvent`, `listEventActivities`, `createActivity`, `getActivity`, `publishActivity`).

## Eventos: `contracts/events/*.json` (JSON Schema 2020-12)

| Arquivo | Produzido quando |
|---|---|
| `event.published.v1.json` | O evento passa de `DRAFT` a `PUBLISHED` |
| `activity.published.v1.json` | A atividade passa de `DRAFT` a `PUBLISHED` |
| `activity.updated.v1.json` | Uma atividade `PUBLISHED` é editada |
| `organization.member-added.v1.json` | O seed cria um vínculo |

**Exchange e roteamento:** os eventos saem na exchange `core.events` (topic, durável), com routing key igual ao `type`.

**Schemas que ficam para outras specs:**
- `event.cancelled.v1` e `activity.cancelled.v1`: S7.
- `organization.member-removed.v1`: S2, consumidor, para o T28.
