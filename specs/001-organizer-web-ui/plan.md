# Implementation Plan: Interface web A — login, logout e área do organizador (S12)

**Branch**: `feature/001-organizer-web-ui` | **Date**: 2026-10-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/001-organizer-web-ui/spec.md`

## Summary

Entregar a primeira fatia da interface web (RI01, T33):

- login e logout reais pelo Keycloak (Authorization Code + PKCE, cliente público `eventhub-web`) atrás do Nginx;
- área do organizador restrita ao papel `ORGANIZER`;
- telas para criar e publicar evento e atividade.

A aplicação é Next.js 16 em **exportação estática** (sem servidor Node: o ADR-010 fica garantido por construção), com HeroUI v3 e `oidc-client-ts`. Ela roda em um contêiner `frontend` servido pelo Nginx em `/`.

Para não depender da S1:

- a spec publica o **contrato HTTP do Núcleo** em `contracts/http/core.openapi.yaml` (OpenAPI 3.1, erros RFC 9457);
- a UI é desenvolvida contra um **dublê MSW** que segue esse contrato;
- o T33 de **aceite** roda no Playwright contra o stack real, sem dublê, assim que a S1 entregar o Gateway e o Núcleo.

O realm ganha ids fixos para os usuários de seed, para que o seed de organização da S1 vincule o organizador.

## Technical Context

**Language/Version**: TypeScript 5.x; Node.js 24 LTS (build e testes); Next.js 16.x (ADR-012)

**Primary Dependencies**: React 19; HeroUI v3 (`@heroui/react`, `@heroui/styles`, 3.2.x) sobre Tailwind CSS v4 e React Aria; `oidc-client-ts` + `react-oidc-context`; `@internationalized/date`; MSW 2.x e `openapi-typescript` (só desenvolvimento e testes)

**Storage**: N/A (sem dados de domínio no cliente; a sessão OIDC fica em `sessionStorage`)

**Testing**: Vitest + Testing Library + MSW (componentes e `apiFetch`); Vitest + Ajv (contrato); Playwright em dois projetos, `mocked` (desenvolvimento) e `integrated` (T33, aceite)

**Target Platform**: navegadores atuais (Chromium no CI); contêiner `nginx:1.28-alpine` servindo os arquivos estáticos na porta 3000

**Project Type**: aplicação web (somente frontend), mais um contrato HTTP compartilhado com o backend da S1

**Performance Goals**: telas da área do organizador interativas em menos de 2 s no ambiente local; o fluxo criar e publicar evento e atividade em menos de 3 min para uma pessoa (SC-002)

**Constraints**: sem segredo no navegador; sem Route Handlers, NextAuth ou BFF; toda chamada via `/api/`; dublê ausente da imagem; nenhum dado pessoal em log; layout utilizável em 360 px de largura

**Scale/Scope**: 6 rotas, 8 operações HTTP, 3 usuários de seed

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Verificação | Status |
|---|---|---|
| I. Documentação normativa | O contrato HTTP e os estados `DRAFT`/`PUBLISHED`/`CANCELLED` são comportamento novo documentado. O PRD (RF02, RF03, §5.2, §15), o ADR-008 (contratos HTTP), o ADR-012 (Node 24) e o README são atualizados no mesmo PR (research R11). Os nomes de campos vêm do PRD §9. | ✅ planejado |
| II. Propriedade de dados | A UI não persiste dados de domínio e só lê o Núcleo via `/api/`; não há HTTP entre serviços. | ✅ |
| III. Eventos e contratos | Nenhum evento novo. A publicação dispara `event.published.v1` e `activity.published.v1`, já existentes no catálogo, pela outbox da S1. | ✅ |
| IV. Consistência e máquinas de estado | A máquina de publicação é explícita no contrato e no data-model; transições não listadas são recusadas (409). A UI não decide regras. | ✅ |
| V. Testes e evidências | Test-first para componentes e contrato. O T33 de aceite usa o stack real; o dublê fica marcado como evidência de desenvolvimento, não de aceite. | ✅ |
| VI. Segurança e privacidade | Cliente público com PKCE; nenhum segredo no repositório nem no bundle (SC-006); a UI exibe só a identificação da própria pessoa; o backend é a barreira real (401/403). | ✅ |
| Restrições técnicas | Next.js 16 (ADR-010, ADR-012); HeroUI v3 (CLAUDE.md); Nginx → `frontend:3000` (ADR-004, `infra/nginx/default.conf`). | ✅ |
| Fluxo de trabalho | Spec por fatia vertical (S12). A pasta `frontend/` nasce com o primeiro código. Gitflow com PR para `develop`. | ✅ |
| Complexidade | Nenhum serviço novo além do `frontend`, já previsto no ADR-010 e no diagrama. O Nginx dentro da imagem é detalhe de empacotamento, não um componente de arquitetura. | ✅ |

**Re-check pós-design (Fase 1):** sem violações. Dois pontos dependem de alinhamento com a S1 e não de exceção à constituição: a revisão do contrato e o seed da organização com o `sub` fixo. Ambos estão registrados como tarefas de integração.

## Project Structure

### Documentation (this feature)

```text
specs/001-organizer-web-ui/
├── plan.md              # este arquivo
├── research.md          # Fase 0: decisões R1–R11
├── data-model.md        # Fase 1: representações, estados e erros
├── quickstart.md        # Fase 1: roteiros de validação (dev, Compose, aceite, API)
├── contracts/
│   └── ui-routes.md     # rotas da UI, mapa para as operações HTTP e seletores do T33
├── checklists/
│   └── requirements.md
└── tasks.md             # Fase 2 (/speckit-tasks)
```

### Source Code (repository root)

```text
contracts/
└── http/
    └── core.openapi.yaml         # contrato do Núcleo usado pela UI (compartilhado com a S1)

