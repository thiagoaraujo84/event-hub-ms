# Research: Núcleo — eventos e atividades publicáveis (S1)

A stack já está fixada no ADR-012 e os mecanismos nos ADR-003, 004, 006, 008 e 011. Esta pesquisa só decide o que esses documentos deixam em aberto para a S1. Não há `NEEDS CLARIFICATION` restante.

## R1. Integração com a S12 (branch `feature/001-organizer-web-ui`, ainda sem PR)

- **Problema:** a S12 já fixou decisões que a S1 precisa honrar. São elas: `id` fixo dos usuários de seed no realm (`00000000-0000-4000-8000-00000000000{1,2,3}`), organização de seed `10000000-0000-4000-8000-000000000001` ("Organização Demo"), PRD §8.9 (estados `DRAFT`/`PUBLISHED`/`CANCELLED`), PRD §9.1 (contratos HTTP em `contracts/http/`, erros RFC 9457) e `contracts/http/core.openapi.yaml`. O aceite da S12 (T33 integrado) depende da S1, então a S1 tende a entrar em `develop` primeiro.
- **Decisão:** a S1 traz para a própria branch, com o mesmo texto, os artefatos de integração da S12: o contrato `core.openapi.yaml` (já copiado e estendido aqui), os `id` fixos do realm e os trechos do PRD §5.2, §8.9 e §9.1. A S1 então estende o contrato. Linhas idênticas nas duas branches se fundem sem conflito. O único conflito esperado é add/add em `core.openapi.yaml`, resolvido ficando com a versão da S1, que é um superconjunto.
- **Alternativas:** fazer o merge da branch da S12 inteira na S1, o que misturaria no PR da S1 código de frontend não revisado; ou divergir e reconciliar depois, o que criaria dois vocabulários.

## R2. Layout do repositório Java

- **Decisão:** um `pom.xml` pai na raiz com os BOMs do Spring Boot 4.1.x e do Spring Cloud 2025.1.x (ADR-012) e o Maven Wrapper na raiz. Os módulos são `gateway/` e `core/`, na raiz, ao lado de `frontend/` (S12). Os pacotes são `eventhub.gateway` e `eventhub.core`. Cada módulo tem um `Dockerfile` multi-stage (`eclipse-temurin:25`) que constrói com `./mvnw -pl <módulo> -am`.
- **Por quê:** o ADR-012 pede um POM pai único, e a constituição manda criar só as pastas dos serviços que a spec exige.
- **Alternativa:** uma pasta `services/`, que não segue a convenção da S12 (`frontend/` na raiz).

## R3. Gateway

- **Decisão:** Spring Cloud Gateway Server WebMVC com `spring-boot-starter-oauth2-resource-server`.
  - **Validação do token:** pela `jwk-set-uri` interna, com o `iss` validado contra a URL pública (ADR-004).
  - **Rotas para o Núcleo:** `/api/me/**`, `/api/organizations/**`, `/api/events/**` e `/api/activities/**`. A rota de disponibilidade de Inscrições (S2) será declarada antes de `/api/activities/**` quando existir.
  - **Correlação:** um filtro gera `X-Correlation-Id` (UUID) quando o cabeçalho está ausente ou inválido e o repassa ao serviço (ADR-011).
  - **Health:** o Gateway expõe `/actuator/health` só na rede interna.
- **Por quê:** é o que o ADR-004 e o ADR-011 determinam. A variante WebMVC permite usar MDC sem propagação reativa.
- **Escopo:** o Gateway não remove cabeçalhos de identidade, porque os serviços simplesmente não os leem (FR-016).

## R4. Autenticação e autorização no Núcleo

