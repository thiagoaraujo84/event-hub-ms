# Implementation Plan: Interface web C — pagamento e cancelamento pelo participante (S14)

**Branch**: `feature/010-participant-payment-cancel-ui` | **Date**: 2026-11-14 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/010-participant-payment-cancel-ui/spec.md`

## Summary

Terceira fatia da interface web (RI01, T35). Ela fecha a jornada do participante sobre o backend que já existe (S3, S4):

- **Inscrição paga pela interface:** atividade paga segue a mesma árvore de ações da gratuita, e o diálogo de confirmação mostra o preço e o aviso de reserva com prazo. O desfecho `PENDING_PAYMENT` exibe o prazo (`expiresAt` de Inscrições) e, quando Pagamentos tiver o link, "Pagar fatura" em nova aba. Antes disso, aparece "Gerando cobrança…".
- **Confirmação só pelo backend:** enquanto houver inscrição `PENDING_PAYMENT` ou `WAITLISTED` na tela, a interface consulta Inscrições (e, para as pendentes, Pagamentos) a cada 3 s. Assim mostra "Confirmada", "Expirada", "Pagamento recusado" ou a promoção sem recarregar a página.
- **Cancelamento** em "Minhas inscrições" e na página do evento, para `CONFIRMED`, `PENDING_PAYMENT` e `WAITLISTED` antes do início da atividade. A confirmação diz o efeito (vaga liberada, saída da fila, sem estorno, fatura sem valor), as recusas têm mensagens próprias e a disponibilidade é atualizada.
- **Página de fatura no stub do Asaas** (clarificação 1, FR-021a): `GET /i/{id}` com "Pagar" e `POST /i/{id}/pay`, que reusa o `pay()` existente. O link passa a usar `STUB_PUBLIC_URL`.

Nenhum contrato HTTP de serviço muda: a UI passa a consumir também `payments.openapi.yaml`, com tipos gerados. O aceite do T35 roda no Playwright contra o stack real, com o pagamento feito no navegador, na página do stub.

## Technical Context

**Language/Version**: TypeScript 5.x, Node.js 24 LTS e Next.js 16.4 (exportação estática) no frontend; Java 25 no `asaas-stub` (JDK `HttpServer`, sem framework), conforme o ADR-012.

**Primary Dependencies**: as da S13, sem dependência nova: React 19, HeroUI v3 (`AlertDialog`, `Button`, `Link`, `Chip`, `Card`), `oidc-client-ts` + `react-oidc-context`, `openapi-typescript`, MSW 2.x (desenvolvimento e teste). No stub, só o JDK e o Jackson, que ele já usa.

**Storage**: N/A. Os dados ficam na memória da tela e a sessão OIDC em `sessionStorage`. O stub guarda o estado em memória, como hoje.

**Testing**: Vitest + Testing Library + MSW com timers falsos (`paymentView`, `usePolling`, `CancelDialog`, `RegisterDialog` com preço, recusas do cancelamento); Vitest + Ajv (dublê contra os três contratos); JUnit no `AsaasStubTest` (página de fatura, pagamento pelo formulário, fatura removida, `STUB_PUBLIC_URL`); Playwright `integrated` (`t35.spec.ts` como aceite e `cancel-waitlist.spec.ts`), com validação de contrato das respostas reais.

**Target Platform**: navegadores atuais (Chromium nos testes); contêineres `frontend` e `asaas-stub` do Compose.

**Project Type**: aplicação web (frontend) mais infraestrutura de teste (stub).

**Performance Goals**: mudança de estado no backend visível na tela em até 30 s (FR-009, SC-003), com consulta a cada 3 s; inscrição paga até a página do provedor em menos de 1 min (SC-004).

**Constraints**: nenhuma chamada fora dos contratos; o link da fatura vem só de Pagamentos; nenhuma regra de confirmação, expiração ou cancelamento no cliente (FR-022); consulta periódica só com pendência e com a aba visível; dublê fora do build; layout utilizável em 360 px; a página do stub sem script nem dependência.

**Scale/Scope**: 2 telas alteradas (`/event`, `/registrations`), 2 operações HTTP novas de 2 contratos, 2 rotas novas no stub, 2 testes de ponta a ponta novos e 1 alterado (T34).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Verificação | Status |
|---|---|---|
| I. Documentação normativa | Sem mudança de comportamento de serviço. O PR atualiza o PRD §9.1 (a UI consome Pagamentos), o §15 (T35 e S14 em RI01, RF05–RF07, RN02 e RN04) e o §16.3 (página de fatura do stub), além do README e do CLAUDE.md. ADR e C4 não mudam (R9). | ✅ planejado |
| II. Propriedade de dados | O link vem de Pagamentos e o estado de Inscrições, compostos no cliente. Não há HTTP entre serviços nem campo de pagamento em Inscrições (R1). | ✅ |
| III. Comunicação e idempotência | Nenhum evento novo. A inscrição paga reusa a chave por intenção (R3 da S13), e o cancelamento é idempotente no backend (200 em `CANCELLED`). | ✅ |
| IV. Invariantes | "Confirmada" só aparece com `CONFIRMED` de Inscrições. A página do stub entrega o mesmo webhook autenticado que o Asaas, e Pagamentos confere a cobrança antes de aprovar (ADR-005); criar a cobrança nunca confirma. | ✅ |
| V. Testes e evidências | Test-first para `paymentView`, `usePolling`, `CancelDialog` e as rotas novas do stub. O T35 usa o stub do Asaas (constituição: pagamento automatizado com stub), no stack real e sem dublê de serviço. | ✅ |
| VI. Segurança e privacidade | Token só no `Authorization`. Pagamentos só devolve o pagamento do dono (404 para alheio). O link abre com `noopener noreferrer`, e a página do stub não mostra dado pessoal (valor, vencimento, id). Sem segredo novo: `STUB_PUBLIC_URL` não é segredo. | ✅ |
| Restrições técnicas | Somente stub ou Asaas Sandbox, nunca Produção. HeroUI v3, sem APIs da v2. Nenhuma dependência nova. | ✅ |
| Fluxo de trabalho | Fatia vertical (S14), branch `feature/010-…` a partir de `develop`, PR para `develop`. | ✅ |
| Complexidade | Nenhum componente novo; o stub ganha duas rotas. | ✅ |

**Re-check pós-design (Fase 1):** sem violações. Pontos de atenção:

- A S5 (PR #35) sobe as versões dos contratos de Pagamentos e de Inscrições. Quem fizer o merge por último regenera os tipos (R1).
- O T34 muda num passo, porque a atividade paga ganha ação (R2).

## Project Structure

### Documentation (this feature)

```text
specs/010-participant-payment-cancel-ui/
├── plan.md              # este arquivo
├── research.md          # Fase 0: decisões R1–R9
├── data-model.md        # Fase 1: representações, visões e textos
├── quickstart.md        # Fase 1: verificações locais, stub, aceite T35, API
├── contracts/
│   └── ui-routes.md     # operações usadas, textos estáveis e página de fatura do stub
├── checklists/
│   └── requirements.md
└── tasks.md             # Fase 2 (/speckit-tasks)
```

### Source Code (repository root)

```text
frontend/
├── package.json                      # gen:types gera também payments.schema.d.ts
├── scripts/check-types.mjs           # confere core, registrations e payments
├── src/
│   ├── api/
│   │   ├── api-fetch.ts              # Paths inclui PaymentsPaths
│   │   ├── registrations.ts          # + cancelRegistration
│   │   ├── payments.ts               # NOVO: PAYMENTS_ROUTES + getRegistrationPayment
│   │   ├── payments.schema.d.ts      # NOVO (gerado)
│   │   ├── types.ts                  # + Payment, PaymentStatus
│   │   └── use-api.ts                # devolve { core, registrations, payments }
│   ├── components/
│   │   ├── ActivityCard.tsx          # ação em atividade paga; estado + pagamento + cancelar
│   │   ├── EventActivities.tsx       # polling; recarrega disponibilidade após mudança
│   │   ├── MyRegistrations.tsx       # pagamento, cancelar, polling
│   │   ├── RegisterDialog.tsx        # preço e aviso de reserva (FR-002)
│   │   ├── CancelDialog.tsx          # NOVO: efeito por situação, recusas (R5)
│   │   └── PaymentInfo.tsx           # NOVO: prazo, "Gerando cobrança…", link (R3)
│   └── lib/
│       ├── participation.ts          # sem o ramo `paid`; + `paid: boolean` (R2)
│       ├── payment.ts                # NOVO: paymentView (R3)
│       ├── cancellation.ts           # NOVO: canCancel, texto do efeito (R5)
│       ├── use-polling.ts            # NOVO (R4)
│       └── registration-errors.ts    # + recusas do cancelamento
├── mocks/                            # + cancel, payment, controle de aprovação (R8)
└── tests/
    ├── unit/                         # + payment, cancellation, use-polling, cancel-dialog, payment-info
    ├── contract/                     # + payments-contract.test.ts; dublê de cancel
    └── e2e/
        ├── support.ts                # + roteamento /registrations/*/payment → Pagamentos
        ├── t34.spec.ts               # passo da atividade paga ajustado (R2)
        ├── t35.spec.ts               # NOVO (só `integrated`)
        └── cancel-waitlist.spec.ts   # NOVO (só `integrated`; US3 fila e US4)

