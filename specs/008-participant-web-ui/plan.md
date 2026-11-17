# Implementation Plan: Interface web B — jornada do participante (S13)

**Branch**: `feature/008-participant-web-ui` | **Date**: 2026-11-13 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/008-participant-web-ui/spec.md`

## Summary

Segunda fatia da interface web (RI01, T34): a jornada do participante sobre backend que já existe (S2, S3). As entregas:

- a página inicial autenticada vira a **programação**, com os eventos publicados e a seção recolhida "Encerradas";
- `/event?id=` mostra as atividades com preço, vagas e janela (composição de Núcleo + Inscrições no cliente, RF04), o estado da pessoa e as ações "Inscrever-se" e "Entrar na lista de espera" para atividades gratuitas, com chave de idempotência por intenção;
- `/registrations` ("Minhas inscrições") lista as inscrições da pessoa com rótulos em português para todos os estados do PRD §8.1.

Atividades pagas aparecem sem ação, porque a inscrição paga é da S14. Nenhum contrato HTTP muda: a UI passa a consumir `registrations.openapi.yaml` com tipos gerados, como já faz com o do Núcleo. O realm ganha `participant2@eventhub.local` para o T34, cujo aceite roda no Playwright contra o stack real.

## Technical Context

**Language/Version**: TypeScript 5.x; Node.js 24 LTS; Next.js 16.4 (exportação estática, ADR-010/ADR-012)

**Primary Dependencies**: as da S12, sem dependência nova: React 19, HeroUI v3 (`Accordion`, `Card`, `Chip`, `Modal`/`AlertDialog`, `Button`), `oidc-client-ts` + `react-oidc-context`, `openapi-typescript`, MSW 2.x (dev/teste)

**Storage**: N/A (dados na memória da tela; sessão OIDC em `sessionStorage`)

**Testing**: Vitest + Testing Library + MSW (função `participationView`, componentes, cliente HTTP); Vitest + Ajv (dublê vs. os dois contratos); Playwright `integrated` (T34, aceite) com validação de contrato das respostas reais

**Target Platform**: navegadores atuais (Chromium nos testes); contêiner `frontend` (Nginx) atrás do Nginx de entrada

**Project Type**: aplicação web (somente frontend), mais um usuário de seed no realm

**Performance Goals**: inscrição em menos de 1 min partindo da página inicial (SC-002); página do evento interativa em menos de 2 s localmente, com as disponibilidades buscadas em paralelo

**Constraints**: nenhuma chamada fora dos contratos; nenhum cabeçalho de identidade; nenhuma regra de reserva no cliente (FR-023); dublê fora do build; nenhum dado de outro participante; layout utilizável em 360 px

**Scale/Scope**: 3 rotas (1 alterada, 2 novas), 6 operações HTTP de 2 contratos, 1 usuário de seed novo

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Verificação | Status |
|---|---|---|
| I. Documentação normativa | Sem mudança de comportamento de backend. O PR atualiza o PRD §5.2 (usuário de seed `participant2@`), §9.1 (a UI consome também o contrato de Inscrições) e §15 (RF04, RF05 e RF06 ganham T34 e S13), e o README (lista de usuários de seed e menção ao aceite do T34). ADR e diagrama não mudam: Frontend → Nginx → Gateway já está no C4. | ✅ planejado |
| II. Propriedade de dados | A UI compõe Núcleo e Inscrições no cliente (RF04); nenhum serviço lê dado alheio, e não há HTTP entre serviços. | ✅ |
| III. Comunicação e idempotência | Nenhum evento novo. Cada inscrição leva `Idempotency-Key` por intenção, reutilizada nas novas tentativas (R3). | ✅ |
| IV. Invariantes | A reserva continua atômica em Inscrições. A UI só orienta, e toda recusa (409/422/404) é exibida e recarrega o estado (R9). | ✅ |
| V. Testes e evidências | Test-first para `participationView`, mapeamento de recusas e componentes. O T34 é aceito só no stack real (projeto `integrated`), e o dublê fica marcado como evidência de desenvolvimento. | ✅ |
| VI. Segurança e privacidade | Token só no `Authorization`. "Minhas inscrições" exige o papel `PARTICIPANT` na UI, e o backend filtra pelo `sub`. A disponibilidade só mostra contagens. O teste prova o isolamento com dois participantes (SC-006). O realm usa `${SEED_USER_PASSWORD}`. | ✅ |
| Restrições técnicas | Stack da S12 sem dependência nova; HeroUI v3 (sem APIs v2). | ✅ |
| Fluxo de trabalho | Fatia vertical (S13), branch `feature/008-…` a partir de `develop`, PR para `develop`. | ✅ |
| Complexidade | Nenhum componente novo. | ✅ |

**Re-check pós-design (Fase 1):** sem violações. Ponto de atenção operacional, não de constituição: o realm novo exige `down -v` em ambientes já criados, e isso está no quickstart.

## Project Structure

### Documentation (this feature)

```text
specs/008-participant-web-ui/
├── plan.md              # este arquivo
├── research.md          # Fase 0: decisões R1–R12
├── data-model.md        # Fase 1: representações, visões compostas e rótulos
├── quickstart.md        # Fase 1: verificações locais, dublê, aceite T34, API
├── contracts/
│   └── ui-routes.md     # operações usadas, rotas e textos estáveis do T34
├── checklists/
│   └── requirements.md
└── tasks.md             # Fase 2 (/speckit-tasks)
```

### Source Code (repository root)

```text
frontend/
├── package.json                      # gen:types gera os dois schemas
├── scripts/check-types.mjs           # confere core e registrations
├── src/
│   ├── app/
│   │   ├── page.tsx                  # sem sessão: boas-vindas; com sessão: <Programme/>
│   │   ├── event/page.tsx            # NOVO: /event?id=
│   │   └── registrations/page.tsx    # NOVO: /registrations (RequireRole PARTICIPANT)
│   ├── api/
│   │   ├── api-fetch.ts              # + query, + Idempotency-Key, caminhos dos dois contratos
│   │   ├── core.ts                   # + listPublishedEvents, listPublishedActivities
│   │   ├── registrations.ts          # NOVO: REGISTRATIONS_ROUTES + cliente
│   │   ├── registrations.schema.d.ts # NOVO (gerado)
│   │   ├── types.ts                  # + Availability, Registration, RegistrationStatus
│   │   └── use-api.ts                # devolve { core, registrations }
│   ├── components/
│   │   ├── Header.tsx                # + "Minhas inscrições" (PARTICIPANT)
│   │   ├── Programme.tsx             # NOVO: eventos ativos + "Encerradas"
│   │   ├── EventActivities.tsx       # NOVO: atividades do evento com disponibilidade
│   │   ├── ActivityCard.tsx          # NOVO: situação, estado e ação
│   │   ├── RegisterDialog.tsx        # NOVO: confirmação, chave por intenção, recusas
│   │   ├── MyRegistrations.tsx       # NOVO
│   │   └── RegistrationStatusChip.tsx# NOVO: rótulos do §8.1
│   └── lib/
│       ├── participation.ts          # NOVO: participationView (R4)
│       └── registration-errors.ts    # NOVO: Problem -> mensagem (R9)
├── mocks/                            # + handlers e estado de Inscrições (R12)
└── tests/
    ├── unit/                         # + participation, registration-errors, componentes novos
    ├── contract/                     # validator multi-contrato; dublê de Inscrições
    └── e2e/
        ├── support.ts                # + participant2; helper de API autenticada no navegador
        └── t34.spec.ts               # NOVO (só `integrated`)

infra/keycloak/eventhub-realm.json    # + participant2@eventhub.local (…0005)
docs/PRD.md                           # §5.2, §9.1, §15
```

**Structure Decision**: tudo no projeto `frontend/` existente, mais o seed do realm e a documentação. Nenhum serviço de backend muda. O roteamento do Gateway já envia `/api/registrations/**` e `/api/activities/*/availability` para Inscrições.

## Riscos e mitigação

| Risco | Mitigação |
|---|---|
| Atraso da réplica deixa o T34 instável | O teste espera a disponibilidade 200 pela API antes de abrir as telas (R11), e a UI mostra "em atualização" (R5). |
| A página inicial nova quebra os E2E da S12 | Rodar a suíte integrada inteira no aceite (quickstart §3). Os helpers da S12 só dependem do cabeçalho. |
| Ambientes antigos sem `participant2@` | `down -v` documentado no quickstart e no PR. |

## Complexity Tracking

Sem violações a justificar.
