# Research: Cadastro com escolha de perfil (S11)

Cada decisão traz o motivo e as alternativas. Itens marcados **[a verificar]** não foram provados e viram a primeira tarefa de implementação (spike).

## R1. O que o realm já faz

- **Decisão:** reaproveitar o perfil de usuário declarativo que já existe e ampliá-lo.
- **Fatos verificados em `infra/keycloak/eventhub-realm.json`:** o componente `declarative-user-profile` já declara `cpfCnpj` (padrão de 11 ou 14 dígitos), `postalCode`, `address`, `addressNumber`, `complement`, `province`, `cityName` e `state`, todos obrigatórios para o papel `user` (menos `complement`); `firstName`, `lastName` e `email` também. O cadastro é aberto (`registrationAllowed`) e usa o e-mail como login.
- **Correção de uma afirmação anterior da conversa:** disse-se que o formulário padrão não coletaria CPF/CNPJ nem endereço. Isso estava errado; a busca por `userProfile` não encontrou o componente, que se chama `org.keycloak.userprofile.UserProfileProvider`. Faltam só os dígitos verificadores, a escolha de perfil e o nome da organização.
- **Alternativa descartada:** recriar o perfil do zero.

## R2. Java do Keycloak e módulo da SPI

- **Decisão:** módulo Maven `keycloak-spi/` na raiz, com `maven.compiler.release=21`.
- **Fato verificado:** `quay.io/keycloak/keycloak:26.5.2` roda OpenJDK 21.0.10; o projeto usa JDK 25 (`.sdkmanrc`). `--release 21` com JDK 25 compila para o bytecode certo.
- **ADR-012 não muda:** ele fixa versões dos serviços do projeto; a SPI roda dentro do Keycloak. A nota fica no ADR-013.
- **Alternativa descartada:** módulo fora do reactor (os testes de unidade não rodariam no CI padrão).

## R3. Como conceder o papel no cadastro

- **Decisão:** uma `FormAction` (SPI de ação de formulário) colocada depois de "Registration User Creation" num fluxo de cadastro próprio do realm. No `validate()` valida `accountType` e `organizationName`; no `success()`, que a documentação do Keycloak 26.5.2 confirma ter `context.getUser()` com o usuário já criado, concede `ORGANIZER` quando `accountType = ORGANIZER`.
- **Por quê:** roda na transação do cadastro: ou o usuário nasce com o papel certo, ou o cadastro falha inteiro (spec FR-007 e FR-003).
- **Alternativas descartadas:**
  - *Listener de eventos `REGISTER`:* exige reativar listeners (o realm os desligou para não registrar e-mail em log, spec 010 T047) e roda fora da transação do cadastro.
  - *Papel por grupo ou por mapeamento de atributo:* o Keycloak não concede papel a partir de atributo de formulário.
  - *Ação pós-login no frontend:* o frontend não participa (spec).
- **[a verificar]** que o realm importa um fluxo de cadastro próprio (`registrationFlow` apontando para um fluxo com a ação) a partir do JSON. A forma segura: exportar do Keycloak em execução o fluxo `registration` padrão e acrescentar a execução da SPI.

## R4. Criação da organização: claim, não evento

- **Decisão:** o nome da organização é atributo do perfil (`organizationName`), exposto no access token por um mapper de atributo num **client scope padrão do realm** (`eventhub-organization`, claim `organization_name`), e não direto no cliente `eventhub-web`: os testes de integração criam o cliente `it-client` em tempo de execução, e só um scope padrão chega a ele. O Núcleo cria a organização na primeira consulta de `GET /me/organizations`.
- **Por quê, contra o evento:**
  - Cadastro e publicação num broker não são atômicos no Keycloak (não há outbox lá). Se a publicação falhasse depois do cadastro, haveria organizador sem organização, sem retentativa confiável; compensar exigiria reconciliação.
  - Seria preciso um usuário de broker novo para o Keycloak e uma fila nova no Núcleo, com credenciais e provisionamento (ADR-003): custo de componente para um dado de 1 campo.
  - Pelo claim, a informação viaja com o token, que só existe se o cadastro concluiu: atomicidade por construção.
