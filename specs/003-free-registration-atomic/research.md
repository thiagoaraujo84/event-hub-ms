# Research: Inscrição gratuita com reserva atômica (S2)

A stack e os mecanismos já estão fixados no ADR-012 e nos ADR-003, 004, 006, 007, 008, 009 e 011, e a S1 já os implementou no Núcleo. Esta pesquisa só decide o que esses documentos deixam em aberto para a S2. Não há `NEEDS CLARIFICATION` restante e nenhuma dependência nova: o módulo `registrations/` usa as mesmas bibliotecas do `core/`.

## R1. Novo módulo `registrations/`, com a infraestrutura copiada do Núcleo

- **Problema:** Inscrições precisa de outbox, publicador com confirms, filtro de `correlationId`, problemas RFC 9457 e configuração de segurança. O Núcleo já tem tudo isso (cerca de 400 linhas), e Pagamentos vai precisar das mesmas peças na S4.
- **Decisão:** criar o módulo Maven `registrations/` (pacote `eventhub.registrations`, mesmo layout por agregado do `core/`) e **copiar** as classes de infraestrutura do Núcleo (`OutboxWriter`, `OutboxPublisher`, `CorrelationIdFilter`, `ProblemException`, `ProblemDetailHandler`, `SecurityConfig`, `CurrentUser`), ajustando só o nome da exchange. Cada cópia leva um comentário `ponytail:` com o gatilho de extração: um módulo `common/` quando o terceiro serviço Java (Pagamentos, S4) precisar do mesmo código.
- **Por quê:** extrair agora obrigaria mexer no Núcleo, que está verde e entregue, para servir um segundo consumidor. Com dois consumidores a forma certa da abstração ainda é um palpite; com três ela é conhecida. A divergência entre as cópias é pequena (nome da exchange e do serviço nos logs).
- **Alternativas:** módulo `common/` já na S2 (refatora a S1 sem requisito que o peça); biblioteca de outbox de terceiros (descartada no ADR-006, que escolheu a implementação própria).
- **Efeito colateral no build:** o POM pai passa a listar `registrations`. Os `Dockerfile` de `core/` e `gateway/` copiam os `pom.xml` dos módulos para resolver o reator (`./mvnw -pl core -am`), então precisam copiar também `registrations/pom.xml`, senão o build das imagens existentes quebra.

## R2. Roteamento no Gateway

- **Decisão:** nova rota `registrations`, declarada **antes** da rota `core`, com `Path=/api/registrations/**,/api/activities/*/availability`. A rota do Núcleo (`/api/activities/**`) fica depois, como o ADR-004 prescreve. A URL vem de `REGISTRATIONS_URL`, sem valor padrão. Na S4, a rota de pagamento (`/api/registrations/*/payment`) entra antes desta.
- **Verificação:** a precedência não está documentada no que lemos do Gateway WebMVC, então ela é provada por teste: o `GatewayTestBase` ganha um segundo upstream, e um teste confirma que `/api/activities/{id}/availability` chega a Inscrições e `/api/activities/{id}` chega ao Núcleo. Se a ordem de declaração não bastar, a propriedade `order` da rota resolve.
- **Alternativas:** rota única `/api/activities/**` para Inscrições, que quebraria as consultas do Núcleo; rota por `Method` e `Path` mais um filtro de reescrita, mais complexa sem ganho.

## R3. Réplica da atividade: `activity_capacity` com o estado completo

