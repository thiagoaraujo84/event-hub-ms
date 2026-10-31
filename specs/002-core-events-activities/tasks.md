# Tasks: Núcleo — eventos e atividades publicáveis (S1)

**Input**: `specs/002-core-events-activities/` (plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md)

**Prerequisites**: plan.md, spec.md. Contratos já existem em `contracts/events/*.json` e `contracts/http/core.openapi.yaml`.

**Tests**: obrigatórios. A constituição (princípio V) exige test-first: cada teste é escrito e visto falhando antes do código que o satisfaz. Testes de integração usam PostgreSQL, RabbitMQ e Keycloak reais em contêiner e tokens reais (nunca `jwt()` do spring-security-test).

**Organization**: tarefas agrupadas por user story. A ordem das fases segue as dependências (US5 → US1 → US2 → US3; US4, US6 e US7 dependem só da Fundação).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência de tarefa incompleta)
- **[Story]**: US1 a US7, conforme `spec.md`
- Pacotes Java: `eventhub.core` em `core/src/main/java/eventhub/core/`, `eventhub.gateway` em `gateway/src/main/java/eventhub/gateway/`. Testes em `core/src/test/java/eventhub/core/` e `gateway/src/test/java/eventhub/gateway/`.

---

## Phase 1: Setup

**Purpose**: esqueleto Maven multimódulo, contêineres e variáveis de ambiente.

- [ ] T001 Criar `pom.xml` pai na raiz (módulos `gateway` e `core`; BOMs Spring Boot 4.1.x e Spring Cloud 2025.1.x; Java 25) e o Maven Wrapper (`mvnw`, `.mvn/`). Confirmar no Context7 as versões exatas e os nomes dos starters do Spring Boot 4 (modularizados; não presumir os nomes da linha 3.x) para T002 e T003 (plan.md, Riscos)
- [ ] T002 Criar `core/pom.xml` com o starter de web MVC do Spring Boot 4 (nome confirmado na T001), `oauth2-resource-server`, `actuator`, `jdbc`, `amqp`, `flyway-core` + `flyway-database-postgresql`, driver PostgreSQL; testes: `spring-boot-starter-test`, Testcontainers (PostgreSQL, RabbitMQ). Virtual threads ligadas em `core/src/main/resources/application.yml` (`spring.threads.virtual.enabled: true`)
- [ ] T003 Criar `gateway/pom.xml` com o starter do Spring Cloud Gateway Server WebMVC (nome confirmado na T001), `oauth2-resource-server`, `actuator`; testes: `spring-boot-starter-test`
- [ ] T004 **Aprovação do usuário**: pedir autorização para as dependências novas (`com.github.dasniko:testcontainers-keycloak`, `com.networknt:json-schema-validator`, `com.atlassian.oai:swagger-request-validator-core`, contêiner `zricethezav/gitleaks`). Só depois adicionar as três primeiras em escopo `test` a `core/pom.xml` (e `testcontainers-keycloak` a `gateway/pom.xml`)
- [ ] T005 [P] Criar `core/Dockerfile` multi-stage (`eclipse-temurin:25`, build com `./mvnw -pl core -am`)
- [ ] T006 [P] Criar `gateway/Dockerfile` multi-stage (`eclipse-temurin:25`, build com `./mvnw -pl gateway -am`)
- [ ] T007 [P] Acrescentar a `.env.example` as variáveis de `core` e `gateway` (URL do banco, `jwk-set-uri` interna, `iss` público, RabbitMQ, `CORE_PORT=8081`), sem segredos reais novos
- [ ] T008 Acrescentar `core` e `gateway` a `docker-compose.yml` com healthcheck em `/actuator/health`; `nginx` passa a depender de `gateway`; ajustar `infra/nginx/default.conf` para encaminhar `/api/` ao Gateway; publicar o Núcleo só em loopback (`127.0.0.1:${CORE_PORT:-8081}:8080`) para o roteiro provar o acesso direto sem o Gateway (quickstart passo 10)
- [ ] T009 [P] Acrescentar `organizer2@eventhub.local` (`id` `00000000-0000-4000-8000-000000000004`, papel `ORGANIZER`) a `infra/keycloak/eventhub-realm.json`, mantendo os `id` fixos existentes (research R1, R7)
- [ ] T079 Completar `core/src/main/resources/application.yml` (criado em T002) e criar `gateway/src/main/resources/application.yml`, depois de T007 e antes de T010: Núcleo com `spring.datasource` (banco `core`, usuário `core`), `spring.flyway`, `spring.rabbitmq` e `jwk-set-uri` interna + `iss` público; Gateway com `jwk-set-uri` e `iss`. Todos os valores vêm de variáveis de ambiente definidas em T007/T008, sem valor padrão que seja segredo (plan.md, Estrutura); no Núcleo e no Gateway, `management.endpoints.web.exposure.include=health` e `management.endpoint.health.show-details=never` (FR-026); no Núcleo, `spring.jackson.deserialization.fail-on-unknown-properties: true`, para campo desconhecido no corpo virar 400 (FR-031), e Jackson com `WRITE_DATES_AS_TIMESTAMPS` desligado e instantes serializados em UTC (FR-032)
- [ ] T010 Configurar logs JSON nos dois módulos: `logging.structured.format.console=logstash` e `service` em `logging.structured.json.add` em `core/src/main/resources/application.yml` e `gateway/src/main/resources/application.yml` (research R9)

