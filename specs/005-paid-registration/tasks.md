---

description: "Tarefas da S4 — Inscrição paga: cobrança e confirmação"
---

# Tasks: Inscrição paga: cobrança e confirmação (S4)

**Input**: `specs/005-paid-registration/` (plan.md, spec.md, research.md, data-model.md, contracts/README.md, quickstart.md)

**Prerequisites**: S2 e S3 mergeadas em `develop`; contratos já escritos em `contracts/` (`registrations.openapi.yaml` v0.3.0, `payments.openapi.yaml` v0.1.0, `payment.requested.v1.json`, `payment.approved.v1.json`).

**Tests**: obrigatórios e escritos antes da implementação (constituição, Princípio V). Cada teste MUST falhar antes da implementação correspondente. PostgreSQL, RabbitMQ e Keycloak reais (Testcontainers), stub do Asaas por HTTP real; nada de testar mock (research R15).

**Decisões da equipe (2026-11-11)**, registradas no plan.md e no research.md por T001 e no ADR-012 por T002, antes de qualquer código:

- **R10 aprovada:** `spring-boot-starter-oauth2-client` (versão do BOM do Boot) em Pagamentos; emenda ao ADR-012 no mesmo PR.
- **R1 revertida:** a infraestrutura comum é **extraída para o módulo `common/` dentro da S4** (Fase 2A), antes de Pagamentos, com os testes de Núcleo e Inscrições como rede de segurança. Pagamentos já nasce usando `common/`. Os comentários `ponytail: cópia do Núcleo; extrair para um módulo common/...` saem.

**Organization**: por história de usuário. Ordem das fases de história: P1 (US1, US2, US3, US4, US5, US7) e depois P2 (US6).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: US1 a US7 do spec.md

## Path Conventions

Maven multimódulo na raiz: `common/`, `core/`, `registrations/`, `payments/` (novo), `asaas-stub/` (novo), `gateway/`. Pacotes `eventhub.<módulo>`. Contratos em `contracts/`. Comandos: `./mvnw verify` (com o Compose derrubado), `./mvnw -pl <módulo> -am verify` para um módulo.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: decisões registradas na especificação, depois módulos novos e configuração base

**Normativo primeiro** (constituição I e Restrições Técnicas: ADR-012 emendado antes da dependência entrar)

- [X] T001 Conferir que `specs/005-paid-registration/plan.md` e `research.md` refletem as decisões de 2026-11-11 (R1: extração de `common/` na S4, passo 2 da ordem de implementação, `common/` na estrutura; R10 aprovada; R5 sem declarar `payments.events`); corrigir o que faltar
- [X] T002 Emendar o ADR-012 em `docs/ADR.md`: `spring-boot-starter-oauth2-client` (versão do BOM do Boot, só em Pagamentos, token de client credentials do cliente `payments-service`) e o módulo Maven `common/` (infraestrutura compartilhada por Núcleo, Inscrições e Pagamentos), com a justificativa de extrair dentro da `feature/005-paid-registration` (commits `refactor:` separados, linha de base de testes); a mesma justificativa vai na descrição do PR

**Módulos**

- [X] T003 Registrar os módulos `common`, `asaas-stub` e `payments` em `pom.xml` (ordem: `common` antes de `core`/`registrations`/`payments`; `asaas-stub` antes de `payments`), sem versões novas fora do BOM
- [X] T004 [P] Criar `common/pom.xml` (jar, sem plugin do Spring Boot; dependências `spring-boot-starter-webmvc`, `spring-boot-starter-amqp`, `spring-boot-starter-jdbc`, `spring-boot-starter-oauth2-resource-server`, como já usados em `registrations/pom.xml`) e o pacote `common/src/main/java/eventhub/common/`
- [X] T005 [P] Criar `asaas-stub/pom.xml` (jar executável, só JDK `HttpServer` + `jackson-databind` do BOM, `junit-jupiter` em teste) e `asaas-stub/Dockerfile` (mesmo padrão de `registrations/Dockerfile`, `ENTRYPOINT` na `Main`)
- [X] T006 [P] Criar `payments/pom.xml` copiando `registrations/pom.xml` (mesmas dependências e plugins, `artifactId` `payments`), mais `common`, `spring-boot-starter-oauth2-client` (sem versão, BOM do Boot; R10) e `asaas-stub` com `<scope>test</scope>`; criar `payments/Dockerfile` copiando o de Inscrições
- [X] T007 [P] Criar `payments/src/main/java/eventhub/payments/PaymentsApplication.java` (`@SpringBootApplication(scanBasePackages = {"eventhub.payments", "eventhub.common"})`, `@EnableScheduling`) e `payments/src/main/resources/application.yml` copiando o de Inscrições: `spring.application.name: payments`, datasource `payments`, `server.port: ${PAYMENTS_PORT:8083}`, exchange `payments.events`, `eventhub.asaas.base-url/api-key/webhook-token` de `ASAAS_BASE_URL`/`ASAAS_API_KEY`/`ASAAS_WEBHOOK_TOKEN`, cliente OAuth2 `payments-service` (`client-credentials`, `PAYMENTS_CLIENT_SECRET`, token-uri do realm `eventhub`), `eventhub.keycloak.admin-url`

**Checkpoint**: `./mvnw -q -DskipTests package` compila os seis módulos

---

## Phase 2: Foundational (Blocking Prerequisites)

**⚠️ CRITICAL**: nenhuma história começa antes desta fase. 2A (extração) vem antes de 2B (broker) porque o retry alterado em 2B passa a morar em `common/`.

### 2A — Extração de `common/` (refatoração sem mudança de comportamento; decisão R1)

Rede de segurança: os testes atuais de `core/` e `registrations/` MUST continuar verdes sem alteração de asserções.

