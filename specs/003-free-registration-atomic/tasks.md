# Tasks: Inscrição gratuita com reserva atômica (S2)

**Input**: `specs/003-free-registration-atomic/` (plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md)

**Prerequisites**: plan.md, spec.md. Os contratos já existem em `contracts/http/registrations.openapi.yaml` e em `contracts/events/` (`registration.created.v1`, `registration.confirmed.v1`, `activity.capacity-conflict.v1`, `organization.member-removed.v1`, mais os da S1).

**Tests**: obrigatórios. A constituição (princípio V) exige test-first: cada teste é escrito e visto falhando antes do código que o satisfaz. Testes de integração usam PostgreSQL, RabbitMQ e Keycloak reais em contêiner e tokens reais (nunca `jwt()` do spring-security-test). Não há dependência nova: tudo o que o módulo usa já foi aprovado na S1 (ADR-012).

**Organization**: tarefas agrupadas por user story. A ordem das fases segue as dependências: a réplica (US5) vem antes da inscrição (US1), porque ninguém se inscreve em atividade que o serviço não conhece.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência de tarefa incompleta)
- **[Story]**: US1 a US6, conforme `spec.md`
- Pacote Java: `eventhub.registrations` em `registrations/src/main/java/eventhub/registrations/`. Testes em `registrations/src/test/java/eventhub/registrations/`. O Gateway é `gateway/src/main/java/eventhub/gateway/`.
- **Código copiado do Núcleo** (T013, T015, T011, T039): copiar de `core/src/main/java/eventhub/core/…` trocando o pacote e o nome da exchange, e deixar em cada classe um comentário `ponytail:` com o gatilho de extração (módulo `common/` quando Pagamentos, S4, precisar do mesmo código). O Núcleo só muda em T051 e T052 (FR-020a); o `OutboxPublisher` do T039 é copiado **depois** dessa correção.

---

## Phase 1: Setup

**Purpose**: módulo Maven, contêiner e variáveis de ambiente.

- [X] T001 Criar `registrations/pom.xml` copiando `core/pom.xml` (mesmas dependências de produção: web MVC, `oauth2-resource-server`, `actuator`, `jdbc`, `amqp`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, driver PostgreSQL; mesmas dependências de teste e a mesma cópia de `infra/keycloak` para `target/test-classes`), com `artifactId` `registrations`; acrescentar `<module>registrations</module>` ao `pom.xml` pai; criar `registrations/src/main/java/eventhub/registrations/RegistrationsApplication.java`; e, **na mesma tarefa**, acrescentar `COPY registrations/pom.xml registrations/pom.xml` a `core/Dockerfile` e a `gateway/Dockerfile` (o reator do `./mvnw -pl <módulo> -am` carrega todos os módulos do POM pai, então as imagens existentes quebram sem isso). Conferir com `./mvnw -q -pl registrations -am -DskipTests package` e `docker build -f core/Dockerfile .`
- [X] T002 [P] Criar `registrations/Dockerfile` multi-stage (`eclipse-temurin:25`, build com `./mvnw -pl registrations -am`, copiando os três `pom.xml`), no formato de `core/Dockerfile`
- [X] T003 [P] Acrescentar `REGISTRATIONS_PORT=8082` a `.env.example`, na seção "Núcleo e Gateway", com o comentário de que a porta só é publicada em loopback; a senha do banco (`REGISTRATIONS_DB_PASSWORD`) já existe
- [X] T004 Acrescentar o serviço `registrations` a `docker-compose.yml`: `build` com `registrations/Dockerfile`, `depends_on` de `postgres`, `rabbitmq` e `keycloak` saudáveis, `DB_URL=jdbc:postgresql://postgres:5432/registrations`, `DB_USER=registrations`, `DB_PASSWORD=${REGISTRATIONS_DB_PASSWORD:?defina no .env}`, as variáveis de RabbitMQ, `JWK_SET_URI` e `JWT_ISSUER_URI` iguais às do `core`, healthcheck em `/actuator/health` idêntico ao do `core`, e porta `127.0.0.1:${REGISTRATIONS_PORT:-8082}:8080`. No serviço `gateway`: `REGISTRATIONS_URL: http://registrations:8080` e `depends_on` de `registrations` saudável
- [X] T005 Criar `registrations/src/main/resources/application.yml` copiando o de `core/` e ajustando: `spring.application.name: registrations`, `logging.structured.json.add.service: registrations`, `spring.flyway.enabled: true`, datasource por `${DB_URL}`, `${DB_USER}`, `${DB_PASSWORD}`, RabbitMQ com `publisher-confirm-type: correlated`, `publisher-returns: true` e `template.mandatory: true`, `jwk-set-uri` e `issuer-uri` por variável, `spring.jackson.deserialization.fail-on-unknown-properties: true` e `time-zone: UTC`, `management.endpoints.web.exposure.include: health` com `show-details: never`; mais `eventhub.consumer.retry-delays: 5s,30s,2m` (research R7). Criar `registrations/src/test/resources/application.properties` com `eventhub.outbox.poll-interval=1h` e `eventhub.consumer.retry-delays=200ms,200ms,200ms`. Nenhum valor padrão que seja segredo

---

## Phase 2: Foundational (bloqueia todas as user stories)

**Purpose**: schema, suporte de teste, correlação, segurança JWT, erros e o lado de escrita da outbox.

**⚠️ CRITICAL**: nenhuma user story começa antes desta fase.