asaas-stub/src/main/java/eventhub/asaasstub/   # GET /i/{id}, POST /i/{id}/pay, STUB_PUBLIC_URL
asaas-stub/src/test/java/eventhub/asaasstub/AsaasStubTest.java
docker-compose.yml                    # asaas-stub: STUB_PUBLIC_URL
docs/PRD.md                           # §9.1, §15, §16.3
README.md, CLAUDE.md
```

**Structure Decision**: o grosso fica no projeto `frontend/` existente; o `asaas-stub/` ganha a página de fatura e o Compose, uma variável. Nenhum serviço de backend, contrato público, migração ou realm muda. O Gateway já roteia `/api/registrations/*/payment` para Pagamentos e `/api/registrations/*/cancel` para Inscrições.

## Riscos e mitigação

| Risco | Mitigação |
|---|---|
| A Saga (Outbox → broker → Pagamentos → Asaas → webhook) é lenta e deixa o T35 instável | Esperas de até 30 s nas asserções, o mesmo limite do quickstart da S4, e consulta a cada 3 s na UI. O critério SC-001 exige 3 execuções verdes seguidas a partir de `down -v`. |
| O link do stub aponta para uma porta que o navegador não alcança | `STUB_PUBLIC_URL` no Compose, derivada de `ASAAS_STUB_PORT` (R6). |
| Merge com a S5 (PR #35) em contratos e no `docker-compose.yml` | Mudanças compatíveis; regenerar os tipos e resolver conflito de linhas no Compose. A UI não depende de `reason`. |
| A consulta periódica sobrecarrega o backend ou vaza entre telas | Só com pendência e com a aba visível, para ao desmontar; testada com timers falsos (R4). |
| A suíte da S12/S13 quebra com a ação nova na atividade paga | T34 ajustado (R2); rodar toda a suíte `integrated` no aceite. |

## Complexity Tracking

Sem violações a justificar.