- [X] T008 Rodar `./mvnw verify` em `develop` atual e guardar a lista de testes verdes como linha de base em `specs/005-paid-registration/checklists/common-extraction-baseline.txt` (nome de cada `*IT`/`*Test` e resultado)
- [X] T009 Mover `OutboxWriter` para `common/src/main/java/eventhub/common/outbox/OutboxWriter.java` (as versões de `core/` e `registrations/` são idênticas fora do pacote) e mover `OutboxWriterTest` para `common/src/test/java/eventhub/common/outbox/OutboxWriterTest.java`; apagar as cópias em `core/.../outbox/` e `registrations/.../outbox/`
- [X] T010 Mover `OutboxPublisher` para `common/src/main/java/eventhub/common/outbox/OutboxPublisher.java`, com o nome da exchange lido de propriedade (`eventhub.outbox.exchange`) em vez de constante por serviço; definir `eventhub.outbox.exchange: core.events` em `core/src/main/resources/application.yml` e `registrations.events` em `registrations/src/main/resources/application.yml`; apagar as cópias. `RabbitConfig` (um bean de exchange) continua por serviço, sem o comentário `ponytail`
- [X] T011 [P] Mover `CorrelationIdFilter`, `ProblemException` (com o `unauthorized()` de Inscrições) e `ProblemDetailHandler` (versão de Inscrições, superconjunto da do Núcleo) para `common/src/main/java/eventhub/common/web/`; mover `CorrelationIdFilterTest` e `ProblemDetailHandlerTest` de `registrations/src/test/.../web/` para `common/src/test/java/eventhub/common/web/` e apagar o `CorrelationIdFilterTest` duplicado do Núcleo; apagar as cópias e atualizar imports em `core/` e `registrations/`
- [X] T012 [P] Extrair de `SecurityConfig` a parte igual nos dois serviços (decoder JWT com validação de emissor/audiência e conversor `realm_access.roles` → `ROLE_*`, entry point e access denied em RFC 9457) para `common/src/main/java/eventhub/common/web/JwtSecurity.java`; `core/.../web/SecurityConfig.java` e `registrations/.../web/SecurityConfig.java` ficam só com as regras de autorização de cada um. `CurrentUser` continua por serviço (formatos diferentes), sem o comentário `ponytail`
- [X] T013 Mover `ConsumerRetry`, `ConsumerTopology` e `ProcessedEvents` de `registrations/` para `common/src/main/java/eventhub/common/messaging/`, trocando as constantes `QUEUE`/`DLQ`/`retryQueue` por propriedades (`eventhub.consumer.queue`, `eventhub.consumer.retry-delays`, `eventhub.consumer.bindings` com exchange e chaves), sem mudar nomes de fila nem TTLs de Inscrições (`registrations.core`, `5s,30s,2m`); mover `ConsumerRetryIT` para continuar em `registrations/src/test/.../messaging/` usando as classes de `common`
- [X] T014 Adicionar `scanBasePackages = {"eventhub.<serviço>", "eventhub.common"}` em `core/.../CoreApplication.java` e `registrations/.../RegistrationsApplication.java`, e a dependência `common` em `core/pom.xml` e `registrations/pom.xml`
- [X] T015 Rodar `./mvnw verify` e comparar com a linha de base do T008: mesma lista de testes verdes (menos os movidos, que agora rodam em `common/`); nenhum comentário `extrair para um módulo common/` restante (`grep -rn "extrair para um módulo" core registrations` vazio)

### 2B — Usuários do broker por serviço (FR-034, research R17)

- [X] T016 Criar `infra/rabbitmq/provision.sh` (POSIX sh, `curl` na API de gerenciamento com `RABBITMQ_USER`/`RABBITMQ_PASSWORD`): cria as exchanges topic duráveis `core.events`, `registrations.events`, `payments.events`; cria os usuários `core`, `registrations`, `payments` com `CORE_RABBITMQ_PASSWORD`, `REGISTRATIONS_RABBITMQ_PASSWORD`, `PAYMENTS_RABBITMQ_PASSWORD`, sem tag de administração; permissões no vhost `/` exatamente: `core` configure `^core\.events$` write `^core\.events$` read `^$`; `registrations` configure `^registrations\..*` write `^registrations\..*` read `^registrations\..*|^core\.events$|^payments\.events$`; `payments` configure `^payments\..*` write `^payments\..*` read `^payments\..*|^registrations\.events$`. Idempotente (rodar duas vezes não falha)
- [X] T017 Em `registrations/src/test/java/eventhub/registrations/support/IntegrationTestBase.java` e `core/src/test/java/eventhub/core/support/IntegrationTestBase.java`, rodar `provision.sh` no `RabbitMQContainer` (`execInContainer` com o script copiado) e conectar a aplicação com o usuário restrito do serviço; o `RabbitTemplate` de teste que publica em `core.events` e `payments.events` usa a credencial de administração (bean de teste separado). Rodar os ITs e registrar os que ficam vermelhos por falta de permissão
- [X] T018 [P] Escrever `registrations/src/test/java/eventhub/registrations/messaging/BrokerPermissionsIT.java` e `core/src/test/java/eventhub/core/outbox/BrokerPermissionsIT.java`: com o usuário do serviço, publicar em exchange de outro serviço e na exchange padrão (`""`, routing key `registrations.core`) fecha o canal com `ACCESS_REFUSED` (SC-009)
- [X] T019 Em `common/src/main/java/eventhub/common/messaging/ConsumerRetry.java` e `ConsumerTopology.java`: retry e DLQ passam a publicar numa exchange direta própria `<fila>.retry` (ex.: `registrations.core.retry`), com as filas de retry e a DLQ ligadas por nome; filas de retry continuam com `deadLetterExchange("")` de volta à fila principal; a topologia deixa de declarar exchanges alheias (só liga as próprias filas a elas). Ajustar `ConsumerRetryIT` se a asserção dependia da exchange padrão
- [X] T020 Rodar `./mvnw -pl common,core,registrations -am verify`: todos verdes com usuário restrito, inclusive os `BrokerPermissionsIT`

### 2C — Stub do Asaas (research R12)

- [X] T021 [P] Escrever `asaas-stub/src/test/java/eventhub/asaasstub/AsaasStubTest.java` (HTTP real contra o stub numa porta livre): rotas do Asaas sob o prefixo `/v3` (como a URL real) e controles na raiz; `access_token` errado → 401; `POST /v3/customers` e `GET /v3/customers?externalReference=` (resposta `{ "data": [...] }`); `POST /v3/payments` devolve `id` e `invoiceUrl`; `GET /v3/payments?externalReference=` não lista removidas; `GET /v3/payments/{id}`; `DELETE /v3/payments/{id}` (segunda vez 404); `POST /__stub/payments/{id}/pay` marca `CONFIRMED` e entrega `PAYMENT_CONFIRMED` (com `id` de evento novo e o cabeçalho `asaas-access-token`) a um receptor HTTP do teste; `GET /__stub/state` com clientes, cobranças, removidas e pedidos recebidos; controles de falha (próxima chamada 500; próxima chamada lenta além de um timeout; falha depois de criar a cobrança)
- [X] T022 Implementar `asaas-stub/src/main/java/eventhub/asaasstub/AsaasStub.java` (estado em memória, `start(int port)`, `stop()`, `baseUrl()` devolvendo `http://localhost:<porta>/v3`, métodos de controle de falha e leitura de estado para os ITs) e `asaas-stub/src/main/java/eventhub/asaasstub/Main.java` (`STUB_PORT` com padrão `8090`, `STUB_API_KEY`, `STUB_WEBHOOK_URL`, `STUB_WEBHOOK_TOKEN` do ambiente) até o T021 passar

### 2D — Esqueleto de Pagamentos

