---

description: "Tarefas da S11 — Cadastro com escolha de perfil, organização e CPF/CNPJ validado"
---

# Tasks: Cadastro com escolha de perfil (S11)

**Input**: Documentos de design em `specs/012-self-signup-profiles/`

**Prerequisites**: plan.md, spec.md (com Clarifications), research.md (R1–R12), data-model.md, contracts/README.md, contracts/registration-form.md, quickstart.md

**Tests**: obrigatórios. A constituição (princípio V) exige teste escrito antes da implementação e visto falhar. Em cada história, os testes vêm primeiro. A aceitação é o T36 no navegador contra o stack real; teste que só valida mock não vale.

**Organization**: tarefas agrupadas por história, na ordem de prioridade: US1 (P1), US2 (P1), US3 (P2). Fundação (Fase 2) bloqueia todas.

## Format: `[ID] [P?] [Story] Descrição`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: US1 a US3, da spec
- Caminhos relativos à raiz do repositório

## Convenções desta spec

- **Papel do cadastro:** só `PARTICIPANT` (padrão do realm) ou `PARTICIPANT` + `ORGANIZER`; `ADMIN` nunca.
- **Restrições de campo (data-model.md), citadas onde o campo aparece:** `accountType` é lista com as opções `PARTICIPANT` e `ORGANIZER`, ausente ou desconhecido vale `PARTICIPANT`; `organizationName` tem "1 a 120 caracteres após remover espaços das pontas"; `cpfCnpj` tem "11 ou 14 dígitos, sem pontuação, com dígitos verificadores válidos; sequência repetida é inválida".
- **Dados pessoais** (nome, CPF/CNPJ, endereço, e-mail) nunca em log, evento ou mensagem de teste que vá a log; o claim `organization_name` também não é registrado.
- Realm só é reimportado com `docker compose down -v`.
- Antes de `./mvnw verify`, derrube o Compose (`docker compose down`); a memória do Docker pode não bastar.

---

## Phase 1: Setup

**Purpose**: o módulo da SPI existe, compila e entra no reactor sem quebrar os demais

- [ ] T001 Criar `keycloak-spi/pom.xml` com o mesmo parent do `pom.xml` raiz (`eventhub-parent`), `groupId` `eventhub`, `artifactId` `keycloak-spi` (como `common` e `core`) e `maven.compiler.release` 21 (o Keycloak 26.5.2 roda OpenJDK 21.0.10, research R2). Dependências em escopo `provided`: `org.keycloak:keycloak-server-spi`, `org.keycloak:keycloak-server-spi-private` e `org.keycloak:keycloak-services`, versão 26.5.2 numa propriedade; JUnit 5 e AssertJ em escopo `test`. Gera jar simples (sem repackage do Spring Boot, que o parent pode aplicar).
- [ ] T002 Acrescentar `<module>keycloak-spi</module>` ao `pom.xml` da raiz (junto aos demais módulos) e confirmar `./mvnw -pl keycloak-spi verify` verde com o módulo ainda vazio.
- [ ] T003 [P] Acrescentar `COPY keycloak-spi/pom.xml keycloak-spi/pom.xml` aos cinco Dockerfiles que copiam o `pom.xml` de cada módulo (`core/Dockerfile`, `gateway/Dockerfile`, `registrations/Dockerfile`, `payments/Dockerfile`, `asaas-stub/Dockerfile`), logo após a linha de `payments/pom.xml`; sem isso o reactor falha ao não achar o módulo (research R12). Verificar com `docker compose build core`.

**Checkpoint**: `./mvnw -pl keycloak-spi verify` e `docker compose build core` verdes.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: a SPI carrega no Keycloak do Compose e dos testes, o realm importa o fluxo de cadastro e o perfil ampliado, e nada que já passava deixa de passar. Verificar antes de construir (spike).

**⚠️ CRITICAL**: nenhuma história começa antes desta fase

