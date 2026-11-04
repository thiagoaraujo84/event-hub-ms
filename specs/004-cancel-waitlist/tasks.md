# Tasks: Cancelamento e lista de espera (S3)

**Input**: `specs/004-cancel-waitlist/` (plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md)

**Prerequisites**: plan.md, spec.md. Os contratos já existem: `contracts/http/registrations.openapi.yaml` (v0.2.0, com `cancelRegistration`) e, em `contracts/events/`, `registration.cancelled.v1` e `registration.promoted.v1` (mais `registration.created.v1` e `registration.confirmed.v1`, já usados pela S2).

**Tests**: obrigatórios. A constituição (princípio V) exige test-first: cada teste é escrito e visto falhando antes do código que o satisfaz. Testes de integração usam PostgreSQL, RabbitMQ e Keycloak reais em contêiner e tokens reais (nunca `jwt()` do spring-security-test). Não há dependência nova: tudo o que a S3 usa já foi aprovado (ADR-012).

**Organization**: tarefas agrupadas por user story, na ordem de prioridade do spec: US1 e US2 (cancelamento, P1), US6 (segurança e confiabilidade, P1), depois US3, US4 e US5 (lista de espera, P2). A fila (US3) vem antes da promoção (US4, US5), porque ninguém é promovido sem estar na fila.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência de tarefa incompleta)
- **[Story]**: US1 a US6, conforme `spec.md`
- Pacote Java: `eventhub.registrations` em `registrations/src/main/java/eventhub/registrations/`. Testes em `registrations/src/test/java/eventhub/registrations/`. O Gateway é `gateway/src/main/java/eventhub/gateway/`.
- **Ordem de bloqueios (research R1), vale para todas as tarefas de código:** a linha de `activity_capacity` é bloqueada **primeiro** (`SELECT ... FOR NO KEY UPDATE`, nunca `FOR UPDATE`), e só depois as linhas de `registration`. Toda mudança de fila ou de vagas acontece com essa linha bloqueada até o commit.
- **Ordem das recusas do cancelamento** (spec, Edge Cases): sem token (401) → papel (403) → identificador que não é UUID (400) → inscrição inexistente ou de outro usuário (404) → já `CANCELLED` (200, sem efeito) → atividade já iniciada (422) → cancelamento. Por isso o `ORGANIZER` e o `ADMIN` recebem **403**, e só outro `PARTICIPANT` recebe 404 (o texto do cenário US2.4 do spec diz "qualquer papel"; vale a ordem das recusas, que o FR-006 e a tabela de papéis confirmam).

---

## Phase 1: Setup

**Purpose**: o esquema novo e os apoios de teste.

- [X] T001 Criar `registrations/src/main/resources/db/migration/V3__waitlist.sql` (roll-forward; a `V2` é `V2__outbox_next_attempt.sql`, não editar migração aplicada), conforme `data-model.md`, com as constraints verbatim:

  ```sql
  CREATE SEQUENCE registration_waitlist_seq;
  ALTER TABLE registration ADD COLUMN waitlist_seq bigint;
  ALTER TABLE registration ADD CONSTRAINT registration_waitlist_seq_ck
      CHECK ((status = 'WAITLISTED') = (waitlist_seq IS NOT NULL));
  CREATE UNIQUE INDEX registration_waitlist_fifo_uk ON registration (activity_id, waitlist_seq)
      WHERE status = 'WAITLISTED';
  ```

  `waitlist_seq` é `bigint`, **nula** em qualquer estado que não seja `WAITLISTED`. Nenhuma linha existente é `WAITLISTED`, então a migração não preenche nada. Os índices da S2 não mudam.
- [X] T002 [P] Estender `registrations/src/test/java/eventhub/registrations/support/IntegrationTestBase.java` (o `activityPayload` de hoje fixa `waitlistEnabled = false` e `startsAt` um dia depois do encerramento): (a) sobrecarga `activityPayload(..., boolean waitlistEnabled)` e `replicateActivity(int capacity, String price, boolean waitlistEnabled)`, mantendo as assinaturas atuais; (b) `startActivityNow(UUID activityId)`, que faz num único `UPDATE activity_capacity` o que as `CHECK` da réplica aceitam (`registration_opens_at` = agora − 4 h, `registration_closes_at` = agora − 3 h, `starts_at` = agora − 2 h, `ends_at` = agora − 1 h), para provar o prazo do cancelamento sem relógio falso; (c) `reserved(UUID)` e `queue(UUID)` (ids das inscrições `WAITLISTED` por `waitlist_seq`) para os asserts. Sem tocar os testes da S2.