- [X] T023 [P] Criar `payments/src/test/java/eventhub/payments/support/IntegrationTestBase.java` (contêineres estáticos PostgreSQL 17, RabbitMQ 4.1 com `provision.sh` e usuário `payments`, Keycloak com o realm versionado; `AsaasStub` no processo numa porta livre, com `eventhub.asaas.base-url` = `stub.baseUrl()` (já com `/v3`); `Clock` controlável; `RabbitTemplate` de administração para publicar em `registrations.events`) e `payments/src/test/java/eventhub/payments/support/ContractValidators.java` (cópia do de Inscrições, apontando para `payments.openapi.yaml` e `contracts/events/`); o helper de publicação em `registrations.events` monta o envelope do ADR-008 e chama `ContractValidators.assertValidEvent` antes de enviar (FR-027, lado do consumidor)
- [X] T024 Escrever `payments/src/test/java/eventhub/payments/PaymentSchemaIT.java` (`JdbcClient` direto no banco migrado; vermelho até o V1 existir): `registration_id` duplicado → violação de unicidade; `amount = 0` → violação; `status` fora da lista → violação; `CANCELLED` sem `amount`/`expires_at` aceito e `PENDING_CREATION` sem eles recusado; `CHARGE_CREATED`/`APPROVED` sem `asaas_payment_id` ou `invoice_url` recusado; `asaas_payment_id` duplicado recusado; `webhook_event.result` fora do enum recusado; `asaas_customer.asaas_customer_id` duplicado recusado
- [X] T025 Criar `payments/src/main/resources/db/migration/V1__schema.sql` exatamente como em data-model.md: `payment` (`id uuid PRIMARY KEY`, `registration_id uuid NOT NULL UNIQUE`, `participant_id uuid NOT NULL`, `amount numeric(9, 2) CHECK (amount > 0)`, `expires_at timestamptz`, `status varchar(20) NOT NULL CHECK (status IN ('PENDING_CREATION', 'CHARGE_CREATED', 'APPROVED', 'REJECTED', 'EXPIRED', 'FAILED', 'CANCELLED'))`, `asaas_payment_id varchar(100) UNIQUE`, `invoice_url varchar(500)`, `version bigint NOT NULL`, `correlation_id uuid NOT NULL`, `created_at`/`updated_at timestamptz NOT NULL DEFAULT now()`, `CHECK (status = 'CANCELLED' OR (amount IS NOT NULL AND expires_at IS NOT NULL))`, `CHECK (status NOT IN ('CHARGE_CREATED', 'APPROVED') OR (asaas_payment_id IS NOT NULL AND invoice_url IS NOT NULL))`); `asaas_customer` (`participant_id uuid PRIMARY KEY`, `asaas_customer_id varchar(100) NOT NULL UNIQUE`, `created_at`); `webhook_event` (`event_id varchar(200) PRIMARY KEY`, `event_type varchar(100) NOT NULL`, `result varchar(20) NOT NULL CHECK (result IN ('APPROVED', 'IGNORED', 'UNKNOWN_CHARGE', 'NO_EFFECT', 'NOT_CONFIRMED'))`, `received_at`); `outbox` e `processed_events` com a estrutura final de Inscrições (`registrations/.../V1__schema.sql` + `V2__outbox_next_attempt.sql`, já com `next_attempt_at`)
- [X] T026 [P] Criar `payments/src/main/java/eventhub/payments/outbox/RabbitConfig.java` (exchange `payments.events`, topic, durável) e configurar `eventhub.outbox.exchange: payments.events` e `eventhub.consumer.queue: payments.registrations` (ligada a `registrations.events` com `payment.requested.v1` e `registration.cancelled.v1`, retry `5s,30s,2m`, DLQ `payments.registrations.dlq`) em `payments/src/main/resources/application.yml`
- [X] T027 [P] Criar `payments/src/main/java/eventhub/payments/web/SecurityConfig.java` (usa `JwtSecurity` de `common`; `GET /api/registrations/*/payment` → `PARTICIPANT`; `POST /api/webhooks/asaas` → `permitAll`; resto autenticado) e `payments/src/main/java/eventhub/payments/web/CurrentUser.java` (cópia da de Inscrições: `sub` UUID, 401 se ausente ou inválido)
- [X] T028 [P] Copiar e adaptar os testes de outbox de Inscrições para `payments/src/test/java/eventhub/payments/outbox/` (`OutboxPublisherIT`, `OutboxResilienceIT`, `OutboxPublisherFailureIT`, `OutboxSchedulerIT`, `OutboxEnvelopeContractIT`), gravando um `payment.approved.v1` direto pelo `OutboxWriter` (T15, T29 do lado de Pagamentos)
- [X] T029 [P] Escrever `payments/src/test/java/eventhub/payments/messaging/BrokerPermissionsIT.java` (padrão do T018): com o usuário `payments`, publicar em `registrations.events` e na exchange padrão (`""`, routing key `registrations.core`) fecha o canal com `ACCESS_REFUSED` (SC-009)
- [X] T030 Criar `payments/src/main/java/eventhub/payments/asaas/AsaasProductionGuard.java` (falha a inicialização se `eventhub.asaas.base-url` tiver o host `api.asaas.com`, ou se `eventhub.asaas.webhook-token` estiver vazio ou tiver menos de 32 caracteres) com o teste `payments/src/test/java/eventhub/payments/asaas/AsaasProductionGuardTest.java` escrito antes (FR-032)
- [X] T031 Criar `payments/src/main/java/eventhub/payments/messaging/RegistrationEventsListener.java` (`@RabbitListener` na fila `payments.registrations`, um consumidor; deduplicação por `messageId` via `ProcessedEvents`, transação, MDC com `correlationId` e `registrationId`, despacho por `type` para os serviços das histórias; tipo desconhecido é confirmado sem efeito), com o comentário `ponytail: consumidor único serializa a criação de clientes do mesmo participante; bloqueio consultivo por participante se a concorrência subir`
- [X] T032 Rodar `./mvnw -pl payments -am verify`: contexto sobe, Flyway aplica `V1`, `PaymentSchemaIT`, testes de outbox e `BrokerPermissionsIT` verdes

### 2E — Base de Inscrições para a paga

- [X] T033 Escrever `registrations/src/test/java/eventhub/registrations/replica/PaidRegistrationSchemaIT.java` (padrão de `ReservationConstraintIT` e `WaitlistSchemaIT`; vermelho até o V4 existir): `PENDING_PAYMENT` com `expires_at` nulo recusado por `registration_pending_expires_ck`; `PENDING_PAYMENT` com prazo e `CONFIRMED` sem prazo aceitos
- [X] T034 Criar `registrations/src/main/resources/db/migration/V4__paid_registration.sql` exatamente: `ALTER TABLE registration ADD COLUMN expires_at timestamptz;` e `ALTER TABLE registration ADD CONSTRAINT registration_pending_expires_ck CHECK (status <> 'PENDING_PAYMENT' OR expires_at IS NOT NULL);` (sem índice novo)
- [X] T035 Adicionar `expiresAt` (`Instant`, nulo fora de `PENDING_PAYMENT`, omitido do JSON quando nulo) a `registrations/src/main/java/eventhub/registrations/registration/Registration.java` e ler `expires_at` nas três consultas de `RegistrationRepository.java`, expondo só em `PENDING_PAYMENT` (FR-004); configurar `eventhub.registration.ttl: ${REGISTRATION_TTL:15m}` (`Duration`) em `registrations/src/main/resources/application.yml`
- [X] T036 Ligar a fila `registrations.core` também a `payments.events` com a chave `payment.approved.v1` em `registrations/src/main/resources/application.yml` (`eventhub.consumer.bindings`); comentário da topologia passa a dizer que `registrations.core` é a fila de entrada de Inscrições (R5)

**Checkpoint**: `./mvnw verify` verde; Pagamentos sobe vazio; Inscrições com `V4` aplicada

---

## Phase 3: User Story 1 - Inscrição paga reserva a vaga até o pagamento (Priority: P1) 🎯 MVP

**Goal**: atividade paga com vaga gera `PENDING_PAYMENT` com `expiresAt`, reserva e `payment.requested.v1` na mesma transação.

**Independent Test**: 201 `PENDING_PAYMENT` com `expiresAt`, `reserved + 1`, `registration.created.v1` (`PENDING_PAYMENT`) e `payment.requested.v1` válidos no schema, sem `registration.confirmed.v1`.

