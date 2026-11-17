# Implementation Plan: Cadastro com escolha de perfil (S11)

**Branch**: `feature/012-self-signup-profiles` | **Date**: 2026-11-17 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/012-self-signup-profiles/spec.md`

## Summary

O realm já tem cadastro aberto e um perfil de usuário declarativo que exige nome, CPF/CNPJ (só o formato), CEP, logradouro, número, bairro, cidade e UF (`infra/keycloak/eventhub-realm.json`, componente `declarative-user-profile`). Falta o que a spec pede:

- **Dígitos verificadores do CPF/CNPJ:** um validador do perfil de usuário, numa SPI nova do Keycloak (`keycloak-spi/`, ADR-004 já a prevê "em spec própria").
- **Escolha do perfil:** dois atributos novos no perfil de usuário, `accountType` (lista: participante ou organizador) e `organizationName`, e uma ação de formulário na SPI que, depois da criação do usuário, concede `ORGANIZER` se `accountType = ORGANIZER`. Ela também valida o nome da organização conforme o perfil e ignora qualquer valor que não seja um dos dois perfis.
- **Organização do organizador:** o nome viaja num claim do token (`organization_name`, mapper de atributo num client scope padrão do realm, que todos os clientes herdam). O Núcleo cria a organização e o vínculo uma única vez, na primeira chamada de `GET /me/organizations` de um `ORGANIZER` sem vínculo, e grava `organization.member-added.v1` na outbox, como o seed já faz.

Nenhum evento novo, nenhuma migração no Núcleo, nenhuma mudança no frontend. A decisão de usar claim em vez de evento do Keycloak está em [research.md](research.md) R4 e vira o ADR-013.

## Technical Context

**Language/Version**: Java 25 no Núcleo (ADR-012). A SPI é Java compilado com `--release 21`, porque roda na JVM do Keycloak 26.5.2, que é OpenJDK 21.0.10 (verificado na imagem). Frontend e demais serviços não mudam.

**Primary Dependencies**: Keycloak 26.5.2 (`keycloak-server-spi`, `keycloak-server-spi-private` e `keycloak-services`, escopo `provided`); no Núcleo, `JdbcClient`, `OutboxWriter` e `Jwt` já existentes. Nenhuma biblioteca nova de runtime.

**Storage**: PostgreSQL do Núcleo (tabelas `organization`, `organization_member`, `outbox` já existem; sem migração). Atributos do perfil ficam no banco do Keycloak.

**Testing**: JUnit para a lógica pura da SPI (CPF/CNPJ, resolução do perfil); testes de integração do Núcleo com PostgreSQL, RabbitMQ e Keycloak reais (`*IT`); Playwright `integrated` para o cadastro de ponta a ponta na tela do Keycloak (T36). Sem teste que valide só mock.

**Target Platform**: contêiner `keycloak` do Compose, agora construído a partir de `infra/keycloak/Dockerfile` (imagem oficial + jar da SPI em `/opt/keycloak/providers/`); contêiner `core`.

**Project Type**: SPI de Keycloak (módulo Maven novo) + serviço web (Núcleo) + realm versionado.

**Performance Goals**: sem meta nova. O provisionamento só faz trabalho extra na primeira consulta de quem não tem vínculo; as demais seguem uma consulta (`findByMember`).

**Constraints**: dados pessoais só no Keycloak (constituição VI); o claim carrega só o nome da organização; a SPI usa mensagens literais em português nas validações (como o `error-message` dos padrões atuais), sem pacote de mensagens; realm só é reimportado com `down -v`; a imagem do Keycloak passa a depender de um build Maven no Compose.

**Scale/Scope**: 1 módulo novo (SPI com 2 classes de lógica e 2 de registro), 1 classe nova no Núcleo e 1 alteração no controlador, 1 contrato HTTP descrito e 1 contrato de evento com a descrição atualizada, 1 teste de ponta a ponta novo, ADR-013.

## Constitution Check

*GATE: passa antes da Fase 0 e foi reavaliado depois da Fase 1.*

| Princípio | Verificação | Status |
|---|---|---|
| I. Documentação normativa | O PR atualiza PRD (§4 "Gestão de organizações", §5.2, RF01, T25, novo T36, §15), ADR (novo ADR-013; nota em ADR-004) e o diagrama C4 (descrição do Keycloak e do Núcleo). Mudança de comportamento e de componente têm ADR. | ✅ |
| II. Propriedade de dados | O Núcleo é dono de organização e vínculo; o Keycloak, dos dados pessoais e do papel. Nenhum serviço lê banco alheio; Inscrições replica o vínculo por `organization.member-added.v1`. | ✅ |
| III. Comunicação e idempotência | Nenhum evento novo. O evento existente sai pela outbox, na mesma transação da criação, sem dado pessoal (`organizationId`, `userId`). A criação é idempotente por pessoa (trava de transação por `sub`, R5). O Keycloak não publica no broker (R4). | ✅ |
| IV. Invariantes | Não toca ocupação, pagamento nem estados de inscrição. | ✅ |
| V. Testes e evidências | Test-first: CPF/CNPJ e resolução do perfil (JUnit); provisionamento com PostgreSQL e Keycloak reais, inclusive concorrência; T36 no navegador contra o stack real. Falhas de adulteração e idempotência têm teste próprio. | ✅ |
| VI. Segurança e privacidade | O claim traz só o nome da organização (dado de negócio, não pessoal; ainda assim não vai a log). CPF/CNPJ, endereço e e-mail não saem do Keycloak. O papel `ORGANIZER` só nasce de `accountType` no cadastro; `ADMIN` nunca é concedido. Listeners de eventos do realm seguem desligados (spec 010, T047). | ✅ com risco aceito pelo usuário: qualquer pessoa pode se tornar organizadora (spec, Assumptions) |
| Restrições técnicas | ADR-012 não muda: a SPI usa o Java do Keycloak (21), não é um serviço do projeto. Migrações: nenhuma. | ✅ |
| Fluxo de trabalho | Fatia vertical (S11), branch `feature/012-…` a partir de `develop`; PR para `develop`. | ✅ |
| Complexidade | Novo componente (`keycloak-spi/` e a imagem própria do Keycloak) → ADR-013, conforme a constituição. | ✅ com ADR |

**Re-check pós-design (Fase 1):** sem violações. Pontos de atenção que a implementação deve tratar primeiro, numa tarefa de verificação (spike) antes do resto:

- Importar pelo JSON do realm o fluxo de cadastro com a ação da SPI e o perfil de usuário ampliado (R1, R9).
- Confirmar como a tela padrão renderiza a lista `accountType` e se o valor padrão é "participante" (R7).
- Confirmar o registro das duas fábricas em `META-INF/services` e a SPI carregada em `start-dev` (R8).

## Project Structure

### Documentation (this feature)

```text
specs/012-self-signup-profiles/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── README.md
│   └── registration-form.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks (não criado aqui)
```

### Source Code (repository root)

```text
keycloak-spi/                                   # novo módulo Maven (ADR-004, ADR-013)
├── pom.xml                                     # Keycloak em escopo provided; --release 21
└── src/
    ├── main/java/eventhub/keycloak/
    │   ├── CpfCnpj.java                        # validação pura de formato e dígitos
    │   ├── SignupProfile.java                  # resolve accountType e nome da organização (puro)
    │   ├── CpfCnpjValidatorFactory.java        # validador do perfil de usuário
    │   └── SignupProfileFormActionFactory.java # ação de formulário: valida e concede ORGANIZER
    ├── main/resources/META-INF/services/       # ValidatorFactory e FormActionFactory
    └── test/java/eventhub/keycloak/            # CpfCnpjTest, SignupProfileTest

