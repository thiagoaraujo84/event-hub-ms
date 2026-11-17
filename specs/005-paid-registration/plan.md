# Implementation Plan: Inscrição paga: cobrança e confirmação (S4)

**Branch**: `feature/005-paid-registration` | **Date**: 2026-11-04 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/005-paid-registration/spec.md`

## Summary

A S4 fecha a Saga da inscrição paga no caminho aprovado (ADR-005). Cria o serviço **Pagamentos** (módulo `payments/`, primeiro código dele), estende **Inscrições** e o **Gateway** e acrescenta um **stub do Asaas** (`asaas-stub/`) para testes e Compose.

- **Inscrições:** a paga deixa de ser recusada. Com vaga, nasce `PENDING_PAYMENT` com `expiresAt = min(agora + REGISTRATION_TTL, registrationClosesAt)` e grava `registration.created.v1` e `payment.requested.v1` na mesma transação (research R2). Consome `payment.approved.v1` e confirma dentro do prazo, ou registra `late_payment_ignored` (R5). Cancela `PENDING_PAYMENT` como `CONFIRMED` (R4). A promoção da fila ganha o ramo pago, que não promove a partir de `registrationClosesAt` (R3, clarify de 2026-11-04).
- **Pagamentos:** consome `payment.requested.v1`, lê o cadastro no Keycloak, garante um cliente por participante e cria a cobrança no provedor com a linha do pagamento bloqueada, o que serializa criação, cancelamento e webhook da mesma inscrição (R7). Expõe `GET /api/registrations/{id}/payment` e o webhook `POST /api/webhooks/asaas` (sem JWT, por token), que aprova e publica `payment.approved.v1` pela outbox própria (R9). Consome `registration.cancelled.v1` e cancela o pagamento, removendo a cobrança se ela existe (R8).
- **Gateway:** as duas rotas novas vão para Pagamentos, antes de `/api/registrations/**`; só o webhook dispensa JWT (R14).

Contratos já escritos: `registrations.openapi.yaml` v0.3.0, `payments.openapi.yaml` v0.1.0 (novo), `payment.requested.v1.json` e `payment.approved.v1.json` (novos), e descrições atualizadas de `registration.created`, `promoted` e `cancelled` ([contracts/README.md](contracts/README.md)).

**Decididas pela equipe em 2026-11-11:** `spring-boot-starter-oauth2-client` aprovado, com emenda ao ADR-012 (R10); a infraestrutura comum é extraída para o módulo `common/` dentro da S4, antes de Pagamentos (R1).

## Technical Context

**Language/Version**: Java 25 (ADR-012).

**Primary Dependencies**:
- As da S2 nos três módulos Java (Spring Boot 4.1.x web MVC com virtual threads, `oauth2-resource-server`, actuator, JDBC com `JdbcClient`, AMQP, Flyway); `RestClient` (já no starter web) para o Asaas e o Keycloak.
- **Nova, aprovada em 2026-11-11:** `spring-boot-starter-oauth2-client` (BOM do Boot) em Pagamentos, para o token de client credentials (R10); emenda ao ADR-012.
- Módulo Maven `common/` (outbox, web, messaging) usado por Núcleo, Inscrições e Pagamentos (R1).
- `asaas-stub`: JDK `HttpServer` e Jackson (já gerenciado pelo BOM), sem dependência nova.

**Storage**:
- PostgreSQL 17. `registrations`: migração `V4__paid_registration.sql` (coluna `expires_at`). `payments`: `V1__schema.sql` (`payment`, `asaas_customer`, `webhook_event`, `outbox`, `processed_events`). Ver [data-model.md](data-model.md).
- RabbitMQ 4.1: exchange nova `payments.events`; fila nova `payments.registrations` (com retry e DLQ); a fila `registrations.core` ganha a ligação `payments.events`/`payment.approved.v1` (R5, R6).

**Testing**:
- JUnit 5 e Testcontainers com PostgreSQL, RabbitMQ e Keycloak reais, tokens reais (S2); Awaitility, `json-schema-validator` e `swagger-request-validator-core` já aprovados.
- Pagamentos: Keycloak real com a service account `payments-service` do realm versionado; o stub do Asaas sobe no processo do teste e é acessado por HTTP real (R12); `Clock` fixo para o `dueDate` em São Paulo.
- Inscrições: relógio fixo para `expiresAt`, prazo da aprovação e janela fechada na promoção.

**Target Platform**: contêineres Linux no Docker Compose local.

**Project Type**: microsserviços web (Java) com contratos compartilhados.

**Performance Goals**: nenhuma meta numérica (RQ02 é P2). O spec mede correção (SC-001, SC-003, SC-004, SC-006, SC-007) e latência de convergência de 30 s para o link e para a confirmação (SC-002).

**Constraints**:
- Só pagamento aprovado por webhook autenticado confirma; criar cobrança nunca confirma (constituição IV).
- A ocupação nunca supera a capacidade e coincide com `PENDING_PAYMENT` + `CONFIRMED`; fila e vagas continuam decididas com a linha da atividade bloqueada (S3).
- Nenhuma cobrança pagável depois que Pagamentos consome o cancelamento (SC-006).
- Nome, CPF/CNPJ, endereço e e-mail fora de banco, logs e eventos (constituição VI).
- Serviços só se falam por RabbitMQ; Pagamentos chama HTTP só o Asaas e o Keycloak, que são externos (constituição III).
- Nunca o Asaas de produção; testes só com o stub (constituição, Restrições).

**Scale/Scope**: protótipo; dezenas de requisições simultâneas por atividade nos testes; um consumidor em Pagamentos.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Como a S4 atende | Situação |
|---|---|---|
| I. Especificação primeiro | Exceção da FR-013 no ADR-007 e no PRD; regra de versão de `payment.requested.v1` no ADR-008; oauth2-client e módulo `common/` no ADR-012, emendado antes do código (T002); diagrama e matriz no mesmo PR (ver "Documentação no mesmo PR") | OK |
| II. Propriedade de dados | Pagamentos com banco e usuário próprios (`payments`); Inscrições sabe do pagamento só por evento; nenhuma leitura cruzada | OK |
| III. Assíncrono, idempotente, confiável | `payment.requested`/`approved` pela outbox nos dois lados, com confirms; consumidores com deduplicação por `messageId`, retry e DLQ; idempotência natural por `registration_id` único, por `externalReference` no provedor e pelo `id` do evento no webhook | OK |
| IV. Invariantes de consistência | Confirmação só por `payment.approved.v1` dentro do prazo; reserva e liberação na transação da mudança de estado; I3 com a única exceção da clarificação antes de `startsAt`; `APPROVED` definitivo; transições fora do §8.1/§8.2 recusadas ou sem efeito | OK |
| V. Testes e evidências | Test-first; T03, T04, T05, T26 e os transversais tocados com infraestrutura real e stub por HTTP, sem testar mocks (R15) | OK |
| VI. Segurança, privacidade, observabilidade | JWT validado em Pagamentos; webhook por token em tempo constante; segredos por ambiente; cadastro só em memória; `correlationId` do pedido até o webhook e a confirmação | OK |
| Restrições técnicas | Stack do ADR-012; uma biblioteca nova do BOM do Spring (R10) e o módulo `common/` (R1), ambos com emenda ao ADR-012 antes do código; migrações roll-forward; Sandbox só na demonstração; guarda contra a URL de produção | OK |
| Fatia vertical | Uma spec atravessando Inscrições, Pagamentos e Gateway; a pasta `payments/` nasce com o primeiro código exigido | OK |
| Complexidade (novo serviço/componente exige ADR) | Pagamentos já está no ADR-001/005; o `asaas-stub` é ferramenta de teste e demonstração local, não componente da arquitetura (PRD §16.3 já o prevê) | OK |
| Simplicidade | Módulo `common/` extraído, removendo três cópias da infraestrutura (R1, justificado no ADR-012); sem fila nova em Inscrições (R5), sem estado de remoção pendente (R7), sem WireMock (R12), sem índice para a S5 | OK |

**Pós-design (Phase 1)**: os itens se mantêm. Não há violação a justificar. Ficam como riscos, não como violações, o bloqueio durante a chamada ao provedor (R7) e o consumidor único (R6).

## Project Structure

### Documentation (this feature)

```text
specs/005-paid-registration/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/README.md      # índice; os contratos ficam em /contracts
├── checklists/
└── tasks.md                 # /speckit-tasks
```

### Source Code (repository root)

```text
contracts/
├── http/registrations.openapi.yaml       # v0.3.0: paga, PENDING_PAYMENT, expiresAt
├── http/payments.openapi.yaml            # v0.1.0 (novo): consulta do pagamento e webhook
└── events/                               # + payment.requested.v1, payment.approved.v1
pom.xml                                   # + módulos common, payments e asaas-stub
common/src/main/java/eventhub/common/     # novo (R1): outbox (OutboxWriter, OutboxPublisher), web (CorrelationIdFilter,
                                          #   ProblemException, ProblemDetailHandler, JwtSecurity), messaging (ConsumerRetry,
                                          #   ConsumerTopology, ProcessedEvents); RabbitConfig, CurrentUser e regras ficam por serviço
asaas-stub/                               # novo: stub do Asaas (JDK HttpServer), main + Dockerfile
payments/                                 # novo serviço
├── Dockerfile
└── src/
    ├── main/java/eventhub/payments/
    │   ├── payment/      # PaymentRepository, ChargeCreation (R7), PaymentCancellation (R8), PaymentController
    │   ├── asaas/        # AsaasClient (RestClient, R11), guarda contra a URL de produção
    │   ├── profile/      # PayerProfiles: leitura do cadastro no Keycloak (R10)
    │   ├── webhook/      # AsaasWebhookController e o processamento (R9)
    │   ├── messaging/    # RegistrationEventsListener; ConsumerTopology, ConsumerRetry e ProcessedEvents vêm de common/
    │   ├── outbox/       # RabbitConfig (exchange payments.events); OutboxWriter e OutboxPublisher vêm de common/
    │   └── web/          # SecurityConfig (regras), CurrentUser; filtro, erros e JWT vêm de common/
    ├── main/resources/application.yml, db/migration/V1__schema.sql
    └── test/java/eventhub/payments/    # ITs de cobrança, cancelamento, webhook, consulta, outbox, PII
registrations/src/main/java/eventhub/registrations/
├── registration/   # RegistrationService (create paga, cancel PENDING_PAYMENT), PaymentResults (novo),
│                   #   Registration (+ expiresAt), RegistrationRepository
├── waitlist/       # WaitlistPromotion: ramo pago e FR-013
├── replica/        # CoreEventsListener: caso payment.approved.v1
├── messaging/      # ConsumerTopology: exchange payments.events e a ligação nova
└── resources/db/migration/V4__paid_registration.sql
gateway/            # application.yml (rota payments), GatewaySecurityConfig (webhook sem JWT), RoutingIT
docker-compose.yml  # + payments, asaas-stub, rabbitmq-init (usuários por serviço, R17); gateway com PAYMENTS_URL
.env.example        # ASAAS_* apontando para o stub; PAYMENTS_PORT; REGISTRATION_TTL; *_RABBITMQ_PASSWORD por serviço (R17)
infra/rabbitmq/provision.sh  # usuários, permissões e exchanges; usado pelo rabbitmq-init e pelos ITs (R17)
core/, registrations/ (messaging) # usuário restrito; retry por exchange própria em vez da padrão; sem declarar exchange alheia (R17)
scripts/s4-smoke.sh, scripts/check-secrets.sh (nomes novos)
```

**Desvios registrados na implementação:**
- Não há `RabbitConfig` por serviço: o bean da exchange de eventos vem de `common/.../outbox/OutboxConfig`, a partir de `eventhub.outbox.exchange` (o mesmo valor que o publicador usa), junto do callback de returns e do agendamento.
- `OutboxWriterTest` continua em `core/` e `registrations/`: é teste de integração e precisa do banco e do contexto do serviço; só os testes unitários (`CorrelationIdFilterTest`, `ProblemDetailHandlerTest`) foram para `common/`.
- Pagamentos escuta 8080 no contêiner, como os demais serviços; o Compose publica `PAYMENTS_PORT` (8083) só em 127.0.0.1. Não há `server.port` no `application.yml`.

**Structure Decision**: Pagamentos replica a organização de Inscrições (pacote por agregado e por mecanismo). O stub é um módulo Maven separado porque é usado em dois lugares: como dependência de teste de `payments` e como imagem no Compose. Nginx e `infra/postgres` não mudam; o realm do Keycloak já tem a service account `payments-service` e os atributos de cadastro.

## Ordem de implementação (test-first, constituição V)

1. **Normativo e contratos:** decisões de 2026-11-11 no plan e no research e emenda ao ADR-012 (T001–T002); contratos já escritos, e os testes de contrato dos dois eventos novos e dos dois OpenAPI entram junto com cada produtor.
2. **Extração de `common/` (R1):** linha de base dos testes de Núcleo e Inscrições; mover a infraestrutura comum para `common/` sem mudar comportamento; a mesma lista de testes verde no fim. Commits `refactor:` separados.
3. **Usuários do broker por serviço (R17, FR-034):** `provision.sh` e os ITs de Núcleo e Inscrições conectando com o usuário restrito (vermelhos onde faltar permissão, e o IT de recusa); depois o retry por exchange própria em `common/` e o fim da declaração de exchange alheia. Antes de Pagamentos, para que ele já nasça com o usuário restrito.
4. **Stub, esqueleto de Pagamentos e base de Inscrições:** `asaas-stub` com o próprio teste de comportamento; módulo `payments` com `V1` (teste de schema antes), usando `common/`, testes de outbox adaptados de Inscrições e permissões do broker; em Inscrições, `V4` (teste de schema antes), `expiresAt`, `REGISTRATION_TTL` e a ligação de `registrations.core` a `payments.events`.
5. **Inscrições, criação paga (US1):** testes vermelhos (201 `PENDING_PAYMENT`, `expiresAt` com TTL e com janela curta, eventos, `correlationId`, lotada, replay, `already-registered`); depois R2.
6. **Pagamentos, cobrança e consulta (US2):** T03, T26, repetição, criação interrompida, pedido depois do prazo, falhas do Keycloak e do provedor; consulta do dono (200/404/400, OpenAPI); depois R7, R10, R11.
7. **Aprovação (US3), dos dois lados:** em Pagamentos, webhook que confere a cobrança no stub e publica `payment.approved.v1` (T04); em Inscrições, testes publicando `payment.approved.v1` em `payments.events` (no prazo, repetida, tardia, de `CANCELLED`, desconhecida) e a concorrência aprovação × cancelamento; depois R9 (caminho aprovado) e R5.
8. **Webhook seguro (US4):** T05, repetidos, ignorados, desconhecidos, não confirmados no provedor, malformado, falha interna, simultâneos; depois o resto do R9.
9. **Cancelamento (US5), dos dois lados:** em Inscrições, cancelar `PENDING_PAYMENT` (R4); em Pagamentos, os cinco casos e a corrida com a criação (R8).
10. **Segurança, dados pessoais, correlação e Gateway (US7):** 401/403, cabeçalho forjado, logs, busca de dados pessoais e segredos; rotas do Gateway e `RoutingIT` (R14).
11. **Promoção paga (US6, P2):** promoção paga por cancelamento e por aumento, preço mudado, janela fechada; concorrência de fila com atividade paga; depois R3.
12. **Integração e documentação:** Compose, `.env.example`, `s4-smoke.sh` (inclui a regressão `s2`/`s3`), `check-secrets.sh`, documentação.

Os passos 1 a 4 são sequenciais. Depois deles, Inscrições (5, o lado Inscrições de 7 e 9, e 11) e Pagamentos (6, o lado Pagamentos de 7 e 9, e 8) só se encontram nos contratos e podem andar em paralelo; o 12 depende de todos.

## Documentação no mesmo PR (PRD §15, constituição I)

- **PRD**
  - §8.3/§8.4: precedência de `POST /api/registrations` sem a recusa de atividade paga; itens 1 a 6 do §8.4 marcados como implementados no caminho aprovado (recusa, expiração e falha continuam S5).
  - RF06 e §8.1: a exceção da FR-013 (atividade paga com a janela fechada não promove; a vaga fica livre).
  - §9: `payment.requested.v1` com `aggregateId` da inscrição e a versão do evento de estado que o acompanha; produtor e consumidor de `payment.*` confirmados.
  - §12.1 e §15: linha da S4 e coluna "Spec" de RF07 (parte), RF06 (promoção paga), RN02, T03, T04, T05, T26.
- **ADR**
  - ADR-005: sem mudança de decisão; nota de validação (T03/T04/T05 cobertos na S4).
  - ADR-003: um usuário do broker por serviço, com privilégio mínimo, e retry sem a exchange padrão (R17).
  - ADR-007: a exceção da FR-013 ao invariante "fila não vazia implica sem vaga livre".
  - ADR-008: regra de versão de `payment.requested.v1` (R13).
  - ADR-012: `spring-boot-starter-oauth2-client` (R10) e módulo `common/` (R1), emendado no início (T002), não no fim.
- **Diagrama C4**: Pagamentos implementado, banco `payments`, rotas do Gateway para Pagamentos (consulta e webhook), Pagamentos → Keycloak (leitura de cadastro) e → Asaas.
- **CLAUDE.md**: S4 implementada (`common/`, `payments/`, `asaas-stub/`), `scripts/s4-smoke.sh`, stub como padrão do `.env.example`, e em "Pontos que só aparecem lendo vários documentos": cada serviço usa o próprio usuário do broker (provisionado por `infra/rabbitmq/provision.sh`), a fila `registrations.core` também recebe `payment.approved.v1`, e a criação da cobrança segura o bloqueio da linha do pagamento.

## Riscos

- **Bloqueio da linha durante a chamada ao provedor (R7):** provedor lento faz o webhook e o cancelamento da mesma inscrição esperarem até o timeout (10 s). `ponytail:` no código com a saída (estado de remoção pendente).
- **Consumidor único em Pagamentos (R6):** vazão de uma cobrança por vez; protege a unicidade do cliente sem bloqueio extra.
- **Reserva paga sem expiração até a S5** e **mensagens na DLQ de Pagamentos** (cobrança não criada, ou não removida depois de cancelamento): ERROR no log e reprocessamento manual; a S5 fecha o primeiro caso.
- **Refatoração no mesmo PR da feature (R1):** extrair `common/` mexe em Núcleo e Inscrições junto com o fluxo pago. Mitigação: commits `refactor:` separados e comparação com a linha de base dos testes antes de seguir para Pagamentos; justificativa no PR e no ADR-012.
- **Usuários do broker por serviço (R17):** muda Núcleo e Inscrições, já entregues, no mesmo PR da S4; os testes deles, rodando com o usuário restrito, são a rede de segurança.
- **Fila `registrations.core` com dois papéis (R5):** nome impreciso, sem efeito funcional.
- **Stub ≠ Asaas real:** o Sandbox só é exercitado na demonstração (risco aceito no spec).
- **Memória do Docker nos testes:** Pagamentos soma mais um contexto Spring com os três contêineres; o aviso do quickstart da S3 (Keycloak estourando o tempo de subida) vale em dobro. Mitigação: os contêineres continuam estáticos e compartilhados por módulo, como hoje.

## Complexity Tracking

Nenhuma violação da constituição a justificar.