- [ ] T004 Criar o esqueleto da SPI em `keycloak-spi/src/main/java/eventhub/keycloak/`:
  - `CpfCnpjValidatorFactory.java` (id `cpf-cnpj`, **temporariamente aceita qualquer valor**; a US3 troca pela validação real) e
  - `SignupProfileFormActionFactory.java` (id `eventhub-signup-profile`, nome de exibição "EventHub: perfil do cadastro", `validate` e `success` sem efeito; a US1 e a US2 preenchem), além de
  - `keycloak-spi/src/main/resources/META-INF/services/org.keycloak.validate.ValidatorFactory` e `.../org.keycloak.authentication.FormActionFactory`, cada um com a classe correspondente.
- [ ] T005 Criar `infra/keycloak/Dockerfile` em dois estágios, como `core/Dockerfile`: estágio de build `eclipse-temurin:25-jdk` que copia `.mvn`, `mvnw`, `pom.xml` e o `pom.xml` de **todos** os módulos da raiz, roda `./mvnw -B -q -pl keycloak-spi -am dependency:go-offline -DexcludeGroupIds=eventhub`, copia `keycloak-spi` e roda `./mvnw -B -q -pl keycloak-spi -am -DskipTests package`; estágio final `FROM quay.io/keycloak/keycloak:26.5.2` com `COPY --from=build /src/keycloak-spi/target/keycloak-spi-*.jar /opt/keycloak/providers/`. Em `docker-compose.yml`, trocar `image:` do serviço `keycloak` por `build: { context: ., dockerfile: infra/keycloak/Dockerfile }`, mantendo `command`, volumes e healthcheck; se o spike (T007) mostrar subida mais lenta, ajustar `start_period`/`retries` do healthcheck.
- [ ] T006 Em `infra/keycloak/eventhub-realm.json`, sem remover nada existente:
  - **Perfil de usuário** (`kc.user.profile.config`): acrescentar `accountType` (`displayName` "Perfil", lista com as opções `PARTICIPANT` e `ORGANIZER`, anotação `inputType: select`, rótulos literais "Participante" e "Organizador de eventos", não obrigatório, `permissions` view e edit para `admin` e `user`) e `organizationName` (`displayName` "Nome da organização", `length.max` 120, não obrigatório, mesmas `permissions`); no `cpfCnpj`, manter o `pattern` atual e acrescentar o validador `cpf-cnpj` com `error-message` "CPF/CNPJ inválido".
  - **Fluxo de cadastro:** exportar do Keycloak em execução o fluxo `registration` padrão (por exemplo `docker compose exec keycloak /opt/keycloak/bin/kcadm.sh get authentication/flows/registration/executions ...`), copiá-lo para `authenticationFlows` como `eventhub registration` (com o subfluxo `eventhub registration form`), acrescentar a execução `eventhub-signup-profile` com `requirement: REQUIRED` **depois** de `registration-user-creation`, e definir `"registrationFlow": "eventhub registration"`.
  - **Claim:** client scope `eventhub-organization` com um mapper `oidc-usermodel-attribute-mapper` (`user.attribute` = `organizationName`, `claim.name` = `organization_name`, `jsonType.label` = `String`, `access.token.claim` = true, `id.token.claim` e `userinfo.token.claim` = false), listado em `defaultDefaultClientScopes` do realm para todos os clientes o herdarem.
  - Manter `"eventsListeners": []`.