- **Decisão:** o Núcleo valida o JWT de novo, com a mesma configuração do Gateway. Os papéis vêm de `realm_access.roles` e viram as autoridades `ROLE_PARTICIPANT`, `ROLE_ORGANIZER` e `ROLE_ADMIN`. 401 e 403 saem como `ProblemDetail` (RFC 9457).
- **Autorização de domínio:** o Núcleo consulta `organization_member` pelo `sub` a cada requisição, sem cache (YAGNI). O organizador precisa do papel `ORGANIZER` e de vínculo com a organização do recurso. O `ADMIN` não tem tratamento especial.
- **Visibilidade (FR-012, FR-015, decidido no clarify de 2026-10-30):**
  - Rascunho ou cancelado, para não membro, em leitura e em escrita (editar, publicar): 404, **qualquer que seja o papel** (`PARTICIPANT`, `ADMIN` ou `ORGANIZER` de outra organização).
  - Recurso visível (publicado), alterado por não membro ou por quem não tem o papel: 403.
  - Criar evento (sem recurso pai): sem o papel `ORGANIZER` ou sem vínculo com a organização existente → 403; organização inexistente → 404. Organizações não são segredo (ids fixos de seed), então 403 não vaza nada relevante.
  - Criar atividade: o recurso alterado é o evento pai, e vale a mesma ordem da escrita sobre recurso existente. Pai rascunho ou cancelado que o chamador não pode ver → 404, qualquer papel; pai publicado sem papel ou de organização alheia → 403; pai inexistente → 404.
- **Ordem das checagens em escrita sobre recurso existente:** (1) autenticação (401); (2) carregar o recurso e aplicar a visibilidade, ou seja, rascunho ou cancelado sem vínculo → 404; (3) papel `ORGANIZER` e vínculo → 403; (4) validação e regras de estado → 400/409. `OrganizationAccess` implementa os passos 2 e 3 numa só chamada, para que nenhum controlador os inverta. A autorização por `hasRole` na rota só vale para `createEvent` e para as consultas (exigir um dos três papéis). `createActivity` e toda escrita sobre recurso existente decidem no serviço, porque a visibilidade do evento pai ou do recurso precisa vir antes do papel.
- **Por quê:** responder 404 a quem não pode ver o recurso impede descobrir que ele existe. Responder 403 a quem vê mas não pode alterar atende o T12.

## R5. Persistência

- **Decisão:** acesso por `JdbcClient` e migrações Flyway em SQL puro (`core/src/main/resources/db/migration`), no banco `core` com o usuário `core` (já criado em `infra/postgres/init`).
- **Tipos:**
  - Preço: `NUMERIC(9,2)`, trafegado na API e nos eventos como string `"25.50"` (padrão do contrato da S12).
  - Instantes: `timestamptz`, em ISO-8601 UTC.
- **Versão do agregado:** `version BIGINT` em `event`, `activity` e `organization_member`, incrementada no mesmo `UPDATE ... RETURNING` da mudança. É esse valor que vai para `aggregateVersion` na outbox.
- **Criação concorrente ou repetida:** ver R12.
- **Edição concorrente:** a última gravação prevalece, sem `If-Match` (decidido no clarify). A publicação concorrente é segura porque usa `UPDATE ... WHERE status = 'DRAFT'`: só um pedido transita, e só ele grava na outbox.
- **Bloqueio de linha em comandos que decidem por estado:** ler o estado e decidir o evento de domínio sem bloqueio abre uma corrida. Exemplo: a edição lê `DRAFT`, a publicação confirma, e a edição grava sem `activity.updated.v1`, deixando os consumidores com o estado antigo (FR-008). Por isso cada comando começa com `SELECT ... FOR UPDATE` do agregado que altera e, para atividade, `FOR SHARE` do evento pai. Ordem fixa de aquisição: evento, depois atividade, para evitar deadlock.
  - Editar ou publicar atividade: `FOR SHARE` no evento, `FOR UPDATE` na atividade.
  - Criar atividade: `FOR SHARE` no evento (lê estado e período).
  - Editar o período do evento: `FOR UPDATE` no evento, depois a checagem de atividades fora do período. Assim, criar atividade e mudar o período do evento se serializam.
  - Publicar evento e editar evento: `FOR UPDATE` no evento.
  - A publicação mantém o `UPDATE ... WHERE status = 'DRAFT'` como defesa adicional.
- **Relógio:** um `Clock` injetado, para testar a trava de edição por `registrationOpensAt` (FR-008) sem esperar o tempo passar.

## R6. Outbox e publicador

- **Decisão:** seguir o ADR-006 à risca.
  - Uma tabela `outbox`, gravada na transação do comando.
  - Um publicador `@Scheduled` que lê lotes com `FOR UPDATE SKIP LOCKED`.
  - Do lado do RabbitTemplate: `publisher-confirm-type: correlated`, `publisher-returns: true`, `mandatory: true` e mensagens persistentes.
  - O publicador espera o confirm de cada mensagem com timeout. Só marca `published_at` com ack e sem *return*. Nack, timeout ou *return* deixam a linha pendente e geram log ERROR.
  - A exchange `core.events` (topic, durável) é declarada pelo Núcleo. A routing key é o `type` (`activity.published.v1`).