- **Decisão:** a tabela guarda todos os campos do evento (`event_id`, `organization_id`, `capacity`, `price`, `starts_at`, `ends_at`, `registration_opens_at`, `registration_closes_at`, `waitlist_enabled`) mais `reserved` (do serviço) e `version`. O ADR-009 cita só capacidade, preço, janela e versão.
- **Por quê:** as specs S3, S7, S8 e S9 vão precisar de `starts_at` (cancelar até o início), `organization_id` (autorizar check-in) e `ends_at`. Uma coluna que não é gravada hoje não pode ser preenchida depois, porque o evento já foi consumido e a regra de migrações da constituição proíbe reescrever o passado. Guardar o payload inteiro custa quatro colunas.
- **Aplicação do evento (uma instrução, sem condição de corrida):**

  ```sql
  INSERT INTO activity_capacity AS a (activity_id, ..., requested_capacity, capacity, reserved, version)
  VALUES (:activityId, ..., :capacity, :capacity, 0, :version)
  ON CONFLICT (activity_id) DO UPDATE
     SET requested_capacity = EXCLUDED.requested_capacity,
         capacity = GREATEST(EXCLUDED.requested_capacity, a.reserved), ..., version = EXCLUDED.version
   WHERE a.version < EXCLUDED.version
  RETURNING capacity, requested_capacity, reserved
  ```

  - Nenhuma linha retornada: o evento é antigo ou repetido, e é descartado sem erro (FR-015).
  - Linha retornada com `capacity` maior que `requested_capacity`: houve clamp (FR-017). O serviço registra WARN e grava `activity.capacity-conflict.v1` na outbox, na mesma transação.
  - `requested_capacity` guarda o valor do organizador (clarify de 2026-11-02). Sem ele, o valor pedido se perderia, porque o evento já foi consumido, e depois que a S3 liberar vagas a atividade aceitaria mais gente do que o organizador quer, até outro `activity.updated.v1`. Com ele, a efetiva volta a `GREATEST(requested_capacity, reserved)` quando `reserved` cair.
  - O `ON CONFLICT DO UPDATE` bloqueia a linha e relê `a.reserved` no valor mais recente, então uma reserva concorrente não escapa do `GREATEST`. A reserva (`UPDATE ... WHERE reserved < capacity`) espera o mesmo bloqueio e enxerga a capacidade nova.
  - A `CHECK (reserved >= 0 AND reserved <= capacity)` é a rede de segurança do ADR-007 e falha só se o código errar.
  - A tabela repete as regras do Núcleo (`capacity >= 1`, `price >= 0`, `ends_at > starts_at`, janela de inscrição ordenada e até `starts_at`). Um evento que as viole falha no consumo, com retry e DLQ (FR-016a), em vez de gravar um dado incoerente. O clamp continua válido, porque `GREATEST(pedido, reserved)` nunca é menor que 1.
  - `published` e `updated` usam o mesmo caminho (upsert, FR-014a): o `updated` de uma atividade desconhecida cria a réplica, e o `published` tardio (versão menor) é descartado (clarify de 2026-11-02).
- **Alternativas:** `SELECT` da versão seguido de `UPDATE` (corrida entre consumidor e reserva); só `published` cria a réplica (réplica fica velha para sempre se a ordem inverter, ver ADR-003).

## R4. Réplica de vínculos: `organization_member` com marcador de remoção

- **Decisão:** `organization_member(organization_id, user_id, version, removed)`, chave primária composta, mesmo upsert com `WHERE version < :version`. `member-removed` grava `removed = true` com a versão (marcador), de modo que um `member-added` antigo reprocessado depois não ressuscita o vínculo (ADR-008).
- **Contrato:** `organization.member-removed.v1` não existe no repositório (o Núcleo só produz `member-added`). A S2 acrescenta `contracts/events/organization.member-removed.v1.json`, que o consumidor valida nos testes. Nenhum serviço o produz no protótipo (PRD §4); o T28 o injeta no broker.
- **Por quê (escopo):** a clarificação de 2026-11-02 manteve a réplica na S2, como o PRD §12.1 já atribuía.

## R5. Criação da inscrição: ordem das operações e idempotência