- [X] T006 Criar `registrations/src/test/java/eventhub/registrations/support/IntegrationTestBase.java` copiando `core/src/test/java/eventhub/core/support/IntegrationTestBase.java`: Testcontainers (PostgreSQL 17, RabbitMQ 4.1, Keycloak 26.5.2 importando `infra/keycloak/eventhub-realm.json`), cliente de teste com *direct access grants*, `token(user)` para os usuários de seed, `call(...)`, `tokenWithoutRoles()`, `expiredToken()`, `tokenFromOtherRealm()`. Trocar o `resetDatabase()` por `DELETE` de `registration`, `activity_capacity`, `organization_member`, `processed_events` e `outbox`, nessa ordem (FK). Acrescentar: `replicateActivity(...)` que publica um `activity.published.v1` válido na exchange `core.events` pelo `RabbitTemplate` e espera (Awaitility) a linha em `activity_capacity`, com parâmetros de capacidade, preço, janela relativa ao relógio real (padrão: abertura 1 h atrás, encerramento 1 dia à frente) e versão; `publishCoreEvent(type, aggregateId, version, payload)` para os testes de réplica; e `outboxEnvelopes(type)` como no Núcleo. Dependências: T005, T009
- [X] T007 [P] Criar `registrations/src/test/java/eventhub/registrations/support/Participants.java`: cria uma vez por JVM N usuários `p<i>@eventhub.local` pela Admin API do Keycloak, cada um com o realm role `PARTICIPANT` (criar o usuário com os atributos de perfil obrigatórios, como `tokenWithoutRoles()` do `IntegrationTestBase`, e mapear o papel por `POST /admin/realms/eventhub/users/{id}/role-mappings/realm`), com cache dos usuários e dos tokens em memória; `token(i)` e `id(i)` devolvem o token e o `sub` do i-ésimo participante. Idempotente se o usuário já existe
- [X] T008 [P] Criar `registrations/src/test/java/eventhub/registrations/support/ContractValidators.java` copiando o do Núcleo, com `assertValidEvent(type, envelope)` contra `contracts/events/<type>.json` e `assertValidResponse(...)` contra `contracts/http/registrations.openapi.yaml`
- [X] T009 Criar `registrations/src/main/resources/db/migration/V1__schema.sql` conforme `data-model.md`, sem seed, com as constraints verbatim:
  - `activity_capacity`: PK `activity_id uuid`; `event_id uuid`; `organization_id uuid`; `requested_capacity integer` (a capacidade do evento) e `capacity integer` (a efetiva, `GREATEST(requested_capacity, reserved)`); `reserved integer NOT NULL DEFAULT 0`; `price numeric(9,2)`; `starts_at`, `ends_at`, `registration_opens_at`, `registration_closes_at` `timestamptz`; `waitlist_enabled boolean`; `version bigint`; `updated_at timestamptz`; `CHECK (reserved >= 0 AND reserved <= capacity)`, `CHECK (requested_capacity >= 1)`, `CHECK (capacity >= requested_capacity)`, `CHECK (price >= 0)`, `CHECK (ends_at > starts_at)` e `CHECK (registration_opens_at < registration_closes_at AND registration_closes_at <= starts_at)` (as regras do Núcleo, como defesa em profundidade; uma violação é falha de consumo, FR-016a).
  - `organization_member`: PK (`organization_id uuid`, `user_id uuid`); `version bigint`; `removed boolean`.
  - `registration`: `id uuid PK`; `activity_id uuid` FK → `activity_capacity`; `participant_id uuid`; `idempotency_key varchar(100)` com `CHECK (idempotency_key ~ '^[\x21-\x7E]{1,100}$')`; `status varchar(20)` com `CHECK IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED','PAYMENT_REJECTED','EXPIRED','CANCELLED')`; `version bigint`; `correlation_id uuid`; `created_at`, `updated_at` `timestamptz`; índice único `(participant_id, idempotency_key)`; índice único parcial `(participant_id, activity_id) WHERE status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED')`; índice `(participant_id, created_at DESC)`.
  - `outbox`: idêntica à de `core/src/main/resources/db/migration/V1__schema.sql` (`id bigserial PK`, `message_id uuid NOT NULL UNIQUE`, `type varchar(100)`, `aggregate_id varchar(100)`, `aggregate_version bigint`, `payload jsonb`, `correlation_id uuid`, `occurred_at`, `created_at`, `published_at`; índice parcial `outbox_pending_idx ON outbox (id) WHERE published_at IS NULL`).
  - `processed_events`: `message_id uuid PK`, `processed_at timestamptz NOT NULL DEFAULT now()`.
  Migração roll-forward (constituição): depois de aplicada, correção só por nova migração
- [X] T010 [P] Escrever teste `registrations/src/test/java/eventhub/registrations/web/CorrelationIdFilterTest.java` (copiar o do Núcleo): UUID válido é mantido; ausente ou inválido gera novo; vai para o MDC `correlationId` e para a resposta `X-Correlation-Id` (FR-024)
- [X] T011 Implementar `registrations/src/main/java/eventhub/registrations/web/CorrelationIdFilter.java` (cópia do Núcleo, `ponytail:`)
- [X] T012 [P] Escrever teste de integração `registrations/src/test/java/eventhub/registrations/web/SecurityIT.java` (T11, T12; FR-023), com tokens reais:
  - sem token, token inválido e token expirado em rota protegida → 401 `ProblemDetail`;
  - token de outro realm → 401;
  - token válido sem nenhum dos três papéis → 403 em `POST /api/registrations`, `GET /api/registrations`, `GET /api/registrations/{id}` e `GET /api/activities/{id}/availability`;
  - `POST /api/registrations` com `organizer` e com `admin` → 403 **antes** de validar cabeçalho e corpo (corpo e cabeçalho inválidos não mudam o 403);
  - `GET /actuator/health` sem token → 200 só com `status`, sem detalhes; os demais endpoints do actuator → 404;
  - precedência 401, 403, 415, 400: `organizer` com cabeçalho e corpo inválidos recebe 403; a resposta devolve o `X-Correlation-Id` usado, e um valor que não seja UUID é trocado por um UUID novo (FR-023, FR-024)