---

## Phase 2: Foundational (bloqueia todas as user stories)

**Purpose**: provar o esquema novo antes de qualquer lógica.

- [X] T003 [P] Escrever `registrations/src/test/java/eventhub/registrations/replica/WaitlistSchemaIT.java` (FR-012, FR-017 da S3, data-model), com SQL direto e PostgreSQL real: `V3` aparece em `flyway_schema_history` com `success`; a sequência `registration_waitlist_seq` existe; a `CHECK` `registration_waitlist_seq_ck` recusa uma linha `WAITLISTED` com `waitlist_seq` nula e uma linha `CONFIRMED` com `waitlist_seq` preenchida; o índice `registration_waitlist_fifo_uk` recusa dois `WAITLISTED` da mesma atividade com o mesmo `waitlist_seq`; uma inscrição que sai de `WAITLISTED` com `waitlist_seq = NULL` é aceita. O teste falha até a T001 existir.

**Checkpoint**: rodar T003; verde antes de seguir.

---

## Phase 3: User Story 1 — Participante cancela a própria inscrição e a vaga volta (Priority: P1) 🎯 MVP

**Goal**: `POST /api/registrations/{id}/cancel` leva uma inscrição `CONFIRMED` a `CANCELLED`, libera a vaga na mesma transação e registra `registration.cancelled.v1`.

**Independent Test** (RF05, RN04): lotar uma atividade gratuita, cancelar uma inscrição como o dono, e ver `CANCELLED`, `reserved` menor em um e a mensagem `registration.cancelled.v1`.

### Tests for User Story 1 (escrever e ver falhar ANTES da implementação)