---

## Phase 2: Foundational (bloqueia todas as user stories)

**Purpose**: schema, suporte de teste, segurança JWT, correlação, erros e o lado de escrita da outbox.

**⚠️ CRITICAL**: nenhuma user story começa antes desta fase.

- [ ] T011 Criar `core/src/test/java/eventhub/core/support/IntegrationTestBase.java`: Testcontainers (PostgreSQL 17, RabbitMQ 4.1, Keycloak importando `infra/keycloak/eventhub-realm.json`), cliente de teste com *direct access grants* criado pela Admin API, e helper que obtém tokens reais por usuário de seed (participant, organizer, organizer2, admin)
- [ ] T012 Criar `core/src/main/resources/db/migration/V1__schema.sql` conforme `data-model.md`, com os CHECK verbatim: `event.ends_at > event.starts_at`; `activity.ends_at > starts_at`; `registration_opens_at < registration_closes_at <= starts_at`; `price >= 0` (`numeric(9,2)`); `capacity >= 1`; `status IN ('DRAFT','PUBLISHED','CANCELLED')`; `event.title` varchar(200) 1–200; `event.description` varchar(5000) 1–5000; `organization.name` varchar(120) não vazio; PK `organization_member(organization_id, user_id)`; tabela `idempotency_key` com PK (`user_id`, `key`), `key` varchar(100) (1–100 ASCII imprimíveis sem espaço, 0x21–0x7E), `request_hash` char(64), `resource_id` uuid e `response_body` jsonb, ambos anuláveis até o commit (o id do recurso é gerado antes do insert e o corpo é gravado por `UPDATE` na mesma transação); índices `organization_member(user_id)`, `activity(event_id, starts_at)`, parcial `outbox(id) WHERE published_at IS NULL`; `outbox.message_id` unique
- [ ] T013 [P] Escrever teste `core/src/test/java/eventhub/core/web/CorrelationIdFilterTest.java`: UUID válido é mantido; ausente ou inválido gera novo; vai para o MDC `correlationId` e para a resposta `X-Correlation-Id` (FR-027)
- [ ] T014 Implementar `core/src/main/java/eventhub/core/web/CorrelationIdFilter.java` (research R9)
- [ ] T015 [P] Escrever teste de integração `core/src/test/java/eventhub/core/web/SecurityIT.java`: sem token, token inválido e token expirado em rota protegida → 401 `ProblemDetail`; token válido sem nenhum dos três papéis → 403 em qualquer rota de `/api` (inclusive `GET /events`, `GET /activities` e `GET /me/organizations`); token assinado por outro realm (criado pela Admin API no mesmo contêiner) ou com `iss` diferente → 401; `GET /actuator/health` → 200 sem token, corpo só com `status`; `/actuator/env` e `/actuator/metrics` → 404 (FR-011, FR-014, FR-015, FR-016, FR-026, T11)
- [ ] T016 Implementar `core/src/main/java/eventhub/core/web/SecurityConfig.java` (resource server, `jwk-set-uri` interna, `iss` público, `realm_access.roles` → `ROLE_PARTICIPANT|ROLE_ORGANIZER|ROLE_ADMIN`; na rota, `hasAnyRole` dos três papéis em todo `/api` e `hasRole('ORGANIZER')` só em `createEvent`; `createActivity` e as escritas sobre recurso existente decidem no serviço, research R4) e `ProblemDetailHandler.java` (RFC 9457, tipos do OpenAPI): JSON malformado ou campo desconhecido → 400 `validation`, `Content-Type` errado → 415, id de rota que não é UUID → 400 `validation` (FR-031); exceção inesperada → 500 com problema genérico, sem pilha, SQL ou nome de tabela; 401, 403 e 422 `idempotency-key-reuse` logados em WARN com `correlationId`, `sub`, rota e status, sem corpo, token, `Authorization` nem valor de `Idempotency-Key` (FR-028). `/actuator/health` sem autenticação
- [ ] T017 [P] Escrever teste `core/src/test/java/eventhub/core/outbox/OutboxWriterTest.java` (com PostgreSQL real): grava linha com envelope do ADR-008 (`messageId`, `type`, `occurredAt`, `correlationId` do MDC, `aggregateId`, `aggregateVersion`); a linha não existe se a transação faz rollback (FR-021)
- [ ] T018 Implementar `core/src/main/java/eventhub/core/outbox/OutboxWriter.java` com `JdbcClient`, exigindo transação ativa
- [ ] T019 [P] Escrever teste `core/src/test/java/eventhub/core/idempotency/IdempotencyServiceIT.java` (PostgreSQL real): mesma chave, mesmo usuário e mesmo `request_hash` → devolve o 201 original guardado, sem executar a criação de novo; mesma chave com `request_hash` diferente → 422 `idempotency-key-reuse`; mesma chave de outro usuário → independente; duas chamadas concorrentes com a mesma chave → um só recurso e a mesma resposta nas duas; rollback da criação não consome a chave; chave fora de 1–100 ASCII imprimíveis sem espaço, 0x21–0x7E → 400; a repetição devolve também o mesmo `Location`; repetição depois de o usuário perder o vínculo → 403 (organização existente) e não a resposta guardada (FR-001, FR-006)
- [ ] T020 Implementar `core/src/main/java/eventhub/core/idempotency/IdempotencyService.java` e `IdempotencyKeyRepository.java`: chamado só depois da autorização (papel, vínculo e visibilidade do evento pai, research R4/R12), então quem perdeu a permissão nunca recebe a resposta guardada; `INSERT ... ON CONFLICT DO NOTHING` na transação da criação, antes de inserir o recurso; o `Location` da repetição é montado a partir de `resource_id`; SHA-256 de método + caminho + corpo JSON reserializado com chaves ordenadas; gera o `id` do recurso antes e grava o corpo do 201 por `UPDATE` na mesma transação. Marcar `ponytail:` "sem expiração, job de limpeza se a tabela crescer" (research R12)
- [ ] T021 [P] Criar `core/src/test/java/eventhub/core/support/ContractValidators.java`: validação de payload contra `contracts/events/<type>.json` (networknt) e de resposta HTTP contra `contracts/http/core.openapi.yaml` (swagger-request-validator-core)
- [ ] T022 [P] Criar a classe principal `core/src/main/java/eventhub/core/CoreApplication.java` com um bean `java.time.Clock` (`Clock.systemUTC()`), para a trava de edição ser testável com relógio fixo (research R5)

