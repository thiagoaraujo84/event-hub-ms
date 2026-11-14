---

description: "Tarefas da S5 — Recusa, expiração, provedor fora e pagamento tardio"
---

# Tasks: Recusa, expiração, provedor fora e pagamento tardio (S5)

**Input**: `specs/008-payment-failures-expiration/` (plan.md, spec.md, research.md, data-model.md, contracts/README.md, quickstart.md)

**Prerequisites**: S4 mergeada em `develop` (PR #27/#28 já na base). Contratos já escritos na fase de plano: `contracts/events/registration.expired.v1.json`, `contracts/events/payment.rejected.v1.json` (novos) e `contracts/http/payments.openapi.yaml` v0.2.0.

**Tests**: obrigatórios e escritos antes da implementação (constituição, Princípio V). Cada teste MUST falhar antes da implementação correspondente. PostgreSQL, RabbitMQ e Keycloak reais (Testcontainers), stub do Asaas por HTTP real (`STUB` em `payments/src/test/java/eventhub/payments/support/IntegrationTestBase.java`), relógio por `MutableClock`; nada de testar mock.

**Organization**: por história de usuário, na ordem de prioridade do spec: P1 (US1, US2, US3, US4) e depois P2 (US5, US6).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: US1 a US6 do spec.md

## Path Conventions

Maven multimódulo na raiz: `common/`, `registrations/`, `payments/`, `asaas-stub/`. Pacotes `eventhub.<módulo>`. Abreviações nas tarefas: `REG` = `registrations/src/main/java/eventhub/registrations`, `REGT` = `registrations/src/test/java/eventhub/registrations`, `PAY` = `payments/src/main/java/eventhub/payments`, `PAYT` = `payments/src/test/java/eventhub/payments`. Comandos: `./mvnw verify` (com o Compose derrubado), `./mvnw -pl <módulo> -am verify` para um módulo.

---

## Phase 1: Setup

**Purpose**: alinhar os artefatos de desenho ao código encontrado antes de escrever testes

- [X] T001 Corrigir o research R10 em `specs/008-payment-failures-expiration/research.md` e a linha "Keycloak fora" do Technical Context em `specs/008-payment-failures-expiration/plan.md`: o teste existente `PAYT/payment/KeycloakUnavailableIT.java` já pausa o contêiner do Keycloak (`pauseContainerCmd`) com sucesso, então a S5 reaproveita esse método em vez de apontar a URL para porta fechada
- [X] T001a Emendar `docs/PRD.md` §8.2 antes de qualquer código (constituição I e IV): transições `REJECTED` → `APPROVED` e `EXPIRED` → `APPROVED` (aprovação tardia, conferida no provedor); `CHARGE_CREATED` → `REJECTED`/`EXPIRED` só depois de consultar o provedor, com remoção da cobrança na mesma operação; `registration.expired.v1`/`registration.cancelled.v1` com a remoção recusada e a cobrança paga mantêm `CHARGE_CREATED` (`charge_already_paid`); `FAILED` só por indisponibilidade (conexão, tempo esgotado, 5xx, 429) ou cadastro incompleto; sem link da fatura na aprovação tardia. Emendar a ADR-005 em `docs/ADR.md` com as transições tardias e a remoção síncrona no webhook. Nomes de estados e eventos idênticos aos do spec
- [X] T002 Listar em `specs/008-payment-failures-expiration/tasks.md` (nota no fim desta fase) os testes da S4 que mudam de expectativa na S5, conferindo: `PAYT/payment/ChargeCreationIT.java` (`aProviderThatKeepsFailingSendsTheMessageToTheDlqWithNothingHalfDone`, `aKeycloakFailureAlsoGoesThroughRetryAndDlqWithoutCallingTheProvider`), `PAYT/payment/KeycloakUnavailableIT.java` (`aStuckKeycloakSendsTheChargeRequestThroughRetryToTheDlq`), `PAYT/payment/PaymentCancellationIT.java` (remoção com 500) e `PAYT/webhook/WebhookEdgeCasesIT.java` (tipos da S5 ignorados com 200)

**Nota (T002)**: os testes da S4 que esperavam DLQ por falha do provedor ou do Keycloak passam a esperar `FAILED` + `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`) só quando a falha dura todas as tentativas; os que esperavam `PAYMENT_OVERDUE`/`PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` ignorados passam a esperar a transição. Conferido em 2026-11-13: `PaymentCancellationIT` não contradiz (usa 500, que segue o retry). `WebhookEdgeCasesIT` usa `PAYMENT_OVERDUE` como "tipo não tratado" (`anUnhandledTypeIsIgnoredWithoutAskingTheProvider`) e em corpos sem `payment.id` (`theBodyIsReadAsJsonWhateverTheContentTypeAndUnknownFieldsAreIgnored`, e o caso de `id` longo): na S5 esses casos passam a usar um tipo realmente não tratado (`PAYMENT_CREATED`), em T024. Atualizar cada um na tarefa da história correspondente, nunca apagar.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: contratos, migrações, retry comum, stub e ajustes de repositório usados por várias histórias

**⚠️ CRITICAL**: nenhuma história começa antes desta fase

**Testes primeiro**