- **Decisão:** a idempotência usa a própria tabela `registration`, como o ADR-007 prescreve: índice único `(participant_id, idempotency_key)`. Não há tabela `idempotency_key` separada (o Núcleo precisa dela porque a criação de evento e de atividade não tem outra linha onde guardar a chave).
- **Ordem, em uma única transação (READ COMMITTED):**
  1. Validar o cabeçalho (400) e o corpo (400/415).
  2. `SELECT` da inscrição por `(participant_id, key)`. Existe: mesma atividade devolve a inscrição (201, mesmo corpo), atividade diferente devolve 422 `idempotency-key-reuse`. Isso vem antes de qualquer checagem de estado (FR-009).
  3. Ler a réplica da atividade: ausente → 404; `price > 0` → 422 `paid-activity-not-supported`; `now < registration_opens_at` → 422 `registration-not-open`; `now >= registration_closes_at` → 422 `registration-closed`. A janela é `[abertura, encerramento)`.
  4. `INSERT INTO registration ... ON CONFLICT (participant_id, idempotency_key) DO NOTHING RETURNING id`. Zero linhas: outro pedido concorrente com a mesma chave acabou de gravar; reler como no passo 2. A violação do índice parcial `(participant_id, activity_id)` vira 409 `already-registered`.
  5. `UPDATE activity_capacity SET reserved = reserved + 1 WHERE activity_id = :id AND reserved < capacity`. Zero linhas: desfaz a transação inteira e responde 409 `activity-full` (a inscrição do passo 4 não sobrevive, FR-007).
  6. Gravar `registration.created.v1` (versão 1) e `registration.confirmed.v1` (versão 2) na outbox, com o `correlationId` do MDC. A inscrição fica com `version = 2`.
- **Concorrência da mesma chave:** o segundo `INSERT` espera a transação do primeiro (índice único). Se o primeiro confirma, o segundo vê `DO NOTHING` e relê; se o primeiro desfaz (lotado), o segundo prossegue sozinho e cai no mesmo 409. Tentativas recusadas não consomem a chave.
- **Por que a reserva é o penúltimo passo:** o bloqueio da linha `activity_capacity` é o ponto quente (ADR-007) e fica retido até o commit. Reservar depois das checagens e do `INSERT` evita retê-lo em pedidos que seriam recusados por outro motivo. Gravar a outbox depois da reserva acrescenta dois `INSERT` curtos ao tempo de retenção; fica aceito (`ponytail:` no código: linha quente por atividade, particionar contador se a carga pedir).
- **Resposta do replay:** reconstruída da linha (identificador, atividade, estado, instante). Na S2 só existe `CONFIRMED`, então a resposta é idêntica à original. Quando a S3 permitir cancelar, o replay mostrará o estado atual, que é o comportamento REST esperado de um recurso (decidido na clarificação de 2026-11-02: estado atual, sem guardar o corpo original).
- **Status do replay:** 201, como na S1, para o cliente tratar a primeira chamada e a repetição do mesmo jeito.
- **Alternativas:** tabela `idempotency_key` com corpo guardado (copia o Núcleo, mas duplica o dado da inscrição); `SELECT ... FOR UPDATE` na atividade (ADR-007, alternativa 1); reservar antes de inserir (consome a vaga num pedido duplicado e exige compensação).

## R6. Eventos de saída