**Checkpoint**: aplicação sobe, valida JWT, devolve erros no formato de problema HTTP e grava na outbox.

---

## Phase 3: User Story 5 — Organizador vê as próprias organizações, vindas do seed (P1)

**Goal**: organizações e vínculos de seed, um `organization.member-added.v1` por vínculo na outbox, listagem das organizações do usuário e a checagem de vínculo usada pelas demais stories.

**Independent Test**: subir do zero; ver uma linha de outbox por vínculo; como `organizer@`, `GET /api/me/organizations` devolve só "Organização Demo".

### Tests (escrever primeiro, ver falhar)

- [ ] T023 [P] [US5] `core/src/test/java/eventhub/core/organization/SeedIT.java`: após migrar, existem as duas organizações e dois vínculos; uma linha `organization.member-added.v1` por vínculo, `aggregateVersion` 1, payload válido contra `contracts/events/organization.member-added.v1.json` e sem dados pessoais; reaplicar as migrações não duplica nada (FR-018, FR-020)
- [ ] T024 [P] [US5] `core/src/test/java/eventhub/core/organization/OrganizationControllerIT.java`: `GET /me/organizations` devolve só as organizações do `sub` (organizer → Demo; organizer2 → Outra); usuário sem vínculo → lista vazia (FR-019)

### Implementation

- [ ] T025 [US5] Criar `core/src/main/resources/db/migration/V2__seed_dev_data.sql`: organizações "Organização Demo" (`10000000-0000-4000-8000-000000000001`) e "Outra Organização" (`…000002`); vínculos `organizer@` → Demo e `organizer2@` → Outra; uma linha de `outbox` por vínculo com `messageId` fixo e `aggregate_id` = `"<organizationId>:<userId>"` (data-model, research R7)
- [ ] T026 [P] [US5] Criar `core/src/main/java/eventhub/core/organization/OrganizationRepository.java` (`JdbcClient`: organizações do usuário; `isMember(organizationId, userId)`)
- [ ] T027 [US5] Criar `core/src/main/java/eventhub/core/organization/OrganizationController.java` (`listMyOrganizations`, `GET /api/me/organizations`) conforme o OpenAPI
- [ ] T028 [US5] Criar `core/src/main/java/eventhub/core/organization/OrganizationAccess.java`: aplica, numa só chamada e nesta ordem, a visibilidade (rascunho ou cancelado sem vínculo → 404) e depois o papel `ORGANIZER` e o vínculo (→ 403), consultando `organization_member` a cada requisição, sem cache (research R4)

**Checkpoint**: seed e vínculo funcionam; base de autorização de domínio pronta.

---

## Phase 4: User Story 1 — Organizador cria, edita e publica eventos (P1) 🎯 MVP

**Goal**: ciclo `DRAFT → PUBLISHED` do evento, edição e `event.published.v1` via outbox.

**Independent Test**: como `organizer@`, criar evento (não aparece na consulta de participante), publicá-lo, ver `event.published.v1` na outbox e republicar sem novo evento.

### Tests (escrever primeiro, ver falhar)

