# Implementation Plan: Cancelamento e lista de espera (S3)

**Branch**: `feature/004-cancel-waitlist` | **Date**: 2026-11-04 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/004-cancel-waitlist/spec.md`

## Summary

A S3 estende o serviço **Inscrições** (módulo `registrations/`, criado na S2) com cancelamento e lista de espera. Nenhum serviço novo, nenhuma dependência nova, nenhuma rota nova no Gateway. O serviço passa a entregar:

- `POST /api/registrations/{id}/cancel`: cancela a inscrição própria até `startsAt`, idempotente por estado (200 na repetição). `CONFIRMED` libera a vaga; `WAITLISTED` só sai da fila.
- Lista de espera em `POST /api/registrations`: sem vaga e com `waitlistEnabled`, a inscrição nasce `WAITLISTED` (201), sem ocupar vaga, ordenada por `waitlist_seq` (FIFO).
- Promoção do primeiro da fila **na mesma transação** que liberou a vaga (cancelamento) ou aumentou a capacidade (consumo de `activity.updated.v1`), publicando `registration.promoted.v1` e `registration.confirmed.v1`.
- Um único ponto de serialização por atividade, o bloqueio da linha de `activity_capacity`, que mantém o invariante "fila não vazia implica sem vaga livre" sob concorrência (research R1).
- Eventos novos `registration.cancelled.v1` e `registration.promoted.v1`, pela outbox da S2.

Contratos: OpenAPI `registrations.openapi.yaml` v0.2.0 (acréscimo compatível) e dois JSON Schemas novos; o schema de `registration.created.v1` e o enum de estados do OpenAPI já previam `WAITLISTED` (research R7).

## Technical Context

**Language/Version**: Java 25 (ADR-012)

**Primary Dependencies**: as da S2, sem nenhuma nova (Spring Boot 4.1.x web MVC com virtual threads, `oauth2-resource-server`, actuator, JDBC com `JdbcClient`, AMQP, Flyway).

**Storage**: PostgreSQL 17, banco `registrations`. Uma migração roll-forward, `V3__waitlist.sql` (coluna `waitlist_seq`, sequência, restrição e índice parcial; `data-model.md`). RabbitMQ 4.1: produz em `registrations.events`, consome `core.events` pela fila `registrations.core` (inalterada).

**Testing**:
- JUnit 5 e Testcontainers com PostgreSQL, RabbitMQ e Keycloak reais, tokens reais, como na S2; Awaitility, `networknt json-schema-validator` e `swagger-request-validator-core` já aprovados (ADR-012).
- Concorrência com participantes criados no Keycloak pela Admin API (`Participants`, S2); relógio fixo (`Clock`) para o prazo do cancelamento.

**Target Platform**: contêineres Linux no Docker Compose local.

**Project Type**: web service (microsserviço Java) com contratos compartilhados.

**Performance Goals**: nenhuma meta numérica (RQ02 é P2). O que a spec mede é correção sob concorrência (SC-002, SC-003), idempotência (SC-004) e convergência da promoção por aumento de capacidade em até 30 s (SC-005).

**Constraints**:
- A ocupação nunca supera a capacidade (RN01); toda mudança de vagas e de fila é decidida no banco, com a linha da atividade bloqueada (research R1).
- Fila não vazia nunca coexiste com vaga livre depois de um commit (FR-015, FR-018).
- Liberar vaga e promover acontecem na mesma transação da mudança de estado (constituição IV).
- Nenhum dado pessoal em logs, eventos ou banco; o participante é o `sub`.
- Inscrições não faz chamadas HTTP a outros serviços (constituição III).

**Scale/Scope**: protótipo; o teste de carga usa dezenas de requisições simultâneas por atividade. A linha quente por atividade (ADR-007) é aceita.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Como a S3 atende | Situação |
|---|---|---|
| I. Especificação primeiro | As decisões novas (promoção publica `promoted` e `confirmed`, `reason` `PARTICIPANT_REQUEST`, bloqueio da atividade como ponto de serialização, `cancellation-closed`) entram no PRD, no ADR-007 e na matriz no mesmo PR (ver "Documentação no mesmo PR") | OK |
| II. Propriedade de dados | Só o banco `registrations`, pelo usuário do serviço; nenhuma leitura de banco ou HTTP alheio | OK |
| III. Assíncrono, idempotente, confiável | Cancelamento idempotente por estado (bloqueio + estado terminal); `POST` continua idempotente por `Idempotency-Key` (replay mostra o estado atual, inclusive depois da promoção); promoção por evento herda a deduplicação por `messageId` e a regra de versão (R6); eventos novos pela outbox, na transação da mudança de estado | OK |
| IV. Invariantes de consistência | `reserved <= capacity` e `reserved` = ocupantes (I1, I4); fila não vazia implica sem vaga (I3, R1); liberação e promoção na mesma transação; só as transições do §8.1 existentes na S3 são oferecidas; capacidade efetiva recalculada a partir da pedida (I2) | OK |
| V. Testes e evidências | Test-first. T18, T27 (aumento), concorrência de fila e os transversais T11, T12, T15, T21, com PostgreSQL, RabbitMQ e Keycloak reais, sem testar só mocks (R10) | OK |
| VI. Segurança, privacidade, observabilidade | JWT validado no serviço, `PARTICIPANT` para cancelar, 404 para alheia, sem cabeçalho de identidade; logs JSON com `correlationId` e `registrationId` (inclusive o do promovido); nenhum campo novo com dado pessoal | OK |
| Restrições técnicas | Stack do ADR-012, sem biblioteca nova; migração roll-forward (`V3`, sem editar migração aplicada); Spring MVC com virtual threads | OK |
| Simplicidade | Sem tabela nova, sem módulo `common`, sem job, sem fila interna, sem posição da fila exposta, sem `not-cancellable` (S4). Uma classe nova (`WaitlistPromotion`), reutilizada pelo cancelamento e pela réplica | OK |

**Pós-design (Phase 1)**: os itens se mantêm. Não há violações a justificar. O ponto de verificação que fica como risco, não como violação, é a ordem de bloqueios (ver "Riscos").

## Project Structure

### Documentation (this feature)

```text
specs/004-cancel-waitlist/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/README.md      # índice; os contratos ficam em /contracts
├── checklists/requirements.md
└── tasks.md                 # /speckit-tasks
```

### Source Code (repository root)

```text
contracts/
├── http/registrations.openapi.yaml            # v0.2.0: + cancelRegistration, WAITLISTED, cancellation-closed
└── events/                                    # + registration.cancelled.v1, registration.promoted.v1
                                               #   (created.v1: só a descrição)