- [ ] T007 **Spike**: subir `docker compose down -v && docker compose up -d --build --wait` e registrar em `research.md` (substituindo os "[a verificar]" de R1, R3, R7, R8 e R12 pelo observado): (a) o realm importa com o fluxo e o perfil novos; (b) a SPI aparece em "Server info" → "Providers" e carrega em `start-dev` sem `kc.sh build`, com o tempo extra de subida; (c) a tela de cadastro (`/auth/realms/eventhub/protocol/openid-connect/registrations?...`) mostra a lista "Perfil" e o campo "Nome da organização", com "participante" como padrão ou não; (d) um `KeycloakContainer` simples, **sem** a SPI, recusa ou aceita importar este realm; (e) nenhum outro módulo da raiz lê `GET /me/organizations` de outro modo (R6: nenhuma rota do Núcleo aceita `organizationId` sem a consulta). Se (c) ou (a) falharem, parar e levar a decisão ao usuário antes de seguir.
- [ ] T008 [P] Fazer os quatro módulos que importam o realm nos testes carregarem a SPI: em `core/src/test/java/eventhub/core/support/IntegrationTestBase.java`, `registrations/src/test/java/eventhub/registrations/support/IntegrationTestBase.java`, `payments/src/test/java/eventhub/payments/support/IntegrationTestBase.java` e `gateway/src/test/java/eventhub/gateway/GatewayTestBase.java`, acrescentar `.withProviderClassesFrom("../keycloak-spi/target/classes")` ao `KeycloakContainer`; e em `core/pom.xml`, `registrations/pom.xml`, `payments/pom.xml` e `gateway/pom.xml`, declarar `eventhub:keycloak-spi` (escopo `test`, versão `${project.version}`) para o reactor construí-la antes (`-am`). Atenção: o caminho é relativo ao diretório do módulo.
- [ ] T009 Checkpoint de não regressão: `docker compose down`, depois `./mvnw verify` (todos os módulos, inclusive `keycloak-spi`), depois `docker compose down -v && docker compose up -d --build --wait` e `cd frontend && npm run test:e2e:integrated` com 19/19 verdes, sem alterar nenhum teste existente (SC-007). Se algum teste existente falhar, corrigir a causa antes de seguir.

**Checkpoint**: realm novo importado, SPI carregada nos quatro módulos de teste e no Compose, suíte anterior intacta.

---

## Phase 3: User Story 1 — Cadastrar-se como participante e já poder se inscrever (Priority: P1) 🎯 MVP

**Goal**: pessoa nova se cadastra com dados válidos e o perfil "participante" (ou nenhum), entra, não acessa a área do organizador e se inscreve, inclusive em atividade paga (FR-001, FR-003, FR-006 a FR-008, FR-010, FR-017).

**Independent Test**: cadastrar uma pessoa nova pela tela do Keycloak, entrar, inscrever-se numa atividade gratuita e numa paga (criada pelo organizador de seed) e ver "Aguardando pagamento" com o link da fatura.

### Tests for User Story 1 (escrever primeiro, ver falhar)

- [ ] T010 [P] [US1] Escrever `keycloak-spi/src/test/java/eventhub/keycloak/SignupProfileTest.java` para `SignupProfile.resolve(String accountType)`: `null`, `""`, `"  "`, `"PARTICIPANT"`, `"participant"` e valor desconhecido (`"xyz"`) resultam em só participante; `"ADMIN"` e `"admin"` também (nunca concede administrador, FR-008); só `"ORGANIZER"` resulta em participante + organizador. O resultado é um tipo que não tem como representar `ADMIN`.
- [ ] T011 [P] [US1] Criar `frontend/tests/e2e/signup-participant.spec.ts` (projeto `integrated`) com os cenários do participante: (a) cadastro com dados válidos e perfil "participante": entra, `/organizer` mostra "Acesso negado", `GET /api/me/organizations` devolve lista vazia; (b) cadastro sem escolher perfil: mesma conta de participante; (c) o participante novo se inscreve numa atividade gratuita e numa paga criadas pelo organizador de seed (`createProgramme`) e vê "Aguardando pagamento" com o link da fatura do stub. Acrescentar a `frontend/tests/e2e/support.ts` (único arquivo compartilhado; as histórias seguintes só usam estes auxiliares, sem editá-los) os auxiliares `uniqueEmail()` (formato `signup-<timestamp>-<n>@eventhub.local`), `validCpf()` (gera CPF com dígitos verificadores corretos) e `registerViaKeycloak(page, dados)` que abre o login, segue "Register" e preenche o formulário.

### Implementation for User Story 1

- [ ] T012 [US1] Implementar `keycloak-spi/src/main/java/eventhub/keycloak/SignupProfile.java` (lógica pura, sem Keycloak): `resolve(accountType)` conforme o T010, retornando um `record` com `organizer` (booleano). Aparar espaços, ignorar caixa, qualquer valor fora de `ORGANIZER` vale participante.
- [ ] T013 [US1] Em `keycloak-spi/src/main/java/eventhub/keycloak/SignupProfileFormActionFactory.java`, implementar a ação: ler `accountType` de `context.getHttpRequest().getDecodedFormParameters()` e resolver com `SignupProfile`; para participante não concede papel (o `PARTICIPANT` vem do papel padrão do realm). O ramo organizador fica para a US2.
- [ ] T014 [US1] Reconstruir (`docker compose down -v && up -d --build --wait`) e rodar o `signup-participant.spec.ts` (T011) até ficar verde; conferir que a conta criada tem só o papel `PARTICIPANT` pela Admin API.