- **Consequência:** sem consumidores, nenhuma fila está ligada a `core.events`. Com `mandatory=true`, toda mensagem volta como não roteável e fica pendente até a S2 declarar as filas dela. Esse é o comportamento correto do T29. No ambiente da S1, o quickstart cria uma fila de inspeção ligada a `#`. Enquanto não houver fila ligada, o publicador gera um ERROR por linha a cada ciclo. Fica marcado com um comentário `ponytail:` no código: backoff por linha, se o ruído atrapalhar.
- **Ordem:** um único publicador por serviço (ADR-006). O lote é ordenado por `id` (ordem de inserção).

## R7. Seed

- **Decisão:** uma migração Flyway versionada (`V2__seed_dev_data.sql`) insere as duas organizações, os vínculos e, na mesma migração, uma linha na `outbox` por vínculo (`organization.member-added.v1`, com `messageId` fixo).
  - Organizações: "Organização Demo" (`…000001`) e "Outra Organização" (`…000002`).
  - Vínculos: `organizer@` em Demo e um novo usuário `organizer2@eventhub.local` em Outra.
- **Idempotência:** vem do próprio Flyway, que roda cada versão uma vez por banco (FR-020).
- **Segundo organizador:** `organizer2@eventhub.local` (`id` `00000000-0000-4000-8000-000000000004`, papel `ORGANIZER`) entra no realm para o T12 "organização alheia". Assim o organizador da outra organização cria dados por API, em vez de o seed criar eventos.
- **Alternativas:** seedar eventos publicados na outra organização, o que exigiria mais linhas de outbox e deixaria dados sem dono que os criou; ou um script de seed separado, um segundo mecanismo para algo que o Flyway já resolve.

## R8. Contratos

- **Eventos:** JSON Schema 2020-12 em `contracts/events/<type>.json` (ADR-008), um por tipo produzido na S1: `event.published.v1`, `activity.published.v1`, `activity.updated.v1` e `organization.member-added.v1`. Cada um valida o envelope e o payload, com `additionalProperties: true` no envelope, porque consumidores ignoram campos desconhecidos. Os schemas de `event.cancelled`, `activity.cancelled` e `organization.member-removed` ficam para as specs que os produzem ou consomem (S7, S2).
- **HTTP:** é o `contracts/http/core.openapi.yaml` da S12, estendido com:
  - Edição de evento e de atividade: `PUT /events/{id}` e `PUT /activities/{id}`.
  - Consulta pública: `GET /events` (publicados) e `GET /activities?eventId=` (publicadas).
  - Os problemas `activity-registration-open` (409) e `event-period-conflict` (400).
  - Ver `contracts/README.md`.
- **Validação nos testes do Núcleo:** os payloads da outbox são validados contra os schemas, e as respostas HTTP contra o OpenAPI (SC-003; FR-024 e FR-025).
- **Bibliotecas de teste:** `com.networknt:json-schema-validator` para os eventos e `com.atlassian.oai:swagger-request-validator-core` para o OpenAPI. São dependências novas: aguardam aprovação antes de instalar (diretriz do usuário e constituição).
- **Alternativa:** validar o OpenAPI só pelo teste integrado da S12 (Ajv). Seria um aceite tardio, e o Núcleo não provaria o contrato sozinho.

## R9. Correlação e logs

- **Decisão:** usar `logging.structured.format.console=logstash` nos dois módulos, com `service` em `logging.structured.json.add`.
- **Correlação no Núcleo:** um filtro lê `X-Correlation-Id`, aceita o valor só se for UUID e, senão, gera um novo (cobre chamadas que não passam pelo Gateway). O valor vai para o MDC (`correlationId`) e volta na resposta. Os comandos gravam o MDC em `outbox.correlation_id`. O publicador restaura esse valor no MDC ao publicar cada linha e o grava no envelope.
- **`registrationId`:** fica ausente na S1, porque não há inscrição.

## R10. Testes