- [ ] T029 [P] [US1] `core/src/test/java/eventhub/core/event/EventValidationTest.java`: término não posterior ao início, título vazio ou > 200, descrição vazia ou > 5000 → erro por campo (FR-005)
- [ ] T030 [P] [US1] `core/src/test/java/eventhub/core/event/EventLifecycleIT.java`: criar → 201 `DRAFT` associado à organização; publicar → 200 `PUBLISHED` e uma linha `event.published.v1` (`aggregateId` = `eventId`, payload `eventId` + `organizationId`, válido pelo schema); publicar de novo → 200 sem nova linha; publicar `CANCELLED` → 409 (o estado `CANCELLED` entra por `UPDATE` direto no banco do teste, porque cancelar é da S7); editar título, descrição e período de `DRAFT` e `PUBLISHED` sem gerar evento; o `X-Correlation-Id` enviado aparece em `outbox.correlation_id` e no envelope publicado (FR-027, SC-007); editar ou publicar rascunho de outra organização → 404 e recurso publicado de outra organização → 403, sem alteração; corpo JSON malformado ou com campo desconhecido (ex. `organizationId`) → 400 `validation`, `Content-Type: text/plain` → 415, `eventId` que não é UUID → 400 (FR-031); instantes enviados com fuso `-03:00` voltam em UTC com sufixo `Z`, mesmo instante e sem perder precisão (FR-032); resposta validada contra o OpenAPI (FR-001 a FR-003, FR-012, FR-015)
- [ ] T031 [P] [US1] `core/src/test/java/eventhub/core/event/EventCreateIdempotencyIT.java`: `POST /organizations/{id}/events` duas vezes com a mesma `Idempotency-Key` e o mesmo corpo → 201 idêntico e um único evento na listagem da organização; mesma chave com corpo diferente → 422; sem chave, duas chamadas criam dois eventos; 400 de validação não consome a chave; a repetição devolve o mesmo `Location` (FR-001)
- [ ] T032 [P] [US1] `core/src/test/java/eventhub/core/event/EventConcurrencyIT.java`: dois pedidos concorrentes de publicação do mesmo evento geram uma única transição e uma única linha de outbox
- [ ] T033 [P] [US1] `core/src/test/java/eventhub/core/event/EventPeriodConflictIT.java`: alterar o período de modo que atividade não cancelada fique fora → 400 `event-period-conflict` com erro por campo; editar evento `CANCELLED` → 409 `event-cancelled`, com o estado montado por `UPDATE` direto no banco do teste (cancelar é da S7); as atividades usadas nos cenários de período entram por `INSERT` direto no banco do teste, porque `ActivityService` só existe na Fase 5 (criar atividade em evento `CANCELLED` é provado em T040); membro ainda lê o evento cancelado e não membro recebe 404 (FR-004, data-model)

### Implementation

- [ ] T034 [P] [US1] Criar `core/src/main/java/eventhub/core/event/Event.java` (record) e `EventStatus.java` (`DRAFT`, `PUBLISHED`, `CANCELLED`)
- [ ] T035 [US1] Criar `core/src/main/java/eventhub/core/event/EventRepository.java`: insert; update com `version = version + 1 ... RETURNING`; publicação por `UPDATE ... WHERE status = 'DRAFT'` (só um pedido transita, research R5); `findForUpdate(id)` com `SELECT ... FOR UPDATE`; consulta de atividades fora do novo período
- [ ] T036 [US1] Criar `core/src/main/java/eventhub/core/event/EventService.java`: criar (404 se organização não existe), editar, publicar; cada comando em uma transação que começa com `findForUpdate` do evento (research R5); criação usa `IdempotencyService`; publicação grava `event.published.v1` com `OutboxWriter`; em escrita sobre evento existente, a ordem é visibilidade e depois papel e vínculo, via `OrganizationAccess` (research R4): rascunho que o chamador não vê → 404 qualquer que seja o papel, publicado sem papel ou de organização alheia → 403; criação: sem `ORGANIZER` ou sem vínculo com organização existente → 403, organização inexistente → 404; a leitura por id (`getEvent`) e a listagem da organização já aplicam a visibilidade (404 a não membro em rascunho ou cancelado) (research R4)
- [ ] T037 [US1] Criar `core/src/main/java/eventhub/core/event/EventController.java`: `createEvent`, `updateEvent`, `getEvent`, `publishEvent`, `listOrganizationEvents` conforme `contracts/http/core.openapi.yaml` (v0.3.0, com `Idempotency-Key` em `createEvent`); erros em `ProblemDetail` por campo

**Checkpoint**: MVP — evento publicável de ponta a ponta no Núcleo.

---

## Phase 5: User Story 2 — Organizador cadastra, altera e publica atividades (P1)

**Goal**: atividades com janela de inscrição, publicação só em evento publicado, trava de edição após `registrationOpensAt` e eventos `activity.published.v1` e `activity.updated.v1` com estado completo.

**Independent Test**: criar atividade gratuita e paga em evento publicado, publicar, alterar capacidade e conferir `activity.updated.v1` com `aggregateVersion` maior; dados inválidos retornam erro por campo.