**Checkpoint**: participante novo completa o fluxo sem passo manual. As três histórias dependem desta fase só pela fundação; a US2 e a US3 podem seguir em paralelo depois dela.

---

## Phase 4: User Story 2 — Cadastrar-se como organizador e já criar evento (Priority: P1)

**Goal**: pessoa nova escolhe "organizador", informa o nome da organização e, ao entrar, já é membro de uma organização com esse nome e cria e publica evento (FR-007, FR-009 a FR-016).

**Independent Test**: cadastrar um organizador novo, entrar na área do organizador e criar e publicar um evento; outro organizador não vê os rascunhos dele; entradas repetidas e simultâneas não duplicam a organização.

### Tests for User Story 2 (escrever primeiro, ver falhar)

- [ ] T015 [P] [US2] Estender `keycloak-spi/src/test/java/eventhub/keycloak/SignupProfileTest.java` com as regras do nome da organização: para o perfil organizador, `organizationName` com "1 a 120 caracteres após remover espaços das pontas" é válido (120 passa, 121 recusa, `""` e `"   "` recusam, espaços nas pontas são aparados); para participante o nome é ignorado (não gera erro nem organização).
- [ ] T016 [P] [US2] Em `core/src/test/java/eventhub/core/support/IntegrationTestBase.java`, acrescentar o auxiliar `createUser(nome, papeis, nomeDaOrganizacao)`: cria `<nome>@eventhub.local` com `SEED_PASSWORD` pela Admin API do Keycloak (como `tokenWithoutRoles()`), com o atributo `organizationName` quando houver, e mapeia os papéis do realm. Como o usuário segue o padrão dos de seed, `token(nome)` e os auxiliares de `EventFixtures` (`createEvent`, `createPublishedEvent`, `createActivity`) funcionam sem mudança. O claim vem do client scope padrão do T006, não é fabricado.
- [ ] T017 [US2] Criar `core/src/test/java/eventhub/core/organization/ProvisionOrganizationIT.java`, estendendo `IntegrationTestBase`, com PostgreSQL, RabbitMQ e Keycloak reais, e validando as respostas por `ContractValidators`: (a) organizador novo com claim e sem vínculo: a primeira `GET /api/me/organizations` devolve a organização com o nome do claim, há uma linha em `organization`, uma em `organization_member` com `version` 1 e uma na `outbox` do tipo `organization.member-added.v1` com `aggregate_version` 1 e payload só com `organizationId` e `userId`; (b) a segunda chamada devolve a mesma organização e não cria linhas; (c) 10 chamadas simultâneas do mesmo organizador novo (`ExecutorService`) resultam em exatamente 1 organização, 1 vínculo e 1 linha de outbox; (d) o organizador do seed (`organizer`), mesmo com claim, não ganha segunda organização; (e) participante com claim não cria; (f) claim vazio, só espaços ou com 121 caracteres não cria e responde `200` com lista vazia; (g) depois de criada, mudar o atributo `organizationName` na Admin API e obter novo token não renomeia nem cria outra; (h) RN07 entre organizadores novos (US2 cenário 4, FR-015, como `VisibilityIT` e `EventLifecycleIT`): A e B, cada um provisionado pela primeira consulta, e A cria um evento na organização de A; B recebe `404` ao ler o rascunho de A, `404` ao alterá-lo (`PUT`) ou publicá-lo, `403` ao alterar um evento já publicado de A e `403` em `GET /api/organizations/{organizationIdDeA}/events`; (i) atomicidade (FR-012): com `@MockitoSpyBean` em `OutboxWriter` (confirmar o pacote na versão do Spring Boot do projeto) que lança exceção na primeira chamada e delega ao bean real nas demais, a primeira consulta falha e o banco real não tem nenhuma linha em `organization`, `organization_member` nem `outbox` para o usuário; a consulta seguinte cria exatamente uma organização, um vínculo e uma linha de outbox (o mock só injeta a falha; o que se verifica é o rollback real); (j) contrato do evento (FR-014): ligar uma fila à exchange `core.events`, chamar `OutboxPublisher.publishPending()` e ler com `rabbit.receive`, como `OutboxEnvelopeContractIT`, a mensagem `organization.member-added.v1` do usuário novo, validá-la com `ContractValidators.assertValidEvent` e afirmar que o corpo não contém o e-mail, o nome da organização nem dado pessoal, só `organizationId` e `userId`. Ver falhar.
- [ ] T018 [P] [US2] Criar `frontend/tests/e2e/signup-organizer.spec.ts` (projeto `integrated`, usa os auxiliares do T011) com os cenários do organizador: (a) cadastro como "organizador de eventos" com o nome "Organização Teste <timestamp>": ao entrar, a área do organizador lista essa organização, e ele cria e publica um evento com uma atividade paga (`createProgramme`); (b) um participante novo se inscreve nessa atividade paga e chega a "Aguardando pagamento" com o link; (c) o organizador de seed (`organizer@`) não vê nem altera o rascunho do novo, e o novo não vê nem altera o rascunho do organizador de seed (RN07 nos dois sentidos); (d) cadastro como participante informando nome de organização: nenhuma organização criada (`GET /api/me/organizations` vazio).