- **Conflito com o ADR-004:** a "Alternativa 4" rejeitou o *vínculo* como claim. Aqui o claim carrega só o nome para uma criação única; o vínculo continua no Núcleo, chaveado pelo `sub`. O ADR-013 registra a distinção.
- **Risco aceito:** o claim fica no token enquanto ele valer; não é usado depois de criada a organização (resposta A da clarificação).

## R5. Idempotência e concorrência da criação

- **Decisão:** `pg_advisory_xact_lock` por `sub` dentro da transação de provisionamento; sob a trava, reconsultar se já há vínculo e só então inserir `organization`, `organization_member` e a linha da outbox.
- **Por quê:** a regra é "quem já é membro de qualquer organização não ganha outra" (FR-013), inclusive usuários do seed, que não têm marca de origem. Uma restrição `UNIQUE` numa coluna nova não cobriria o organizador do seed e exigiria migração.
- **Caminho barato:** a trava só é tomada se `findByMember` vier vazio, o usuário for `ORGANIZER` e o claim existir; as demais chamadas não pagam custo.
- **Alternativas descartadas:** `UNIQUE (owner_user_id)` em `organization` (migração e não cobre o seed); `SELECT ... FOR UPDATE` em linha (não há linha a travar antes de a organização existir).

## R6. Onde disparar o provisionamento

- **Decisão:** em `GET /me/organizations`, antes da listagem.
- **Por quê:** é o único meio de o organizador obter um `organizationId` (o contrato `core.openapi.yaml` só o devolve por ali e na resposta de criação de evento, que o exige). Logo, sem essa chamada ele não consegue criar evento, e a criação sob demanda cobre todos os casos sem mudar o frontend.
- **Trade-off:** um `GET` com efeito colateral na primeira chamada. Mitigação: idempotente, descrito no contrato, e a resposta tem o mesmo formato.
- **[a verificar]** que nenhuma outra rota do Núcleo aceita `organizationId` sem ter passado por essa consulta (leitura do contrato indica que não).

## R7. Tela de cadastro e lista de perfis

- **Decisão:** declarar `accountType` no perfil como lista (`inputType: select`, opções `PARTICIPANT` e `ORGANIZER`) e `organizationName` como texto opcional de até 120 caracteres; o tema padrão renderiza ambos na tela de cadastro.
- **Efeitos:** `accountType` fica gravado como atributo do usuário (inofensivo: o papel vem da ação, não do atributo). O campo da organização aparece para todos; a obrigatoriedade condicional ao perfil é validada pela ação, que devolve o erro no campo.
- **[a verificar]** como o tema padrão rotula a lista (rótulos literais em português por `displayName` e `inputOptionLabels`) e que "participante" é o padrão quando nada é escolhido; a ação já trata valor ausente ou desconhecido como participante (spec FR-006 e borda).
- **Alternativa descartada:** tema próprio com mostrar/esconder o campo conforme o perfil (mais código de apresentação sem requisito que o exija).

## R8. Mensagens, fábricas e carregamento da SPI

- **Decisão:** mensagens literais em português nas validações (como o `error-message` dos padrões atuais), sem pacote de mensagens. Fábricas registradas em `META-INF/services/org.keycloak.validate.ValidatorFactory` e `org.keycloak.authentication.FormActionFactory`.
- **[a verificar]** que `start-dev --import-realm` carrega o jar de `/opt/keycloak/providers/` sem passo extra de `kc.sh build` e quanto aumenta o tempo de subida (ajustar o `start_period` do healthcheck se preciso).
- **Realm continua sem localização:** não se habilita `internationalizationEnabled` (os E2E atuais dependem da tela em inglês).

## R9. Imagem do Keycloak no Compose