- [X] T003 [P] Teste de schema de `registrations` em `REGT/replica/ExpirationSchemaIT.java` (no molde de `PaidRegistrationSchemaIT`): existe o índice `registration_pending_expires_idx` em `registration (expires_at) WHERE status = 'PENDING_PAYMENT'`; `flyway_schema_history` tem `V5` com `success = t`
- [X] T004 [P] Teste de schema de `payments` em `PAYT/PaymentSchemaIT.java` (acrescentar casos): coluna `failure_reason varchar(30)` com `CHECK (failure_reason IN ('REFUSED', 'EXPIRED', 'PROVIDER_UNAVAILABLE', 'PROFILE_INCOMPLETE'))`; restrição `payment_failure_reason_ck` (`status NOT IN ('REJECTED', 'EXPIRED', 'FAILED') OR failure_reason IS NOT NULL`) recusa `FAILED` sem motivo; coluna `charge_removed_at timestamptz` nula por padrão; `webhook_event_result_check` aceita `REJECTED`, `EXPIRED`, `NOT_APPLIED` e continua recusando valor desconhecido
- [X] T005 [P] Teste unitário de `ConsumerRetry.lastAttempt(Message)` em `common/src/test/java/eventhub/common/messaging/ConsumerRetryTest.java`: com `retry-delays` de três valores, falso sem cabeçalho `x-attempt` e com `x-attempt` 1 e 2, verdadeiro com 3 (e acima); usar `Message` real do Spring AMQP, sem broker
- [X] T006 [P] Teste do stub em `asaas-stub/src/test/java/eventhub/asaasstub/AsaasStubTest.java` (acrescentar casos): `deliverEvent(chargeId, "PAYMENT_OVERDUE")` envia ao webhook configurado um evento com `id` novo a cada chamada, `event` igual ao tipo pedido e `payment.id` igual à cobrança, com o cabeçalho `asaas-access-token`; `POST /__stub/payments/{id}/events/{type}` faz o mesmo e devolve o status HTTP da entrega

**Implementação**

- [X] T007 [P] Criar `registrations/src/main/resources/db/migration/V5__expiration.sql` com `CREATE INDEX registration_pending_expires_idx ON registration (expires_at) WHERE status = 'PENDING_PAYMENT';` (T003 verde)
- [X] T008 [P] Criar `payments/src/main/resources/db/migration/V2__failures.sql` exatamente como em `specs/008-payment-failures-expiration/data-model.md` (`failure_reason` com o `CHECK` dos quatro valores, `charge_removed_at timestamptz`, `payment_failure_reason_ck`, e a troca de `webhook_event_result_check` incluindo `'APPROVED', 'REJECTED', 'EXPIRED', 'IGNORED', 'UNKNOWN_CHARGE', 'NO_EFFECT', 'NOT_CONFIRMED', 'NOT_APPLIED'`) (T004 verde)
- [X] T009 Implementar `public boolean lastAttempt(Message message)` em `common/src/main/java/eventhub/common/messaging/ConsumerRetry.java` (`attempts(message) >= maxRetries`), com javadoc dizendo que o chamador decide o destino final da última tentativa (T005 verde)
- [X] T010 Implementar `deliverEvent(String chargeId, String eventType)` e a rota `POST /__stub/payments/{id}/events/{type}` em `asaas-stub/src/main/java/eventhub/asaasstub/AsaasStub.java`, reaproveitando o envio de `deliver(JsonNode)`; `pay(id)` continua como está (T006 verde)
- [X] T011 [P] Em `REG/registration/RegistrationRepository.java`, trocar `markCancelled(UUID)` por `long markStatus(UUID id, RegistrationStatus status)` (mesmo SQL: `waitlist_seq = NULL`, `version = version + 1`, `RETURNING version`) e ajustar a chamada em `REG/registration/RegistrationService.java`; acrescentar `List<UUID> findExpired(Instant now, int limit)` (`status = 'PENDING_PAYMENT' AND expires_at <= :now ORDER BY expires_at LIMIT :limit`, sem bloqueio) e `UUID activityOf(UUID registrationId)`; tornar a classe e esses métodos acessíveis ao pacote `registration` (já são); a suíte de cancelamento da S3/S4 (`RegistrationCancelIT`, `RegistrationCancelSafetyIT`) continua verde
- [X] T012 [P] Em `PAY/payment/PaymentRepository.java`: `Payment` ganha `failureReason` (String, pode ser nulo) e `chargeRemovedAt` (Instant, pode ser nulo) e `COLUMNS`/`MAPPER` passam a lê-los; `markCancelled(UUID id, boolean chargeRemoved)` grava `charge_removed_at = now()` quando a cobrança foi removida; novo `long markRejected(UUID id, PaymentStatus status, String reason, boolean chargeRemoved)` para `REJECTED`/`EXPIRED`/`FAILED` (`version = version + 1`, `RETURNING version`); `markApproved` sem mudança; atualizar a única chamada de `markCancelled` em `PAY/payment/PaymentCancellation.java` (`true` em `CHARGE_CREATED`, `false` em `PENDING_CREATION`)
- [X] T013 [P] Atualizar os javadocs de estado em `PAY/payment/PaymentStatus.java` e `REG/registration/RegistrationStatus.java` (todos os estados produzidos a partir da S5)
- [X] T014 Acrescentar as ligações: em `registrations/src/main/resources/application.yml`, `payments.events:payment.rejected.v1` ao fim de `eventhub.consumer.bindings`, e `eventhub.registration.expiration-interval: ${REGISTRATION_EXPIRATION_INTERVAL:10s}` e `eventhub.registration.expiration-batch: 100`; em `payments/src/main/resources/application.yml`, `registrations.events:registration.expired.v1` ao fim de `eventhub.consumer.bindings`. Conferir em `PAYT/messaging/BrokerPermissionsIT.java` e `REGT/messaging/BrokerPermissionsIT.java` que as permissões de `infra/rabbitmq/provision.sh` bastam (sem mudar o script, FR-021)

**Checkpoint**: `./mvnw verify` verde; nada de comportamento novo ainda.

---