infra/keycloak/
├── Dockerfile                                  # novo: imagem oficial + jar da SPI
└── eventhub-realm.json                         # perfil ampliado, fluxo de cadastro, mapper

core/src/main/java/eventhub/core/organization/
├── OrganizationProvisioning.java               # novo: cria organização + vínculo + outbox
├── OrganizationController.java                 # chama o provisionamento antes de listar
└── OrganizationRepository.java                 # insert de organização e vínculo
core/src/test/java/eventhub/core/organization/  # ProvisionOrganizationIT

frontend/tests/e2e/signup-participant.spec.ts    # T36 (integrated), uma por história:
frontend/tests/e2e/signup-organizer.spec.ts      #   participante, organizador e recusas;
frontend/tests/e2e/signup-validation.spec.ts     #   auxiliares compartilhados em support.ts
docker-compose.yml                              # keycloak: build em vez de image
pom.xml                                         # módulo keycloak-spi na raiz
docs/PRD.md  docs/ADR.md  docs/Arquitetura-Diagrama-C4-N2.mmd  CLAUDE.md
contracts/http/core.openapi.yaml                # descrição e versão de GET /me/organizations
contracts/events/organization.member-added.v1.json  # descrição (origem do vínculo)
```

**Structure Decision**: a SPI vai para um módulo Maven da raiz, como diz o ADR-004, para os testes de unidade rodarem em `./mvnw verify`. A lógica de CPF/CNPJ e de resolução do perfil fica em classes puras, testáveis sem Keycloak; as fábricas do Keycloak são finas e cobertas pelo T36 contra o Keycloak real.

## Complexity Tracking

| Violação | Por que é necessária | Alternativa mais simples descartada porque |
|---|---|---|
| Novo componente: SPI do Keycloak e imagem própria | Concessão de papel e validação de dígitos não existem no Keycloak padrão | Concessão por evento de listener exigiria reativar listeners (revertendo a decisão de privacidade da spec 010) e roda fora da transação do cadastro (R3) |
| `GET /me/organizations` com efeito colateral na primeira chamada | É o único caminho para o organizador descobrir um `organizationId`, sem mexer no frontend | Um `POST` dedicado exigiria mudar o frontend, fora do escopo; evento do Keycloak não é atômico com o cadastro (R4) |