- **Decisão:** `infra/keycloak/Dockerfile` em dois estágios, como os serviços Java: estágio de build com o wrapper Maven (`./mvnw -pl keycloak-spi -am package`) e estágio final `FROM quay.io/keycloak/keycloak:26.5.2` com `COPY` do jar para `/opt/keycloak/providers/`. O Compose passa de `image:` para `build:`.
- **Risco conhecido:** o CI já falhou duas vezes por download do wrapper Maven (PR #36, causa não determinada); mais uma imagem com build Maven aumenta a superfície. Mitigação: reutilizar o mesmo estágio de dependências dos outros serviços para aproveitar o cache.
- **Alternativa descartada:** montar o jar por volume (o jar teria de existir antes do `up`, quebrando "sobe do zero seguindo o README").

## R10. Estratégia de testes

- **Lógica pura (JUnit):** CPF e CNPJ válidos e inválidos (dígitos, repetidos como `11111111111`, comprimento); resolução do perfil (valor ausente, desconhecido, `ADMIN`, caixa baixa, nome só com espaços, mais de 120 caracteres).
- **Núcleo (IT, PostgreSQL e Keycloak reais):** organizador sem vínculo com claim cria uma organização, um vínculo e uma linha na outbox; repetição não duplica; 10 chamadas concorrentes criam uma só; organizador do seed com claim não ganha outra; participante com claim não cria; nome inválido não cria; mudar o claim depois não renomeia nem cria outra. Os usuários de teste vêm da Admin API do Keycloak (como o `s4-smoke.sh`), com o atributo `organizationName`, para o claim ser real, não fabricado.
- **Ponta a ponta (Playwright `integrated`, T36):** cadastro de participante e de organizador pela tela do Keycloak; organizador cria e publica evento com atividade paga; participante novo inscreve-se e chega à cobrança; recusas por campo (CPF inválido, endereço faltando, organizador sem nome); adulteração do select (injetar `ADMIN` na lista) sem privilégio; e-mails únicos por execução e CPFs válidos gerados.
- **`scripts/check-secrets.sh`** roda depois da suíte (SC-006).

## R11. Prioridade RF01 × S11

- **Fato:** o PRD marca o RF01 como P1 ("nunca cortar") e a S11 como P2, e o critério de cadastro com CPF/CNPJ está no RF01.
- **Decisão (usuário):** subir a **S11 para P1** no plano de specs (§12.1), mantendo o RF01 como está. É a menor mudança que resolve a inconsistência, e a S11 já não aparece na ordem de corte do §12, então na prática já não seria cortada. Alternativas descartadas: rebaixar o cadastro no RF01 (altera o texto de um requisito P1) e só registrar a divergência (deixa a inconsistência no PRD).

## R12. Testes de integração dos outros módulos importam o mesmo realm

- **Fato verificado:** `core`, `registrations`, `payments` e `gateway` importam `eventhub-realm.json` num `KeycloakContainer("quay.io/keycloak/keycloak:26.5.2")` sem a SPI (`IntegrationTestBase` e `GatewayTestBase`). O realm passa a referenciar o validador `cpf-cnpj` e a ação de cadastro, que só existem com o jar da SPI.
- **[a verificar no spike]** se o Keycloak recusa a importação com essas referências sem a SPI.
- **Decisão (vale com ou sem a falha):** os quatro módulos carregam as classes da SPI no contêiner de teste (`withProviderClassesFrom("../keycloak-spi/target/classes")`) e declaram `keycloak-spi` como dependência de teste, para o reactor construí-la antes (`-am`). Determinístico; a alternativa de tolerar a referência ausente depende de comportamento do Keycloak que não se deve assumir.
- **Efeito colateral:** os Dockerfiles dos serviços copiam o `pom.xml` de cada módulo da raiz; um módulo novo exige `COPY keycloak-spi/pom.xml` nos cinco Dockerfiles (`core`, `gateway`, `registrations`, `payments`, `asaas-stub`), senão o reactor falha ao não achar o módulo.