### Implementation for User Story 2

- [ ] T019 [US2] Em `keycloak-spi/src/main/java/eventhub/keycloak/SignupProfile.java`, implementar a validação do nome da organização do T015: `organizationName` aparado, 1 a 120 caracteres para o perfil organizador, com a mensagem literal "Informe o nome da organização (1 a 120 caracteres)"; ignorado para participante.
- [ ] T020 [US2] Em `keycloak-spi/src/main/java/eventhub/keycloak/SignupProfileFormActionFactory.java`: no `validate`, se o perfil é organizador e o nome é inválido, devolver erro no campo `organizationName` (`FormMessage`) preservando o formulário (menos a senha); no `success`, se o perfil é organizador, conceder o papel de realm `ORGANIZER` ao `context.getUser()` (`context.getRealm().getRole("ORGANIZER")`); nunca conceder outro papel; para participante, ignorar o nome da organização.
- [ ] T021 [US2] Em `core/src/main/java/eventhub/core/organization/OrganizationRepository.java`, acrescentar `createOrganization(UUID id, String name)` e `addMember(UUID organizationId, UUID userId)` (`INSERT` em `organization` e em `organization_member` com `version` 1, via `JdbcClient`, como as demais consultas da classe).
- [ ] T022 [US2] Criar `core/src/main/java/eventhub/core/organization/OrganizationProvisioning.java` conforme data-model.md: método transacional `ensureOrganization(CurrentUser user, String claimedName)` que (1) retorna sem fazer nada se o usuário não é organizador, o nome aparado não tem de 1 a 120 caracteres ou `findByMember` já traz alguma organização; (2) senão toma `SELECT pg_advisory_xact_lock(hashtextextended(:sub, 0))` com o `sub` do usuário, reconsulta o vínculo e, se ainda vazio, insere a organização, o vínculo e grava `organization.member-added.v1` pela `OutboxWriter` com `aggregateId` `"<organizationId>:<userId>"`, `aggregateVersion` 1 e payload `organizationId` e `userId`. Não registrar o nome em log; registrar só `organizationId` e `userId`. Sem migração.
- [ ] T023 [US2] Em `core/src/main/java/eventhub/core/organization/OrganizationController.java`, em `listMyOrganizations`, ler o claim `organization_name` do `Jwt` (`authentication.getPrincipal()`) e chamar `OrganizationProvisioning.ensureOrganization` antes de `findByMember`. Se o método do controlador passar a escrever, garantir que roda em transação de escrita (não `readOnly`).
- [ ] T024 [P] [US2] Atualizar os contratos conforme `contracts/README.md`: em `contracts/http/core.openapi.yaml`, versão `0.3.0` → `0.4.0` e a nova `description` de `listMyOrganizations`; em `contracts/events/organization.member-added.v1.json`, a `description` (pelo seed e pelo provisionamento do cadastro de organizador), sem mudar o schema.
- [ ] T025 [US2] Rodar `ProvisionOrganizationIT` (T017) e o `signup-organizer.spec.ts` (T018) até ficarem verdes, depois `./mvnw -pl core -am verify` inteiro (inclui `OrganizationControllerIT` e `SeedIT`, que não podem mudar) e conferir em `registrations` que o vínculo novo chega (linha em `organization_member` no banco de Inscrições, aplicada por `MemberReplica`), registrando o resultado nas evidências do T036. Risco residual declarado: o consumo em si é coberto pelos testes de `registrations` (`MemberReplica`); o T017(j) prova só o lado do produtor.