frontend/
├── package.json / package-lock.json
├── next.config.ts                # output: 'export'
├── Dockerfile                    # node:24-alpine (build) -> nginx:1.28-alpine (porta 3000)
├── nginx.conf                    # fallback /rota -> /rota.html -> /index.html
├── .env.development              # NEXT_PUBLIC_API_MOCKING=enabled, NEXT_PUBLIC_OIDC_AUTHORITY
├── src/
│   ├── app/                      # App Router, todas as páginas 'use client'
│   │   ├── layout.tsx            # HeroUI + AuthProvider + MockProvider (condicional)
│   │   ├── page.tsx              # /
│   │   ├── forbidden/page.tsx
│   │   └── organizer/
│   │       ├── page.tsx
│   │       ├── event/page.tsx
│   │       ├── events/new/page.tsx
│   │       └── activities/new/page.tsx
│   ├── auth/                     # oidcConfig, RequireRole, useRoles
│   ├── api/                      # apiFetch, ProblemError, core.ts (8 operações), core.schema.d.ts (gerado do contrato)
│   ├── components/               # EventForm, ActivityForm, StatusChip, PublishButton, ErrorState
│   └── lib/                      # datas (fuso <-> RFC 3339), preço (vírgula <-> "0.00")
├── mocks/                        # MSW: handlers com estado + seed (ids do realm), browser.ts, node.ts
└── tests/
    ├── unit/                     # Vitest + Testing Library + MSW (node)
    ├── contract/                 # Ajv: respostas do dublê vs core.openapi.yaml
    └── e2e/
        ├── t33.spec.ts           # mesmo roteiro nos dois projetos
        └── playwright.config.ts  # projetos "mocked" (localhost:3000) e "integrated" (localhost:8080)

docker-compose.yml                # + serviço frontend (build ./frontend)
infra/keycloak/eventhub-realm.json# + ids fixos dos usuários de seed; + redirect/origin localhost:3000 (dev)
```

**Structure Decision**: um único projeto `frontend/` (Next.js), mais o contrato no nível do repositório em `contracts/http/`, ao lado do `contracts/events/` do ADR-008. Não há backend nesta spec: as rotas do contrato são implementadas pela S1 no Núcleo e no Gateway.

## Integração com a S1 (o que fica pendente e quem faz)

| Item | Responsável | Quando |
|---|---|---|
| Revisar e aceitar `contracts/http/core.openapi.yaml` | S1 + S12 | antes de a S1 implementar os controllers |
| Implementar as 8 operações e as rotas do Gateway (`/api/me/**`, `/api/organizations/**`, `/api/events/**`, `/api/activities/{id}/publish`) | S1 | implementação da S1 |
| Seed "Organização Demo" (`10000000-…-0001`) com o membro `00000000-…-0002` | S1 | implementação da S1 |
| Rodar `test:e2e:integrated` (T33) e corrigir divergências no mesmo PR | S12 | após o merge da S1 em `develop` |

Se o T33 integrado ainda não puder rodar quando o PR da S12 for aberto, o PR declara o T33 como **pendente de integração** e a issue #19 continua aberta até ele passar (constituição V: o dublê não vale como aceite).

## Complexity Tracking

Sem violações a justificar.