- [X] T013 Implementar `registrations/src/main/java/eventhub/registrations/web/SecurityConfig.java`, `CurrentUser.java`, `ProblemException.java` e `ProblemDetailHandler.java` (cópias do Núcleo, `ponytail:`): resource server com `jwk-set-uri` interna e `iss` público, `realm_access.roles` → `ROLE_PARTICIPANT|ROLE_ORGANIZER|ROLE_ADMIN`; na rota, `POST /api/registrations` com `hasRole('PARTICIPANT')`, o resto de `/api/**` com `hasAnyRole` dos três, `/actuator/**` liberado (só `health` está exposto) e todo o resto `denyAll`. `CurrentUser` expõe o `sub` como `participant`; sem o campo `organizer`. O handler cobre 400 `validation`, 401, 403 `forbidden`, 404 `not-found`, 415 `unsupported-media-type`, 422 e 500 genérico, sem pilha, SQL nem nome de tabela (FR-028) `CurrentUser.from` valida o `sub` como UUID e, se não for (ausente, vazio ou malformado), o handler responde 401 e não 500 (FR-023); o teste é o T053, escrito antes.
- [X] T014 [P] Escrever teste `registrations/src/test/java/eventhub/registrations/outbox/OutboxWriterTest.java` (com PostgreSQL real, copiar o do Núcleo): grava a linha com o envelope do ADR-008 (`messageId`, `type`, `occurredAt`, `correlationId` do MDC, `aggregateId`, `aggregateVersion`); a linha não existe se a transação faz rollback; sem transação ativa lança `IllegalStateException` (FR-019)
- [X] T015 Implementar `registrations/src/main/java/eventhub/registrations/outbox/OutboxWriter.java` (cópia do Núcleo, `ponytail:`), `JdbcClient`, exigindo transação ativa

- [X] T051 [P] Escrever, em `core/src/test/java/eventhub/core/outbox/OutboxPublisherFailureIT.java` (código da S1; FR-020a, T29): uma linha de um tipo sem fila ligada à frente de outra de um tipo com fila → a segunda é publicada e marcada, a primeira continua pendente com ERROR e é tentada de novo no ciclo seguinte; nack (fila com `x-max-length: 1` e `overflow: reject-publish`) e timeout continuam interrompendo o lote e preservam a ordem. Ver o teste novo falhar contra o publicador atual antes de T052
- [X] T052 Corrigir `core/src/main/java/eventhub/core/outbox/OutboxPublisher.java` (FR-020a, research R6): hoje `publishPending()` faz `break` na primeira linha cujo `publish()` devolve `false`. Separar o resultado em "publicada", "não roteável" (`correlation.getReturned() != null`, que segue para a próxima linha sem marcar) e "falha" (nack, timeout, exceção, que continua interrompendo o lote). Atualizar o `ponytail:` e o Javadoc da classe. Rodar toda a suíte do Núcleo (`./mvnw -pl core verify`): `OutboxPublisherIT`, `OutboxPublisherFailureIT`, `OutboxResilienceIT` e `OutboxSchedulerIT` continuam verdes
- [X] T053 [P] Escrever `registrations/src/test/java/eventhub/registrations/web/CurrentUserTest.java` (unitário, FR-023): um `Jwt` com `sub` ausente, vazio ou que não é UUID faz `CurrentUser.from` falhar, e o `ProblemDetailHandler` converte a falha em 401 `ProblemDetail` (não 500); um `sub` UUID válido produz o `CurrentUser`. Ver o teste falhar antes do T013

**Checkpoint**: contêiner sobe, migração aplica, segurança e correlação passam, e o publicador do Núcleo não trava em linha não roteável.

---

## Phase 3: User Story 5 — Réplicas locais tolerantes a eventos fora de ordem (Priority: P1)

**Goal**: o serviço conhece as atividades e os vínculos por evento, sem consultar o Núcleo, e converge mesmo com mensagens repetidas, reordenadas ou atrasadas.

**Independent Test**: publicar `activity.published.v1` e ver a linha em `activity_capacity`; reprocessar um `updated` antigo depois de um novo e ver que a réplica não regride; consumir `member-removed` antes de `member-added` e ver o vínculo ausente (T28).

### Tests for User Story 5

- [X] T016 [P] [US5] Escrever `registrations/src/test/java/eventhub/registrations/replica/ActivityReplicaIT.java` (T28, FR-014 a FR-018, T27 na parte da redução), chamando `ActivityReplica` com PostgreSQL real:
  - `published` v1 cria a réplica com todos os campos do payload, `reserved = 0`;
  - `updated` v3 depois `published` v2 → estado final é o do v3 (US5, cenário 3a, FR-014a);
  - versão menor ou igual é descartada sem erro e sem alterar a linha (FR-015);
  - um evento nunca altera `reserved`: com `reserved = 4` aplicar `updated` com capacidade maior deixa `reserved = 4` (FR-018);
  - capacidade maior só atualiza o limite, sem `capacity-conflict` na outbox;
  - capacidade menor que `reserved` (ex.: `reserved = 4`, pedido 2) → `capacity = 4` e `requested_capacity = 2` (o valor pedido continua guardado), WARN registrado, uma linha `activity.capacity-conflict.v1` na outbox com `aggregateId = activityId`, `aggregateVersion` igual à versão do evento, `requestedCapacity = 2`, `appliedCapacity = 4`, `reserved = 4`, válida contra o schema (ADR-007);
  - `requested_capacity` é gravado como veio em todo evento aplicado, inclusive na criação, e uma `updated` seguinte com capacidade 10 deixa `requested_capacity = 10` e `capacity = 10`;
  - capacidade igual a `reserved` não gera conflito;
  - o consumo do clamp não lança e nenhuma inscrição muda;
  - concorrência: reservas simultâneas durante um `updated` que reduz a capacidade nunca violam `CHECK (reserved <= capacity)`