**Checkpoint**: organizador novo cria e publica evento sem passo manual; criação única sob concorrência; US1 continua verde.

---

## Phase 5: User Story 3 — Cadastro recusado com mensagem por campo (Priority: P2)

**Goal**: dados incompletos ou inválidos não criam conta; a tela aponta o campo e mantém o que foi digitado (FR-002 a FR-004, FR-008, FR-009, SC-003, SC-004).

**Independent Test**: tentar cadastro com CPF de dígitos errados, endereço em branco e organizador sem nome da organização; nenhuma conta nem organização é criada e a mensagem aponta o campo.

### Tests for User Story 3 (escrever primeiro, ver falhar)

- [ ] T026 [P] [US3] Escrever `keycloak-spi/src/test/java/eventhub/keycloak/CpfCnpjTest.java` para `CpfCnpj.isValid(String)`: CPFs válidos (`52998224725`, `11144477735`, `39053344705`), CPF com dígito verificador errado, as sequências repetidas `00000000000` a `99999999999`, comprimentos 10, 12, 13 e 15, texto com não dígitos e pontuação (`529.982.247-25` é inválido, o campo exige dígitos), CNPJ válido (`11222333000181`), CNPJ com dígito errado e as sequências repetidas de 14 dígitos. Regra: "11 ou 14 dígitos, sem pontuação, com dígitos verificadores válidos; sequência repetida é inválida".
- [ ] T027 [P] [US3] Criar `frontend/tests/e2e/signup-validation.spec.ts` (projeto `integrated`, usa os auxiliares do T011) com as recusas: (a) CPF com dígito errado: erro no campo CPF/CNPJ, nenhuma conta (a tentativa de login com o e-mail falha) e demais campos mantidos, menos a senha; (b) endereço em branco: erro nos campos obrigatórios; (c) organizador sem nome da organização, só com espaços e com 121 caracteres: erro no campo da organização; (d) adulteração: injetar a opção `ADMIN` na lista "Perfil" pelo navegador (`page.evaluate`) e enviar; a conta nasce só com `PARTICIPANT` (conferir pela Admin API) e sem acesso à área do organizador; (e) e-mail já cadastrado: recusa sem criar outra conta.

### Implementation for User Story 3

- [ ] T028 [US3] Implementar `keycloak-spi/src/main/java/eventhub/keycloak/CpfCnpj.java` (lógica pura): aceita só 11 dígitos (CPF) ou 14 dígitos (CNPJ), calcula os dois dígitos verificadores (CPF módulo 11 com pesos 10 a 2 e 11 a 2; CNPJ com pesos 5,4,3,2,9,8,7,6,5,4,3,2 e 6,5,4,3,2,9,8,7,6,5,4,3,2) e recusa sequências repetidas.
- [ ] T029 [US3] Trocar o esqueleto de `keycloak-spi/src/main/java/eventhub/keycloak/CpfCnpjValidatorFactory.java` pela validação real: validador do perfil de usuário (estende o validador simples do Keycloak) que usa `CpfCnpj.isValid`, ignora valor vazio (a obrigatoriedade já é do perfil) e usa o `error-message` da configuração, com padrão "CPF/CNPJ inválido".
- [ ] T030 [US3] Reconstruir e rodar o `signup-validation.spec.ts` (T027) até verde; conferir pelo formulário que as mensagens aparecem junto de cada campo e que `scripts/check-secrets.sh` não acha e-mail, CPF/CNPJ nem endereço nos logs depois das recusas.