registrations/
└── src/
    ├── main/java/eventhub/registrations/
    │   ├── registration/    # RegistrationController (+ cancel), RegistrationService (create com fila; cancel),
    │   │                    #   RegistrationRepository (consultas novas), RegistrationStatus (já completo)
    │   ├── waitlist/        # WaitlistPromotion (novo): vagas livres, primeiros da fila, promoção e eventos
    │   ├── replica/         # ActivityReplica: chama WaitlistPromotion quando o upsert foi aplicado
    │   └── web/             # SecurityConfig (+ matcher do cancelamento), ProblemDetailHandler (sem mudança: já registra WARN para 401, 403 e 422)
    ├── main/resources/db/migration/V3__waitlist.sql
    └── test/java/eventhub/registrations/   # novos ITs de fila, cancelamento, promoção e concorrência
gateway/
└── src/test/java/eventhub/gateway/RoutingIT.java   # + caso do caminho .../cancel
scripts/s3-smoke.sh          # roteiro do quickstart
CLAUDE.md                    # S3 implementada
```

**Structure Decision**: o mesmo módulo, com um pacote novo por mecanismo (`waitlist/`), como a S2 organizou por agregado e mecanismo. O Gateway, o Nginx, o Compose, o `.env.example` e `check-secrets.sh` não mudam.

## Ordem de implementação (test-first, constituição V)

1. **Contratos e testes de contrato:** schemas e OpenAPI já escritos; estender o `OutboxEnvelopeContractIT` aos eventos novos (o `ContractValidators.assertValidEvent` já lê o schema pelo nome do tipo em `contracts/events/`, então não muda).
2. **Cancelamento (US1, US2):** testes de cancelar `CONFIRMED` e `WAITLISTED`, repetição, prazo com relógio fixo, dono, papéis e 404; depois o endpoint, o `SecurityConfig` e o serviço (R5), ainda sem promoção.
3. **Migração e fila (US3):** `V3__waitlist.sql`; testes vermelhos de entrada na fila (201 `WAITLISTED`, 409 sem fila, precedência, replay), depois a mudança em `RegistrationService.create` (R4). A fila só depende da Fundação e pode andar em paralelo com o cancelamento; as tarefas seguem a prioridade do spec (cancelamento P1 antes da fila P2).
4. **Promoção por cancelamento (US4, T18):** testes de FIFO, ocupação e eventos; depois `WaitlistPromotion` e a chamada no cancelamento (R3).
5. **Aumento de capacidade (US5, T27):** testes de `min(N, K)`, lista vazia, reentrega e redução + cancelamento; depois a chamada em `ActivityReplica` (R6).
6. **Concorrência de fila:** o teste de criações e cancelamentos em paralelo com o invariante conferido por rodada, antes de afinar a ordem dos bloqueios (R1, R10).
7. **Confiabilidade e segurança (US6):** correlação nos logs, formas de recusa (401, 403, 404, cabeçalho forjado), outbox dos eventos novos após reinício e nack.
8. **Integração:** `RoutingIT`, `s3-smoke.sh`, `check-secrets.sh`, documentação.

## Documentação no mesmo PR (PRD §15, constituição I)

- **PRD**
  - §8.5, passo 3: a promoção publica `registration.promoted.v1` e `registration.confirmed.v1`.
  - §9: linha de `registration.promoted.v1` com a nota de que, para `CONFIRMED`, vem seguida de `registration.confirmed.v1`; `registration.cancelled.v1` com `reason` (`PARTICIPANT_REQUEST` ou `ACTIVITY_CANCELLED`).
  - §12.1 e §15: conferir a linha da S3 e a coluna "Spec" de RF05, RF06, RN04, T18 e T27 (o PRD já os atribui à S3).
- **ADR**
  - ADR-007: o bloqueio da linha da atividade como ponto de serialização da fila, `waitlist_seq`, o recálculo da capacidade efetiva na liberação e a regra "fila não vazia implica sem vaga livre".
  - ADR-008: sem mudança (o `aggregateVersion` por inscrição já é a regra).
  - ADR-012: sem mudança (nenhuma biblioteca nova).
- **Diagrama C4**: conferir Inscrições ↔ RabbitMQ para `registration.cancelled` e `registration.promoted`. Sem outra mudança esperada.
- **CLAUDE.md**: S3 implementada, `scripts/s3-smoke.sh` e a regra do bloqueio da atividade em "Pontos que só aparecem lendo vários documentos".
- **Contratos da S2** (`specs/003-.../contracts/README.md`): sem mudança; o da S3 aponta para o OpenAPI v0.2.0.

## Riscos

- **Ordem de bloqueios e deadlock (R1):** a análise em papel diz que não há ciclo (atividade primeiro, depois as inscrições; `FOR NO KEY UPDATE`, não `FOR UPDATE`). O teste de concorrência de fila e o de cancelar e reinscrever em paralelo provam. Se algum falhar, o remédio é bloquear a atividade no início da criação.
- **Fila criada antes de a atividade virar paga (R8):** a S3 promove a `CONFIRMED`; a S4 decide o caso pago. Sem cenário na S3, porque a criação paga é recusada.
- **Linha quente por atividade:** o custo conhecido do ADR-007, agora também para cancelamentos (`ponytail:` já no código da S2).
- **Sem limite de taxa:** entrar e sair da fila repetidamente é possível (risco aceito do protótipo, herdado da S2).
- **Atrito de contrato:** `registration.promoted.v1` com `status` `PENDING_PAYMENT` e `registration.cancelled.v1` com `ACTIVITY_CANCELLED` entram no schema antes de serem produzidos (S4 e S7), porque o PRD já os fixa; um enum fechado que ganhasse valor depois quebraria consumidores estritos.
- **Documentação a conferir:** o PRD hoje só cita `promoted` na promoção (§8.5, §9); a divergência com a clarificação de 2026-11-04 se resolve neste PR.

## Complexity Tracking

Nenhuma violação da constituição a justificar.