### Tests (escrever primeiro, ver falhar)

- [ ] T038 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityValidationTest.java`: término ≤ início; `capacity < 1`; `price < 0`; janela ausente, invertida ou com encerramento depois do início; período fora do evento; título vazio ou > 200 → erro por campo, nada persistido (FR-007)
- [ ] T039 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityEditLockTest.java` com `Clock` fixo: `DRAFT` → tudo editável; `PUBLISHED` antes de `registrationOpensAt` → tudo editável; `PUBLISHED` a partir de `registrationOpensAt` → só `capacity` e `registrationClosesAt`; qualquer outro campo diferente do persistido → 409 `activity-registration-open` com `errors[]` dos campos travados e nada aplicado, inclusive em pedido misto (FR-008)
- [ ] T040 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityLifecycleIT.java`: criar → `DRAFT`; publicar em evento `DRAFT` → 409 `event-not-published`; publicar → 200 e `activity.published.v1` com estado completo (`price` como string `"25.50"`, válido pelo schema); republicar → 200 sem nova linha; editar `PUBLISHED` → `activity.updated.v1` com `aggregateVersion` maior e estado completo; editar `DRAFT` → nenhuma linha; editar ou publicar atividade `CANCELLED` → 409 `activity-cancelled`, e criar atividade em evento `CANCELLED` → 409 `event-cancelled`, com os estados montados por `UPDATE` direto no banco do teste (cancelar é da S7) (FR-004); capacidade menor que vagas ocupadas é aceita (Núcleo não conhece reservas); campo desconhecido (ex. `eventId` no corpo) → 400 e `activityId` que não é UUID → 400 (FR-031); `registrationOpensAt` enviado com fuso diferente do persistido, mas o mesmo instante, não conta como campo travado alterado (FR-008, FR-032)
- [ ] T041 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityCreateIdempotencyIT.java`: mesmo comportamento da criação de evento para `POST /events/{id}/activities`; a mesma chave usada em outro evento pai ou em `createEvent` → 422 `idempotency-key-reuse` (FR-006)
- [ ] T042 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityConcurrencyIT.java`: publicação concorrente da mesma atividade gera uma transição e uma linha de outbox

- [ ] T080 [P] [US2] `core/src/test/java/eventhub/core/activity/ActivityEditPublishConcurrencyIT.java`: edição e publicação concorrentes da mesma atividade `DRAFT` (barreira nos dois pedidos): ou a edição vem antes e a publicação publica o estado editado, ou a publicação vem antes e a edição gera `activity.updated.v1` com `aggregateVersion` maior; nunca uma edição sem evento. Segundo cenário: criar atividade e mudar o período do evento ao mesmo tempo nunca deixa atividade fora do período (FR-008, research R5)

### Implementation

- [ ] T043 [P] [US2] Criar `core/src/main/java/eventhub/core/activity/Activity.java` (record) e `ActivityStatus.java`
- [ ] T044 [US2] Criar `core/src/main/java/eventhub/core/activity/ActivityValidator.java` (FR-007, período dentro do evento)
- [ ] T045 [US2] Criar `core/src/main/java/eventhub/core/activity/ActivityEditPolicy.java`: aplica a tabela da trava de edição usando o `Clock` injetado
- [ ] T046 [US2] Criar `core/src/main/java/eventhub/core/activity/ActivityRepository.java`: insert, update com `version + 1 RETURNING`, publicação por `UPDATE ... WHERE status = 'DRAFT'`, `findForUpdate(id)` com `SELECT ... FOR UPDATE`; e em `EventRepository.java` `findForShare(id)` com `FOR SHARE`
- [ ] T047 [US2] Criar `core/src/main/java/eventhub/core/activity/ActivityService.java`: criar, editar, publicar; transação única; criação usa `IdempotencyService`; grava `activity.published.v1` e `activity.updated.v1` (estado completo, PRD §9) na outbox; cada comando trava primeiro o evento pai com `findForShare` e depois a atividade com `findForUpdate`, nessa ordem (research R5); a ordem de checagem em escrita é visibilidade e depois papel e vínculo (404 em rascunho que o chamador não vê, qualquer papel; 403 em publicado sem papel ou alheio); na criação, o recurso checado é o evento pai: pai rascunho ou cancelado que o chamador não vê → 404 qualquer papel, pai publicado sem papel ou alheio → 403, pai inexistente → 404 (research R4); `getActivity` e `listEventActivities` já aplicam a visibilidade de leitura (404 a não membro em rascunho ou cancelado)
- [ ] T048 [US2] Criar `core/src/main/java/eventhub/core/activity/ActivityController.java`: `createActivity`, `updateActivity`, `getActivity`, `publishActivity`, `listEventActivities` conforme o OpenAPI (`Idempotency-Key` em `createActivity`)

**Checkpoint**: atividades publicáveis com contrato de eventos validado.

---

## Phase 6: User Story 3 — Qualquer pessoa consulta eventos e atividades publicados (P1)

**Goal**: consulta pública de publicados, 404 para rascunho de não membro, visão completa para membros.

**Independent Test**: com evento e atividades publicados e um rascunho, o participante vê só os publicados e recebe 404 no rascunho por id.

### Tests (escrever primeiro, ver falhar)

- [ ] T049 [P] [US3] `core/src/test/java/eventhub/core/event/PublicQueryIT.java`: `GET /events` lista só `PUBLISHED`, ordenado por `startsAt`; `GET /activities?eventId=` lista só atividades `PUBLISHED` de eventos `PUBLISHED`, com horário, preço, capacidade, janela e `waitlistEnabled`, sem dado de participante; respostas validadas contra o OpenAPI (FR-011, T01 parte do Núcleo)
- [ ] T050 [P] [US3] `core/src/test/java/eventhub/core/event/VisibilityIT.java`: rascunho de evento ou atividade consultado por id por não membro → 404 igual ao de id inexistente (FR-012, SC-005); membro vê todos os estados em `GET /organizations/{id}/events`, `GET /events/{id}/activities` e por id (FR-013); rascunho de outra organização → 404

### Implementation

- [ ] T051 [US3] Acrescentar a `EventRepository.java` e `ActivityRepository.java` as consultas de publicados e por organização; marcar `ponytail:` "sem paginação, cursor quando o volume exigir" (research R11)
- [ ] T052 [US3] Implementar `listPublishedEvents` e `listPublishedActivities` em `EventController.java` e `ActivityController.java`

**Checkpoint**: jornada de consulta do participante completa no Núcleo.

---

## Phase 7: User Story 4 — Acesso protegido por autenticação, papel e organização (P1)

**Goal**: 401 e 403 em todas as operações, na entrada e no Núcleo, sem confiar em cabeçalhos de identidade.

**Independent Test**: chamar operações protegidas sem token, inválido, expirado, como participante e como organizador alheio; repetir direto no Núcleo com cabeçalhos forjados.

### Tests (escrever primeiro, ver falhar)

- [ ] T054 [P] [US4] `core/src/test/java/eventhub/core/web/AuthorizationMatrixIT.java` (T11, T12): para cada operação de escrita do OpenAPI — sem token/inválido/expirado → 401; `participant` criar evento → 403; `organizer2` criar evento na Demo → 403 e em organização inexistente → 404; `participant` e `organizer2` criar atividade em evento `PUBLISHED` da Demo → 403 e em evento `DRAFT` da Demo → 404; token sem nenhum papel → 403 também nas consultas públicas e em `GET /me/organizations`; para `participant`, `admin` sem vínculo e `organizer2` (organização alheia): alterar ou publicar evento e atividade `PUBLISHED` da Demo → 403 e nada muda, e os mesmos pedidos sobre rascunho da Demo → 404 e nada muda (visibilidade antes do papel, FR-015); o OpenAPI não declara operação de administração de organizações nem de cancelamento (FR-010, FR-018) (FR-014, FR-015, FR-017)
- [ ] T055 [P] [US4] `core/src/test/java/eventhub/core/web/ForgedHeadersIT.java`: requisição direta ao Núcleo com `X-User-Id` e `X-Roles` forjados e sem token → 401; com token de participante e cabeçalhos de organizador → 403 (FR-016)
- [ ] T056 [P] [US4] `gateway/src/test/java/eventhub/gateway/GatewaySecurityIT.java` (Keycloak em contêiner, upstream simulado): sem token, token inválido e token de outro realm (`iss` diferente) → 401 sem chegar ao upstream; token válido é repassado; `/actuator` não é exposto pela rota pública (FR-016, FR-026)
- [ ] T057 [P] [US4] `gateway/src/test/java/eventhub/gateway/CorrelationIdIT.java`: `X-Correlation-Id` ausente ou inválido é gerado (UUID) e repassado ao serviço; válido é mantido (FR-027)

### Implementation

- [ ] T058 [US4] Rodar `AuthorizationMatrixIT` e `ForgedHeadersIT` contra as rotas das Fases 4 e 5; corrigir na causa raiz o que falhar em `EventController.java`, `ActivityController.java` ou `OrganizationAccess.java` (nenhum cabeçalho de identidade é lido)
- [ ] T059 [P] [US4] Criar `gateway/src/main/java/eventhub/gateway/GatewaySecurityConfig.java` (resource server, `jwk-set-uri` interna, `iss` público; 401 em `ProblemDetail`) e `gateway/src/main/resources/application.yml` com as rotas `/api/me/**`, `/api/organizations/**`, `/api/events/**`, `/api/activities/**` para o Núcleo (research R3)
- [ ] T060 [P] [US4] Criar `gateway/src/main/java/eventhub/gateway/CorrelationIdFilter.java` (gera UUID quando ausente ou inválido, repassa ao serviço, devolve na resposta, MDC `correlationId`)

**Checkpoint**: RN07, T11 e T12 atendidos nos dois pontos de validação.

---

## Phase 8: User Story 6 — Eventos de domínio publicados de forma confiável e versionada (P1)

**Goal**: publicador com confirms que só marca após ack, mantém pendente em nack ou não roteável e retoma após reinício.

**Independent Test**: parar o publicador, gerar linhas, reiniciar e ver as mensagens chegarem (T15); simular nack e não roteável e ver a linha pendente (T29).

### Tests (escrever primeiro, ver falhar)

- [ ] T061 [P] [US6] `core/src/test/java/eventhub/core/outbox/OutboxPublisherIT.java` (T15): com publicador parado, linhas pendentes; ao subir, todas chegam a uma fila ligada a `core.events` com `message_id` AMQP = `messageId`, routing key = `type`, mensagem persistente, e só então `published_at` é preenchido; ordem por `id`
- [ ] T062 [P] [US6] `core/src/test/java/eventhub/core/outbox/OutboxPublisherFailureIT.java` (T29): sem fila ligada (mensagem não roteável, `mandatory`) e com nack real do broker (fila ligada a `core.events` com `x-max-length: 1` e `x-overflow: reject-publish`, research R10; o timeout de confirm fica em teste de unidade do publicador), a linha permanece com `published_at` nulo e há log ERROR; ao ligar a fila a linha é publicada
- [ ] T063 [P] [US6] `core/src/test/java/eventhub/core/outbox/OutboxEnvelopeContractIT.java`: todos os tipos produzidos na S1 (seed, publicar evento, publicar e atualizar atividade) trazem o envelope do ADR-008 e payload válido contra `contracts/events/*.json`, sem dados pessoais (FR-023, FR-024, SC-003); duas alterações sucessivas da atividade têm `aggregateVersion` crescente
- [ ] T064 [P] [US6] `core/src/test/java/eventhub/core/outbox/OutboxResilienceIT.java`: broker indisponível durante o comando de negócio → operação concluída e linha pendente; publicador concorrente com `FOR UPDATE SKIP LOCKED` não duplica entrega dentro de um serviço

### Implementation

- [ ] T065 [US6] Criar `core/src/main/java/eventhub/core/outbox/RabbitConfig.java`: exchange `core.events` (topic, durável), `publisher-confirm-type: correlated`, `publisher-returns: true`, `mandatory: true`, mensagens persistentes (research R6)
- [ ] T066 [US6] Criar `core/src/main/java/eventhub/core/outbox/OutboxPublisher.java`: `@Scheduled`, lote por `FOR UPDATE SKIP LOCKED` ordenado por `id`, espera confirm com timeout, restaura `correlationId` no MDC, marca `published_at` só com ack sem *return*; nack, timeout ou return → pendente e log ERROR. Marcar `ponytail:` no ruído de ERROR por ciclo sem consumidor (plan.md, Riscos)

**Checkpoint**: T15, T29 e atomicidade da outbox comprovados.

---

## Phase 9: User Story 7 — Ambiente reproduzível, observável e sem segredos expostos (P1)

**Goal**: subir do zero pelo README, `correlationId` ponta a ponta, logs JSON sem dados pessoais e busca de segredos.

**Independent Test**: clone limpo → README → API responde (T14); mesmo `correlationId` nos logs do Gateway, do Núcleo e na mensagem; `check-secrets.sh` sem ocorrências (T21).

### Tests (escrever primeiro, ver falhar)

- [ ] T067 [P] [US7] `core/src/test/java/eventhub/core/web/StructuredLoggingIT.java`: linhas de log são JSON com `correlationId`, registram erros, evento registrado e evento publicado; nenhuma linha contém e-mail, CPF/CNPJ ou nome de seed, corpo de requisição, token, cabeçalho `Authorization` ou valor de `Idempotency-Key`; 401, 403 e 422 aparecem em WARN com `correlationId`, `sub`, rota e status; um erro 500 provocado não expõe pilha nem SQL na resposta (FR-028)
- [ ] T068 [P] [US7] Criar `scripts/check-secrets.sh` (T21): `gitleaks` em contêiner sobre o repositório em modo git, com o histórico completo (após a aprovação da T004; imagens ficam fora, SC-008), com `.gitleaks.toml` na raiz que libera só os valores fictícios com prefixo `dev-` do `.env.example` (FR-029); busca nos logs do Compose pelos e-mails e CPFs de seed e pelos valores de `.env`; falha com qualquer outra ocorrência, inclusive um `.env` real no repositório. Verificar que falha primeiro com um segredo plantado em arquivo temporário e com um `.env` plantado
- [ ] T069 [P] [US7] Criar `scripts/s1-smoke.sh` (T14, T11, T12): obtém tokens dos usuários de seed por cliente de teste criado na Admin API do Keycloak e executa os 10 passos de `quickstart.md` (o passo 10 chama o Núcleo em `localhost:${CORE_PORT:-8081}`) verificando cada código HTTP, incluindo `Idempotency-Key`, 404 para rascunho alheio (inclusive `participant@` criando atividade em evento `DRAFT`), 403 para `organizer2@` criando evento na Demo e `correlationId` ponta a ponta

### Implementation

- [ ] T070 [US7] Registrar nos logs do Núcleo (`core/src/main/java/eventhub/core/event/EventService.java`, `activity/ActivityService.java`, `outbox/OutboxWriter.java`, `outbox/OutboxPublisher.java`) os erros, o evento registrado e o evento publicado, sem dados pessoais
- [ ] T071 [US7] Escrever `README.md` na raiz: pré-requisitos, `cp .env.example .env && docker compose up -d --build --wait`, fila de inspeção, `scripts/s1-smoke.sh`, `./mvnw verify`, `scripts/check-secrets.sh`; conferir `.env.example` sem segredos reais (FR-030)
- [ ] T072 [US7] Executar o quickstart completo a partir de `docker compose down -v` e registrar o resultado e o tempo total medido, que deve ficar em até 15 minutos (T14, SC-006); registrar também o tempo dos passos 3, 4 e 6 executados manualmente com `curl` a partir de um token já obtido, que deve ficar abaixo de 2 minutos (SC-001)

**Checkpoint**: todas as stories entregues e verificáveis.

---

## Phase 10: Polish e documentação no mesmo PR

**Purpose**: PRD §15 e constituição I — comportamento e documentos mudam juntos.

- [ ] T073 [P] Atualizar `docs/PRD.md`: trazer da S12, com o mesmo texto, §5.2 (`id` fixos), §8.9 (publicação) e §9.1 (contratos HTTP, com `Idempotency-Key` nas criações e a regra 403/404); acrescentar `organizer2@eventhub.local` (`…000004`) e "Outra Organização" ao §5.2; matriz de rastreabilidade: RF02 e RF03 → ADR 008, RF02 → S1, S7, S12
- [ ] T074 [P] Atualizar `docs/ADR.md`: ADR-004 (realm de desenvolvimento e `organizer2`), ADR-008 (linha de contratos HTTP), ADR-012 (bibliotecas de teste aprovadas na T004)
- [ ] T075 [P] Conferir `docs/Arquitetura-Diagrama-C4-N2.mmd`: Gateway → Núcleo e Núcleo → RabbitMQ (`core.events`); corrigir só se faltar
- [ ] T076 [P] Atualizar `CLAUDE.md`: estado do repositório (agora há código), comandos `./mvnw verify`, `scripts/s1-smoke.sh`, `scripts/check-secrets.sh` e fila de inspeção
- [ ] T077 Rodar `./mvnw verify` e `scripts/check-secrets.sh` completos; corrigir toda falha, inclusive as que não forem do código novo
- [ ] T078 Marcar os checklists `specs/002-core-events-activities/checklists/requirements.md`, `api.md` e `security.md` e reconciliar `contracts/http/core.openapi.yaml` com a S12 se a branch dela já estiver em `develop` (FR-025)

---

## Dependencies & Execution Order

- **Phase 1 → Phase 2 → stories → Phase 10.** A T004 (aprovação) bloqueia T011, T021 e T068.
- **Idempotência** (T019–T020, `IdempotencyService`) fica na Fundação e é usada por US1 (T036) e US2 (T047).
- **US5** (organização e vínculo) antes de **US1**, **US2** e **US3**, que dependem de `OrganizationAccess`.
- **US1 → US2** (atividade só publica em evento publicado) **→ US3** (consulta cobre ambos).
- **US4** só depende da Fundação, mas seus testes cobrem as rotas de US1 e US2, então roda depois delas.
- **US6**: o publicador e T061/T062/T064 dependem só da Fundação (T017–T018) e de T065; podem andar em paralelo com US1 a US3. T063 (contrato do envelope) só roda depois de US5, US1 e US2, porque valida os eventos de seed, de evento e de atividade.
- **US7** depende de US1 a US6 para o roteiro ponta a ponta; T068 e T069 podem começar antes.

## Parallel Opportunities

- Setup: T005, T006, T007, T009 (T079 vem depois de T007; T010 depois de T079).
- Fundação: T013, T015, T017, T021, T022 (testes e utilitários em arquivos distintos).
- Cada story: todos os testes `[P]` de uma story em paralelo (arquivos distintos).
- Entre stories, com dois desenvolvedores: US6 (outbox) em paralelo com US5 → US1 → US2.
- Gateway (T056, T057, T059, T060) em paralelo com o Núcleo.

## Implementation Strategy

- **MVP**: Fases 1 e 2, US5 e US1 — evento criado, editado, publicado e registrado na outbox. Valide aí com `EventLifecycleIT` antes de seguir.
- **Incremento**: US2 → US3 → US4 → US6 → US7, validando o critério de teste independente de cada phase. Cada story termina com seus testes verdes.
- **Test-first**: para cada tarefa de implementação, o teste correspondente deve ter sido executado e visto falhar antes (constituição V). Sem mocks como única prova: Keycloak, PostgreSQL e RabbitMQ reais.
- **Pontos de parada**: depois da Fase 2, de US1 (MVP), de US4 (segurança fechada) e de US6 (confiabilidade).
