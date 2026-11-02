# Implementation Plan: Inscrição gratuita com reserva atômica (S2)

**Branch**: `feature/003-free-registration-atomic` | **Date**: 2026-11-02 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/003-free-registration-atomic/spec.md`

## Summary

A S2 cria o serviço **Inscrições** (módulo Maven `registrations/`, Spring Boot 4.1, `JdbcClient` e Flyway) e liga o Gateway a ele. O serviço entrega:

- `POST /api/registrations`: inscrição em atividade gratuita, nascendo `CONFIRMED`, com reserva atômica de vaga (`UPDATE` condicional, ADR-007), idempotente por `Idempotency-Key` e com no máximo uma inscrição ativa por participante e atividade (índices únicos).
- `GET /api/registrations`, `GET /api/registrations/{id}` e `GET /api/activities/{id}/availability`.
- Réplicas locais de atividade (`activity_capacity`, com o ajuste de capacidade abaixo das vagas ocupadas) e de vínculo (`organization_member`), alimentadas por `registrations.core` e tolerantes a eventos fora de ordem, repetidos ou atrasados (T28).
- Consumo com retry em filas TTL, DLQ e deduplicação por `messageId` (ADR-003, ADR-008).
- Outbox com publisher confirms, que publica `registration.created.v1`, `registration.confirmed.v1` e `activity.capacity-conflict.v1` em `registrations.events`.

A infraestrutura (outbox, segurança, problemas RFC 9457, correlação) é copiada do Núcleo, sem módulo comum (research R1). Os contratos são o OpenAPI novo `registrations.openapi.yaml` e quatro JSON Schemas novos; a S1 já deixou os de `activity.*` e `organization.member-added.v1`.

## Technical Context

**Language/Version**: Java 25 (ADR-012)

**Primary Dependencies**: as do Núcleo, sem nenhuma nova.
- Spring Boot 4.1.x: web MVC com virtual threads, `oauth2-resource-server`, actuator, JDBC (`JdbcClient`), AMQP.
- Flyway (`spring-boot-starter-flyway` e `flyway-database-postgresql`).
- Spring Cloud Gateway Server WebMVC (só uma rota nova no `gateway/`).

**Storage**: PostgreSQL 17, banco `registrations` (ADR-002, já criado em `infra/postgres/init`). RabbitMQ 4.1: produz em `registrations.events`, consome `core.events` pela fila `registrations.core`.

**Testing**:
- JUnit 5 e Testcontainers com PostgreSQL, RabbitMQ e Keycloak reais, como no Núcleo; Awaitility, `testcontainers-keycloak`, `networknt json-schema-validator` e `swagger-request-validator-core` já aprovados na S1 (ADR-012).
- Concorrência com 40 usuários criados no Keycloak pela Admin API (research R9).

**Target Platform**: contêineres Linux no Docker Compose local.

**Project Type**: web service (microsserviço Java) com contratos compartilhados.

**Performance Goals**: nenhuma meta numérica. O RQ02 é P2 e fica para relatório. O que a spec mede é correção sob concorrência (SC-002) e convergência das réplicas em até 30 s (SC-004).

**Constraints**:
- A ocupação nunca supera a capacidade (RN01); a reserva é decidida em uma instrução atômica no banco.
- O publicador da outbox só marca a linha depois do confirm (T29).
- Nenhum dado pessoal em logs, eventos ou banco; o participante é o `sub`.
- Segredos só por variáveis de ambiente.
- Inscrições não faz chamadas HTTP a outros serviços (constituição III).

**Scale/Scope**: protótipo; o teste de carga usa dezenas de requisições simultâneas por atividade. Linha quente por atividade (`activity_capacity`) é aceita (ADR-007).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Princípio | Como a S2 atende | Situação |
|---|---|---|
| I. Especificação primeiro | As decisões novas (rotas, tipos de problema, filas, `T27` dividido entre S2 e S3, estado completo na réplica) entram no PRD, nos ADRs e na matriz no mesmo PR (ver "Documentação no mesmo PR") | OK |
| II. Propriedade de dados | O banco `registrations` é acessado só pelo usuário `registrations`. Atividades e vínculos entram por evento, nunca por leitura do banco ou HTTP do Núcleo | OK |
| III. Assíncrono, idempotente, confiável | `POST` idempotente por `Idempotency-Key` (índice único na inscrição). Consumidores deduplicam por `messageId` (`processed_events`) e aplicam só `aggregateVersion` maior, com marcadores de remoção. Outbox na transação da reserva, com confirms, `mandatory` e mensagens persistentes. Envelope do ADR-008. Retry em filas TTL e DLQ (ADR-003) | OK |
| IV. Invariantes de consistência | Reserva por `UPDATE ... WHERE reserved < capacity` (ADR-007), `CHECK (reserved >= 0 AND reserved <= capacity)` e índice único parcial. T08 prova `reserved` = confirmadas sob N próximo e muito acima de C. Redução de capacidade nunca derruba o consumo (clamp). Só as transições do §8.1 existentes na S2 são oferecidas | OK |
| V. Testes e evidências | Test-first. T02, T08, T16, T28 e os transversais T11, T12, T15, T21 com PostgreSQL, RabbitMQ e Keycloak reais, sem testar só mocks (tokens reais). Sem stub de pagamento: não há pagamento na S2 | OK |
| VI. Segurança, privacidade, observabilidade | JWT validado no Gateway e em Inscrições, sem confiar em cabeçalhos do cliente. Logs JSON com `correlationId` e `registrationId`. Nenhum dado pessoal. Busca de segredos nos logs de `registrations` | OK |
| Restrições técnicas | Stack do ADR-012, sem troca e sem biblioteca nova. Migrações Flyway roll-forward (regra da constituição v1.3.0): `V1__schema.sql`, sem editar migração aplicada | OK |
| Simplicidade | Sem módulo `common`, sem cache, sem paginação, sem `WAITLISTED`, sem `PENDING_PAYMENT`. Infra copiada do Núcleo e marcada `ponytail:` com o gatilho de extração (S4). Réplica guarda o estado completo da atividade porque uma coluna não gravada hoje não se recupera depois | OK, com a cópia justificada no research R1 |

**Pós-design (Phase 1)**: os itens se mantêm. Não há violações a justificar. Dois pontos de verificação ficam como risco, não como violação (ver "Riscos").

## Project Structure

### Documentation (this feature)

```text
specs/003-free-registration-atomic/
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
pom.xml                      # + <module>registrations</module>
contracts/
├── http/registrations.openapi.yaml            # v0.1.0 (novo)
└── events/                                    # + registration.created.v1, registration.confirmed.v1,
                                               #   activity.capacity-conflict.v1, organization.member-removed.v1