- [X] T017 [P] [US5] Escrever `registrations/src/test/java/eventhub/registrations/replica/MemberReplicaIT.java` (T28): `member-added` v1 cria o vínculo com `removed = false`; `member-removed` v2 marca `removed = true`; `member-removed` v2 consumido antes de `member-added` v1 deixa o vínculo removido e o `added` tardio é descartado (não ressuscita); evento repetido sem efeito; o payload de `member-removed` injetado valida contra `contracts/events/organization.member-removed.v1.json`
- [X] T018 [P] [US5] Escrever `registrations/src/test/java/eventhub/registrations/replica/CoreEventsListenerIT.java` com RabbitMQ real: uma mensagem publicada em `core.events` com a chave `activity.published.v1` chega a `activity_capacity` pela fila `registrations.core`; a mesma `messageId` entregue duas vezes tem efeito uma vez e `processed_events` tem uma linha (FR-016); campo desconhecido no envelope e no payload é ignorado; com o contêiner do listener parado (`RabbitListenerEndpointRegistry`), mensagens publicadas ficam na fila durável e são consumidas ao religar, e as réplicas convergem (US5, cenário 8); a atividade replicada passa a aceitar inscrição só depois do consumo; o serviço sobe e declara a fila mesmo com a exchange `core.events` ainda inexistente no broker (o Núcleo pode subir depois), e a exchange passa a existir com os mesmos argumentos do Núcleo (topic, durável, sem auto-delete), de modo que uma declaração do Núcleo depois dela não dá `PRECONDITION_FAILED`
- [X] T019 [P] [US5] Escrever `registrations/src/test/java/eventhub/registrations/messaging/ConsumerRetryIT.java` com RabbitMQ real e atrasos de 200 ms (mensagem venenosa, ADR-003):
  - existem `registrations.core`, `registrations.core.retry.1`, `.2`, `.3` e `registrations.core.dlq`;
  - uma mensagem de `activity.updated.v1` com payload inválido percorre as três filas de retry, na ordem, e termina em `registrations.core.dlq` com os cabeçalhos originais e `x-attempt` igual a 3;
  - resultado: o RabbitMQ não preserva o `x-death` numa mensagem republicada pelo cliente (o contador ficou preso na segunda tentativa), então a contagem usa o cabeçalho próprio `x-attempt`, com a emenda no ADR-003 (T046);
  - eventos com `capacity` 0 e com `registrationClosesAt` anterior a `registrationOpensAt` (violam as CHECKs de `activity_capacity`) vão para a DLQ sem alterar a réplica (FR-016a);
  - uma mensagem que falha uma vez e passa na segunda tentativa é aplicada uma vez, e o registro em `processed_events` da primeira tentativa foi desfeito (mesma transação do efeito);
  - o `correlationId` do envelope fica no MDC durante o processamento

### Implementation for User Story 5

- [X] T020 [US5] Implementar `registrations/src/main/java/eventhub/registrations/replica/ActivityReplica.java` com `JdbcClient`: o upsert de uma instrução da research R3 (`INSERT ... ON CONFLICT (activity_id) DO UPDATE SET requested_capacity = EXCLUDED.requested_capacity, capacity = GREATEST(EXCLUDED.requested_capacity, a.reserved), ... WHERE a.version < EXCLUDED.version RETURNING capacity, requested_capacity, reserved`), sem tocar `reserved`; linha não retornada = descarte; `capacity` retornada maior que `requested_capacity` = clamp, com WARN e `OutboxWriter.write("activity.capacity-conflict.v1", activityId, version, {activityId, requestedCapacity, appliedCapacity, reserved})` na mesma transação. `price` entra como `numeric(9,2)` vindo da string do payload. `ponytail:` linha quente por atividade
- [X] T021 [P] [US5] Implementar `registrations/src/main/java/eventhub/registrations/replica/MemberReplica.java`: upsert em `organization_member` com `WHERE version < :version`, `removed = false` para `member-added` e `true` para `member-removed`; `aggregateId` `"<organizationId>:<userId>"` separado em duas colunas
- [X] T022 [US5] Implementar `registrations/src/main/java/eventhub/registrations/messaging/ConsumerTopology.java` (declara a exchange `core.events` como `new TopicExchange("core.events", true, false)`, com os mesmos argumentos de `core/.../outbox/RabbitConfig.java`, porque quem consome não pode depender de o Núcleo subir antes e uma divergência de argumento dá `PRECONDITION_FAILED`; fila durável `registrations.core` ligada a ela pelas chaves `activity.published.v1`, `activity.updated.v1`, `organization.member-added.v1` e `organization.member-removed.v1`; filas `registrations.core.retry.1..3` com `x-message-ttl` vindo de `eventhub.consumer.retry-delays` e dead-letter para a fila principal pela exchange padrão; `registrations.core.dlq`), `messaging/ConsumerRetry.java` (em exceção republica a mensagem com os cabeçalhos na próxima fila de retry e confirma a original, contando as tentativas; esgotadas as três publica na DLQ), `replica/CoreEventsListener.java` (`@RabbitListener`, despacha por `type`, coloca o `correlationId` do envelope no MDC, abre a transação e insere o `messageId` em `processed_events` com `ON CONFLICT DO NOTHING` antes do efeito, zero linhas = duplicata confirmada sem efeito; delega a falha a `ConsumerRetry`) e `replica/ProcessedEvents.java`. Evento de tipo desconhecido é confirmado e ignorado. `ponytail:` sem expiração de `processed_events`, job de limpeza se a tabela crescer

**Checkpoint**: T016 a T019 passam; a atividade replicada está pronta para receber inscrições.

---

## Phase 4: User Story 1 — Participante se inscreve em uma atividade gratuita (Priority: P1) 🎯 MVP

**Goal**: inscrição `CONFIRMED` com a vaga reservada e os dois eventos registrados, na mesma transação.

**Independent Test**: replicar uma atividade gratuita, solicitar a inscrição como `participant@` e ver `CONFIRMED`, `reserved = 1` e duas linhas na outbox (T02).

### Tests for User Story 1

