# Implementation Plan: Recusa, expiração, provedor fora e pagamento tardio (S5)

**Branch**: `feature/008-payment-failures-expiration` | **Date**: 2026-11-13 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/008-payment-failures-expiration/spec.md`

## Summary

A S5 fecha os desfechos negativos da Saga da inscrição paga (ADR-005), sobre o código da S4, sem serviço nem dependência nova.

- **Inscrições**
  - Job de expiração (research R1): `PENDING_PAYMENT` vencida → `EXPIRED`, com vaga liberada, promoção e `registration.expired.v1` na mesma transação, uma inscrição por transação.
  - Consumo de `payment.rejected.v1` (R3): → `PAYMENT_REJECTED`, com vaga liberada e promoção.
  - A promoção passa a gravar o `correlationId` da causa (R2).
- **Pagamentos**
  - Webhooks de vencimento e recusa (R4): consulta a cobrança no Asaas, remove-a e grava `payment.rejected.v1` na mesma transação. `PAYMENT_DELETED` não tem efeito.
  - Aprovação tardia a partir de `CANCELLED`, `REJECTED` e `EXPIRED` (R4).
  - Esgotamento das tentativas → `FAILED` + `PROVIDER_UNAVAILABLE`, sem DLQ (R5, R6). Cadastro incompleto → `FAILED` + `PROFILE_INCOMPLETE`, sem retry (R5).
  - Consumo de `registration.expired.v1` igual ao cancelamento (R7).
  - `reason` na consulta (R8).
- **`common/`:** `ConsumerRetry.lastAttempt` (R6).
- **Stub:** disparo de eventos arbitrários do webhook (R9).

Contratos já escritos: `registration.expired.v1.json` e `payment.rejected.v1.json` (novos), `payments.openapi.yaml` v0.2.0 ([contracts/README.md](contracts/README.md)).

**Ajustes ao spec feitos nesta fase** (já aplicados em `spec.md`):
- **FR-009:** a remoção da cobrança é feita na mesma transação do webhook; se falhar, a resposta é 502 e nada fica persistido (R4).
- **FR-012 a FR-014:** a classificação das falhas. Indisponibilidade são falha de conexão, tempo esgotado, 5xx e 429. O cadastro exige só nome e CPF/CNPJ (o endereço é opcional, como diz o RF07). Os demais 4xx continuam no retry e na DLQ (R5).

## Technical Context

**Language/Version**: Java 25 (ADR-012).

**Primary Dependencies**:
- As da S4: Spring Boot 4.1.x MVC, `JdbcClient`, Spring AMQP, Flyway, `RestClient`, `oauth2-client` em Pagamentos e o módulo `common/`.
- Nenhuma nova. O agendamento já está habilitado por `OutboxConfig` (`@EnableScheduling`).

**Storage**:
- PostgreSQL 17:
  - `registrations` `V5__expiration.sql`: índice parcial de `expires_at` em `PENDING_PAYMENT`.
  - `payments` `V2__failures.sql`: `failure_reason`, `charge_removed_at` e os resultados novos de `webhook_event`.
  - Detalhes em [data-model.md](data-model.md).
- RabbitMQ: só ligações novas, sem fila nova.
  - `registrations.core` recebe `payments.events:payment.rejected.v1`.
  - `payments.registrations` recebe `registrations.events:registration.expired.v1`.
  - As permissões de `provision.sh` já cobrem as duas.

**Testing**:
- JUnit 5 e Testcontainers (PostgreSQL, RabbitMQ e Keycloak reais), Awaitility e validadores de JSON Schema e OpenAPI, como na S4.
- Stub do Asaas por HTTP real, com falhas injetadas.
- Relógio fixo para prazo, expiração e `dueDate`.
- Captura de log JSON para T32.
- Keycloak fora por URL apontando para porta fechada ou para atraso no stub (R10).

**Target Platform**: contêineres Linux no Docker Compose local.

**Project Type**: microsserviços web (Java) com contratos compartilhados.

**Performance Goals**: convergência, não vazão. Expiração em até 60 s depois de `expiresAt` (SC-001), recusa refletida em até 30 s (SC-002) e `FAILED` em cerca de 2,6 min com os atrasos padrão (R6).

**Constraints**:
- Nunca confirmar depois de `EXPIRED`/`CANCELLED`/`PAYMENT_REJECTED` (constituição IV).
- Nunca `REJECTED`/`EXPIRED` com a cobrança pagável (FR-009).
- Toda liberação de vaga na transação da mudança de estado, com a atividade bloqueada antes da inscrição (ADR-007).
- Nenhum dado pessoal nos logs dos caminhos de falha.
- Nenhum Asaas real nos testes.

**Scale/Scope**: protótipo; um consumidor em Pagamentos; job com lote de 100 a cada 10 s.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Como a S5 atende | Situação |
|---|---|---|
| I. Especificação primeiro | PRD §8.2 ganha `REJECTED`/`EXPIRED` → `APPROVED` e a remoção da cobrança nesses estados; §8.4 sem a nota "da S5"; matriz e §12.1; ADR-003 (destino `FAILED` em vez da DLQ para a criação da cobrança) e ADR-005 (nota de validação). Tudo no mesmo PR | OK |
| II. Propriedade de dados | Inscrições só sabe da recusa por `payment.rejected.v1`; Pagamentos só sabe da expiração por `registration.expired.v1`; nenhuma leitura cruzada | OK |
| III. Assíncrono, idempotente, confiável | Eventos novos pela outbox dos dois lados; consumo com deduplicação por `messageId`; o `FAILED` marca a mensagem como processada na mesma transação; o webhook deduplica pelo `id` do evento | OK |
| IV. Invariantes de consistência | Liberação de vaga e promoção na transação de `EXPIRED`/`PAYMENT_REJECTED`; transições só a partir de `PENDING_PAYMENT`; `APPROVED` definitivo; a aprovação tardia não confirma | OK |
| V. Testes e evidências | T06, T07, T17, T22, T23, T31, T32 e T08 estendido, test-first, com infraestrutura real e stub por HTTP, sem testar mocks | OK |
| VI. Segurança, privacidade, observabilidade | Exceções de falha só com status e código; cadastro incompleto sem dados no log; `correlationId` persistido usado no job e no webhook | OK |
| Restrições técnicas | Stack do ADR-012 sem acréscimo; migrações roll-forward (V5, V2); Sandbox só na demonstração | OK |
| Fatia vertical | Uma spec atravessando Inscrições, Pagamentos, `common/` e o stub | OK |
| Simplicidade | Job com `@Scheduled` existente, sem ShedLock (R1); remoção síncrona sem estado pendente (R4); retry por filas TTL reaproveitado, só troca o destino final (R6); expiração em Pagamentos reaproveita o cancelamento (R7) | OK |

**Pós-design (Phase 1)**: os itens se mantêm. Não há violação a justificar.

## Project Structure

### Documentation (this feature)

```text
specs/008-payment-failures-expiration/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/README.md      # índice; os contratos ficam em /contracts
├── checklists/requirements.md, api.md
└── tasks.md                 # /speckit-tasks
```

### Source Code (repository root)

```text
contracts/
├── events/registration.expired.v1.json, payment.rejected.v1.json   # novos (escritos no plan)
└── http/payments.openapi.yaml                                      # v0.2.0
common/src/main/java/eventhub/common/messaging/ConsumerRetry.java   # + lastAttempt(Message) (R6)
registrations/src/main/
├── java/eventhub/registrations/
│   ├── registration/ExpirationJob.java        # novo (R1)
│   ├── registration/PaymentResults.java       # + reject (R3)
│   ├── registration/RegistrationRepository.java # markCancelled -> markStatus; seleção das vencidas
│   ├── registration/RegistrationService.java  # cancel usa markStatus
│   ├── waitlist/WaitlistPromotion.java        # grava correlation_id da causa (R2)
│   └── replica/CoreEventsListener.java        # + payment.rejected.v1
└── resources/application.yml (ligação nova, expiration-interval/-batch), db/migration/V5__expiration.sql
payments/src/main/
├── java/eventhub/payments/
│   ├── payment/ChargeFailure.java             # novo: FAILED + payment.rejected.v1 (R6)
│   ├── payment/ProviderUnavailableException.java, ProfileIncompleteException.java  # novas (R5)
│   ├── payment/ChargeCreation.java, AsaasCustomers.java  # validação de nome/CPF, classificação das falhas
│   ├── payment/PaymentRepository.java         # markFailed(status, reason); failure_reason no Payment
│   ├── payment/PaymentCancellation.java       # remoção recusada com cobrança paga -> charge_already_paid; grava charge_removed_at (R7)
│   ├── payment/PaymentController.java         # reason; link só sem charge_removed_at (R8)
│   ├── asaas/AsaasClient.java                 # 5xx/429/IO -> ProviderUnavailable; 400 em /customers -> ProfileIncomplete
│   ├── profile/PayerProfiles.java             # 404 -> ProfileIncomplete; IO/5xx/token -> ProviderUnavailable
│   ├── webhook/WebhookProcessing.java         # vencimento, recusa, remoção, aprovação tardia (R4)
│   ├── webhook/AsaasWebhookController.java    # payment.id obrigatório também em vencimento e recusa
│   └── messaging/RegistrationEventsListener.java # registration.expired.v1; desvio de falha para ChargeFailure (R6, R7)
└── resources/application.yml (ligação nova), db/migration/V2__failures.sql
asaas-stub/src/main/java/eventhub/asaasstub/AsaasStub.java  # deliverEvent + POST /__stub/payments/{id}/events/{type} (R9)
scripts/s5-smoke.sh                                         # novo (quickstart, passo 3)
```

**Structure Decision**: tudo cabe nos pacotes existentes, por agregado e por mecanismo, como na S4. O job fica em `registration/` porque muda o estado da inscrição. As exceções de falha ficam em `payment/`, ao lado de quem decide o `FAILED`.

## Ordem de implementação (test-first, constituição V)

1. **Contratos e migrações:** testes de contrato dos dois eventos novos e do OpenAPI v0.2.0, e testes de schema de V5 e V2. Depois as migrações.
2. **`common/`:** teste de `lastAttempt` com a contagem de `x-attempt`. Depois a implementação.
3. **Inscrições, expiração (US1, T07):** testes vermelhos com relógio fixo:
   - expira e libera;
   - promove, ou não promove com a janela fechada paga;
   - não expira o que mudou de estado;
   - duas execuções simultâneas;
   - falha numa inscrição não para o lote;
   - `correlationId` (T32), inclusive na promovida (R2).
   Depois R1 e R2.
4. **Inscrições, recusa (US2, lado Inscrições):** testes publicando `payment.rejected.v1` em `payments.events` (`PENDING_PAYMENT`, já terminal, repetida, desconhecida, depois do prazo). Depois R3.
5. **Pagamentos, webhooks (US2 e US4, T06, T23):**
   - testes vermelhos de vencimento e recusa: aplicados; com a cobrança paga no stub (`NOT_APPLIED`); com 404; com falha na consulta e na remoção (502, nada persistido); repetidos; fora de `CHARGE_CREATED`;
   - `PAYMENT_DELETED`;
   - aprovação tardia a partir dos três estados.
   Depois R4.
6. **Pagamentos, falhas na criação (US3, T17):**
   - recuperação antes do fim (uma cobrança, inclusive com `failNextAfterEffect`);
   - esgotamento (`FAILED`, nada na DLQ) e Keycloak fora (R10);
   - cadastro sem CPF, usuário inexistente e 400 em `/customers` (`PROFILE_INCOMPLETE` na primeira tentativa);
   - erro 401 do provedor (continua indo à DLQ);
   - cancelamento durante as tentativas (FR-015).
   Depois R5 e R6.
7. **Pagamentos, expiração (T31):** os casos do cancelamento da S4 com `registration.expired.v1`, mais a remoção recusada com a cobrança paga (`charge_already_paid`, sem DLQ) para `registration.expired.v1` e `registration.cancelled.v1`. Isso muda a S4: um teste da S4 que espere DLQ nesse caso passa a esperar `charge_already_paid`. Depois R7.
8. **Consulta com `reason` (R8):** testes de contrato e de estado. Depois a implementação.
9. **Prazo (US5, T22):** testes dedicados nos dois serviços. A implementação já existe, então devem passar de primeira; se algum falhar, é bug a corrigir.
10. **Transversais:** T08 estendido (concorrência com expiração e recusa); busca de dados pessoais e segredos nos logs dos caminhos de falha (T21).
11. **Stub, smoke e documentação:** `deliverEvent` com o próprio teste; `s5-smoke.sh`; documentos (abaixo).

Os passos 1 e 2 vêm primeiro. Depois, Inscrições (3, 4) e Pagamentos (5 a 8) só se encontram nos contratos e podem andar em paralelo; 9 a 11 vêm no fim.

## Documentação no mesmo PR (PRD §15, constituição I)

- **PRD:**
  - §8.2: `REJECTED`/`EXPIRED` → `APPROVED` (aprovação tardia); remoção da cobrança ao ir a `REJECTED`/`EXPIRED`; consulta ao provedor antes de aplicar vencimento ou recusa; a classificação do `FAILED`; remoção recusada com a cobrança paga (`charge_already_paid`); sem link da fatura na aprovação tardia.
  - §8.4: tirar a nota "da S5" e ajustar o item 9 (o pagamento tardio também a partir de `REJECTED`/`EXPIRED`).
  - RF07: estado e critérios (`reason` na consulta; endereço opcional já está lá).
  - §12.1 e §15: coluna "Spec" de RF07, RN02, RN03, RN08, RQ04, RQ06 e de T06, T07, T17, T22, T23, T31, T32.
- **ADR:**
  - ADR-003: a fila `payments.registrations` também recebe `registration.expired.v1`, e `registrations.core` também recebe `payment.rejected.v1`; na criação da cobrança, o esgotamento por indisponibilidade vira `FAILED`, não DLQ.
  - ADR-005: nota de validação (T06, T07, T17, T23, T31 na S5) e as transições tardias.
  - ADR-006 já descreve o `correlationId` do job; só a nota da promovida (R2).
- **Diagrama C4:** sem mudança de contêiner. Conferir os rótulos de eventos entre Inscrições e Pagamentos (`payment.rejected`, `registration.expired`).
- **CLAUDE.md:** S5 implementada, `scripts/s5-smoke.sh`; em "Pontos que só aparecem lendo vários documentos": o job de expiração, a remoção da cobrança no webhook de vencimento e recusa, e o `FAILED` no lugar da DLQ.

## Riscos

- **Cobrança órfã em `FAILED`** (tempo esgotado depois de o Asaas criar): sem identificador nem provedor disponível para remover. Risco aceito no spec; a aprovação dela chega como cobrança desconhecida (`webhook_unknown_charge`).
- **Recusa de cartão em cobrança `UNDEFINED`:** não confirmamos que o Asaas emite `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` no checkout. A conferência fica para a demonstração com o Sandbox.
- **Remoção síncrona no webhook:** com o Asaas lento, o webhook espera até o timeout (10 s) segurando a linha do pagamento, como a aprovação da S4 (R7 da S4).
- **Job num só nó:** sem trava distribuída. Execuções sobrepostas são seguras, mas fazem trabalho em dobro; nada a fazer no protótipo.
- **Smoke com o stub parado:** o stub perde o estado em memória ao reiniciar, então o passo de provedor fora fica por último.

## Complexity Tracking

Nenhuma violação da constituição a justificar.