registrations/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/java/eventhub/registrations/
    │   ├── registration/    # RegistrationController, RegistrationService, RegistrationRepository, Registration
    │   ├── availability/    # AvailabilityController (leitura da réplica)
    │   ├── replica/         # ActivityReplica (upsert + clamp), MemberReplica, CoreEventsListener, ProcessedEvents
    │   ├── outbox/          # copiado do Núcleo: OutboxWriter, OutboxPublisher, RabbitConfig (registrations.events)
    │   ├── messaging/       # ConsumerTopology (exchange core.events, fila, retry 1..3, DLQ) e ConsumerRetry (republicação com contagem de tentativas)
    │   └── web/             # copiado do Núcleo: SecurityConfig, CurrentUser, ProblemDetailHandler,
    │                        #   ProblemException, CorrelationIdFilter
    ├── main/resources/
    │   ├── application.yml  # datasource (usuário registrations), Flyway, RabbitMQ (confirms/returns),
    │   │                    # jwk-set-uri e iss, virtual threads, logs JSON, retry-delays; tudo por variável de ambiente
    │   └── db/migration/    # V1__schema.sql
    └── test/java/eventhub/registrations/   # unidade + integração (Testcontainers) + contratos
gateway/
├── Dockerfile               # copia também registrations/pom.xml
├── src/main/resources/application.yml      # + rota registrations antes da rota core
└── src/test/java/eventhub/gateway/         # + RoutingIT (precedência das rotas)
core/Dockerfile              # copia também registrations/pom.xml
scripts/
├── s2-smoke.sh              # roteiro do quickstart
└── check-secrets.sh         # + logs de registrations
docker-compose.yml           # + registrations; gateway depende dele e recebe REGISTRATIONS_URL
.env.example                 # + REGISTRATIONS_PORT (a senha do banco já existe)
```

**Structure Decision**: mais um módulo Maven na raiz, ao lado de `core/` e `gateway/`, com pacotes por agregado e mecanismo, não por camada técnica, como o Núcleo. Os contratos ficam na raiz (ADR-008).

## Ordem de implementação (test-first, constituição V)

1. **Contratos e testes de contrato:** schemas e OpenAPI já escritos; `ContractValidators` do módulo novo.
2. **Esqueleto do módulo:** POM, Dockerfile, aplicação, `V1__schema.sql`, `IntegrationTestBase`; testes vermelhos de segurança (T11, T12, cabeçalho forjado) e de saúde.
3. **Réplicas (US5, T28):** testes de upsert por versão, `updated` antes de `published`, clamp e `capacity-conflict`, vínculo removido antes de adicionado, mensagem repetida; depois o consumidor com topologia, retry e DLQ (teste da mensagem venenosa primeiro).
4. **Inscrição (US1, US3):** testes de criação, recusas na ordem do contrato, idempotência sequencial e paralela, depois o serviço.
5. **Concorrência (US2, T08):** teste com N próximo e muito acima de C, antes de afinar a ordem das operações.
6. **Consulta (US4):** disponibilidade e inscrições próprias, 404 para outro usuário.
7. **Outbox (US6, T15, T29):** publicação, reinício, nack e não roteável.
8. **Integração:** Gateway (rota e `RoutingIT`), Compose, `s2-smoke.sh`, `check-secrets.sh`, documentação.

## Documentação no mesmo PR (PRD §15, constituição I)

- **PRD**
  - §12.1: na linha S2, acrescentar o T27 (redução de capacidade).
  - §13, T27: indicar que a redução é da S2 e o aumento com promoção da fila é da S3.
  - §15: RF03 e RF06 listam S2 para o T27; a coluna "Spec" de RF04, RF05, RF06 e RN01 já cita a S2.
- **ADR**
  - ADR-003: nomes das filas de consumo e o resultado do teste de `x-death` (ou a troca para `x-attempt`).
  - ADR-009: a réplica de atividade guarda o estado completo do evento, não só capacidade, preço e janela.
  - ADR-012: sem mudança (nenhuma biblioteca nova).
- **Diagrama C4**: conferir Gateway → Inscrições e Inscrições ↔ RabbitMQ (já presentes). Sem mudança esperada.
- **CLAUDE.md e README**: S2 implementada, módulo `registrations/`, `scripts/s2-smoke.sh`, `REGISTRATIONS_PORT` e a fila de inspeção de `registrations.events`.
- **Contratos da S1** (`specs/002-.../contracts/README.md`): sem mudança; a nota de que `organization.member-removed.v1` ficava para a S2 passa a ser cumprida.

## Riscos

- **`x-death` em mensagem republicada:** não confirmei que o RabbitMQ preserva e incrementa o cabeçalho quando o cliente republica a mensagem. O teste da mensagem venenosa decide; o fallback é um cabeçalho próprio e uma emenda de uma linha no ADR-003 (research R7).
- **Precedência das rotas do Gateway:** a ordem de declaração não está confirmada na documentação lida; o `RoutingIT` prova, e a propriedade `order` é o remédio (research R2).
- **Dockerfiles existentes:** o POM pai listando `registrations` quebra o build das imagens `core` e `gateway` se elas não copiarem `registrations/pom.xml`; e copiar um arquivo que ainda não existe também quebra. Por isso o módulo, a linha no POM pai e a mudança nos dois Dockerfiles entram na mesma tarefa (T001).
- **Memória do Docker:** `./mvnw verify` com o Compose no ar falhou em 2026-11-02 (Keycloak do Testcontainers sem ficar pronto em 120 s, Docker com cerca de 3 GB). A suposição de causa não foi confirmada; o quickstart manda derrubar o Compose antes dos testes.
- **Eventos sem consumidor:** até S6 e S10, `registrations.events` não tem fila ligada, e o Núcleo continua com `event.published.v1` sem fila. As linhas ficam pendentes com ERROR a cada ciclo. Com a correção da FR-020a (T051, T052, research R6) elas não travam as linhas seguintes. Marcado `ponytail:` (backoff por linha se o ruído atrapalhar).
- **Correção no código da S1:** a FR-020a muda `core/.../outbox/OutboxPublisher.java` e o texto do ADR-006. É a única mudança de comportamento do Núcleo nesta spec; os testes `OutboxPublisherFailureIT` do Núcleo cobrem a regressão (T051).
- **Divergência do PRD sobre o T27:** o PRD §12.1 e a matriz colocam o T27 só na S3, mas o ADR-007 exige o clamp no consumidor da S2. Resolvida na documentação deste PR.
- **Linha quente por atividade:** sob carga alta, as reservas se serializam em `activity_capacity`. É o custo conhecido do ADR-007 (`ponytail:` no código).

- **Riscos de segurança aceitos:** a subseção "Riscos aceitos do protótipo" de `spec.md` (Assumptions) reúne o `aud` não verificado, a credencial única do RabbitMQ, o dono do banco rodando migrações, o HTTP interno sem TLS, a ausência de limite de taxa e de corpo, a falta de retenção e a cadeia de suprimentos limitada ao `check-secrets.sh`. Cada item tem o motivo escrito lá.

## Complexity Tracking

Nenhuma violação da constituição a justificar.