- [X] T023 [P] [US1] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationCreateIT.java` (T02; FR-001 a FR-008, FR-013, FR-019), cada resposta validada contra `contracts/http/registrations.openapi.yaml` e cada evento contra o schema:
  - atividade gratuita, janela aberta, com vaga → 201 com `id`, `activityId`, `status = CONFIRMED`, `createdAt`; `reserved` passa a 1; a inscrição fica persistida com `participant_id` igual ao `sub` do token, `version = 2` e `correlation_id` do pedido;
  - a outbox tem `registration.created.v1` (`aggregateVersion = 1`, `status = CONFIRMED` no payload) e `registration.confirmed.v1` (`aggregateVersion = 2`), `aggregateId = registrationId`, sem dados pessoais, e `created` tem versão menor que `confirmed`;
  - atividade paga (`price` `0.01`) → 422 `paid-activity-not-supported`;
  - antes de `registration_opens_at` → 422 `registration-not-open`; a partir de `registration_closes_at` (instante igual e depois) → 422 `registration-closed`; um instante antes do encerramento é aceito;
  - atividade desconhecida → 404 `not-found`;
  - sem vaga (`capacity = 1`, uma inscrição de outro participante de `Participants`) → 409 `activity-full`, mesmo com `waitlistEnabled = true`;
  - segunda solicitação do mesmo participante para a atividade com outra chave → 409 `already-registered`, `reserved` não muda;
  - toda recusa deixa sem inscrição, sem `reserved` alterado e sem linha nova na outbox (FR-007);
  - validação: `Idempotency-Key` ausente ou malformada → 400 `validation` (as demais variantes de chave são do T028); corpo vazio, `activityId` ausente ou não UUID, campo desconhecido (inclusive `participantId`, que nunca vem do cliente, FR-001) e JSON malformado → 400 `validation` com `errors[{field, message}]`; `Content-Type` diferente de JSON → 415 `unsupported-media-type`

### Implementation for User Story 1

- [X] T024 [US1] Implementar em `registrations/src/main/java/eventhub/registrations/registration/`: `Registration.java` (record: `id`, `activityId`, `participantId`, `status`, `version`, `createdAt`), `RegistrationStatus.java` (os seis estados do PRD §8.1), `RegistrationRepository.java` (`JdbcClient`: `insert` com `ON CONFLICT (participant_id, idempotency_key) DO NOTHING RETURNING id`, mapeando a violação do índice parcial `(participant_id, activity_id)` para 409 `already-registered`; `reserve` com `UPDATE activity_capacity SET reserved = reserved + 1 WHERE activity_id = :id AND reserved < capacity`; leitura da réplica `activity_capacity`), `RegistrationService.java` (`@Transactional`, na ordem da research R5: validar chave e corpo; ler a réplica e decidir 404, 422 paga, 422 `registration-not-open` e `registration-closed` com a janela `[abertura, encerramento)` pelo `Clock` injetado; inserir; reservar, com 409 `activity-full` e rollback total se zero linhas; gravar `registration.created.v1` com versão 1 e `registration.confirmed.v1` com versão 2) e `RegistrationController.java` (`POST /api/registrations`, 201, `Idempotency-Key` com o padrão `^[\x21-\x7E]{1,100}$`, corpo com `additionalProperties: false`). `ponytail:` linha quente por atividade, particionar o contador se a carga pedir. O replay da chave é do T029

**Checkpoint**: T023 passa. MVP: inscrição gratuita funcionando.

---

## Phase 5: User Story 2 — A ocupação nunca supera a capacidade sob concorrência (Priority: P1)

**Goal**: exatamente as vagas existentes são concedidas, qualquer que seja a carga.

**Independent Test**: N solicitações simultâneas de participantes distintos contra capacidade C, com N próximo e muito acima de C: confirmadas = C e `reserved` = C (T08).

### Tests for User Story 2

- [X] T025 [P] [US2] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationConcurrencyIT.java` (T08, SC-002, FR-006), com participantes distintos de `Participants` (T007):
  - capacidade 10 e 40 solicitações simultâneas (threads liberadas por um `CountDownLatch`): exatamente 10 respostas 201, as demais 409 `activity-full`, e `reserved = 10`;
  - capacidade 10 e 12 solicitações (N próximo de C): 10 confirmadas, 2 recusadas;
  - capacidade C e C−1 vagas ocupadas, 2 solicitações simultâneas: uma 201 e uma 409;
  - ao fim de toda rodada: `reserved` = número de inscrições `CONFIRMED` da atividade = C, nenhuma acima da capacidade, número de linhas `registration.created.v1` e `registration.confirmed.v1` na outbox igual ao de confirmadas (nenhum evento de recusada, US2 cenário 4)
- [X] T026 [P] [US2] Escrever `registrations/src/test/java/eventhub/registrations/replica/ReservationConstraintIT.java`: com SQL direto, `UPDATE activity_capacity SET reserved = capacity + 1` e `SET reserved = -1` falham pela `CHECK (reserved >= 0 AND reserved <= capacity)` (rede de segurança do ADR-007); o `UPDATE ... WHERE reserved < capacity` afeta 0 linhas com a atividade lotada

### Implementation for User Story 2

- [X] T027 [US2] Rodar T025 e T026 contra a implementação da T024. Se algum falhar, corrigir na causa raiz em `RegistrationService` ou `RegistrationRepository` (ordem das operações da research R5, escopo da transação), sem relaxar o teste nem afrouxar a `CHECK`. Registrar no teste o número de threads e a duração da rodada

**Checkpoint**: nenhuma execução de T025 produz overbooking.

---

## Phase 6: User Story 3 — Repetir a solicitação é seguro (Priority: P1)

**Goal**: a mesma chave e a mesma atividade devolvem a mesma inscrição; ninguém fica com duas inscrições ativas.

**Independent Test**: enviar o mesmo pedido em sequência e em paralelo e ver uma inscrição, a mesma inscrição na resposta e `reserved` + 1 (T16).

### Tests for User Story 3