### Tests for User Story 1 ⚠️

- [X] T037 [P] [US1] Escrever `registrations/src/test/java/eventhub/registrations/registration/PaidRegistrationCreateIT.java`: paga com vaga → 201 `PENDING_PAYMENT`, `expiresAt`, `reserved + 1`; outbox com `registration.created.v1` (versão 1, `PENDING_PAYMENT`) e `payment.requested.v1` (versão 1, `aggregateId` = `registrationId`, `amount` = preço com 2 casas, `expiresAt`), ambos validados por `ContractValidators`, e nenhum `registration.confirmed.v1`; relógio fixo: TTL 15 min com janela fechando em 1 h → agora + 15 min; janela fechando em 5 min → `registrationClosesAt` (FR-002, RN08); paga lotada sem fila → 409 `activity-full` sem efeito; paga lotada com fila → 201 `WAITLISTED` sem `payment.requested.v1` (FR-005); `PENDING_PAYMENT` existente e chave nova → 409 `already-registered`; com `X-Correlation-Id` informado no pedido, o mesmo valor aparece no `correlationId` de `registration.created.v1` e de `payment.requested.v1` na outbox (FR-031)
- [X] T038 [P] [US1] Atualizar `registrations/src/test/java/eventhub/registrations/registration/RegistrationCreateIT.java` (remover o caso 422 `paid-activity-not-supported`) e `RegistrationIdempotencyIT.java` (replay de paga com a mesma chave → 201 com o estado atual, sem nova reserva nem evento, inclusive depois de `CONFIRMED`)
- [X] T039 [P] [US1] Em `registrations/src/test/java/eventhub/registrations/registration/RegistrationQueryIT.java`: `GET /api/registrations/{id}` e a lista das próprias trazem `expiresAt` só em `PENDING_PAYMENT`; respostas validadas contra `registrations.openapi.yaml` v0.3.0

### Implementation for User Story 1

- [X] T040 [US1] Em `registrations/src/main/java/eventhub/registrations/registration/RegistrationService.java`: remover a recusa 422 `paid-activity-not-supported`; após reservar (caminho rápido ou sob o bloqueio), se `price > 0`: `expiresAt = min(clock.instant() + ttl, registrationClosesAt)`, `RegistrationRepository.markPendingPayment(id, expiresAt)` (`UPDATE registration SET status = 'PENDING_PAYMENT', expires_at = :e, version = 1, updated_at = now() WHERE id = :id`) e outbox `registration.created.v1` (1, `PENDING_PAYMENT`) + `payment.requested.v1` (1, `registrationId`, `participantId`, `amount`, `expiresAt`), sem `registration.confirmed.v1`; INFO por criação
- [X] T041 [US1] Adicionar `markPendingPayment` em `registrations/src/main/java/eventhub/registrations/registration/RegistrationRepository.java` e remover o tipo `paid-activity-not-supported` de `ProblemException`/handler se só a S2 o usava; rodar T037–T039 até verde

**Checkpoint**: US1 testável sozinha (mensagens na fila de inspeção)

---

## Phase 4: User Story 2 - Pagamentos cria a cobrança e o participante obtém o link (Priority: P1)

**Goal**: `payment.requested.v1` → cliente único por participante, cobrança no stub, `CHARGE_CREATED` com link; consulta do dono.

**Independent Test**: T03 e T26 com o stub; `GET /api/registrations/{id}/payment` como dono.

### Tests for User Story 2 ⚠️

- [X] T042 [P] [US2] Escrever `payments/src/test/java/eventhub/payments/payment/ChargeCreationIT.java` publicando `payment.requested.v1` em `registrations.events`: (T03) pagamento `CHARGE_CREATED` com `asaas_payment_id` e `invoice_url`; cobrança no stub com `externalReference` = `registrationId`, `billingType` `UNDEFINED`, valor do evento e `dueDate` = data de `expiresAt` em `America/Sao_Paulo` (inclusive `expiresAt` às 22h de Brasília, que em UTC já é o dia seguinte); `correlation_id` do envelope gravado; mesma mensagem duas vezes (e `messageId` diferente para a mesma inscrição) → um pagamento e uma cobrança; stub falha depois de criar a cobrança → reentrega reutiliza a cobrança (uma só); `expiresAt` já vencido (relógio controlado) → stub sem chamada, pagamento `PENDING_CREATION`, WARN `charge_skipped_expired`, mensagem fora da fila e da DLQ; stub 500 e Keycloak inacessível → retry e DLQ, pagamento `PENDING_CREATION`, nada pela metade, nenhum corpo de erro do provedor no log nem nos cabeçalhos da DLQ; toda mensagem publicada pelo teste passa pelo helper validado do T023 (o mesmo vale para T062 e T063)
- [X] T043 [P] [US2] Escrever `payments/src/test/java/eventhub/payments/payment/AsaasCustomerIT.java` (T26): duas inscrições do mesmo participante → um cliente no stub (`externalReference` = `participantId`, `notificationDisabled` true) e um vínculo em `asaas_customer`; cliente já existente no stub sem vínculo local → reutilizado, nenhum `POST /customers`
- [X] T044 [P] [US2] Escrever `payments/src/test/java/eventhub/payments/payment/PaymentQueryIT.java`: dono com `PENDING_CREATION` → 200 sem `invoiceUrl`; com `CHARGE_CREATED` → 200 com estado, `amount`, `expiresAt`, `invoiceUrl`; alheia e desconhecida → 404 idêntico; não UUID → 400 `validation`; respostas validadas contra `payments.openapi.yaml` v0.1.0
- [X] T045 [P] [US2] Escrever `payments/src/test/java/eventhub/payments/profile/PayerProfilesIT.java`: com o Keycloak real e a service account `payments-service`, lê `firstName`, `lastName`, `cpfCnpj`, `postalCode`, `address`, `addressNumber`, `province` de um usuário de seed; `toString` do perfil não contém nenhum desses valores; usuário inexistente → exceção

### Implementation for User Story 2

