# Implementation Plan: Núcleo — eventos e atividades publicáveis (S1)

**Branch**: `feature/002-core-events-activities` | **Date**: 2026-10-29 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/002-core-events-activities/spec.md`

## Summary

Esta é a primeira spec com código. Ela cria o **Gateway** (Spring Cloud Gateway WebMVC, validação de JWT, `X-Correlation-Id`) e o **Núcleo** (Spring Boot 4.1, `JdbcClient` e Flyway). O Núcleo entrega:

- Organizações e vínculos vindos do seed.
- Eventos e atividades com ciclo `DRAFT → PUBLISHED`, edição (com trava depois de `registrationOpensAt`) e consulta pública.
- Autorização por papel e por organização (RN07).
- Criação idempotente (`Idempotency-Key` opcional) para evento e atividade.
- Outbox com publisher confirms, que publica `event.published.v1`, `activity.published.v1`, `activity.updated.v1` e `organization.member-added.v1` na exchange `core.events`.

Os contratos são JSON Schema (eventos) e o OpenAPI que a S12 começou, estendido aqui. A S1 adota os artefatos de integração da S12 com o mesmo texto (research R1).

## Technical Context

**Language/Version**: Java 25 (ADR-012)

**Primary Dependencies**:
- Spring Boot 4.1.x: web MVC com virtual threads, `oauth2-resource-server`, actuator, JDBC (`JdbcClient`), AMQP.
- Spring Cloud 2025.1.x: Gateway Server WebMVC.
- Flyway.

**Storage**: PostgreSQL 17, banco `core` (ADR-002). RabbitMQ 4.1, exchange `core.events`.

**Testing**:
- JUnit 5 e Testcontainers com PostgreSQL, RabbitMQ e Keycloak.
- Dependências novas, a aprovar antes de instalar: `testcontainers-keycloak`, `networknt json-schema-validator`, `swagger-request-validator-core` e `gitleaks` (contêiner).

**Target Platform**: contêineres Linux no Docker Compose local.

**Project Type**: web services (gateway + microsserviço), com contratos compartilhados.

**Performance Goals**: nenhuma meta na S1. O RQ02 é P2 e fica para relatório. O SC-001 (criar e publicar em menos de 2 min) é medido à mão com `curl` nos passos 3, 4 e 6 do quickstart (T072).

**Constraints**:
- O publicador da outbox só marca a linha depois do confirm (T29).
- Nada de dados pessoais nos logs nem nos eventos.
- Segredos só por variáveis de ambiente.
- O Núcleo não faz chamadas HTTP a outros serviços.

**Scale/Scope**: protótipo com dezenas de eventos e atividades, 2 organizações de seed e 4 usuários de seed.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Como a S1 atende | Situação |
|---|---|---|
| I. Especificação primeiro | As decisões novas (rotas, problemas HTTP, `organizer2`, dependências de teste) entram no PRD, no ADR e na matriz no mesmo PR (ver "Documentação no mesmo PR") | OK |
| II. Propriedade de dados | O banco `core` é acessado só pelo usuário `core`. Vínculos e papéis vêm do JWT e do banco próprio | OK |
| III. Assíncrono, idempotente, confiável | Criação idempotente por `Idempotency-Key` (R12); publicação e edição já idempotentes. A outbox grava na transação do comando. Confirms, `mandatory` e mensagens persistentes. Envelope do ADR-008. `aggregateVersion` monotônico. Publicar duas vezes não gera evento duplicado. Não há consumidores na S1 | OK |
| IV. Invariantes de consistência | A máquina de estados do §8.9 é aplicada com `UPDATE` condicional e com bloqueio de linha (`FOR UPDATE` no agregado, `FOR SHARE` no evento pai, nessa ordem; research R5), para que editar × publicar e criar atividade × mudar período do evento se serializem. Não há reserva de vaga na S1 | OK (sem reserva) |
| V. Testes e evidências | Test-first. T11, T12, T15 e T29 com Keycloak, PostgreSQL e RabbitMQ reais em contêiner. Sem testar só mocks (tokens reais, não `jwt()`). T14 e T21 por script | OK |
| VI. Segurança, privacidade, observabilidade | O JWT é validado no Gateway e no Núcleo, sem confiar em cabeçalhos do cliente. Logs JSON com `correlationId`. Segredos em `.env`. Busca automatizada de segredos | OK |
| Restrições técnicas | Stack do ADR-012, sem troca. As dependências novas são só de teste e ficam justificadas no research R8 e R10, com aprovação pendente | OK, com aprovação pendente |
| Simplicidade | Sem API de `ADMIN`, sem paginação, sem cache de vínculo, sem `If-Match`, sem expiração de chaves. Um único mecanismo de seed (Flyway) e um único mecanismo de idempotência (tabela com PK por usuário e chave) | OK |

**Pós-design (Phase 1)**: os itens se mantêm. Não há violações a justificar.

## Project Structure

### Documentation (this feature)

```text
specs/002-core-events-activities/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/README.md      # índice; os contratos ficam em /contracts
├── checklists/requirements.md
└── tasks.md                 # /speckit-tasks
```

### Source Code (repository root)

```text
pom.xml                      # POM pai: BOMs Spring Boot 4.1 + Spring Cloud 2025.1, módulos gateway e core
mvnw, .mvn/
contracts/
├── http/core.openapi.yaml   # v0.3.0 (S12 + S1)
└── events/                  # event.published.v1, activity.published.v1, activity.updated.v1, organization.member-added.v1
gateway/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/java/eventhub/gateway/   # rotas, resource server, filtro de correlationId
    ├── main/resources/application.yml
    └── test/java/eventhub/gateway/   # 401, correlationId gerado/repassado