## Phase 3: User Story 1 - Reserva paga não paga expira e libera a vaga (Priority: P1) 🎯 MVP

**Goal**: o job de Inscrições expira `PENDING_PAYMENT` vencida, libera a vaga e promove; Pagamentos cancela o pagamento e remove a cobrança, sem cobrança pagável depois (RN02, T07, T31).

**Independent Test**: com relógio controlado, inscrição paga vencida → `EXPIRED`, `reserved` cai, `registration.expired.v1` publicado; em Pagamentos, pagamento `CANCELLED` e cobrança removida no stub.

### Tests for User Story 1 ⚠️ (escrever antes, ver falhar)

- [X] T015 [P] [US1] `REGT/registration/ExpirationJobIT.java`, com `MutableClock` e o job chamado direto (método público de `ExpirationJob`, sem esperar o agendamento):
  - `PENDING_PAYMENT` com `expiresAt <= agora` → `EXPIRED`, `reserved` − 1, versão + 1 e `registration.expired.v1` (validado contra `contracts/events/registration.expired.v1.json` por `REGT/support/ContractValidators.java`, `aggregateId` = `registrationId`);
  - `expiresAt` no futuro → nada;
  - fila não vazia com janela aberta → o primeiro é promovido na mesma transação (paga: `PENDING_PAYMENT` + `payment.requested.v1`; gratuita: `CONFIRMED`);
  - atividade paga a partir de `registrationClosesAt` → vaga livre, fila intacta;
  - inscrição que virou `CONFIRMED`/`CANCELLED`/`PAYMENT_REJECTED` entre a seleção e o bloqueio → nada (US1 cenário 7);
  - uma inscrição com falha (forçar uma violação numa delas) não impede as demais do lote; ERROR no log;
  - `GET /api/registrations/{id}` da inscrição `EXPIRED` validado contra `contracts/http/registrations.openapi.yaml` por `REGT/support/ContractValidators.java` (sem `expiresAt`)
- [X] T016 [P] [US1] `REGT/registration/ExpirationConcurrencyIT.java`: duas execuções do job em paralelo sobre as mesmas inscrições → cada uma expira uma vez, um único `registration.expired.v1` por inscrição, `reserved` coerente; expiração simultânea a `payment.approved.v1` e a cancelamento da mesma inscrição → exatamente uma transição vence (FR-003)
- [X] T017 [P] [US1] `PAYT/payment/PaymentExpirationIT.java` (no molde de `PAYT/payment/PaymentCancellationIT.java`), publicando `registration.expired.v1` em `registrations.events` pela credencial de administração:
  - `CHARGE_CREATED` → `CANCELLED`, `DELETE` no stub, `charge_removed_at` preenchido;
  - `PENDING_CREATION` (inclusive depois de `charge_skipped_expired`) → `CANCELLED` sem chamada ao provedor, e nenhuma cobrança criada depois (T31);
  - `registration.expired.v1` antes de `payment.requested.v1` → `CANCELLED` e o pedido atrasado ignorado (T31);
  - `APPROVED`, `REJECTED`, `EXPIRED`, `FAILED` → sem efeito;
  - mensagem repetida → sem efeito;
  - a mensagem valida contra `contracts/events/registration.expired.v1.json` (lado consumidor)
- [X] T018 [P] [US1] `PAYT/payment/ChargeAlreadyPaidIT.java`: para `registration.expired.v1` e para `registration.cancelled.v1`, com o stub recusando `DELETE /v3/payments/` (400) e a cobrança paga (`setCharge(id, "RECEIVED", valor)`) → pagamento continua `CHARGE_CREATED`, WARN `charge_already_paid` com `registrationId`, nada na DLQ; com a recusa e a cobrança não paga → retry (e DLQ ao esgotar), como antes. Atualizar `PAYT/payment/PaymentCancellationIT.java` se algum caso da S4 contradisser

### Implementation for User Story 1

- [X] T019 [US1] Em `REG/waitlist/WaitlistPromotion.java`, gravar `correlation_id = :correlation` (o `correlationId` do MDC, a causa) nas duas atualizações de promoção (R2); teste em `REGT/registration/PaidWaitlistPromotionIT.java` (acrescentar caso: a promovida guarda o `correlationId` da causa)
- [X] T020 [US1] Criar `REG/registration/ExpirationJob.java` (R1): `@Scheduled(fixedDelayString = "${eventhub.registration.expiration-interval:10s}")` chamando um método público `expireDue()`, que pega até `expiration-batch` ids por `findExpired(clock.instant(), batch)` e expira cada um num `TransactionTemplate` próprio: `activityOf` → `lockActivity` → `lockRegistration` → confere `PENDING_PAYMENT` e `expiresAt <= agora` → `markStatus(EXPIRED)` → `releaseSeat` → `outbox.write("registration.expired.v1", id, version, payload)` (`registrationId`, `activityId`, `participantId`) → `promotion.promote(activityId)`; MDC `correlationId` = `registration.correlation_id` e `registrationId` durante cada uma; INFO por expiração; exceção numa inscrição gera ERROR com `registrationId` e a classe da exceção, e o laço continua (T015, T016 verdes). Se `lockRegistration` não devolver `correlation_id`/`participant_id`, acrescentar ao `LockedRegistration` em `REG/registration/RegistrationRepository.java`
- [X] T020a [US1] FR-023: em `REGT/registration/RegistrationCancelIT.java`, cancelar inscrição `EXPIRED` e `PAYMENT_REJECTED` (estado preparado no banco) → 409 `registration-not-cancellable` validado contra `contracts/http/registrations.openapi.yaml` v0.4.0, nada muda, sem evento; depois, em `REG/registration/RegistrationService.java` `cancel`, recusar esses estados logo depois da repetição de `CANCELLED`
- [X] T021 [US1] Em `PAY/messaging/RegistrationEventsListener.java`, encaminhar `registration.expired.v1` para `cancellations.handle(...)`, como `registration.cancelled.v1` (R7); atualizar o javadoc da classe (T017 verde)
- [X] T022 [US1] Em `PAY/payment/PaymentCancellation.java`, no ramo `CHARGE_CREATED`: se `asaas.deletePayment` lançar `AsaasException` com status 4xx diferente de 404, consultar `asaas.getPayment(id)`; com `status` `CONFIRMED`/`RECEIVED`, não mudar o pagamento, logar WARN `charge_already_paid: remoção recusada, cobrança já paga registrationId={}` e retornar; senão relançar (T018 verde)