- [X] T046 [P] [US2] Criar `payments/src/main/java/eventhub/payments/profile/PayerProfile.java` (record com `toString` sobrescrito sem dados) e `PayerProfiles.java` (`RestClient` com `OAuth2ClientHttpRequestInterceptor` do cliente `payments-service`; `GET {admin-url}/admin/realms/eventhub/users/{participantId}`; erros sobem só com status HTTP, sem corpo) (R10, FR-015)
- [X] T047 [P] [US2] Criar `payments/src/main/java/eventhub/payments/asaas/AsaasClient.java` (`RestClient`, `JdkClientHttpRequestFactory` com conexão 5 s e leitura 10 s, cabeçalho `access_token`, `User-Agent` fixo; `findCustomer(externalRef)`, `createCustomer(profile, participantId)` com `notificationDisabled = true`, `findPayment(externalRef)` ignorando removidas, `getPayment(id)`, `createPayment(customer, value, dueDate, registrationId)` com `billingType = UNDEFINED` e `description` sem dado pessoal, `deletePayment(id)` tratando 404 como sucesso; exceções só com status e código de erro do provedor, sem corpo nem `getMessage()` do provedor) (R11)
- [X] T048 [US2] Criar `payments/src/main/java/eventhub/payments/payment/PaymentRepository.java` com as consultas de data-model.md (§Pagamentos/Consultas): `insertPendingIfAbsent` (`ON CONFLICT (registration_id) DO NOTHING`), `lockByRegistration` (`FOR UPDATE`), `markChargeCreated` (versão 2), `markCancelled`, `insertCancelledIfAbsent`, `lockByAsaasPaymentId`, `markApproved`, `findForOwner(registrationId, sub)`; e `AsaasCustomers.java` (vínculo: lê, senão `findCustomer`, senão `createCustomer`; grava com `ON CONFLICT (participant_id) DO NOTHING`)
- [X] T049 [US2] Criar `payments/src/main/java/eventhub/payments/payment/ChargeCreation.java` (R7): na transação do listener, insere `PENDING_CREATION` e bloqueia a linha; estado ≠ `PENDING_CREATION` → nada; `clock.instant() >= expires_at` → WARN `charge_skipped_expired` e retorna; senão perfil, cliente, achar-ou-criar a cobrança por `externalReference`, `markChargeCreated`, INFO; com o comentário `ponytail: bloqueio da linha durante a chamada ao provedor; trocar por estado de remoção pendente se o provedor lento travar webhook e cancelamento`; ligar `payment.requested.v1` em `RegistrationEventsListener`
- [X] T050 [US2] Criar `payments/src/main/java/eventhub/payments/payment/PaymentController.java` (`GET /api/registrations/{registrationId}/payment`; `invoiceUrl` só em `CHARGE_CREATED` e `APPROVED`; 404 `not-found` para ausente ou alheio; 400 `validation` para não UUID) e o record de resposta; rodar T042–T045 até verde

**Checkpoint**: US1 + US2 dão link de pagamento ao participante

---

## Phase 5: User Story 3 - Pagamento aprovado confirma a inscrição (Priority: P1)

**Goal**: webhook autenticado e conferido no provedor → `APPROVED` + `payment.approved.v1`; Inscrições confirma no prazo.

**Independent Test**: T04 — pagar no stub, ver `APPROVED`, `payment.approved.v1`, inscrição `CONFIRMED`, `registration.confirmed.v1`, ocupação inalterada.

### Tests for User Story 3 ⚠️

- [X] T051 [P] [US3] Escrever `payments/src/test/java/eventhub/payments/webhook/WebhookApprovalIT.java` (T04, lado Pagamentos): `POST /__stub/payments/{id}/pay` com o webhook do stub apontado para Pagamentos → 200, pagamento `APPROVED` (versão 3), `payment.approved.v1` na outbox (`aggregateId` = `paymentId`, `registrationId`, `paymentId`, `amount`, `correlationId` do pagamento) validado no schema, `webhook_event.result = 'APPROVED'`; `PAYMENT_RECEIVED` também aprova; logs do processamento com o `correlationId` do pagamento; resposta 200 validada com `ContractValidators.assertValidResponse` contra `payments.openapi.yaml`; depois da aprovação, `GET /api/registrations/{id}/payment` do dono → 200 `APPROVED` com `invoiceUrl` (FR-020)
- [X] T052 [P] [US3] Escrever `registrations/src/test/java/eventhub/registrations/registration/PaymentApprovalIT.java` publicando `payment.approved.v1` em `payments.events` (credencial de administração): `PENDING_PAYMENT` no prazo → `CONFIRMED`, `registration.confirmed.v1` (v+1, mesmo `correlationId` do envelope recebido), `reserved` inalterado; mesma mensagem duas vezes → uma confirmação, um evento; já `CONFIRMED`, `CANCELLED` ou `agora >= expiresAt` (relógio fixo) → nada muda, nenhum evento, WARN `late_payment_ignored` com `registrationId` e `paymentId`; `registrationId` desconhecido → retry e DLQ (FR-007); publica por um helper novo `publishEvent(exchange, type, aggregateId, version, payload, correlationId)` em `registrations/src/test/java/eventhub/registrations/support/IntegrationTestBase.java`, que monta o envelope como `publishCoreEvent` e chama `ContractValidators.assertValidEvent` antes de enviar (`publishCoreEvent` fica como está: há testes que mandam eventos inválidos de propósito); o caso de `registrationId` desconhecido continua válido no schema
- [X] T053 [P] [US3] Escrever `registrations/src/test/java/eventhub/registrations/registration/PaymentApprovalCancelRaceIT.java`: muitas rodadas de aprovação e cancelamento simultâneos da mesma inscrição → exatamente um vence; se o cancelamento vence, nenhum `registration.confirmed.v1`; se a aprovação vence, `CONFIRMED` seguido de `CANCELLED`; `reserved` coerente; sem deadlock (FR-008)

### Implementation for User Story 3

- [X] T054 [US3] Criar `payments/src/main/java/eventhub/payments/webhook/AsaasWebhookController.java`: `POST /api/webhooks/asaas`; compara `asaas-access-token` com `eventhub.asaas.webhook-token` por `MessageDigest.isEqual` sobre bytes UTF-8 **antes** de ler o corpo (ausente, vazio ou diferente → 401 `unauthorized`, WARN sem o valor recebido); lê o corpo como bytes e o converte em `JsonNode`, seja qual for o `Content-Type` (campos desconhecidos ignorados), e delega
- [X] T055 [US3] Criar `payments/src/main/java/eventhub/payments/webhook/WebhookProcessing.java` (R9, numa transação): `INSERT INTO webhook_event ... ON CONFLICT DO NOTHING`; tipo ∈ {`PAYMENT_CONFIRMED`, `PAYMENT_RECEIVED`} → `lockByAsaasPaymentId`; `CHARGE_CREATED` → troca o MDC pelo `correlationId` do pagamento, `AsaasClient.getPayment`, e só com `status` ∈ {`CONFIRMED`, `RECEIVED`} e `value` igual a `amount` (`BigDecimal` escala 2): `markApproved`, `payment.approved.v1` na outbox, `result = 'APPROVED'`, INFO
- [X] T056 [US3] Criar `registrations/src/main/java/eventhub/registrations/registration/PaymentResults.java` (`approve(registrationId, paymentId)`: `SELECT ... FROM registration WHERE id = :id FOR UPDATE`; ausente → exceção; `PENDING_PAYMENT` e `clock.instant() < expires_at` → `CONFIRMED`, `version + 1`, `registration.confirmed.v1`, INFO; senão WARN `late_payment_ignored`) e despachar `payment.approved.v1` em `registrations/src/main/java/eventhub/registrations/replica/CoreEventsListener.java`; rodar T051–T053 até verde

**Checkpoint**: fluxo pago aprovado fecha ponta a ponta nos testes

---

## Phase 6: User Story 4 - Webhook seguro e repetição sem efeito (Priority: P1)

**Goal**: T05 — token inválido recusado, repetidos/ignorados/desconhecidos 200 sem efeito, malformado 400, falha 5xx/502, simultâneos uma vez.

**Independent Test**: sem token e token errado 401 sem efeito; reenvio 200 sem segundo `payment.approved.v1`; tipo não tratado 200.

### Tests for User Story 4 ⚠️