- [X] T004 [P] [US1] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationCancelIT.java` (FR-001, FR-002, FR-007, FR-008; US1.1 a US1.4), com tokens reais e a resposta validada com `ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 200, "application/json", ...)` contra o OpenAPI 0.2.0: o dono cancela uma inscrição `CONFIRMED` e recebe 200 com `status` `CANCELLED`, a linha fica `CANCELLED` com `waitlist_seq` nula e `version` 3; `reserved` cai em um e `capacity` não muda; existe um `registration.cancelled.v1` na outbox, validado com `ContractValidators.assertValidEvent`, com `reason` `PARTICIPANT_REQUEST`, só `registrationId`, `activityId`, `participantId` e `reason` no payload, `aggregateVersion` 3 e o `correlationId` do pedido; a disponibilidade mostra a vaga livre e outro participante é confirmado em seguida (US1.3); o mesmo participante se inscreve de novo com outra `Idempotency-Key` e recebe 201 com uma inscrição nova (US1.4). Uma falha ao gravar a outbox desfaz o cancelamento e a liberação (FR-002, FR-027), no estilo do teste de atomicidade da S2. Uma falha de infraestrutura injetada no meio do cancelamento (por exemplo, o `OutboxWriter` lançando) responde 500 de tipo `internal-error`, com o problema genérico (sem pilha, SQL nem nome de tabela), e a repetição do mesmo cancelamento depois da falha conclui normalmente (FR-027). O dono lê a inscrição cancelada em `GET /api/registrations/{id}` (200, `CANCELLED`, validada contra o OpenAPI) e a vê em `GET /api/registrations`; outro participante recebe 404 (FR-028).

### Implementation for User Story 1

- [X] T005 [US1] Implementar o cancelamento de uma inscrição `CONFIRMED` (research R1, R3, R5): em `registrations/src/main/java/eventhub/registrations/web/SecurityConfig.java`, `requestMatchers(HttpMethod.POST, "/api/registrations/*/cancel").hasRole("PARTICIPANT")` **antes** do `/api/**` genérico (o `GET` continua aberto aos três papéis); em `registration/RegistrationController.java`, `@PostMapping("/{registrationId}/cancel")` sem `@RequestBody` nem `consumes`, que devolve 200 com o `Registration`; em `registration/RegistrationRepository.java`, as consultas de `data-model.md`: ler a inscrição do dono sem bloqueio (`id` e `participant_id = sub`), bloquear a atividade com `SELECT ... FROM activity_capacity WHERE activity_id = :id FOR NO KEY UPDATE`, reler a inscrição com `FOR UPDATE`, `UPDATE registration SET status = 'CANCELLED', waitlist_seq = NULL, version = version + 1, updated_at = now() WHERE id = :id` e a liberação `UPDATE activity_capacity SET reserved = reserved - 1, capacity = GREATEST(requested_capacity, reserved - 1), updated_at = now() WHERE activity_id = :id`; em `registration/RegistrationService.java`, um `cancel(UUID participantId, UUID registrationId)` `@Transactional` na ordem de bloqueios do research R1, que grava `registration.cancelled.v1` (`aggregateVersion` = `version` + 1, `reason` `PARTICIPANT_REQUEST`) pelo `OutboxWriter`, com `ponytail:` na linha quente da atividade. Aqui só o caminho feliz do `CONFIRMED`; replay, prazo, 404 e 400 vêm na T007.

**Checkpoint**: T004 verde. US1 é o MVP: a vaga volta.

---

## Phase 4: User Story 2 — Cancelar é seguro: só o dono, só até o início, e repetir não duplica (Priority: P1)

**Goal**: repetir o cancelamento não libera outra vaga nem publica outro evento; só o dono cancela; só até `startsAt`.

**Independent Test** (T16 por analogia, SC-004): cancelar a mesma inscrição duas vezes, em sequência e em paralelo, e ver uma liberação e uma mensagem; cancelar a inscrição de outro participante e receber 404; cancelar depois de `startsAt` e receber 422.

### Tests for User Story 2

- [X] T006 [P] [US2] Escrever `registrations/src/test/java/eventhub/registrations/registration/RegistrationCancelSafetyIT.java` (FR-004, FR-005, FR-006, FR-009; US2.1 a US2.7; SC-004; T11, T12), com tokens reais, na ordem das recusas do cancelamento: repetir o cancelamento devolve 200 com `CANCELLED`, sem nova liberação (`reserved` igual), sem novo evento e sem mudar `version`; duas requisições simultâneas (`CountDownLatch`, como no `RegistrationConcurrencyIT`) deixam uma liberação, uma linha `registration.cancelled.v1` e duas respostas 200; com a atividade iniciada (`startActivityNow`) o cancelamento de uma inscrição ativa recebe 422 de tipo `cancellation-closed`, validado contra o OpenAPI, sem mudar a inscrição, a ocupação nem a outbox; **repetir** o cancelamento de uma inscrição já `CANCELLED` com a atividade iniciada continua 200 (a idempotência vem antes do prazo); outro `PARTICIPANT` recebe 404 sem efeito, e o mesmo para um identificador inexistente; `ORGANIZER` e `ADMIN` recebem 403 e nada muda; token sem papel algum recebe 403; sem token, com token inválido, expirado e de outro realm, 401; identificador que não é UUID recebe 400 de tipo `validation`; um cancelamento em paralelo de **duas inscrições distintas** da mesma atividade libera duas vagas, sem `reserved` negativo.

### Implementation for User Story 2

- [X] T007 [US2] Completar `RegistrationService.cancel` e `RegistrationRepository` (FR-004 a FR-006, research R5): depois de reler a inscrição com `FOR UPDATE` sob o bloqueio da atividade, uma inscrição já `CANCELLED` devolve a inscrição atual (200) **antes** da checagem do prazo, sem tocar vaga, outbox nem versão; senão, `clock.instant()` (o `Clock` injetado, como na janela da S2) maior ou igual a `starts_at` da atividade lança `ProblemException` 422 de tipo `cancellation-closed`; inscrição ausente para o par `id` e `participant_id` lança `ProblemException::notFound`; o identificador não UUID já resulta em 400 pelo `ProblemDetailHandler` (`MethodArgumentTypeMismatchException`). Conferir que `ProblemDetailHandler` registra o 422 em WARN (já registra 403 e 422). Rodar T006 contra o resultado; se algo falhar, corrigir na causa raiz.

**Checkpoint**: T004 e T006 verdes. O cancelamento está completo para inscrições `CONFIRMED`.

---

## Phase 5: User Story 6 — Acesso protegido, rastreável e com publicação confiável de eventos (Priority: P1)

**Goal**: a rota nova herda a segurança, a correlação e a outbox da S2, sem mecanismo novo.

**Independent Test** (T15, RQ06): cancelar com `X-Correlation-Id` e achar o mesmo valor nos logs e na mensagem; parar o publicador, cancelar, reiniciar e ver a mensagem chegar.

### Tests for User Story 6

- [X] T008 [P] [US6] Estender `registrations/src/test/java/eventhub/registrations/web/SecurityIT.java` (a lista `PROTECTED` com a rota `POST /api/registrations/{id}/cancel`, nos mesmos casos de token ausente, inválido, expirado, de outro realm e sem papel) e `registrations/src/test/java/eventhub/registrations/web/ForgedHeadersIT.java` (`X-User-Id`, `X-Roles`, `X-Participant-Id` forjados, sem token → 401; com token de um participante, cabeçalho forjado com o `sub` de outro não deixa cancelar a inscrição alheia, que segue 404) (FR-006, FR-025, FR-030; US6.1; T11, T12).
- [X] T009 [P] [US6] Estender `registrations/src/test/java/eventhub/registrations/web/StructuredLoggingIT.java` (FR-024, FR-031, SC-007; US6.2): um cancelamento com `X-Correlation-Id` deixa, nos logs JSON de Inscrições, o mesmo `correlationId`, o `registrationId` e uma linha INFO do cancelamento, e o mesmo `correlationId` na mensagem `registration.cancelled.v1`; a resposta devolve o `X-Correlation-Id`; os logs não contêm token nem `Idempotency-Key`; o 422 `cancellation-closed` deixa uma linha WARN com `correlationId`, rota e status e o `sub` só aparece no log se for UUID (regra já coberta pelo `ProblemDetailHandlerTest`; o Keycloak não emite `sub` malformado, então este IT não a repete); a busca de segredos (T21) continua sem ocorrência.
- [X] T010 [P] [US6] Estender `registrations/src/test/java/eventhub/registrations/outbox/OutboxResilienceIT.java` e `OutboxEnvelopeContractIT.java` (FR-022, FR-031, SC-007, SC-008; US6.4, US6.5; T15, T29): com o publicador parado, um cancelamento conclui e a linha `registration.cancelled.v1` fica pendente e é publicada depois do reinício, só marcada após o confirm; o envelope do `registration.cancelled.v1` publicado no broker valida com `ContractValidators.assertValidEvent`, e `aggregateId` é o `registrationId`. Os eventos `promoted` e `created` com `WAITLISTED` são validados nas T013 e T015. O mesmo vale para os eventos da promoção (SC-008): com o publicador parado e uma promoção concluída, `registration.promoted.v1` e `registration.confirmed.v1` ficam pendentes, na ordem de `id`, e são publicados depois do reinício, só marcados após o confirm; esse caso usa a fila criada pela T014 e só passa depois da T017.
- [X] T011 [P] [US6] Estender `gateway/src/test/java/eventhub/gateway/RoutingIT.java` (FR-026): `POST /api/registrations/{id}/cancel` chega ao upstream de Inscrições (e não ao do Núcleo), com `Authorization` e `X-Correlation-Id` repassados, e sem token nenhum upstream é chamado. Nenhuma mudança em `gateway/src/main/resources/application.yml` (a rota `/api/registrations/**` já cobre o caminho).

### Implementation for User Story 6

- [X] T012 [US6] Em `RegistrationService.cancel`, colocar o `registrationId` no MDC durante a operação (e remover no `finally`, como em `create`) e registrar uma linha INFO por cancelamento (`registrationId`, sem `participantId` como texto livre); rodar T008 a T011 e corrigir na causa raiz o que falhar. `ProblemDetailHandler` e `SecurityConfig` já estão prontos (T005, T007); só ajustar se um teste mostrar lacuna.

**Checkpoint**: T004, T006 e T008 a T011 verdes. P1 completo (cancelamento seguro e rastreável).

---

## Phase 6: User Story 3 — Participante entra na lista de espera de uma atividade lotada (Priority: P2)

**Goal**: sem vaga e com `waitlistEnabled`, o `POST /api/registrations` cria uma inscrição `WAITLISTED` (201), sem ocupar vaga e com ordem de entrada.

**Independent Test**: lotar uma atividade com `waitlistEnabled`, pedir mais uma inscrição e ver `WAITLISTED`, `reserved` igual e `registration.created.v1` com `WAITLISTED`.

### Tests for User Story 3

- [X] T013 [P] [US3] Escrever `registrations/src/test/java/eventhub/registrations/registration/WaitlistEntryIT.java` (FR-010 a FR-014; US3.1 a US3.7), com `replicateActivity(capacity, "0.00", true)` e tokens reais: atividade lotada com `waitlistEnabled` devolve 201 `WAITLISTED`, validado contra o OpenAPI, a linha tem `waitlist_seq` preenchida, `version` 1 e `reserved` inalterado; a outbox tem **só** `registration.created.v1` com `status` `WAITLISTED` e `aggregateVersion` 1, validado contra o schema, e nenhum `registration.confirmed.v1`; dois participantes entram na ordem e o segundo tem `waitlist_seq` maior; sem `waitlistEnabled` a lotação segue 409 `activity-full` e não deixa linha nem evento (FR-014); quem já está na fila, ou tem outra inscrição ativa, recebe 409 `already-registered` com outra chave; repetir o `POST` com a mesma chave devolve 201 com a mesma inscrição, sem evento novo; atividade paga e janela fechada seguem 422 antes de qualquer decisão de fila; `GET /api/registrations/{id}` e `GET /api/registrations` mostram `WAITLISTED` ao dono e 404 a outro usuário (FR-028). Uma falha injetada na entrada na fila (depois do `INSERT` e antes do commit) responde 500 genérico e não deixa linha, `waitlist_seq`, ocupação alterada nem evento; repetir o `POST` com a mesma chave conclui (FR-027). O corpo de `GET /api/activities/{id}/availability` continua com só os campos do contrato (`activityId`, `capacity`, `reserved`, `registrationOpensAt`, `registrationClosesAt`), sem posição nem tamanho da fila, e `reserved` não conta a inscrição `WAITLISTED` (FR-029).

### Implementation for User Story 3

- [X] T014 [US3] Mudar `RegistrationService.create` e `RegistrationRepository` (research R4): depois do `INSERT` provisório `CONFIRMED` (versão 2) e da reserva falhando, em vez de lançar sempre 409: bloquear a atividade (`SELECT waitlist_enabled ... FOR NO KEY UPDATE`, que lê o valor **depois** do bloqueio), **tentar a reserva de novo** (outra transação pode ter liberado) e, se ainda sem vaga, com `waitlist_enabled` falso lançar `activity-full` (a transação desfaz tudo, como na S2) e com verdadeiro executar `UPDATE registration SET status = 'WAITLISTED', waitlist_seq = nextval('registration_waitlist_seq'), version = 1, updated_at = now() WHERE id = :id` e gravar só `registration.created.v1` (`status` `WAITLISTED`, `aggregateVersion` 1). O caminho rápido de quem reserva de primeira não muda (continua `created` v1 e `confirmed` v2). Responder 201 com o estado `WAITLISTED`. Não tocar o replay (já reconstrói a resposta da linha, com o estado atual).

**Checkpoint**: T013 verde. A fila existe; ainda ninguém sai dela.

---

## Phase 7: User Story 4 — O cancelamento promove o primeiro da fila (Priority: P2)

**Goal**: a vaga liberada vai para o primeiro da fila, na mesma transação do cancelamento, sem janela de vaga livre com fila; cancelar quem está na fila só o tira dela.

**Independent Test** (T18): atividade lotada com três na fila, em ordem; cancelar uma confirmada; o primeiro vira `CONFIRMED`, os outros dois ficam na fila e `reserved` continua igual à capacidade.

### Tests for User Story 4

- [X] T015 [P] [US4] Escrever `registrations/src/test/java/eventhub/registrations/registration/WaitlistPromotionIT.java` (FR-003, FR-015, FR-018, FR-020, FR-021; US4.1 a US4.5, US4.7; SC-001, SC-002; T18), com `replicateActivity(..., true)`: com K na fila e uma vaga liberada por cancelamento, o primeiro da fila (menor `waitlist_seq`) vira `CONFIRMED` com `waitlist_seq` nula e `version` 3, `reserved` continua igual à capacidade e a leitura de disponibilidade logo após a resposta já mostra isso (SC-001); com K na fila e M cancelamentos, os min(K, M) primeiros são promovidos na ordem de entrada e os demais mantêm a ordem (SC-002); a outbox traz, nessa ordem de `id`, `registration.cancelled.v1` e, para o promovido, `registration.promoted.v1` (`status` `CONFIRMED`, `aggregateVersion` 2) e `registration.confirmed.v1` (`aggregateVersion` 3), todos validados contra os schemas, com o `correlationId` do cancelamento; lista de espera vazia: o cancelamento só libera a vaga (sem promoção); cancelar uma inscrição `WAITLISTED` (primeiro, do meio e último) a leva a `CANCELLED`, `waitlist_seq` nula, `reserved` inalterado, `registration.cancelled.v1` registrado (versão 2), sem promoção e com a ordem relativa dos demais mantida; repetir o `POST` de quem foi promovido, com a mesma chave, devolve 201 com `CONFIRMED` e nenhum evento novo (FR-011); com a atividade iniciada (`startActivityNow`) não há promoção; o log da promoção traz o `registrationId` do promovido e o `correlationId` do cancelamento (US6.3).
- [X] T016 [P] [US4] Escrever `registrations/src/test/java/eventhub/registrations/registration/WaitlistConcurrencyIT.java` (FR-009, FR-018, SC-003; US4.6; T08 estendido), com `Participants` (como o `RegistrationConcurrencyIT`) e vários rounds: N criações simultâneas contra capacidade C com N muito acima de C e `waitlistEnabled`, depois M cancelamentos de confirmadas em paralelo com novas criações; ao fim de cada round, e com timeout de 60 s por tarefa para provar ausência de deadlock: `CONFIRMED` nunca supera a capacidade, `reserved` = número de inscrições `CONFIRMED`, e **fila não vazia implica `reserved` = `capacity`** (I3); nenhuma `waitlist_seq` repetida; cada vaga liberada produziu exatamente uma promoção, em ordem de `waitlist_seq`. Também: cancelar e reinscrever o **mesmo** participante em paralelo não trava nem duplica a inscrição ativa; dois cancelamentos de inscrições distintas liberam duas vagas e promovem os dois primeiros.

### Implementation for User Story 4

- [X] T017 [US4] Criar `registrations/src/main/java/eventhub/registrations/waitlist/WaitlistPromotion.java` (research R3, R8), chamada **dentro da transação** de quem liberou a vaga, com a linha da atividade já bloqueada: vagas livres = `capacity - reserved` (zero ou `clock.instant()` maior ou igual a `starts_at`: nada a fazer); `SELECT id, participant_id, version FROM registration WHERE activity_id = :a AND status = 'WAITLISTED' ORDER BY waitlist_seq LIMIT :n`; `UPDATE registration SET status = 'CONFIRMED', waitlist_seq = NULL, version = version + 2, updated_at = now() WHERE id = ANY(:ids)` e `UPDATE activity_capacity SET reserved = reserved + :k WHERE activity_id = :id`; para cada promovida, na ordem da fila, gravar `registration.promoted.v1` (`aggregateVersion` = versão antiga + 1, `status` `CONFIRMED`) e `registration.confirmed.v1` (versão antiga + 2), com o `registrationId` no MDC durante cada uma e uma linha INFO; devolver a lista das promovidas. Ligar a classe em `RegistrationService.cancel`: (a) inscrição `CONFIRMED`: depois do `registration.cancelled.v1` (gravado **antes** dos eventos da promoção, FR-031), liberar a vaga e chamar `WaitlistPromotion`; (b) inscrição `WAITLISTED` (FR-003): `UPDATE` para `CANCELLED` com `waitlist_seq = NULL` e `version + 1`, `registration.cancelled.v1`, sem tocar vagas nem promover. Marcar `ponytail:` o ponto de extensão para a promoção paga da S4 (`PENDING_PAYMENT`). Rodar T015. A promoção age como o próprio serviço (FR-030): `WaitlistPromotion` não recebe token, cabeçalho nem `participantId` de quem chamou; usa só o `correlationId` já no MDC (o do pedido ou o do evento do Núcleo) e o `registrationId` do promovido.
- [X] T018 [US4] Rodar T016 contra a implementação da T017 (e da T014). Se algum round falhar, corrigir na causa raiz (ordem de bloqueios em `RegistrationService.create` e `cancel`, research R1; se aparecer deadlock, bloquear a atividade no início da criação, como o plano prevê), sem afrouxar o teste.

**Checkpoint**: T015 e T016 verdes. T18 provado e o invariante da fila sustentado sob concorrência.

---

## Phase 8: User Story 5 — Aumentar a capacidade promove da lista de espera (Priority: P2)

**Goal**: um `activity.updated.v1` que aumenta a capacidade promove, em FIFO e na mesma transação da atualização da réplica, tantas inscrições quantas as vagas novas.

**Independent Test** (T27): lotar com três na fila, aumentar a capacidade em dois: os dois primeiros ficam `CONFIRMED`, o terceiro espera e `reserved` iguala a nova capacidade.

### Tests for User Story 5

- [X] T019 [P] [US5] Escrever `registrations/src/test/java/eventhub/registrations/replica/CapacityIncreasePromotionIT.java` (FR-016, FR-017, FR-019, FR-021, FR-024, SC-005; US5.1 a US5.7; T27), publicando eventos reais em `core.events` com `publishActivity` e esperando a réplica: aumento de capacidade com K na fila promove min(N, K) na ordem de entrada, com `reserved` e `capacity` iguais à nova capacidade e os pares `promoted`/`confirmed` na outbox, com o `correlationId` do envelope do Núcleo; lista vazia só atualiza a capacidade; o mesmo evento entregue duas vezes e um evento de versão antiga reprocessado não promovem de novo; redução abaixo da ocupação (S2) seguida de cancelamento recalcula `capacity = GREATEST(requested_capacity, reserved - 1)` e **não** promove quando não sobra vaga, e promove quando sobra (US5.4); `waitlistEnabled` passando a falso mantém a fila e continua promovendo, e um novo pedido lotado recebe 409 (US5.6); com a atividade iniciada (`startActivityNow`) o aumento atualiza a capacidade e não promove (US5.7); um evento com `correlationId` que não é UUID vai à DLQ pelo retry da S2 sem promover (FR-024). Uma falha injetada no meio da promoção por evento (o padrão `doThrow` do `ConsumerRetryIT`, depois do upsert e de algumas promoções) desfaz tudo: capacidade, inscrições promovidas, `reserved` e linhas da outbox ficam como antes, a mensagem vai ao retry e, ao ser reentregue, a promoção acontece uma única vez (FR-021, FR-027). Um `activity.updated.v1` que torna a atividade paga depois de a fila existir não afeta as inscrições existentes, e um cancelamento seguinte ainda promove o primeiro da fila a `CONFIRMED` (Edge Cases, preço alterado depois).

### Implementation for User Story 5

- [X] T020 [US5] Em `registrations/src/main/java/eventhub/registrations/replica/ActivityReplica.java`, injetar `WaitlistPromotion` e o `Clock` e, quando o upsert **foi aplicado** (retorno não vazio, não descartado por versão), chamar a promoção na mesma transação do `TransactionTemplate` do `CoreEventsListener` (a capacidade efetiva já vem recalculada como `GREATEST(requested_capacity, reserved)`, então `capacity - reserved` são as vagas novas livres); o caminho do conflito de capacidade e o descarte por versão não mudam. Rodar T019; mensagem repetida continua caindo no `processed_events` antes da réplica.

**Checkpoint**: T019 verde. T27 completo (aumento e redução).

---

## Phase 9: Polish, operação e documentação no mesmo PR

- [X] T021 [P] Criar `scripts/s3-smoke.sh` executando o roteiro do `quickstart.md`, passo 3, no formato de `scripts/s2-smoke.sh` (`check`, `code`, `body`, tokens do cliente de smoke, participantes extras pela Admin API, esperar a réplica em até 30 s): atividade com `waitlistEnabled` de capacidade 2 e outra de capacidade 1 sem fila; dois confirmados, dois na fila, repetição do `POST`, cancelar o primeiro e ver o promovido, repetir o cancelamento, 403 e 404, cancelar quem está na fila, aumento de capacidade promovendo o próximo, atividade que começa em ~15 s e o 422, e as mensagens em `debug.registrations-events`.
- [X] T022 [P] Atualizar `docs/PRD.md` (FR-032 do spec, constituição I): §8.5, passo 3, a promoção publica `registration.promoted.v1` e `registration.confirmed.v1`; §9, linha de `registration.promoted.v1` com a nota de que, para `CONFIRMED`, vem seguida de `registration.confirmed.v1`, e `registration.cancelled.v1` com `reason` (`PARTICIPANT_REQUEST` ou `ACTIVITY_CANCELLED`); conferir §12.1 e a matriz de §15 (RF05, RF06, RN04, T18, T27 já apontam para a S3).
- [X] T023 [P] Atualizar `docs/ADR.md`, ADR-007: o bloqueio da linha da atividade (`FOR NO KEY UPDATE`) como ponto de serialização da fila, `waitlist_seq`, o recálculo da capacidade efetiva na liberação e o invariante "fila não vazia implica sem vaga livre". ADR-008 e ADR-012 sem mudança.
- [X] T024 [P] Conferir `docs/Arquitetura-Diagrama-C4-N2.mmd`: Inscrições → RabbitMQ para `registration.cancelled` e `registration.promoted`. Sem outra mudança esperada; se a legenda listar os eventos, acrescentá-los.
- [X] T025 [P] Atualizar `CLAUDE.md`: S3 implementada, `scripts/s3-smoke.sh` e, em "Pontos que só aparecem lendo vários documentos", a regra do bloqueio da atividade e da promoção na mesma transação.
- [X] T026 Subir do zero (`docker compose down -v && docker compose up -d --build --wait`), rodar `scripts/s2-smoke.sh` (regressão) e `scripts/s3-smoke.sh`, e conferir em `flyway_schema_history` de `registrations` as versões `V1`, `V2` e `V3` com `success = t`. Registrar o resultado no `quickstart.md` ("Resultado da verificação"), como a S2 fez.
- [X] T027 Rodar `docker compose down` e depois `./mvnw verify` completo (módulos `gateway`, `core` e `registrations`) e `scripts/check-secrets.sh` (T21); corrigir toda falha, inclusive as que não foram causadas por esta spec.
- [X] T028 Marcar `specs/004-cancel-waitlist/checklists/requirements.md` e este `tasks.md`, e conferir: `info.version` do OpenAPI em `0.2.0`; nenhum `[NEEDS CLARIFICATION]`; o PRD §8.5 e §9 agora citam `promoted` e `confirmed` (isso permite ao revisor fechar o item CHK015 do `api.md`, que a ferramenta não marca por ele).

---

## Dependencies & Execution Order

- **Phase 1 → Phase 2 → stories → Phase 9.** T001 antes de T003 (o teste do esquema precisa da migração, mas é escrito e visto falhando primeiro); T002 pode andar em paralelo com T001.
- **US1 → US2 → US6.** A T007 completa o que a T005 deixou (replay, prazo, 404); T008 a T011 dependem de T005 e T007 (precisam do cancelamento) e a T012 depois deles.
- **US3** depende só da Fundação e pode andar em paralelo com US1, US2 e US6 (arquivos diferentes: `WaitlistEntryIT` e `RegistrationService.create`, contra `RegistrationService.cancel`); se o mesmo desenvolvedor faz os dois, a ordem do arquivo `RegistrationService.java` (T005, T007, T012, T014) é sequencial.
- **US4** depende de US1 (o cancelamento), de US2 (o replay e o prazo) e de US3 (a fila): T015 e T016 precisam das inscrições `WAITLISTED` da T014; T017 muda `cancel` da T005 e da T007; T018 só depois da T017.
- **US5** depende de US4 (a `WaitlistPromotion` da T017) e da réplica da S2; T019 antes de T020.
- **T016 e T018** exercitam a implementação da T014 e da T017 juntas; a T018 é o ponto onde a ordem de bloqueios é provada.
- **Polish:** T021 depende de US1 a US5; T022 a T025 são independentes entre si; T026 depende de T021 e libera o Compose antes do T027, que precisa da memória livre.
- **Tarefas que editam o mesmo arquivo rodam em sequência:** `RegistrationService.java` (T005, T007, T012, T014, T017), `RegistrationRepository.java` (T005, T007, T014), `ActivityReplica.java` (T020), `IntegrationTestBase.java` (T002).

## Parallel Opportunities

- Setup: T001 e T002 em paralelo.
- US6: T008, T009, T010 e T011 em paralelo (arquivos distintos).
- US4: T015 e T016 em paralelo.
- Entre stories, com dois desenvolvedores: US3 (T013, T014) em paralelo com US1, US2 e US6 (T004 a T012).
- Polish: T021 a T025 em paralelo.

## Implementation Strategy

- **MVP**: Fases 1 e 2 e a US1: o participante cancela e a vaga volta. Valide com `RegistrationCancelIT` antes de seguir.
- **Incremento P1**: US2 (cancelar é seguro) → US6 (segurança e rastreio), fechando o que o PRD marca como P1 (cancelamento).
- **Incremento P2** (primeiro a cortar, PRD §12): US3 (entrar na fila) → US4 (promoção por cancelamento, T18, e a prova de concorrência) → US5 (promoção por aumento de capacidade, T27). Cortar a lista de espera é parar depois da US6 e remover US3 a US5, sem mexer no cancelamento.
- **Test-first**: para cada tarefa de implementação, o teste correspondente deve ter sido executado e visto falhar antes (constituição V). Sem mocks como única prova: Keycloak, PostgreSQL e RabbitMQ reais.
- **Risco que os testes decidem**: deadlock e vaga perdida na ordem de bloqueios (T016, T018). Se falhar, aplicar o remédio do plano (bloquear a atividade no início da criação) e atualizar a documentação no mesmo PR.
- **Pontos de parada**: depois da Fase 2, de US1 (MVP), de US6 (P1 completo), de US4 (invariante da fila provado) e de US5 (T27).

## Phase 10: Convergence

- [X] T029 Estender `registrations/src/test/java/eventhub/registrations/registration/WaitlistConcurrencyIT.java` com uma rodada em que aumentos de capacidade (`activity.updated.v1` publicados em `core.events` com versões crescentes) chegam enquanto criações e cancelamentos correm em paralelo; ao fim da rodada, conferir o mesmo invariante (`CONFIRMED` nunca acima da capacidade, `reserved` = `CONFIRMED`, fila não vazia implica `reserved` = `capacity`, promoções em ordem de `waitlist_seq`) e ausência de deadlock (timeout de 60 s); se falhar, corrigir na causa raiz per SC-003 (partial)