**Checkpoint**: US1 completa e testável sozinha: reserva abandonada libera a vaga e a cobrança some.

---

## Phase 4: User Story 2 - Pagamento recusado libera a vaga sem confirmar (Priority: P1)

**Goal**: webhooks de vencimento e recusa levam o pagamento a `EXPIRED`/`REJECTED` (com consulta e remoção no provedor) e publicam `payment.rejected.v1`; Inscrições leva a inscrição a `PAYMENT_REJECTED` e libera a vaga (RN03, T06).

**Independent Test**: com `CHARGE_CREATED`, `STUB.deliverEvent(id, "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED")` → pagamento `REJECTED` (`REFUSED`), cobrança removida no stub, `payment.rejected.v1`; em Inscrições, publicar esse evento → `PAYMENT_REJECTED` e `reserved` − 1.

### Tests for User Story 2 ⚠️

- [X] T023 [P] [US2] `PAYT/webhook/WebhookRejectionIT.java`:
  - `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` e `PAYMENT_OVERDUE` com `CHARGE_CREATED` e a cobrança não paga no stub → `REJECTED`/`REFUSED` e `EXPIRED`/`EXPIRED`, `DELETE` no stub, `charge_removed_at` preenchido, `webhook_event.result` = `REJECTED`/`EXPIRED`, `payment.rejected.v1` na outbox (validado contra `contracts/events/payment.rejected.v1.json`, `aggregateId` = `paymentId`, `correlationId` do pagamento);
  - cobrança paga no stub (`CONFIRMED`/`RECEIVED`) → 200, pagamento continua `CHARGE_CREATED`, `NOT_APPLIED`, WARN `webhook_not_applied` com o estado;
  - cobrança não encontrada (404) → 200, `NOT_APPLIED`, WARN `webhook_not_applied` com `NOT_FOUND`;
  - consulta com 500/tempo esgotado e remoção com 500 → 502, nada persistido (nem `webhook_event`), reenvio do mesmo `id` depois processa;
  - pagamento fora de `CHARGE_CREATED` → 200 sem consulta ao provedor;
  - evento repetido → 200 sem novo efeito;
  - vencimento ou recusa sem `payment.id` → 400
- [X] T024 [P] [US2] Em `PAYT/webhook/WebhookEdgeCasesIT.java`: trocar os casos que esperavam vencimento e recusa ignorados pela nova expectativa (ou removê-los, apontando para `WebhookRejectionIT`); `PAYMENT_DELETED` em `CANCELLED` → 200, `IGNORED`; em outro estado → 200, `IGNORED`, WARN `charge_deleted_externally`; `PAYMENT_DELETED` sem `payment.id` → 200 (nunca 400)
- [X] T025 [P] [US2] `REGT/registration/PaymentRejectionIT.java`, publicando `payment.rejected.v1` em `payments.events` pela credencial de administração (validado contra o schema, lado consumidor):
  - `PENDING_PAYMENT` → `PAYMENT_REJECTED` para cada `reason`, `reserved` − 1, versão + 1, nenhum evento de inscrição, promoção da fila (com a exceção da janela fechada paga);
  - `PENDING_PAYMENT` com `expiresAt` já vencido → `PAYMENT_REJECTED` igual;
  - `CONFIRMED`, `EXPIRED`, `CANCELLED`, `PAYMENT_REJECTED` → nada, INFO `payment_rejected_ignored` com `registrationId`, `paymentId` e estado;
  - mensagem repetida → nada;
  - inscrição desconhecida → retry e DLQ;
  - `GET /api/registrations/{id}` da inscrição `PAYMENT_REJECTED` validado contra `contracts/http/registrations.openapi.yaml` (sem `expiresAt`)
- [X] T026 [P] [US2] Em `REGT/registration/PaymentRejectionIT.java` (ou `ExpirationConcurrencyIT`): recusa simultânea a cancelamento e a aprovação da mesma inscrição → uma transição vence, vaga liberada uma vez

### Implementation for User Story 2