- [X] T057 [P] [US4] Escrever `payments/src/test/java/eventhub/payments/webhook/WebhookSecurityIT.java` (T05): sem cabeçalho, vazio, curto e errado → 401, nada em `webhook_event`, `payment` nem `outbox`, mesmo com corpo ilegível (401 antes de 400); WARN sem o token recebido; resposta validada no OpenAPI
- [X] T058 [P] [US4] Escrever `payments/src/test/java/eventhub/payments/webhook/WebhookEdgeCasesIT.java`: mesmo `id` reenviado → 200, sem novo evento; `PAYMENT_OVERDUE` → 200 `IGNORED` sem chamar o stub; cobrança desconhecida → 200 `UNKNOWN_CHARGE` com WARN; pagamento fora de `CHARGE_CREATED` → 200 `NO_EFFECT`; stub responde cobrança não paga, valor diferente ou 404 → 200 `NOT_CONFIRMED`, WARN `webhook_not_confirmed`, nada muda; stub 500 ou lento na consulta → 502, nenhum `webhook_event` gravado, e o reenvio depois aprova; corpo não JSON, sem `id`, sem `event`, ou tipo tratado sem `payment.id`, `id` com 201 caracteres ou `event` com 101 → 400 `validation`, nada gravado, WARN `webhook_malformed` sem o corpo; corpo JSON válido com `Content-Type: text/plain` é processado normalmente; campo desconhecido no corpo é ignorado; banco indisponível → 500; cada resposta (200, 400, 500, 502) validada com `ContractValidators.assertValidResponse` contra `payments.openapi.yaml` (FR-029)
- [X] T059 [P] [US4] Escrever `payments/src/test/java/eventhub/payments/webhook/WebhookConcurrencyIT.java`: `PAYMENT_CONFIRMED` e `PAYMENT_RECEIVED` simultâneos (ids diferentes) da mesma cobrança, muitas rodadas → uma transição e um `payment.approved.v1`; `APPROVED` não muda com webhooks posteriores (FR-024)

### Implementation for User Story 4

- [X] T060 [US4] Completar `WebhookProcessing.java`: resultados `IGNORED`, `UNKNOWN_CHARGE` (WARN), `NO_EFFECT`, `NOT_CONFIRMED` (WARN `webhook_not_confirmed` com `registrationId`, estado e valor informados); falha de acesso ao provedor sobe exceção que desfaz a transação e vira 502 problem genérico; validação do corpo em `AsaasWebhookController.java` (400 `validation`, WARN `webhook_malformed` sem corpo) antes da transação; falha de banco → 500 genérico pelo `ProblemDetailHandler`; rodar T057–T059 até verde

**Checkpoint**: webhook seguro conforme T05

---

## Phase 7: User Story 5 - Cancelar inscrição paga libera vaga e cancela a cobrança (Priority: P1)

**Goal**: `PENDING_PAYMENT` cancelável (S3); Pagamentos cancela o pagamento e remove a cobrança; nenhuma cobrança pagável depois do cancelamento.

**Independent Test**: cancelar com `CHARGE_CREATED` → removida no stub; cancelar antes do pedido → stub nunca recebe criação.

### Tests for User Story 5 ⚠️

- [X] T061 [P] [US5] Em `registrations/src/test/java/eventhub/registrations/registration/RegistrationCancelIT.java`: cancelar `PENDING_PAYMENT` pelo dono antes de `startsAt` → 200 `CANCELLED`, `reserved - 1`, `registration.cancelled.v1` (v+1); com fila gratuita, promoção na mesma transação (regras da S3); cancelar paga `CONFIRMED` segue a S3; recusas e idempotência da S3 valem para `PENDING_PAYMENT`
- [X] T062 [P] [US5] Escrever `payments/src/test/java/eventhub/payments/payment/PaymentCancellationIT.java` publicando `registration.cancelled.v1`: `CHARGE_CREATED` → `DELETE` no stub, `CANCELLED`, nenhum evento, consulta responde `CANCELLED` sem `invoiceUrl`; `PENDING_CREATION` → `CANCELLED` e nenhum `POST /payments` no stub, nem depois de um `payment.requested.v1` reentregue; desconhecido → linha `CANCELLED` (sem `amount`/`expires_at`) e o `payment.requested.v1` seguinte ignorado; `APPROVED` → nada removido; repetido ou já `CANCELLED` → nenhum novo `DELETE`; `DELETE` com 500 no stub → retry e, depois, conclusão; `DELETE` com 404 → sucesso
- [X] T063 [P] [US5] Escrever `payments/src/test/java/eventhub/payments/payment/CancelDuringCreationIT.java`: stub lento na criação da cobrança; `registration.cancelled.v1` chega durante a chamada → espera o bloqueio, vê `CHARGE_CREATED` e remove a cobrança recém-criada (FR-026, SC-006)

### Implementation for User Story 5

- [X] T064 [P] [US5] Em `registrations/src/main/java/eventhub/registrations/registration/RegistrationService.java` (`cancel`): liberar vaga e promover quando o status for `PENDING_PAYMENT` ou `CONFIRMED` (antes só `CONFIRMED`); resto da S3 inalterado (R4)
- [X] T065 [US5] Criar `payments/src/main/java/eventhub/payments/payment/PaymentCancellation.java` (R8): `insertCancelledIfAbsent`/bloqueio; `PENDING_CREATION` → `markCancelled`; `CHARGE_CREATED` → `AsaasClient.deletePayment` e `markCancelled`; `APPROVED`/`CANCELLED` → nada; INFO por cancelamento; ligar `registration.cancelled.v1` em `RegistrationEventsListener`; rodar T061–T063 até verde

**Checkpoint**: SC-006 coberto

---

## Phase 8: User Story 7 - Acesso protegido, sem dados pessoais, rastreável, publicação confiável (Priority: P1)

**Goal**: RQ06, RQ07, T11, T12, T15, T21, T26 e rotas do Gateway.

**Independent Test**: `correlationId` ponta a ponta; busca de PII vazia; outbox de Pagamentos sobrevive a reinício.

### Tests for User Story 7 ⚠️

- [X] T066 [P] [US7] Escrever `payments/src/test/java/eventhub/payments/web/SecurityIT.java` e `ForgedHeadersIT.java` (cópias adaptadas das de Inscrições): consulta sem token / token inválido → 401; `ORGANIZER` e `ADMIN` → 403; `X-User-Id` forjado não muda quem consulta (T11, T12)
- [X] T067 [P] [US7] Escrever `payments/src/test/java/eventhub/payments/web/StructuredLoggingIT.java` e `payments/src/test/java/eventhub/payments/PersonalDataIT.java`: logs JSON com `service: payments`, `correlationId` e `registrationId` no consumo e no webhook; após o fluxo completo (cobrança, webhook, cancelamento), `pg_dump` lógico das tabelas de `payments`, logs capturados, mensagens de `payments.events` e mensagens nas filas de retry e na DLQ de `payments.registrations` não contêm nome, CPF/CNPJ, endereço nem e-mail do usuário de seed, nem o `invoiceUrl` nos logs, nem `ASAAS_API_KEY`/`ASAAS_WEBHOOK_TOKEN`/segredo do cliente (T21, T26)
- [X] T068 [P] [US7] Atualizar `gateway/src/test/java/eventhub/gateway/RoutingIT.java` e `GatewaySecurityIT.java`: `GET /api/registrations/{id}/payment` vai para Pagamentos (precedência sobre `/api/registrations/**`); `POST /api/webhooks/asaas` sem JWT chega a Pagamentos; `GET /api/webhooks/asaas` e a consulta sem JWT → 401 no Gateway; demais rotas inalteradas