- **Unidade:** validações de domínio (FR-005, FR-007), regra de trava de edição (FR-008) e regras de visibilidade.
- **Integração:** JUnit 5 + Testcontainers com PostgreSQL, RabbitMQ e Keycloak (`com.github.dasniko:testcontainers-keycloak`, dependência nova a aprovar), importando o mesmo `eventhub-realm.json`.
  - Os tokens são reais. O setup cria, pela Admin API do contêiner, um cliente de teste com *direct access grants*, sem alterar o realm versionado.
  - Isso cobre T11 e T12 com validação real de assinatura. `jwt()` do spring-security-test seria só comportamento de mock.
- **Outbox:** T15 (parar e retomar o publicador), T29 (nack e mensagem sem fila ligada, que é o caso padrão sem consumidor), atomicidade (comando que falha não grava outbox) e publicação concorrente.
  - **Como provocar nack com o RabbitMQ real:** o teste liga a `core.events` uma fila com `x-max-length: 1` e `x-overflow: reject-publish`. A primeira mensagem é aceita e a seguinte recebe nack do broker, sem mock. Mensagem não roteável é o caso sem fila ligada (*return* por `mandatory`). Timeout de confirm fica sem teste de integração e é coberto por teste de unidade do publicador, com um `RabbitTemplate` cujo confirm nunca chega (registrado como limite conhecido).
- **Gateway:** teste de integração com o Keycloak em contêiner e um upstream simulado. Verifica 401 sem token e a geração e repasse de `X-Correlation-Id`.
- **Fumaça (T14):** subir o Compose do zero e chamar a API com token do usuário de seed. É um script em `scripts/`, usado pelo quickstart.
- **Segredos (T21):** `gitleaks` via contêiner (`zricethezav/gitleaks`, ferramenta nova a aprovar) sobre o repositório, mais uma busca nos logs do Compose pelos e-mails e CPFs de seed e pelos valores de `.env`. Fica em `scripts/check-secrets.sh`.
- **Test-first (constituição V):** cada teste acima é escrito antes do código e visto falhando.

## R11. Consulta pública

- **Decisão:** `GET /api/events` lista os eventos publicados, ordenados por `startsAt`. `GET /api/activities?eventId=` lista as atividades publicadas de eventos publicados. Não há paginação nem busca textual. Fica marcado `ponytail:` no código: paginação por cursor quando o volume exigir.
- **Por quê:** o RF04 cita `GET /api/activities`, e o volume do protótipo é de dezenas de itens.

## R12. Idempotência da criação (FR-001, FR-006)

- **Decisão:** `Idempotency-Key` opcional em `POST` de evento e de atividade, com a tabela `idempotency_key` (data-model).
  - A chave vale por usuário (`sub`): PK (`user_id`, `key`).
  - O `INSERT ... ON CONFLICT DO NOTHING` roda na transação da criação, antes de inserir o recurso. Assim, retries concorrentes esperam no índice único e só um recurso nasce.
  - O corpo do 201 original é guardado e repetido, porque "resposta original" não pode mudar se o recurso foi editado depois.
  - Mesma chave com pedido diferente (rota, evento pai ou corpo) → 422 `idempotency-key-reuse`. Escolha do plano, porque a spec deixou em aberto; é o comportamento de Stripe e IETF `Idempotency-Key`.
  - Ordem: a autorização (papel, vínculo e visibilidade do evento pai, R4) vem **antes** da consulta à chave. Quem perdeu a permissão recebe 403/404 e nunca a resposta guardada. A repetição devolve o mesmo 201, o mesmo corpo e o mesmo `Location`, montado a partir de `resource_id`.
  - Falha de validação ou de autorização desfaz a transação e não consome a chave.
  - Sem expiração na S1. Fica marcado `ponytail:` no código: job de limpeza se a tabela crescer.
- **Por quê:** a constituição (III) pede comandos idempotentes e o clique duplo ou o retry de rede duplicaria rascunhos. Seguir o padrão do ADR-007 (`UNIQUE (participant_id, idempotency_key)`) mantém um só mecanismo para o projeto.
- **Alternativas:** deduplicar por conteúdo (título + período), o que impede criar dois eventos legítimos iguais; cabeçalho obrigatório, o que quebra o contrato da S12 (não envia a chave); não ter idempotência, rejeitado no clarify.
- **Fora de escopo:** `PUT` e `publish` já são idempotentes por natureza (FR-003, FR-009).
