# Data Model: Interface web A (S12)

A interface não persiste dados de domínio (ADR-010). As entidades abaixo são as **representações** trocadas com o Núcleo pelo contrato [`contracts/http/core.openapi.yaml`](../../contracts/http/core.openapi.yaml), mais o estado de sessão que vive só no navegador. A fonte de verdade de Organização, Evento e Atividade é o Núcleo (S1).

## Sessão (somente navegador)

| Campo | Origem | Uso |
|---|---|---|
| `sub` | claim do token | identificar a pessoa; nunca exibido |
| `name` / `email` | claims do ID token | exibir quem está autenticado (FR-023: só da própria pessoa) |
| `roles` | `realm_access.roles` do access token | liberar a área do organizador se contiver `ORGANIZER` |
| `accessToken` | Keycloak | cabeçalho `Authorization: Bearer` |
| `returnTo` | `state` do fluxo OIDC | voltar à página de destino após o login |

Guardada em `sessionStorage` pela biblioteca OIDC; apagada no logout.

## Organization

| Campo | Tipo | Regras |
|---|---|---|
| `organizationId` | UUID | — |
| `name` | string | 1–120 caracteres |

Somente leitura nesta spec (`GET /api/me/organizations`).

## Event

| Campo | Tipo | Regras (validadas pelo Núcleo; a UI antecipa as marcadas com *) |
|---|---|---|
| `eventId` | UUID | gerado pelo Núcleo |
| `organizationId` | UUID | organização da qual o autor é membro (403 caso contrário) |
| `title` | string | obrigatório*, 1–200 caracteres* |
| `description` | string | informações públicas; obrigatório*, até 5000 caracteres* |
| `startsAt` | date-time (RFC 3339) | obrigatório* |
| `endsAt` | date-time | obrigatório*, `endsAt > startsAt`* |
| `status` | enum | `DRAFT`, `PUBLISHED`, `CANCELLED` |
| `publishedAt` | date-time \| null | preenchido ao publicar |

### Estados

```text
(novo) ──criar──▶ DRAFT ──publicar──▶ PUBLISHED
                    │                     │
                    └──────cancelar───────┴──▶ CANCELLED   (RF02; sem tela na S12)
```

- Publicar `PUBLISHED`: idempotente (200, sem novo `event.published.v1`).
- Publicar `CANCELLED`: 409 `event-cancelled`.
- Transições não listadas: recusadas (constituição IV).

## Activity

| Campo | Tipo | Regras (a UI antecipa as marcadas com *) |
|---|---|---|
| `activityId` | UUID | gerado pelo Núcleo |
| `eventId` | UUID | evento da organização do autor |
| `organizationId` | UUID | herdado do evento (somente leitura) |
| `title` | string | obrigatório*, 1–200* |
| `startsAt` | date-time | obrigatório* |
| `endsAt` | date-time | obrigatório*, `> startsAt`* |
| `price` | string decimal `^\d{1,7}\.\d{2}$` | obrigatório*, `>= 0.00`*; `0.00` = gratuita |
| `capacity` | integer | obrigatório*, `>= 1`* |
| `registrationOpensAt` | date-time | obrigatório* |
| `registrationClosesAt` | date-time | obrigatório*, `> registrationOpensAt`*; limite final de inscrição (RN08) |
| `waitlistEnabled` | boolean | padrão `false` |
| `status` | enum | `DRAFT`, `PUBLISHED`, `CANCELLED` |
| `publishedAt` | date-time \| null | — |

Regras que só o Núcleo decide (a UI apenas exibe o erro devolvido): relação entre a janela de inscrição e o horário da atividade, atividade dentro do período do evento, e qualquer outra regra que a S1 definir.

### Estados

Mesma máquina do Evento, com mais uma recusa:

- Publicar uma atividade cujo evento não está `PUBLISHED`: 409 `event-not-published`.

## Erro (Problem Details, RFC 9457)

| Campo | Tipo | Uso na UI |
|---|---|---|
| `type` | URI | distingue as recusas de domínio (`.../problems/validation`, `.../event-not-published`, …) |
| `title` | string | mensagem genérica |
| `status` | integer | 400, 401, 403, 404, 409 |
| `detail` | string | mensagem exibida ao usuário em recusas de domínio |
| `errors[]` | `{ field, message }` | só em 400 de validação; vira `validationErrors` do `Form` (FR-016) |

Mapeamento na UI: 401 → renovar a sessão uma vez e depois ir ao login; 403 → página ou aviso de acesso negado; 404 → "não encontrado"; 409 → `detail` junto ao botão da ação; 5xx ou rede → estado de erro com "tentar de novo".