### Implementation for User Story 7

- [X] T069 [US7] Em `gateway/src/main/resources/application.yml`: rota `payments` (`Path=/api/registrations/*/payment,/api/webhooks/asaas`, `uri: ${PAYMENTS_URL}`) declarada antes de `registrations`; em `gateway/src/main/java/eventhub/gateway/GatewaySecurityConfig.java`: `requestMatchers(HttpMethod.POST, "/api/webhooks/asaas").permitAll()` antes de `/api/**`; rodar T068
- [X] T070 [US7] Configurar `logging.structured` em `payments/src/main/resources/application.yml` como em Inscrições (`format.console: logstash`, `json.add.service: payments`) e conferir que nenhum log de `PayerProfiles`, `AsaasClient`, `ConsumerRetry` e do webhook leva corpo, token ou mensagem de erro do provedor; rodar T066–T067 até verde

**Checkpoint**: todas as histórias P1 completas

---

## Phase 9: User Story 6 - Lista de espera paga e promoção para pagamento (Priority: P2)

**Goal**: promoção da fila segue o preço atual; paga vai a `PENDING_PAYMENT` com novo prazo e `payment.requested.v1`; nenhuma promoção paga a partir de `registrationClosesAt` (FR-013).

**Independent Test**: lotar atividade paga com fila, cancelar, ver o primeiro em `PENDING_PAYMENT` com `expiresAt`, `registration.promoted.v1` + `payment.requested.v1`, sem `confirmed`.

### Tests for User Story 6 ⚠️

- [X] T071 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/registration/PaidWaitlistPromotionIT.java`: cancelamento em atividade paga lotada com fila → primeiro da fila `PENDING_PAYMENT`, `expiresAt = min(agora + TTL, registrationClosesAt)` no instante da promoção, `reserved` = capacidade, `registration.promoted.v1` (v+1, `PENDING_PAYMENT`) e `payment.requested.v1` (v+1, preço atual, `correlationId` do cancelamento), nenhum `registration.confirmed.v1`; `registration.promoted.v1` e `payment.requested.v1` validados com `ContractValidators.assertValidEvent` (FR-027); preço mudado para gratuito → `CONFIRMED` (S3); gratuito mudado para pago → `PENDING_PAYMENT` com o valor atual; cancelamento depois de `registrationClosesAt` e antes de `startsAt` em atividade paga → ninguém promovido, fila `WAITLISTED`, vaga livre, nenhum evento de promoção; o mesmo em atividade gratuita → promove (S3)
- [X] T072 [P] [US6] Em `registrations/src/test/java/eventhub/registrations/replica/CapacityIncreasePromotionIT.java`: aumento de N vagas em atividade paga com fila → `min(N, fila)` em `PENDING_PAYMENT`, cada um com `payment.requested.v1`, e os dois eventos de cada promovido validados com `ContractValidators.assertValidEvent` (FR-027); aumento depois de `registrationClosesAt` em atividade paga → nenhuma promoção
- [X] T073 [P] [US6] Em `registrations/src/test/java/eventhub/registrations/registration/WaitlistConcurrencyIT.java`: incluir atividades pagas, aprovações (`payment.approved.v1`) e cancelamentos de `PENDING_PAYMENT` concorrentes; invariantes: `reserved` = `PENDING_PAYMENT` + `CONFIRMED` ≤ capacidade; fila não vazia implica sem vaga livre, exceto `agora >= starts_at` ou atividade paga com `agora >= registration_closes_at` (I3 ajustada, SC-007)

### Implementation for User Story 6

- [X] T074 [US6] Em `registrations/src/main/java/eventhub/registrations/waitlist/WaitlistPromotion.java` (R3): a consulta de vagas sob `FOR NO KEY UPDATE` passa a ler `price` e `registration_closes_at`; `price = 0` → ramo da S3; `price > 0` e `agora >= registration_closes_at` → não promove, INFO de promoção suspensa; `price > 0` antes do fechamento → os `n` primeiros viram `PENDING_PAYMENT` (`UPDATE registration SET status = 'PENDING_PAYMENT', waitlist_seq = NULL, expires_at = :e, version = version + 1, updated_at = now() WHERE id IN (:ids)`), `reserved + k`, e por promovido `registration.promoted.v1` (`PENDING_PAYMENT`) + `payment.requested.v1` com a mesma versão; rodar T071–T073 até verde

**Checkpoint**: todas as histórias completas

---

## Phase 10: Polish & Cross-Cutting Concerns

- [X] T075 Atualizar `.env.example`: `ASAAS_BASE_URL=http://asaas-stub:8090/v3`, `ASAAS_API_KEY` e `ASAAS_WEBHOOK_TOKEN` fictícios de desenvolvimento (comentário com as variáveis do Sandbox para a demonstração), `PAYMENTS_PORT`, `REGISTRATION_TTL=15m`, `CORE_RABBITMQ_PASSWORD`, `REGISTRATIONS_RABBITMQ_PASSWORD`, `PAYMENTS_RABBITMQ_PASSWORD`
- [X] T076 Atualizar `docker-compose.yml`: serviço `rabbitmq-init` (imagem do RabbitMQ, roda `infra/rabbitmq/provision.sh`, depende do `rabbitmq` saudável); `core` e `registrations` com o próprio usuário em `RABBITMQ_USER`/`RABBITMQ_PASSWORD` e `depends_on: rabbitmq-init: condition: service_completed_successfully`; serviços novos `payments` (banco `payments`, usuário `payments` do broker, `ASAAS_*`, `PAYMENTS_CLIENT_SECRET`, Keycloak, healthcheck) e `asaas-stub` (`STUB_PORT=8090`, `STUB_API_KEY=${ASAAS_API_KEY}`, `STUB_WEBHOOK_URL=http://nginx/api/webhooks/asaas`, `STUB_WEBHOOK_TOKEN=${ASAAS_WEBHOOK_TOKEN}`); `gateway` com `PAYMENTS_URL`
- [X] T077 [P] Criar `scripts/s4-smoke.sh` com os 12 passos de `specs/005-paid-registration/quickstart.md` §3 (verificando cada código HTTP e estado, inclusive a busca de `correlationId` e de dados pessoais do §4) e chamar `s2-smoke.sh` e `s3-smoke.sh` como regressão
- [X] T078 [P] Incluir `ASAAS_API_KEY`, `ASAAS_WEBHOOK_TOKEN`, `PAYMENTS_CLIENT_SECRET` e as três `*_RABBITMQ_PASSWORD` na busca de `scripts/check-secrets.sh`
- [X] T079 [P] Atualizar `docs/ADR.md` (o ADR-012 já foi emendado em T002): ADR-003 (um usuário do broker por serviço, retry por exchange própria, sem `amq.default`); ADR-007 (exceção da FR-013 ao invariante da fila, a única antes de `startsAt`); ADR-008 (versão de `payment.requested.v1`); ADR-005 (nota de validação T03/T04/T05)
- [X] T080 [P] Atualizar `docs/PRD.md`: precedência de `POST /api/registrations` sem a recusa de atividade paga (§8.3/§8.4), itens 1 a 6 do §8.4 no caminho aprovado, RF06 e §8.1 com a exceção da FR-013 (a única antes de `startsAt`), §9 com `payment.requested.v1`, §14 com o compartilhamento de nome, CPF/CNPJ e endereço com o Asaas como operador da cobrança, §12.1 e matriz §15 (coluna "Spec" de RF07 parte, RF06 promoção paga, RN02, T03, T04, T05, T26)
- [X] T081 [P] Atualizar `docs/Arquitetura-Diagrama-C4-N2.mmd`: Pagamentos implementado, banco `payments`, rotas do Gateway para Pagamentos, Pagamentos → Keycloak (leitura de cadastro) e → Asaas
- [X] T082 [P] Atualizar `CLAUDE.md`: S4 implementada (`common/`, `payments/`, `asaas-stub/`), `scripts/s4-smoke.sh`, stub como padrão do `.env.example`, usuários do broker por serviço, `registrations.core` também recebe `payment.approved.v1`, criação da cobrança segura o bloqueio da linha do pagamento
- [X] T083 `docker compose down && ./mvnw verify` verde (todas as regressões S1–S3); `docker compose up -d --build --wait` com nove contêineres saudáveis e `rabbitmq-init` com código 0; `scripts/s4-smoke.sh` e `scripts/check-secrets.sh` sem falhas; registrar os resultados em `specs/005-paid-registration/quickstart.md`

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (1)** → **Foundational (2)**: 2A → 2B (retry em `common/`); 2C independente de 2A/2B; 2D depende de 2A, 2B e 2C; 2E depende de 2A e 2B
- **US1 (3)**: depende de 2E
- **US2 (4)**: depende de 2D (consome `payment.requested.v1` publicado pelo teste; não precisa de US1)
- **US3 (5)**: lado Pagamentos depende de US2 (precisa de `CHARGE_CREATED`); lado Inscrições depende de US1
- **US4 (6)**: depende de US3 (mesmos `AsaasWebhookController`/`WebhookProcessing`)
- **US5 (7)**: lado Inscrições depende de US1; lado Pagamentos depende de US2
- **US7 (8)**: depende de US2–US5 (fluxo completo para a busca de PII); Gateway (T068–T069) pode começar depois de 2D
- **US6 (9)**: depende de US1 (e de US5 para cancelar `PENDING_PAYMENT`)
- **Polish (10)**: depende de todas