- [X] T027 [US2] Em `PAY/webhook/AsaasWebhookController.java`, exigir `payment.id` também para `PAYMENT_OVERDUE` e `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` (constante de eventos que exigem cobrança em `WebhookProcessing`); `PAYMENT_DELETED` continua sem exigir; atualizar o javadoc
- [X] T028 [US2] Em `PAY/webhook/WebhookProcessing.java` (R4): mapa `PAYMENT_OVERDUE` → (`EXPIRED`, `"EXPIRED"`) e `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` → (`REJECTED`, `"REFUSED"`); `Result` ganha `REJECTED`, `EXPIRED`, `NOT_APPLIED`; para esses tipos, achar o pagamento por `lockByAsaasPaymentId` (desconhecido → `UNKNOWN_CHARGE`), restaurar o `correlationId` do pagamento no MDC, fora de `CHARGE_CREATED` → `NO_EFFECT` sem consulta; senão `asaas.getPayment`: vazio → WARN `webhook_not_applied` com `NOT_FOUND` e `NOT_APPLIED`; `CONFIRMED`/`RECEIVED` → WARN `webhook_not_applied` com o estado e `NOT_APPLIED`; senão `asaas.deletePayment`, `payments.markRejected(id, status, reason, true)` e `outbox.write("payment.rejected.v1", paymentId, version, {registrationId, paymentId, reason})`, INFO; `PAYMENT_DELETED` → `IGNORED`, com WARN `charge_deleted_externally` se o pagamento existir e não estiver `CANCELLED` (sem consulta); falha do provedor continua subindo para o 502 do controlador (T023, T024 verdes)
- [X] T029 [US2] Em `REG/registration/PaymentResults.java`, `public void reject(UUID registrationId, UUID paymentId)` (R3): lê a atividade da inscrição sem bloqueio (desconhecida → exceção, retry e DLQ), `lockActivity`, `lockRegistration`; se `PENDING_PAYMENT` → `markStatus(PAYMENT_REJECTED)`, `releaseSeat`, `promotion.promote(activityId)`, INFO; senão INFO `payment_rejected_ignored` com `registrationId`, `paymentId` e estado. Injetar `RegistrationRepository` e `WaitlistPromotion`; atualizar o javadoc da classe (aprovação bloqueia só a inscrição; recusa bloqueia atividade e depois inscrição)
- [X] T030 [US2] Em `REG/replica/CoreEventsListener.java`, caso `payment.rejected.v1` → `payments.reject(registrationId, paymentId)` com `registrationId` no MDC (T025, T026 verdes)

**Checkpoint**: US1 e US2 funcionam de forma independente; a vaga volta em recusa e em expiração.

---

## Phase 5: User Story 3 - Provedor fora ou cadastro incompleto não deixa a inscrição presa (Priority: P1)

**Goal**: indisponibilidade do Asaas ou do Keycloak é repetida com limite e, ao esgotar, vira `FAILED` + `PROVIDER_UNAVAILABLE` sem DLQ; cadastro incompleto vira `FAILED` + `PROFILE_INCOMPLETE` na primeira tentativa (T17).

**Independent Test**: stub falhando em todas as tentativas → pagamento `FAILED`, `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`), DLQ vazia; stub falhando só na primeira → uma cobrança.

### Tests for User Story 3 ⚠️

- [X] T031 [P] [US3] `PAYT/payment/ChargeFailureIT.java`:
  - 500 em `GET /v3/customers` (ou `POST /v3/payments`) em todas as tentativas → `FAILED`, `failure_reason = PROVIDER_UNAVAILABLE`, `payment.rejected.v1` na outbox (schema), `messageId` marcado como processado, DLQ vazia;
  - 429 e tempo esgotado (`delayNext` acima do `read-timeout`) contam como indisponibilidade;
  - falha só nas primeiras tentativas, inclusive `failNextAfterEffect("POST /v3/payments", 500)` → uma cobrança no stub, `CHARGE_CREATED`;
  - 401 do provedor em todas as tentativas → DLQ, nenhum `FAILED` (erro de configuração, FR-013);
  - service account do Keycloak com segredo errado (propriedade do teste) → DLQ, nenhum `FAILED` (FR-013);
  - `registration.cancelled.v1` consumido entre as tentativas → o esgotamento não tem efeito: sem evento, INFO, mensagem concluída (FR-015)
- [X] T032 [P] [US3] `PAYT/payment/ProfileIncompleteIT.java`, com usuário de teste criado no Keycloak do teste (`IntegrationTestBase`): sem CPF/CNPJ, sem nome e inexistente (`participantId` aleatório) → `FAILED` + `PROFILE_INCOMPLETE` na primeira tentativa (uma única leitura no Keycloak, nenhuma chamada a `POST /v3/customers`); sem endereço → cobrança criada normalmente; `failNext("POST /v3/customers", 400)` → `PROFILE_INCOMPLETE`; nenhum dado de cadastro no log capturado
- [X] T033 [US3] Atualizar os testes da S4 listados na nota de T002: em `PAYT/payment/ChargeCreationIT.java` e `PAYT/payment/KeycloakUnavailableIT.java`, a falha que dura todas as tentativas passa a terminar em `FAILED` + `PROVIDER_UNAVAILABLE` com DLQ vazia (manter a pausa do contêiner do Keycloak, R10 corrigido em T001); manter as asserções de "nada pela metade" e de ausência de `stub_failure` no log e nos cabeçalhos

### Implementation for User Story 3