**Checkpoint**: as três histórias funcionam de forma independente.

---

## Phase 6: Polish & Cross-Cutting Concerns

- [ ] T031 [P] Atualizar `docs/PRD.md` (constituição I): §4 "Gestão de organizações e vínculos" (hoje diz que não há operação para criar organização: passa a dizer que o cadastro de organizador cria a organização e o vínculo, `organization.member-added.v1` agora também vem daí); §5.2 (parágrafo do realm: perfil, SPI, claim `organization_name`, `eventsListeners: []` já descrito); RF01 (critérios: perfil escolhido no cadastro e papel imediato sem aprovação, como risco aceito; a prioridade do RF01 **não muda**); linha da S11 em §12.1 (**prioridade P2 → P1**, decisão do usuário, resolvendo a inconsistência com o RF01 P1; a ordem de corte do §12 não muda, a S11 não consta dela; entrega: "Cadastro com escolha de perfil, organização do organizador e validação de CPF/CNPJ (SPI do Keycloak)", RF01 e RN07, testes T25 e T36); linha do T25 e nova linha do **T36** ("Cadastro com escolha de perfil", Playwright e IT) na tabela de §13; matriz §15 (RF01 e RN07 com a spec 012 e o T36); §9.1 se a descrição de `GET /me/organizations` constar.
- [ ] T032 [P] Registrar o **ADR-013** em `docs/ADR.md` (título "Cadastro com perfil e organização do organizador"): decisão (SPI com validador e ação de formulário; claim `organization_name` por client scope padrão; provisionamento no Núcleo em `GET /me/organizations`; trava por `sub`), alternativas (evento do Keycloak, listener de eventos, papel por grupo, endpoint `POST` dedicado) com os motivos de research R3 a R6, a nota de que a SPI usa o Java 21 do Keycloak sem alterar o ADR-012, o risco aceito (qualquer pessoa vira organizadora) e a relação com a "Alternativa 4" do ADR-004 (o claim só carrega o nome, o vínculo fica no Núcleo). Em ADR-004, trocar "é entregue em spec própria" por uma referência ao ADR-013 e à spec 012. Atualizar "ADR-001 a ADR-012" para "ADR-001 a ADR-013" em `CLAUDE.md`.
- [ ] T033 [P] Atualizar `docs/Arquitetura-Diagrama-C4-N2.mmd`: descrição do Keycloak (SPI de validação de CPF/CNPJ e ação de cadastro) e do Núcleo (cria a organização do organizador a partir do token); nomes de serviços, eventos e estados idênticos ao PRD e ao ADR; sem seta nova.
- [ ] T034 [P] Atualizar `CLAUDE.md`: "Estado do repositório" (S11: `keycloak-spi/`, cadastro com perfil), comandos (`./mvnw -pl keycloak-spi verify`) e o ponto "Dados pessoais" (o claim `organization_name` não é dado pessoal e não vai a log). Atualizar `README.md` (seção de testes de ponta a ponta) com os três `signup-*.spec.ts`.
- [ ] T035 [P] Conferir os fluxos do GitHub Actions: `grep -rn "keycloak" .github/workflows` e ajustar qualquer passo que use a imagem pronta do Keycloak ou não construa a SPI (o Compose agora constrói a imagem; o CI do Reports e o Java–Python sobem o stack). Registrar o resultado no PR.
- [ ] T036 Rodar o quickstart inteiro e registrar as evidências em `quickstart.md` (nova seção "Evidências"): §1 (`./mvnw -pl keycloak-spi verify`), §2 (`./mvnw -pl core -am verify`, com o Compose derrubado), §3 (stack do zero), §4 (suíte `integrated` inteira, **3 execuções seguidas a partir de `down -v`**, T36 incluído), §5 (API por `curl`) e §6 (`scripts/check-secrets.sh`); mais `./mvnw verify` de toda a raiz e a conferência do vínculo replicado em Inscrições (`select count(*) from organization_member` no banco de `registrations`, para um organizador criado pelo E2E). Registrar também as contagens de testes e o tempo extra de subida do Keycloak.
- [ ] T037 Revisão final de rastreabilidade: cada FR e SC da spec tem teste ou evidência; `plan.md`, `research.md` (sem "[a verificar]" restante) e `data-model.md` refletem o que foi construído; mudanças no PRD, ADR e C4 batem em nomes e estados (constituição I). Abrir o PR para `develop` listando RF01, RN07, T25 e T36 e declarando a S11 como P1, o risco aceito (qualquer pessoa vira organizadora) e a S15.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Fase 1)**: sem dependências. T003 é paralelo a T001 e T002.
- **Foundational (Fase 2)**: depende da Fase 1 e bloqueia todas as histórias. T004 e T005 podem andar juntos; T006 precisa do T004 e T007 (spike) do T004 a T006; T008 [P] depende do T002 e do T004 e roda em paralelo com T005 a T007; T009 fecha a fase.
- **US1 (P1)**: depende da Fase 2. Entrega o MVP de conta de participante.
- **US2 (P1)**: depende da Fase 2 e do `SignupProfile` e da ação da US1 (T012 e T013). Pode ser testada à parte com a US1 pronta.
- **US3 (P2)**: depende da Fase 2; é independente da US2 (CPF/CNPJ e recusas de campo). A recusa do organizador sem nome (T027c) precisa do T020. US2 e US3 só correm em paralelo depois do T011 (auxiliares em `support.ts`); cada uma tem o próprio arquivo de E2E, então não há conflito de merge.
- **Polish (Fase 6)**: depende das histórias que entram no PR; T031 a T035 são paralelos entre si.