### Within Each User Story

Testes escritos e vermelhos → repositório/consultas → serviço → controller/listener → testes verdes.

### Parallel Opportunities

- T004–T007 em paralelo; T011 e T012 em paralelo; 2C (T021–T022) em paralelo com 2A/2B
- Inscrições (US1, US3 lado Inscrições, US5 T061/T064, US6) e Pagamentos (US2, US3 lado Pagamentos, US4, US5 T062/T063/T065) só se encontram nos contratos: duas trilhas paralelas depois da Fase 2
- Todos os testes marcados [P] dentro de uma história
- T077–T082 em paralelo

---

## Parallel Example: User Story 2

```bash
# Testes primeiro, juntos:
Task: "T042 ChargeCreationIT em payments/src/test/java/eventhub/payments/payment/"
Task: "T043 AsaasCustomerIT em payments/src/test/java/eventhub/payments/payment/"
Task: "T044 PaymentQueryIT em payments/src/test/java/eventhub/payments/payment/"
Task: "T045 PayerProfilesIT em payments/src/test/java/eventhub/payments/profile/"

# Clientes HTTP, juntos:
Task: "T046 PayerProfiles em payments/src/main/java/eventhub/payments/profile/"
Task: "T047 AsaasClient em payments/src/main/java/eventhub/payments/asaas/"
```

---

## Implementation Strategy

### MVP First

1. Fases 1 e 2 (a 2A sozinha é um checkpoint: `./mvnw verify` igual à linha de base)
2. US1 → US2 → US3: inscrição paga, link de pagamento e confirmação (T03, T04)
3. **Parar e validar**: fluxo pago aprovado ponta a ponta nos ITs

### Incremental Delivery

1. + US4 (T05) → webhook seguro: mínimo para expor a rota
2. + US5 → nenhuma cobrança órfã (SC-006)
3. + US7 → Gateway, PII, correlação: mínimo para subir no Compose e rodar o smoke
4. + US6 (P2) → promoção paga
5. Polish: Compose, smoke, documentação no mesmo PR (PRD §15)

### Duas trilhas

Depois da Fase 2: uma trilha em `registrations/` (T037–T041, T052–T053, T056, T061, T064, T071–T074) e outra em `payments/` (T042–T051, T054–T055, T057–T060, T062–T063, T065–T067, T070); o Gateway (T068–T069) pode entrar em qualquer das duas depois da 2D; o encontro é o Polish.

---

## Notes

- As decisões de 2026-11-11 já foram aplicadas ao `plan.md` e ao `research.md` depois do `/speckit-analyze`; T001 só confere antes de começar.
- A extração de `common/` (2A) é refatoração pura dentro de uma `feature/`, decisão da equipe contra a separação `chore/*` sugerida no R1; os commits dela devem ser `refactor:`/`chore:` separados dos `feat:` para manter o histórico legível.
- Migrações roll-forward: não editar `V1`–`V3` de Inscrições; `V1` de Pagamentos é nova.
- Commit por tarefa ou grupo lógico; commits convencionais.

## Phase 11: Convergence

- [X] T084 Atualizar `README.md` para a S4: status (S4 implementada), serviços do Compose (Pagamentos, stub do Asaas, `rabbitmq-init`), `scripts/s4-smoke.sh`, portas `PAYMENTS_PORT` e `ASAAS_STUB_PORT`, e o `docker compose down -v` obrigatório vindo da S3 per Constitution (Restrições: reprodutibilidade) e FR-033 (partial)
- [X] T085 Escrever em `payments/src/test/java/eventhub/payments/webhook/WebhookApprovalIT.java` o caso do broker indisponível: webhook de aprovação com o RabbitMQ pausado → 200, pagamento `APPROVED` e `payment.approved.v1` pendente na outbox, publicado depois de o broker voltar per US7/AC5 (partial)
- [X] T086 Escrever em `payments/src/test/java/eventhub/payments/payment/` um IT com `eventhub.keycloak.admin-url` apontando para uma porta fechada: o pedido de cobrança segue retry e DLQ, sem pagamento gravado nem chamada ao provedor per FR-019 (partial)
- [X] T087 Conferir em `scripts/s4-smoke.sh` (passo 3) que o `dueDate` da cobrança no stub é a data de `expiresAt` em `America/Sao_Paulo` per T077 (partial)
- [X] T088 Registrar em `specs/005-paid-registration/plan.md` e `research.md` (R1) que a exchange de eventos vem de `common/.../OutboxConfig` por `eventhub.outbox.exchange`, sem `RabbitConfig` por serviço, ou voltar ao bean por serviço per plan: estrutura, T010 e T026 (contradicts)
- [X] T089 Registrar no research R1 que `OutboxWriterTest` fica em `core/` e `registrations/` por precisar do banco do serviço, em vez de ir para `common/` per T009 (contradicts)
- [X] T090 Registrar no plan que Pagamentos escuta 8080 no contêiner, como os demais serviços, e o Compose publica `PAYMENTS_PORT`, ou aplicar `server.port: ${PAYMENTS_PORT:8083}` per T007 (contradicts)