- [X] T028 [P] [US3] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationIdempotencyIT.java` (T16, FR-005, FR-009, FR-010), respostas validadas contra o OpenAPI:
  - repetição sequencial (mesma chave, mesma atividade) → 201 com a mesma inscrição (mesmos `id`, `activityId` e `status`, sem exigir igualdade byte a byte, FR-009); `reserved` e as linhas da outbox não mudam;
  - 20 repetições simultâneas da mesma chave → uma inscrição, 20 respostas com a mesma inscrição, `reserved` + 1, duas linhas na outbox;
  - mesma chave com outra atividade → 422 `idempotency-key-reuse`, nada criado;
  - a repetição é decidida antes das checagens de estado: depois de a janela encerrar (atualizar a réplica com `registrationClosesAt` no passado) e depois de a atividade lotar, repetir o pedido original ainda devolve 201 com a mesma inscrição;
  - uma tentativa recusada não consome a chave: 409 `activity-full` com a chave K, aumentar a capacidade por `updated`, repetir com K → 201;
  - `Idempotency-Key` ausente, vazia, com 101 caracteres ou com espaço → 400 `validation`, nada criado; com 100 caracteres ASCII imprimíveis → aceita;
  - a mesma chave usada por dois participantes diferentes cria duas inscrições independentes;
  - o mesmo participante, 10 chaves diferentes, mesma atividade, em paralelo → exatamente uma inscrição ativa (201) e 9 respostas 409 `already-registered`, `reserved` = 1 (US3, FR-005)

### Implementation for User Story 3

- [X] T029 [US3] Completar `RegistrationService` e `RegistrationRepository`: passo 2 da research R5 (antes de qualquer checagem de estado, `SELECT` por `(participant_id, idempotency_key)`: mesma atividade devolve a inscrição existente com 201; atividade diferente lança 422 `idempotency-key-reuse`), e passo 4 (quando `ON CONFLICT DO NOTHING` não retorna linha, reler por chave e aplicar a mesma decisão). A resposta do replay é reconstruída da linha (`id`, `activityId`, `status`, `createdAt`). Garantir que uma exceção após o `INSERT` desfaz a transação inteira e libera a chave

**Checkpoint**: T028 passa, incluindo as repetições simultâneas.

---

## Phase 7: User Story 4 — Consultar a disponibilidade e as próprias inscrições (Priority: P1)

**Goal**: o participante vê as vagas e a situação das próprias inscrições, e ninguém vê as de outros.

**Independent Test**: consultar a disponibilidade antes e depois de uma inscrição e ver `reserved` subir; consultar a inscrição como dono (200) e como outro usuário (404).

### Tests for User Story 4

- [X] T030 [P] [US4] Escrever `registrations/src/test/java/eventhub/registrations/availability/AvailabilityIT.java` (RF04, FR-011), respostas validadas contra o OpenAPI: `participant`, `organizer` e `admin` recebem 200 com `activityId`, `capacity`, `reserved`, `registrationOpensAt`, `registrationClosesAt` e nenhum dado de participante; `reserved` sobe depois de uma inscrição; atividade desconhecida → 404; `activityId` que não é UUID → 400 `validation`; sem token → 401; token sem papel → 403; depois de um `updated`, a disponibilidade reflete o novo limite
- [X] T031 [P] [US4] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationQueryIT.java` (RF05, FR-012): o dono lê a inscrição (200, `id`, `activityId`, `status`, `createdAt`); outro participante, `organizer` e `admin` recebem 404 `not-found`, indistinguível da inscrição inexistente; id que não é UUID → 400; `GET /api/registrations` lista só as do usuário, da mais recente para a mais antiga; sem inscrições a lista é vazia (inclusive para `organizer` e `admin`); respostas validadas contra o OpenAPI

### Implementation for User Story 4

- [X] T032 [US4] Implementar `registrations/src/main/java/eventhub/registrations/availability/AvailabilityController.java` (`GET /api/activities/{activityId}/availability`, lê a réplica, 404 se ausente) e, em `registration/RegistrationController.java` e `RegistrationRepository.java`, `GET /api/registrations/{registrationId}` e `GET /api/registrations`, sempre com `participant_id = sub` na consulta SQL (inscrição alheia = 404, nunca 403); lista com `ORDER BY created_at DESC`, sem paginação (`ponytail:`)

**Checkpoint**: T030 e T031 passam.

---

## Phase 8: User Story 6 — Acesso protegido, rastreável e com publicação confiável (Priority: P1)

**Goal**: toda operação recusa o que não deve passar, cada inscrição é rastreável do pedido ao evento, e os eventos saem de forma confiável.

**Independent Test**: chamar o serviço sem token, com papel insuficiente e com cabeçalhos forjados e ver 401 ou 403; criar uma inscrição com um `X-Correlation-Id` e achá-lo nos logs e nas mensagens; parar o publicador, inscrever, reiniciar e ver as mensagens chegarem (T15).

### Tests for User Story 6

- [X] T033 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/outbox/OutboxPublisherIT.java` e `OutboxPublisherFailureIT.java` (T29, FR-020), adaptando os do Núcleo à exchange `registrations.events`: com fila ligada, as linhas pendentes saem e só são marcadas depois do confirm; nack do broker (fila com `x-max-length: 1` e `overflow: reject-publish`) e mensagem não roteável mantêm a linha pendente com ERROR; a ordem de publicação é a de gravação Acrescentar o caso da FR-020a (US6, cenário 6a): uma linha de um tipo sem fila ligada à frente de outra de um tipo com fila → a segunda sai e é marcada, a primeira continua pendente com ERROR e é tentada de novo no ciclo seguinte; nack ou timeout continuam interrompendo o lote
- [X] T034 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/outbox/OutboxResilienceIT.java` e `OutboxSchedulerIT.java` (T15, FR-020): parar o publicador, criar uma inscrição, reiniciar e ver as duas mensagens na fila; com o broker fora do ar, a inscrição é concluída e as linhas aguardam (US6, cenário 7); o agendamento real publica sem acionamento manual
- [X] T035 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/outbox/OutboxEnvelopeContractIT.java` (FR-021, SC-007): `registration.created.v1`, `registration.confirmed.v1` (produzidos por uma inscrição real) e `activity.capacity-conflict.v1` (produzido por uma redução de capacidade real) saem com o envelope do ADR-008, `aggregateVersion` correta, payload só com identificadores e válidos contra `contracts/events/`; a mensagem publicada no broker tem `messageId` AMQP igual ao do envelope, entrega persistente e routing key igual ao `type` Além de validar no schema, comparar o conjunto de chaves do payload com a lista exata do PRD §9 para o tipo (`registration.created.v1`: `registrationId`, `activityId`, `participantId`, `status`; `registration.confirmed.v1`: `registrationId`, `activityId`, `participantId`; `activity.capacity-conflict.v1`: `activityId`, `requestedCapacity`, `appliedCapacity`, `reserved`), para provar que só há identificadores e contagens.
- [X] T036 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/web/StructuredLoggingIT.java` (RQ06, FR-024, FR-028, SC-008): um `POST /api/registrations` com `X-Correlation-Id` conhecido gera linhas JSON com esse `correlationId` e o `registrationId` da inscrição, a inscrição persiste o `correlation_id` e as duas linhas da outbox o carregam; um `activity.updated.v1` com `correlationId` conhecido gera log e `capacity-conflict` com o mesmo valor; nenhum log contém token, valor de `Idempotency-Key`, corpo da requisição, nem dados pessoais (e-mail do usuário de seed, `Authorization`) Acrescentar: uma falha de consumo registra só `messageId`, `type` e o nome da exceção, sem o payload (FR-016a); 401 e 403 saem em WARN com `correlationId`, `sub` (quando houver), rota e status (FR-024); um `X-Correlation-Id` inválido é trocado por um UUID novo.
- [X] T037 [P] [US6] Escrever `registrations/src/test/java/eventhub/registrations/web/ForgedHeadersIT.java` (FR-023): `X-User-Id`, `X-Roles` e `X-Participant-Id` forjados sem token → 401; com token válido de `participant`, os cabeçalhos forjados não mudam o participante: o `participant_id` gravado é o `sub` do token
- [X] T038 [P] [US6] Escrever `gateway/src/test/java/eventhub/gateway/RoutingIT.java` e estender `GatewayTestBase.java` com um segundo upstream de teste: `GET /api/activities/{id}/availability` chega ao upstream de Inscrições; `GET /api/activities/{id}` e `GET /api/activities` chegam ao upstream do Núcleo; `POST /api/registrations`, `GET /api/registrations` e `GET /api/registrations/{id}` chegam a Inscrições; sem token → 401 e o upstream não é chamado (T11); o `X-Correlation-Id` é repassado a Inscrições (research R2)