- **Exchange:** `registrations.events` (topic, durável), chave de roteamento igual ao `type` (ADR-003). Idêntico ao Núcleo, com outro nome.
- **Versões:** `registration.created.v1` com `aggregateVersion = 1` e `registration.confirmed.v1` com `aggregateVersion = 2`, `aggregateId = registrationId`. Em `created`, `status` é `CONFIRMED` (o estado atual da inscrição quando o evento é emitido), o que mantém a projeção de Relatórios correta mesmo com a ordem trocada.
- **`activity.capacity-conflict.v1`:** `aggregateId = activityId` e `aggregateVersion` igual à versão do evento `activity.*` do Núcleo que causou o conflito. É monotônica por atividade e não colide com nada que Inscrições produza, já que a atividade pertence ao Núcleo (ADR-008). Payload do PRD §9: `activityId`, `requestedCapacity`, `appliedCapacity`, `reserved`.
- **Eventos não roteáveis:** enquanto S6 e S10 não ligarem filas em `registrations.events`, as mensagens ficam pendentes na outbox, como as do Núcleo ficaram na S1. A S2 mantém a regra do T29 (não marcar sem confirm), com um ERROR por linha a cada ciclo. O `quickstart.md` cria a fila de inspeção de `registrations.events` só para ler as mensagens. Marcado `ponytail:` no publicador.
- **Linha não roteável não trava o lote (clarify de 2026-11-02, FR-020a):** o publicador copiado do Núcleo hoje faz `break` na primeira linha que falha. Isso é seguro para nack e timeout (o broker pode estar com problema, e o lote espera), mas para uma linha **devolvida como não roteável** é um defeito: é problema de configuração (nenhuma fila ligada àquela chave), e ele trava todas as linhas seguintes. No Núcleo isso é decisivo para a S2: `event.published.v1` não tem fila em `registrations.core` e é gravado antes de `activity.published.v1`, então sem a correção Inscrições nunca conheceria nenhuma atividade em um Compose limpo. A decisão é corrigir a causa: a linha não roteável fica pendente com ERROR, o publicador segue para as seguintes e a tenta de novo no ciclo seguinte; nack, timeout e exceção continuam interrompendo o lote. A ordem por agregado só se perde entre tipos de evento de roteabilidade diferente, e os consumidores já não dependem de ordem (ADR-003, ADR-008). A correção é feita no Núcleo (T051, T052, código da S1) e a cópia de Inscrições (T039) nasce com ela; o ADR-006 é ajustado no mesmo PR. Alternativas descartadas: ligar `registrations.core` a `#` (o Núcleo passa a depender de Inscrições estar ligada, e o ERROR de fila ausente nunca mais aparece para eventos do Núcleo); ligar também `event.published.v1` (qualquer evento novo do Núcleo, como `event.cancelled.v1` na S7, volta a travar a fila).
- **Alternativas:** `mandatory=false` (viola o ADR-006 e o T29); fila "de auditoria" permanente em Inscrições (inventa um consumidor que ninguém pediu).

## R7. Consumo de eventos: fila, retry e deduplicação

- **Decisão:** Inscrições declara a exchange `core.events` (topic, durável, sem auto-delete, os mesmos argumentos do Núcleo): quem consome não pode depender da ordem de subida dos serviços, e nos testes o broker do contêiner não a tem. Uma fila durável `registrations.core`, ligada a ela pelas chaves `activity.published.v1`, `activity.updated.v1`, `organization.member-added.v1` e `organization.member-removed.v1` (nome `<serviço>.<domínio>`, ADR-003). Um `@RabbitListener` despacha pelo `type`.
- **Retry e DLQ (ADR-003):** filas `registrations.core.retry.1`, `.2` e `.3` (TTL 5 s, 30 s e 2 min, configuráveis por `eventhub.consumer.retry-delays`), cada uma com dead-letter de volta para `registrations.core`, e `registrations.core.dlq`. O consumidor captura a exceção, republica a mensagem (com os cabeçalhos, incluindo `x-death`) na próxima fila de retry e confirma a original; esgotadas as três, publica na DLQ. Os atrasos dos testes usam milissegundos.
- **Contagem de tentativas:** pelo cabeçalho `x-death` (soma das entradas de expiração das filas de retry), como o ADR-003 descreve. **Risco:** não confirmei que o RabbitMQ preserva e incrementa o `x-death` de uma mensagem republicada pelo cliente. O teste da mensagem venenosa (chega à DLQ depois de três retries) é escrito primeiro e prova ou refuta isso. Se refutar, o fallback é um cabeçalho próprio `x-attempt` e uma emenda de uma linha no ADR-003.
- **Idempotência:** tabela `processed_events(message_id)`. O consumidor insere o `messageId` na mesma transação do efeito (`ON CONFLICT DO NOTHING`); zero linhas significa duplicata e a mensagem é confirmada sem efeito. Falha no efeito desfaz o registro, e o retry reprocessa. A regra de versão já torna a réplica idempotente; a tabela cobre o contrato do ADR-008 e os eventos sem versão útil. Sem expiração (`ponytail:` job de limpeza se a tabela crescer).
- **Contexto de log:** o consumidor coloca o `correlationId` do envelope no MDC, então o log e o `activity.capacity-conflict.v1` gerado carregam o `correlationId` original (RQ06).
- **Ruído do Núcleo:** a fila `registrations.core` liga só as quatro chaves que Inscrições usa, então o Núcleo continua registrando ERROR para `event.published.v1` (sem consumidor até S6 e S10). Com a FR-020a esse ERROR deixa de travar o lote e passa a ser só ruído.
- **Alternativas:** `RepublishMessageRecoverer` e retry em memória do Spring AMQP (sem atraso persistente, perde o estado no reinício); Spring Retry (idem); biblioteca de retry em filas TTL de terceiros (não há uma estabelecida; o ADR-003 já decidiu escrever).

