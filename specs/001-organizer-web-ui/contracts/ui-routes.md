# Contratos da S12

## 1. HTTP do Núcleo (artefato compartilhado com a S1)

Fonte única: [`contracts/http/core.openapi.yaml`](../../../contracts/http/core.openapi.yaml), no nível do repositório e ao lado de `contracts/events/` (ADR-008). Não é duplicado aqui. As decisões de projeto estão em [research.md](../research.md) R5. Qualquer mudança passa por revisão de quem pegou a S1 (#8).

| Operação | Usada em |
|---|---|
| `GET /api/me/organizations` | `/organizer` |
| `GET /api/organizations/{id}/events` | `/organizer` |
| `POST /api/organizations/{id}/events` | `/organizer/events/new` |
| `GET /api/events/{id}` | `/organizer/event` |
| `POST /api/events/{id}/publish` | `/organizer/event` |
| `GET /api/events/{id}/activities` | `/organizer/event` |
| `POST /api/events/{id}/activities` | `/organizer/activities/new` |
| `POST /api/activities/{id}/publish` | `/organizer/event` |

Toda operação é exercitável por `curl` com um token do Keycloak (FR-019; ver [quickstart.md](../quickstart.md)).

## 2. Rotas da interface

A exportação é estática (R2), então os identificadores vão na query string.

| Rota | Acesso | Conteúdo |
|---|---|---|
| `/` | público | início; botão Entrar ou identificação + Sair; atalho "Área do organizador" só com `ORGANIZER` |
| `/organizer` | `ORGANIZER` | seletor de organização (se houver mais de uma), lista de eventos com status, botão "Novo evento"; aviso se não houver organização |
| `/organizer/events/new?organizationId=` | `ORGANIZER` | formulário de evento |
| `/organizer/event?id=` | `ORGANIZER` | detalhe do evento, botão Publicar (com confirmação), lista de atividades com status e Publicar, botão "Nova atividade" |
| `/organizer/activities/new?eventId=` | `ORGANIZER` | formulário de atividade |
| `/forbidden` | autenticado | acesso negado (sem papel, ou 403 do backend) |

Comportamento comum:

- Uma rota protegida acessada sem sessão inicia o login e volta à mesma URL (FR-005).
- O callback OIDC é tratado na própria rota de origem (`redirect_uri` = origem + `/`, com o `state` levando a URL de destino).
- Após o logout, a pessoa volta para `/`.

## 3. Seletores estáveis para os testes de ponta a ponta

As telas usam rótulos acessíveis (React Aria), e o Playwright localiza elementos por papel e nome (`getByRole('button', { name: 'Publicar' })`), não por classe CSS. Os textos visíveis abaixo são, portanto, parte do contrato do T33:

- Botões: "Entrar", "Sair", "Área do organizador", "Novo evento", "Nova atividade", "Salvar", "Publicar", "Confirmar publicação".
- Status: "Rascunho" (`DRAFT`), "Publicado" (`PUBLISHED`), "Cancelado" (`CANCELLED`).
- Página de acesso negado: título "Acesso negado".