### Implementation for User Story 6

- [X] T039 [US6] Implementar `registrations/src/main/java/eventhub/registrations/outbox/OutboxPublisher.java` e `RabbitConfig.java` (cópias do Núcleo, `ponytail:`): exchange `registrations.events` (topic, durável), `@EnableScheduling`, publicador com `FOR UPDATE SKIP LOCKED`, confirms, `mandatory` e mensagens persistentes, chave de roteamento = `type`; copiar a versão **já corrigida** do Núcleo (T052): linha não roteável fica pendente e o lote segue; `ponytail:` um ERROR por linha não roteável a cada ciclo até S6 e S10 ligarem filas (research R6)
- [X] T040 [US6] Em `RegistrationService`, colocar o `registrationId` no MDC durante a operação e registrar uma linha de log de nível INFO por inscrição criada e por recusa (`type` do problema), sem token, chave nem corpo; remover o `registrationId` do MDC ao fim
- [X] T041 [US6] Acrescentar a rota `registrations` a `gateway/src/main/resources/application.yml`, **antes** da rota `core`: `uri: ${REGISTRATIONS_URL}`, `predicates: Path=/api/registrations/**,/api/activities/*/availability`; sem valor padrão para a URL. Se a ordem de declaração não bastar para o T038, usar a propriedade `order` da rota (research R2)

**Checkpoint**: T033 a T038 passam; as rotas do Gateway chegam ao serviço certo.

---

## Phase 9: Polish, operação e documentação no mesmo PR

**Purpose**: roteiro ponta a ponta, busca de segredos, PRD §15 e constituição I — comportamento e documentos mudam juntos.

- [X] T042 [P] Criar `scripts/s2-smoke.sh` executando o roteiro do `quickstart.md`, passo 3, no formato de `scripts/s1-smoke.sh` (`check`, `code`, `body`, tokens do cliente de teste do Keycloak): cria mais dois participantes pela Admin API (com o papel `PARTICIPANT` por role mapping, idempotente), cria e publica evento e duas atividades gratuitas de capacidade 2 com a janela aberta agora (datas por `jq -n 'now+...|todate'`, portável entre macOS e Linux), espera a réplica por até 30 s e verifica os 13 passos (401, 403, 201, replay, 422, 400, 409 já inscrito, 409 lotada, redução de capacidade com `capacity-conflict` na fila `debug.registrations-events`, 404 em inscrição alheia, 401 direto em `localhost:${REGISTRATIONS_PORT:-8082}` com cabeçalho forjado, e `GET $BASE/actuator/health` pelo Nginx sem retornar 200 com `status`, FR-027), mais o `correlationId` ponta a ponta nos logs do Gateway e de Inscrições
- [X] T043 [P] Atualizar `scripts/check-secrets.sh` para incluir `registrations` em `docker compose logs --no-color core gateway registrations` (T21)
- [X] T044 Subir do zero (`docker compose down -v && docker compose up -d --build --wait`), rodar `scripts/s2-smoke.sh` **sem** a fila de inspeção de `core.events` (o fluxo atividade publicada → réplica → inscrição não pode depender dela, FR-020a); criar antes só a fila de inspeção de `registrations.events` (`quickstart.md`, passo 2), que o passo de `capacity-conflict` lê; e `scripts/check-secrets.sh`; conferir `flyway_schema_history` de `registrations`; registrar em `quickstart.md` uma seção "Resultado da verificação" com a data, o tempo da subida (T14) e os resultados reais. Corrigir toda falha na causa raiz Conferir também as portas publicadas (FR-028): `docker compose ps` e `docker compose port` mostram que só o Nginx escuta fora de `127.0.0.1`; PostgreSQL, RabbitMQ, Núcleo e Inscrições só em loopback.
- [X] T045 [P] Atualizar `docs/PRD.md`: §12.1, linha S2, acrescentar o T27 (redução de capacidade) à coluna de testes; §13, T27, nota dividindo as duas metades (redução na S2, aumento com promoção da fila na S3); §15, RF03 e RF06 listam S2 para o T27 (mantendo S3), e conferir que RF04, RF05, RF06 e RN01 citam a S2 Em `docs/PRD.md` RF06, acrescentar a nota de que, até a S3, atividade lotada com `waitlistEnabled` responde 409 (FR-004).
- [X] T046 [P] Atualizar `docs/ADR.md`: ADR-003 com os nomes das filas de consumo (`registrations.core`, `.retry.1` a `.3`, `.dlq`) e o resultado do teste de `x-death` da T019 (ou a troca para `x-attempt`, com a emenda); ADR-009 com a decisão de a réplica de atividade guardar o estado completo do evento; ADR-006 com a regra da FR-020a (linha não roteável fica pendente e não trava o lote; nack e timeout continuam interrompendo) no lugar da frase de ordem de publicação; ADR-012 sem mudança (nenhuma biblioteca nova)
- [X] T047 [P] Conferir `docs/Arquitetura-Diagrama-C4-N2.mmd`: Gateway → Inscrições, Inscrições → RabbitMQ (`registration.*`, `activity.capacity-conflict`) e RabbitMQ → Inscrições (`activity.*`, `organization.member-*`); corrigir só se faltar
- [X] T048 [P] Atualizar `CLAUDE.md` (estado do repositório: S2 implementada, módulo `registrations/`, `scripts/s2-smoke.sh`, `REGISTRATIONS_PORT`, `./mvnw verify` exige o Compose derrubado) e `README.md` se citar os módulos ou as filas de inspeção
- [X] T049 Rodar `docker compose down` e depois `./mvnw verify` completo (módulos `gateway`, `core` e `registrations`); corrigir toda falha, inclusive as que não forem do código novo. Se o Keycloak do Testcontainers não ficar pronto, conferir primeiro a memória livre do Docker (falha de 2026-11-02, causa não confirmada)
- [X] T050 Marcar `specs/003-free-registration-atomic/checklists/requirements.md` e `specs/003-free-registration-atomic/tasks.md`, e conferir que `contracts/http/registrations.openapi.yaml` (v0.1.0) e `specs/003-free-registration-atomic/contracts/README.md` descrevem exatamente o que o serviço faz (tipos de problema, status, ordem das recusas); divergência se resolve no mesmo PR