- [X] T034 [P] [US3] Criar `PAY/payment/ProviderUnavailableException.java` e `PAY/payment/ProfileIncompleteException.java` (RuntimeException com mensagem só de status/código, nunca corpo nem dados)
- [X] T035 [US3] Em `PAY/asaas/AsaasClient.java`: `ResourceAccessException` e respostas 5xx/429 viram `ProviderUnavailableException` (preservando status e código seguros na mensagem); `createCustomer` com 400 vira `ProfileIncompleteException`; os demais 4xx continuam `AsaasException`. Conferir que o tratamento de 502 em `PAY/webhook/AsaasWebhookController.java` captura também `ProviderUnavailableException` (acrescentar ao `catch`) _(feito: a indisponibilidade é classificada num só lugar, `ChargeFailure.unavailable`, que reconhece `AsaasException` 5xx/429, `ResourceAccessException` e `ProviderUnavailableException` na cadeia de causas; `AsaasClient` só converte o 400 de `/customers` em `ProfileIncompleteException`, e o 502 do webhook não muda)_
- [X] T036 [US3] Em `PAY/profile/PayerProfiles.java`: 404 do Keycloak vira `ProfileIncompleteException`; falha de conexão, tempo esgotado e 5xx/429, na leitura do usuário ou na obtenção do token (só quando a causa é I/O ou resposta 5xx/429 do endpoint de token), viram `ProviderUnavailableException`; cliente nulo, 401/403 e `invalid_client` continuam como `IllegalStateException` (retry e DLQ, FR-013), porque são credencial ou configuração errada
- [X] T037 [US3] Em `PAY/payment/AsaasCustomers.java`, antes de `asaas.createCustomer`, recusar o cadastro sem nome ou sem `cpfCnpj` com `ProfileIncompleteException` (endereço opcional, RF07)
- [X] T038 [US3] Criar `PAY/payment/ChargeFailure.java` (R6): `@Transactional public void fail(UUID messageId, UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt, UUID correlationId, String reason)` → `processed.markProcessed(messageId)` (repetida → retorna), `payments.insertPendingIfAbsent(...)`, `lockByRegistration`; se `PENDING_CREATION` → `markRejected(id, FAILED, reason, false)`, `payment.rejected.v1` na outbox, INFO; senão INFO "esgotamento sem efeito" com o estado (FR-015)
- [X] T039 [US3] Em `PAY/messaging/RegistrationEventsListener.java`: no `catch`, para `payment.requested.v1`, `ProfileIncompleteException` → `ChargeFailure.fail(..., "PROFILE_INCOMPLETE")`; `ProviderUnavailableException` com `retry.lastAttempt(message)` → `ChargeFailure.fail(..., "PROVIDER_UNAVAILABLE")`; qualquer outro caso, ou falha do próprio `ChargeFailure`, → `retry.fail(message, e)`. Ler o envelope uma vez para ter os campos no `catch`; MDC com `correlationId` e `registrationId` também nesse caminho (T031, T032, T033 verdes)

**Checkpoint**: nenhuma falha do provedor deixa vaga presa sem resposta; DLQ só para erro de configuração ou interno.

---

## Phase 6: User Story 4 - Pagamento tardio nunca confirma e fica rastreável (Priority: P1)

**Goal**: aprovação conferida no provedor leva `CANCELLED`/`REJECTED`/`EXPIRED` a `APPROVED` com `late_payment_recorded`; Inscrições não confirma; a consulta não mostra link de cobrança removida (T23).

**Independent Test**: pagamento `REJECTED` (ou `CANCELLED`, `EXPIRED`) com a cobrança paga no stub → webhook de aprovação → `APPROVED`, `payment.approved.v1`, consulta sem `invoiceUrl`; Inscrições com a inscrição `PAYMENT_REJECTED`/`EXPIRED` → `late_payment_ignored`.

### Tests for User Story 4 ⚠️

- [X] T040 [P] [US4] `PAYT/webhook/WebhookLateApprovalIT.java`: a partir de `CANCELLED`, `REJECTED` e `EXPIRED`, com o stub informando `RECEIVED` e o valor certo → `APPROVED`, `payment.approved.v1` (schema, versão maior que a do `payment.rejected.v1` anterior), WARN `late_payment_recorded` com `registrationId` e `paymentId`; com valor diferente ou não paga → 200, `NOT_CONFIRMED`; `APPROVED` não muda com novo webhook; `PAYMENT_DELETED` em `CANCELLED` → nada (US4 cenário 4); `registration.expired.v1`/`registration.cancelled.v1` em `APPROVED` → continua `APPROVED`
- [X] T041 [P] [US4] `PAYT/payment/PaymentQueryIT.java` (acrescentar casos, validando contra `contracts/http/payments.openapi.yaml` v0.2.0): `REJECTED`, `EXPIRED`, `FAILED` → `reason` presente, sem `invoiceUrl`; `APPROVED` com `charge_removed_at` preenchido → sem `invoiceUrl` e sem `reason`; `APPROVED` normal e `CHARGE_CREATED` → com `invoiceUrl`; `CANCELLED` → sem link nem `reason`; autorização e 404 como na S4
- [X] T042 [P] [US4] Em `REGT/registration/PaymentApprovalIT.java`: `payment.approved.v1` para inscrição `EXPIRED` e `PAYMENT_REJECTED` → nada, WARN `late_payment_ignored` (a regra da S4 já cobre; o teste prova os estados novos)

### Implementation for User Story 4

- [X] T043 [US4] Em `PAY/webhook/WebhookProcessing.java`, na aprovação: aceitar `CHARGE_CREATED`, `CANCELLED`, `REJECTED` e `EXPIRED` (demais → `NO_EFFECT`); nos três últimos, depois da confirmação no provedor, WARN `late_payment_recorded: aprovação tardia registrationId={} paymentId={}` antes de `markApproved` (T040 verde)
- [X] T044 [US4] Em `PAY/payment/PaymentController.java`: `PaymentView` ganha `reason`; `invoiceUrl` só em `CHARGE_CREATED`/`APPROVED` com `chargeRemovedAt` nulo; `reason` só em `REJECTED`, `EXPIRED`, `FAILED` (T041 verde)

**Checkpoint**: todas as histórias P1 completas.

---

## Phase 7: User Story 5 - Prazo da reserva nunca ultrapassa a janela da atividade (Priority: P2)

**Goal**: prova dedicada da RN08 (T22). A regra já existe desde a S4: os testes devem passar de primeira; se falharem, é bug a corrigir na causa.