core/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/java/eventhub/core/
    │   ├── organization/    # GET /me/organizations, OrganizationAccess (visibilidade antes do papel, R4)
    │   ├── event/           # comandos e consultas de evento
    │   ├── activity/        # comandos, validação, trava de edição
    │   ├── idempotency/     # Idempotency-Key das criações (R12)
    │   ├── outbox/          # gravação na transação, publicador com confirms
    │   └── web/             # segurança (JWT, papéis), ProblemDetail, filtro de correlationId
    ├── main/resources/
    │   ├── application.yml  # datasource (usuário core), Flyway, RabbitMQ (confirms/returns), jwk-set-uri e iss, virtual threads, logs JSON, todos por variável de ambiente
    │   └── db/migration/    # V1__schema.sql, V2__seed_dev_data.sql
    └── test/java/eventhub/core/   # unidade + integração (Testcontainers) + contratos
scripts/
├── s1-smoke.sh              # roteiro do quickstart (T14, T11, T12)
└── check-secrets.sh         # T21
docker-compose.yml           # + core, gateway; nginx passa a depender do gateway
.env.example                 # + variáveis do core e do gateway (sem segredos novos além da senha do banco, que já existe)
infra/keycloak/eventhub-realm.json   # ids fixos (S12) + organizer2@eventhub.local
```

**Structure Decision**: Maven multimódulo na raiz, com `gateway/` e `core/` ao lado do `frontend/` da S12. Os contratos ficam na raiz para Java, Python e frontend usarem o mesmo arquivo (ADR-008). Os pacotes do Núcleo são organizados por agregado, não por camada técnica.

## Documentação no mesmo PR (PRD §15, constituição I)

- **PRD**
  - Trazer da S12, com o mesmo texto: §5.2 (`id` fixos), §8.9 (publicação) e §9.1 (contratos HTTP).
  - Acrescentar `organizer2@eventhub.local` (`…000004`) e a organização "Outra Organização" ao §5.2.
  - Atualizar a matriz: RF02 e RF03 → ADR 008. RF02 → S1, S7, S12.
- **ADR**
  - ADR-004: trazer da S12 a linha do realm de desenvolvimento e citar `organizer2`.
  - ADR-008: trazer da S12 a linha de contratos HTTP.
  - ADR-012: acrescentar as bibliotecas de teste aprovadas.
- **Diagrama C4**: conferir se Gateway → Núcleo e Núcleo → RabbitMQ (`core.events`) já aparecem. Sem mudança esperada.
- **CLAUDE.md e README**: estado do repositório (há código), comandos `./mvnw verify`, `scripts/s1-smoke.sh` e fila de inspeção.

## Riscos

- **A S12 entra antes:** inverte quem reconcilia. O conflito previsto é add/add em `core.openapi.yaml` e no realm (`organizer2`), e a resolução fica com o superconjunto.
- **Ruído de ERROR sem consumidores:** o publicador loga um ERROR por linha não roteável a cada ciclo até a S2 ligar filas. Fica aceito na S1, marcado com `ponytail:` no código.
- **Nack real no teste T29:** provocado com fila `x-max-length: 1` + `reject-publish` (research R10). O timeout de confirm só tem teste de unidade.
- **Spring Boot 4.1 e Spring Cloud 2025.1:** são versões recentes (ADR-012). A Gateway WebMVC com resource server deve ser verificada no Context7 durante a implementação.

## Complexity Tracking

Nenhuma violação da constituição a justificar.