## R8. Autorização e rotas

- **`POST /api/registrations`:** exige `ROLE_PARTICIPANT` no filtro de segurança; `ORGANIZER`, `ADMIN` e quem não tem papel recebe 403 antes de qualquer validação do corpo. Sem token, 401.
- **`GET /api/activities/{id}/availability`:** qualquer um dos três papéis (como as consultas do Núcleo); sem papel, 403.
- **`GET /api/registrations` e `GET /api/registrations/{id}`:** qualquer um dos três papéis, com filtro por dono no SQL (`participant_id = sub`). A inscrição de outro usuário e a inexistente são indistinguíveis (404). Para `ORGANIZER` e `ADMIN` a lista é vazia, porque eles não têm inscrições (a consulta por organizador é da S8 e da S10).
- **Validação do JWT:** igual ao Núcleo (JWKS interno, `iss` público, tolerância de 5 s), sem confiar em cabeçalhos de identidade (ADR-004). O `sub` é o `participant_id`.
- **Ordem das recusas em `POST /api/registrations`:** 401 (token), 403 (papel, no filtro de segurança), 415, 400 e, por fim, as regras de negócio (R5). Um `sub` que não seja UUID é 401: `CurrentUser.from` do Núcleo faz `UUID.fromString` sem proteção e viraria 500 se fosse copiado como está, então a cópia valida o `sub` e o handler responde 401 (T053, T013).
- **`/actuator`:** só `health`, sem detalhes; o Nginx só encaminha `/api/`.

## R9. Testes

- **Base:** `IntegrationTestBase` copiada do Núcleo e adaptada (PostgreSQL, RabbitMQ e Keycloak reais em contêiner, tokens reais). O `pom.xml` copia `infra/keycloak` para `target/test-classes`, como o do Núcleo.
- **Concorrência (T08):** exige participantes distintos. O teste cria uma vez por classe 40 usuários no Keycloak pela Admin API (cada um com papel `PARTICIPANT`, cacheados em memória) e dispara 40 solicitações simultâneas contra uma atividade de capacidade 10, e depois outra rodada com N próximo de C (capacidade 10, 12 solicitações). Cada rodada confere: confirmadas = C, `reserved` = C, nenhuma acima. O custo é de alguns segundos de preparação; aceito. Alternativa descartada: tokens forjados com chave própria (não provaria a cadeia real de validação).
- **Mesmo participante em paralelo (T16, US3):** uma chave repetida em N chamadas paralelas dá uma inscrição; N chaves diferentes para a mesma atividade dão uma ativa e as demais 409.
- **Réplicas (T28):** os testes publicam mensagens reais na `core.events` (via `RabbitTemplate`) e aguardam o efeito no banco (Awaitility, que o Núcleo já usa em `OutboxResilienceIT` e `OutboxSchedulerIT`, sem dependência nova).
- **Tempo:** os testes usam a janela da atividade em relação ao relógio real (abertura no passado, encerramento no futuro) e não precisam de `Clock` controlado; a `ActivityEditLockTest` do Núcleo precisava dele para a trava de edição, e a S2 não tem equivalente.
- **Contratos:** payloads validados contra os schemas de `contracts/events/`; respostas HTTP contra `contracts/http/registrations.openapi.yaml` (mesmo `ContractValidators`, apontando para o outro arquivo).
- **Custo:** cada módulo sobe um Keycloak por execução (cerca de 1 minuto). A falha de memória observada em 2026-11-02 com o Compose no ar mostra que `./mvnw verify` precisa do Docker livre; o `quickstart.md` registra isso.