**Independent Test**: atividade paga fechando antes de agora + TTL → `expiresAt = registrationClosesAt`; `dueDate` às 23h30 de São Paulo é o mesmo dia; inscrição depois do fechamento → 422.

- [X] T045 [P] [US5] T22 em Inscrições: marcar `REGT/registration/PaidRegistrationCreateIT.java` `aWindowClosingBeforeTheTtlCapsTheDeadline` como evidência de T22 (javadoc `T22, RN08`) e acrescentar ao mesmo arquivo o caso que falta: atividade **paga** com `registrationClosesAt` exato e depois (`MutableClock`) → 422 `registration-closed`, `reserved` inalterado, sem `payment.requested.v1`
- [X] T046 [P] [US5] T22 em Pagamentos: marcar o teste de `PAYT/payment/ChargeCreationIT.java` que verifica `dueDate = 2026-11-13` às 22h30 de Brasília como evidência de T22 (javadoc), sem criar arquivo novo

**Checkpoint**: T22 verificado.

---

## Phase 8: User Story 6 - Um mesmo identificador de correlação segue o fluxo até o fim (Priority: P2)

**Goal**: T32 e RQ06: o `correlationId` do pedido original aparece nas duas pontas em cada desfecho.

**Independent Test**: para expiração, recusa e falha, filtrar o log JSON capturado pelo `correlationId` e encontrar cada etapa.

- [X] T047 [P] [US6] Em `REGT/web/StructuredLoggingIT.java` (acrescentar casos, com `CapturedOutput`): inscrição paga criada com `X-Correlation-Id` fixo → a linha da expiração pelo job e `registration.expired.v1` trazem esse `correlationId`; `payment.rejected.v1` publicado com um `correlationId` → a linha de `PAYMENT_REJECTED` traz o mesmo; inscrição promovida → expiração com o `correlationId` da causa (R2)
- [X] T048 [P] [US6] Em `PAYT/web/StructuredLoggingIT.java` (acrescentar casos): webhook de recusa (sem cabeçalho de correlação) → linhas do webhook e `payment.rejected.v1` com o `correlationId` guardado no pagamento; `registration.expired.v1` → linha do cancelamento com o `correlationId` do envelope; `FAILED` por esgotamento → linha e evento com o `correlationId` do pedido

**Checkpoint**: T32 verificado.

---

## Phase 9: Polish & Cross-Cutting Concerns

- [X] T049 [P] Concorrência T08 estendida em `REGT/registration/RegistrationConcurrencyIT.java` (acrescentar caso): inscrições pagas e gratuitas, cancelamentos, `payment.approved.v1`, `payment.rejected.v1` e o job de expiração em paralelo na mesma atividade → `reserved` = `PENDING_PAYMENT` + `CONFIRMED` ≤ capacidade; fila não vazia sem vaga livre, salvo as exceções da S3/S4 (SC-006)
- [X] T050 [P] Dados pessoais e segredos (T21) em `PAYT/PersonalDataIT.java` (acrescentar casos): nos caminhos de `PROFILE_INCOMPLETE`, `PROVIDER_UNAVAILABLE`, `charge_already_paid` e webhooks de recusa, nenhum nome, CPF, endereço ou e-mail dos participantes de teste aparece no log, na outbox, nas filas de retry nem na DLQ
- [X] T051 [P] Contratos de saída: em `REGT/outbox/OutboxEnvelopeContractIT.java` e `PAYT/outbox/OutboxEnvelopeContractIT.java`, incluir `registration.expired.v1` e `payment.rejected.v1` na validação de envelope e payload contra `contracts/events/`
- [ ] T052 Criar `scripts/s5-smoke.sh` (no molde de `scripts/s4-smoke.sh`) com o roteiro do passo 3 de `specs/008-payment-failures-expiration/quickstart.md`: expiração por atividade que fecha em cerca de 70 s (sem mudar `REGISTRATION_TTL`), recusa e vencimento por `POST /__stub/payments/{id}/events/{type}`, aprovação tardia, provedor fora (`docker compose stop asaas-stub` por último, `start` no fim), conferência de `correlationId` em `docker compose logs`; termina rodando `scripts/s4-smoke.sh`
- [ ] T053 [P] Configuração por ambiente (FR-001, FR-012): em `docker-compose.yml`, no `environment:` de `registrations`, `REGISTRATION_EXPIRATION_INTERVAL: ${REGISTRATION_EXPIRATION_INTERVAL:-10s}` e, no de `payments`, `EVENTHUB_CONSUMER_RETRY_DELAYS: ${PAYMENTS_RETRY_DELAYS:-5s,30s,2m}`; as duas no `.env.example`, comentadas com o padrão; se a ligação relaxada não pegar `EVENTHUB_CONSUMER_RETRY_DELAYS`, usar `retry-delays: ${PAYMENTS_RETRY_DELAYS:5s,30s,2m}` em `payments/src/main/resources/application.yml` (conferir subindo o Compose); conferir `scripts/check-secrets.sh` com os nomes de log novos (`charge_already_paid`, `webhook_not_applied`, `late_payment_recorded`, `payment_rejected_ignored`)
- [ ] T054 Documentação normativa no mesmo PR (FR-022, constituição I), conforme "Documentação no mesmo PR" de `specs/008-payment-failures-expiration/plan.md` (§8.2 e ADR-005 já emendados em T001a): `docs/PRD.md` (§8.4 sem a nota "da S5" e item 9; RF07; §12.1; matriz §15 com a coluna Spec para RF07, RN02, RN03, RN08, RQ04, RQ06, T06, T07, T17, T22, T23, T31, T32), `docs/ADR.md` (ADR-003, ADR-006), `docs/Arquitetura-Diagrama-C4-N2.mmd` (rótulos `payment.rejected` e `registration.expired`); nomes de eventos e estados idênticos nos três
- [ ] T055 [P] Atualizar `CLAUDE.md`: S5 implementada, `scripts/s5-smoke.sh` e, em "Pontos que só aparecem lendo vários documentos", o job de expiração, a remoção da cobrança no webhook de vencimento e recusa (com `charge_already_paid`) e o `FAILED` no lugar da DLQ para indisponibilidade
- [ ] T056 Validação final: `docker compose down && ./mvnw verify` verde; `docker compose up -d --build --wait`, `scripts/s5-smoke.sh` e `scripts/check-secrets.sh` sem falha; marcar no `quickstart.md` as evidências

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: sem dependência; T001a antes de qualquer tarefa de implementação.
- **Foundational (Phase 2)**: depende do Setup; bloqueia todas as histórias.
- **US1 a US4 (Phases 3 a 6, P1)**: dependem só da Phase 2. Inscrições e Pagamentos só se encontram nos contratos.
- **US5, US6 (Phases 7, 8, P2)**: US5 independente; US6 depende de US1 (job), US2 (recusa) e US3 (`FAILED`) para ter o que logar.
- **Polish (Phase 9)**: depois das histórias; T054 e T055 podem começar quando US1 a US4 estiverem verdes.