### Within Each User Story

1. Testes escritos e vistos falhando (T010 e T011; T015 a T018; T026 e T027).
2. Lógica pura antes das fábricas do Keycloak (T012 antes de T013; T028 antes de T029).
3. Repositório antes do serviço e do controlador (T021, T022, T023).
4. Reconstruir o stack e rodar o E2E ao fim de cada história (T014, T025, T030).

### Parallel Opportunities

- Fase 1: T003 com T001/T002.
- Fase 2: T008 com T005 a T007.
- US1: T010 com T011.
- US2: T015, T016 e T018 (arquivos diferentes); T024 com T021 a T023.
- US3: T026 com T027.
- Fase 6: T031 a T035.

## Parallel Example: User Story 2

```text
Em paralelo (arquivos diferentes), antes da implementação:
  T015 SignupProfileTest (regras do nome)       -> keycloak-spi/src/test/.../SignupProfileTest.java
  T016 tokenForNewUser                          -> core/src/test/.../support/IntegrationTestBase.java
  T018 cenários do organizador no E2E           -> frontend/tests/e2e/signup-organizer.spec.ts
Depois, em sequência: T017 (IT) -> T019 -> T020 -> T021 -> T022 -> T023, com T024 em paralelo.
```

## Implementation Strategy

1. **Fundação primeiro (Fase 2).** É a parte arriscada: realm com fluxo próprio, SPI no Compose e nos testes de quatro módulos. O spike (T007) decide antes de gastar esforço nas histórias.
2. **MVP honesto:** a US1 sozinha entrega pouco além do que o realm já faz (o cadastro de participante já existe sem validação de dígitos); o valor novo está na US2. Tratar US1 e US2 como o MVP conjunto (ambas P1) e só então a US3.
3. **Incremental:** cada história termina com o E2E verde e a suíte anterior intacta; commits por história (`feat:`/`test:`/`docs:`).
4. **Riscos para acompanhar:** o fluxo de cadastro importado por JSON (R3), o carregamento da SPI em `start-dev` (R8), o build Maven na imagem do Keycloak e o erro de download do wrapper que já derrubou o CI (R9), e o tempo de subida do Keycloak.

## Notes

- [P] = arquivos diferentes, sem dependência pendente.
- A S15 (proteção do cadastro aberto contra abuso) está fora desta entrega; não implementar limite de taxa nem captcha aqui.
- Commits convencionais por tarefa ou grupo lógico (`test:`, `feat:`, `docs:`).