## R10. Contratos

- **HTTP:** `contracts/http/registrations.openapi.yaml` v0.1.0, com `createRegistration`, `listMyRegistrations`, `getRegistration` e `getActivityAvailability`; erros RFC 9457, tipos `https://eventhub.local/problems/<slug>`.
- **Tipos reaproveitados do Núcleo:** `validation`, `not-found`, `forbidden`, `idempotency-key-reuse`. **Novos:** `activity-full` (409), `already-registered` (409), `registration-not-open` (422), `registration-closed` (422), `paid-activity-not-supported` (422).
- **Eventos novos:** `registration.created.v1`, `registration.confirmed.v1`, `activity.capacity-conflict.v1` (produzidos) e `organization.member-removed.v1` (consumido), todos com o envelope do ADR-008.
- **Por quê um arquivo OpenAPI por serviço:** é a convenção do ADR-008 (`contracts/http/<serviço>.openapi.yaml`).

## R11. Compose, Nginx e scripts

- **Compose:** serviço `registrations` (build `registrations/Dockerfile`, mesmo healthcheck do Núcleo, `DB_URL` para o banco `registrations` com usuário `registrations` e `REGISTRATIONS_DB_PASSWORD`, que o `.env.example` e o `infra/postgres/init/01-databases.sh` já definem). Porta publicada só em loopback (`127.0.0.1:${REGISTRATIONS_PORT:-8082}:8080`) para provar o acesso direto sem Gateway (FR-023). O Gateway ganha `REGISTRATIONS_URL` e passa a depender de `registrations`.
- **Nginx:** sem mudança (`/api/` já vai ao Gateway).
- **Scripts:** `scripts/s2-smoke.sh` executa o roteiro do quickstart (sem token, papéis, inscrição, replay, lotação); `scripts/check-secrets.sh` passa a incluir `registrations` nos logs do Compose.
- **Migrações:** Flyway, SQL puro, roll-forward (constituição, ADR-012). Uma `V1__schema.sql` com `activity_capacity`, `organization_member`, `registration`, `outbox` e `processed_events`; sem seed (as atividades e os vínculos chegam por evento).

## R12. Documentação no mesmo PR

- **PRD:** §12.1 (linha S2: incluir T27 parcial, a redução de capacidade) e §15 (RF03 e RF06 em S2 para o T27; manter T27 também na S3 pelo aumento e pela promoção da fila). §13, T27: uma nota dividindo as duas metades por spec.
- **ADR:** ADR-003 com os nomes das filas e o resultado do teste de `x-death` (ou a emenda para `x-attempt`); ADR-012 sem mudança (nenhuma biblioteca nova); ADR-009 com a decisão de guardar o estado completo da atividade na réplica.
- **Diagrama C4:** conferir (Gateway → Inscrições, Inscrições → RabbitMQ, RabbitMQ → Inscrições já aparecem nas linhas 32, 40 e 43); sem mudança esperada.
- **CLAUDE.md e README:** estado do repositório (S2 implementada), módulo `registrations/`, `scripts/s2-smoke.sh` e `REGISTRATIONS_PORT`.