### Story Dependencies

- **US1**: só Phase 2. Usa T011 (`markStatus`, `findExpired`), T012 (`markCancelled` com remoção), T014 (ligação).
- **US2**: só Phase 2. Usa T008, T010 (stub `deliverEvent`), T012 (`markRejected`), T014.
- **US3**: só Phase 2. Usa T009 (`lastAttempt`), T012.
- **US4**: depende de US2 para o estado `REJECTED`/`EXPIRED` com `charge_removed_at` e de US1 (T022) para `CANCELLED` com remoção; os testes podem preparar o estado direto no banco, então podem ser escritos em paralelo.
- `WebhookProcessing.java` é tocado por T028 (US2) e T043 (US4): fazer em sequência.
- `RegistrationEventsListener.java` é tocado por T021 (US1) e T039 (US3): fazer em sequência.

### Within Each User Story

- Testes primeiro, vermelhos; depois a implementação na ordem listada; checkpoint com o módulo verde.

### Parallel Opportunities

- Phase 2: T003 a T006 juntos; T007, T008, T011, T012, T013 juntos.
- Depois da Phase 2: US1 (Inscrições: T015, T016, T019, T020) em paralelo com US2 do lado Pagamentos (T023, T024, T027, T028) e US3 (T031 a T039).
- Dentro de cada história, todos os testes marcados [P].

---

## Parallel Example: User Story 1

```bash
# Testes da US1 juntos (arquivos diferentes):
Task: "ExpirationJobIT em registrations/src/test/java/eventhub/registrations/registration/ExpirationJobIT.java"
Task: "ExpirationConcurrencyIT em registrations/src/test/java/eventhub/registrations/registration/ExpirationConcurrencyIT.java"
Task: "PaymentExpirationIT em payments/src/test/java/eventhub/payments/payment/PaymentExpirationIT.java"
Task: "ChargeAlreadyPaidIT em payments/src/test/java/eventhub/payments/payment/ChargeAlreadyPaidIT.java"

# Implementação em paralelo por serviço:
Task: "ExpirationJob + WaitlistPromotion (Inscrições)"
Task: "RegistrationEventsListener + PaymentCancellation (Pagamentos)"
```

## Parallel Example: User Story 2

```bash
Task: "WebhookRejectionIT em payments/src/test/java/eventhub/payments/webhook/WebhookRejectionIT.java"
Task: "PaymentRejectionIT em registrations/src/test/java/eventhub/registrations/registration/PaymentRejectionIT.java"
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Phases 1 e 2.
2. Phase 3 (US1): a reserva abandonada deixa de prender a vaga, que é o maior risco aceito na S4.
3. **Parar e validar**: `./mvnw -pl registrations,payments -am verify` e o passo 1 do smoke.

### Incremental Delivery

1. US1 (expiração) → US2 (recusa) → US3 (provedor fora) → US4 (tardio): cada uma fecha um desfecho negativo da Saga e é demonstrável sozinha.
2. US5 e US6: provas dedicadas (T22, T32).
3. Polish: concorrência estendida, dados pessoais, contratos de saída, smoke, documentação.

### Notes

- [P] = arquivos diferentes, sem dependência pendente.
- Commits convencionais por tarefa ou grupo lógico (`test:`, `feat:`, `docs:`).
- Teste da S4 que mude de expectativa é atualizado, nunca apagado sem substituto (T002, T024, T033).
- Migrações aplicadas são imutáveis: correção é nova migração.

## Phase 10: Convergence

- [x] T057 Provar em `PAYT/payment/KeycloakTokenUnavailableIT.java` (contexto próprio, com o endpoint de token apontado para o stub do Asaas com `failNext` 503 e para uma porta fechada; a base registra `spring.security.oauth2.client.provider.keycloak.token-uri` e prevalece sobre a subclasse, como visto em `KeycloakCredentialIT`, então usar um provider próprio na registration `payments-service` — `spring.security.oauth2.client.registration.payments-service.provider` — que a base não registra) que falha de conexão e 5xx no endpoint de token da service account terminam em `FAILED` com `PROVIDER_UNAVAILABLE` depois das tentativas, sem DLQ; se o código de erro do Spring para 5xx não for `server_error`/`temporarily_unavailable`, ajustar a classificação em `PAY/profile/PayerProfiles.java` per FR-012 (partial)