---

## Dependencies & Execution Order

- **Phase 1 → Phase 2 → stories → Phase 9.** Na Phase 1, T001 vem antes de todas: cria o módulo e atualiza os Dockerfiles do `core` e do `gateway` na mesma tarefa. T004 depende de T002; T005 vem depois de T001.
- **Fundação:** T009 (schema) antes de T006 (o reset do banco usa as tabelas). T006 usa T005. T012 depende de T013 só na ordem test-first (o teste é escrito primeiro e visto falhando). T014/T015 e T010/T011 idem.
- **US5 → US1.** A atividade tem de estar replicada para receber inscrição. T016 a T019 antes de T020 a T022.
- **US1 → US2 → US3.** A concorrência (T025) e a idempotência (T028) exercitam a implementação da T024; T029 completa o replay da T024.
- **US4** depende de T024 (precisa de inscrições para consultar) e pode andar em paralelo com US2 e US3.
- **T053** (`sub` malformado → 401) é escrito e visto falhando antes do T013.
- **FR-020a (T051, T052):** corrigem o publicador do Núcleo e podem rodar logo depois da Fase 1, em paralelo com o resto da Fundação. O T039 só começa depois do T052 (copia a versão corrigida), e o T044 só passa com ele.
- **US6:** T033 a T037 dependem da Fundação e da T024 (precisam de inscrições reais); T039 (publicador) pode começar logo depois de T015 e andar em paralelo com US1 a US4, mas T034 só passa depois dela. T038 e T041 (Gateway) dependem só de T001 e podem andar em paralelo com o resto.
- **Polish:** T042 depende de US1 a US4 e de T041; T044 depende de T004, T041, T042 e T043; T049 só depois de T044 (precisa do Compose derrubado e libera memória).

## Parallel Opportunities

- Setup: T002 e T003 em paralelo, depois de T001.
- Fundação: T007, T008 (suporte de teste), T010, T012 e T014 (testes em arquivos distintos).
- US5: T016, T017, T018 e T019 em paralelo; T020 e T021 em paralelo (T022 depois, porque despacha para as duas).
- US2: T025 e T026. US4: T030 e T031.
- US6: T033 a T038 em paralelo (arquivos distintos).
- Entre stories, com dois desenvolvedores: US6 (outbox e Gateway) em paralelo com US5 → US1 → US2 → US3.
- Polish: T042, T043, T045, T046, T047 e T048 em paralelo.

## Implementation Strategy

- **MVP**: Fases 1 e 2, US5 e US1: a atividade chega por evento, o participante se inscreve e a inscrição e os dois eventos ficam registrados. Valide aí com `RegistrationCreateIT` antes de seguir.
- **Incremento**: US2 (concorrência, a invariante central) → US3 (idempotência) → US4 (consulta) → US6 (confiabilidade e Gateway), validando o critério de teste independente de cada fase. Cada story termina com seus testes verdes.
- **Test-first**: para cada tarefa de implementação, o teste correspondente deve ter sido executado e visto falhar antes (constituição V). Sem mocks como única prova: Keycloak, PostgreSQL e RabbitMQ reais.
- **Riscos que os testes decidiram**: `x-death` em mensagem republicada (T019, trocado por `x-attempt`) e precedência das rotas do Gateway (T038, a ordem de declaração bastou). Se qualquer um falhar, aplicar o fallback do plano e atualizar a documentação no mesmo PR.
- **Pontos de parada**: depois da Fase 2, de US1 (MVP), de US2 (invariante provada) e de US6 (confiabilidade).

---

## Phase 10: Convergence

- [X] T054 Registrar em WARN (`correlationId`, rota, status; `sub` ausente porque é inválido) o 401 lançado por `CurrentUser.from` quando o `sub` do token é ausente, vazio ou não é UUID: hoje `ProblemDetailHandler.problem()` só registra 403 e 422, então esse 401 sai sem log; cobrir em `CurrentUserTest` ou `SecurityIT` com um token real de `sub` malformado e conferir a linha no log per FR-024 (partial)
- [X] T055 Rejeitar no `CoreEventsListener` (`longField` + cast `(int)` de `capacity`) um `capacity` fora do intervalo de `int`, tratando-o como falha de consumo (retry e DLQ), em vez de truncar em silêncio e gravar uma capacidade errada; acrescentar o caso a `ConsumerRetryIT` (`payloadsThatBreakTheReplicaRulesGoToTheDlq...`) per FR-016a (partial)
