# Contratos da S3

Os contratos ficam na raiz do repositório, não nesta pasta. Eles são compartilhados entre specs e linguagens (ADR-008, PRD §9.1).

## HTTP: `contracts/http/registrations.openapi.yaml` (v0.2.0)

Acréscimo compatível sobre a v0.1.0 (semver: sobe o minor).

| Operação | Rota | Notas |
|---|---|---|
| `cancelRegistration` | `POST /api/registrations/{registrationId}/cancel` | **nova.** Papel `PARTICIPANT`; sem corpo; 200 com a inscrição `CANCELLED` (também na repetição); só do dono |
| `createRegistration` | `POST /api/registrations` | agora também responde 201 com `status` `WAITLISTED` (sem vaga e com `waitlistEnabled`); sem `waitlistEnabled`, a lotação segue 409 `activity-full` |
| `getRegistration`, `listMyRegistrations` | `GET /api/registrations[/{id}]` | sem mudança; mostram `WAITLISTED` e `CANCELLED` |
| `getActivityAvailability` | `GET /api/activities/{activityId}/availability` | sem mudança; `reserved` não conta `WAITLISTED` |

Erros do `cancelRegistration`, na ordem em que são decididos:

| Situação | Status | `type` (`https://eventhub.local/problems/...`) |
|---|---|---|
| Sem token, token inválido, expirado, de outro realm ou com `sub` que não é UUID | 401 | |
| Sem o papel `PARTICIPANT` | 403 | `forbidden` |
| `registrationId` que não é UUID | 400 | `validation` |
| Inscrição inexistente ou de outro usuário (qualquer papel) | 404 | `not-found` |
| Inscrição já `CANCELLED` | 200 | (repetição, sem efeito) |
| Atividade já começou (`agora >= startsAt`) | 422 | `cancellation-closed` |

O único tipo de problema novo é `cancellation-closed`. `activity-full` e `already-registered` mantêm o significado da S2 (o segundo agora também vale para quem está na fila).

## Eventos: `contracts/events/*.json` (JSON Schema 2020-12)

| Arquivo | Papel de Inscrições | Quando |
|---|---|---|
| `registration.cancelled.v1.json` | produz | **novo.** Cancelamento; `reason` `PARTICIPANT_REQUEST` (a S7 produz `ACTIVITY_CANCELLED`, já no enum) |
| `registration.promoted.v1.json` | produz | **novo.** Promoção da fila; `status` `CONFIRMED` (`PENDING_PAYMENT` é da S4, já no enum); seguido de `registration.confirmed.v1` |
| `registration.created.v1.json` | produz | sem mudança de schema; agora também com `status` `WAITLISTED` (o enum já o previa); só a descrição foi atualizada |
| `registration.confirmed.v1.json` | produz | sem mudança; agora também na promoção |
| `activity.capacity-conflict.v1.json`, `activity.updated.v1.json` e os demais da S2 | produz ou consome | sem mudança |
