# Quickstart: validar a S2

## Pré-requisitos

- Docker com Compose v2 e memória livre: o `./mvnw verify` sobe PostgreSQL, RabbitMQ e Keycloak em contêiner, e o Keycloak não fica pronto a tempo se o Compose do projeto estiver no ar ao mesmo tempo (observado com 3 GB de RAM no Docker). Rode `docker compose down` (sem `-v`) antes dos testes.
- `curl` e `jq`.
- JDK 25 só para rodar os testes fora do Docker. O Maven Wrapper dispensa instalar o Maven.

## 1. Subir do zero (T14)

```bash
cp .env.example .env
docker compose down -v          # garante bancos e realm limpos
docker compose up -d --build --wait
```

Resultado esperado: `postgres`, `rabbitmq`, `keycloak`, `core`, `registrations`, `gateway` e `nginx` ficam saudáveis. As migrações de cada serviço rodam.

Para conferir as migrações aplicadas de Inscrições:

```bash
docker compose exec postgres psql -U registrations -d registrations -c \
  "select installed_rank, version, description, success from flyway_schema_history order by installed_rank"
```

Resultado esperado: `V1` (`schema`) com `success = t`.

## 2. Filas de inspeção

A S2 liga a fila `registrations.core` à `core.events`, então os eventos do Núcleo passam a ser consumidos e deixam de ficar pendentes. Os eventos de Inscrições saem em `registrations.events`, que ainda não tem consumidor (S6 e S10); sem uma fila ligada, ficam pendentes na outbox (T29). As filas de inspeção abaixo servem só para **ler** as mensagens: o fluxo (atividade publicada no Núcleo, réplica em Inscrições, inscrição) funciona sem elas, porque uma linha não roteável fica pendente sem travar as seguintes (FR-020a). Para ler as mensagens, crie uma fila de inspeção em cada exchange:

```bash
source .env
for ex in core registrations; do
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H 'content-type: application/json' \
    localhost:15672/api/queues/%2F/debug.$ex-events -d '{"durable":false}'
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H 'content-type: application/json' \
    localhost:15672/api/bindings/%2F/e/$ex.events/q/debug.$ex-events -d '{"routing_key":"#"}'
done
```

Para ler as mensagens sem consumi-las:

```bash
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H 'content-type: application/json' \
  localhost:15672/api/queues/%2F/debug.registrations-events/get \
  -d '{"count":10,"ackmode":"ack_requeue_true","encoding":"auto"}' | jq '.[].payload | fromjson'
```

Resultado esperado: a topologia de consumo existe (`registrations.core`, `registrations.core.retry.1` a `.3` e `registrations.core.dlq`), e a fila `registrations.core` recebe as duas mensagens `organization.member-added.v1` do seed do Núcleo (o publicador do Núcleo as reenvia a cada ciclo até haver fila ligada, então elas chegam em poucos segundos depois que `registrations` sobe).

## 3. Roteiro pela API

O script `scripts/s2-smoke.sh` obtém tokens dos usuários de seed, cria mais dois participantes pela Admin API do Keycloak (o seed só tem um) e executa o roteiro abaixo, verificando cada código HTTP:

1. Sem token, `POST /api/registrations` → 401. Com token inválido → 401 (T11).
2. Como `organizer@`: criar um evento, publicá-lo e criar e publicar duas atividades gratuitas de capacidade 2, com a janela aberta agora.
3. Esperar a réplica: `GET /api/activities/{id}/availability` vira 200 em até 30 s (SC-004). Antes disso é 404.
4. Como `participant@`: `POST /api/registrations` com `Idempotency-Key` → 201 `CONFIRMED`; a disponibilidade mostra `reserved = 1` (T02).
5. Repetir com a mesma chave e a mesma atividade → 201 com a mesma inscrição; `reserved` continua 1 (T16).
6. Mesma chave com a outra atividade → 422 `idempotency-key-reuse`. Sem a chave → 400. Chave malformada → 400.
7. Nova chave para a mesma atividade → 409 `already-registered`.
8. Como `organizer@` e como `admin@`: `POST /api/registrations` → 403 (T12).
9. Como o segundo participante: inscrever-se na atividade → 201 (`reserved = 2`). Como o terceiro participante, o pedido recebe 409 `activity-full` (a atividade tem capacidade 2).
10. Como `organizer@`: reduzir a capacidade da atividade para 1 → a disponibilidade passa a `capacity = 2` e `reserved = 2` em até 30 s, e `activity.capacity-conflict.v1` aparece em `debug.registrations-events` (ADR-007, T27 na parte da redução).
11. `GET /api/registrations/{id}`: o dono recebe 200; o outro participante, o organizador e o admin recebem 404. `GET /api/registrations` lista só as próprias.
12. Chamar Inscrições direto, sem passar pelo Gateway (`curl localhost:8082/api/registrations`, porta só em loopback, `REGISTRATIONS_PORT`), com `X-User-Id` forjado e sem token → 401 (FR-023).
13. Pelo Nginx, `curl $BASE/actuator/health` não retorna 200 com `status`: só `/api/` e `/auth/` são encaminhados (FR-027).

A concorrência (T08) e o retry com DLQ (`x-attempt`) são provados pelos testes de integração, com carga e relógio que o roteiro manual não reproduz.

## 4. Correlação e logs (RQ06)

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -H 'Idempotency-Key: corr-1' -H 'X-Correlation-Id: 22222222-2222-4222-8222-222222222222' \
  -d "{\"activityId\":\"$AID\"}" localhost:8080/api/registrations >/dev/null
docker compose logs gateway registrations | grep 22222222-2222-4222-8222-222222222222
```

Resultado esperado: linhas JSON do Gateway e de Inscrições com esse `correlationId`; as linhas de Inscrições trazem também o `registrationId`. As mensagens `registration.created.v1` e `registration.confirmed.v1` em `debug.registrations-events` carregam o mesmo `correlationId`.

## 5. Testes automatizados

```bash
docker compose down                 # libera memória para o Keycloak do Testcontainers
./mvnw verify                       # unidade + integração, módulos gateway, core e registrations
scripts/check-secrets.sh            # T21: gitleaks no repositório + busca nos logs do Compose
```

Resultado esperado:
- Os testes T02, T08, T11, T12, T15, T16 e T28, a redução de capacidade (T27, parte da S2), a mensagem venenosa chegando à DLQ, a atomicidade da outbox e as validações de contrato (eventos e OpenAPI) passam.
- `check-secrets.sh` termina com zero ocorrências, incluindo os logs de `registrations`.

Referências: [data-model.md](data-model.md), [contracts/README.md](contracts/README.md), [research.md](research.md).

## Resultado da verificação (2026-11-02)

- `docker compose down -v && docker compose up -d --build --wait` do zero: 958 s (cerca de 16 min), incluindo o build das três imagens Java com o Docker limitado a cerca de 3 GB de RAM; passa um pouco do limite de 15 min do T14. Com as imagens em cache e `down -v`, a pilha sobe em 49 s.
- Os sete contêineres ficam saudáveis. Só o Nginx escuta fora de loopback (`0.0.0.0:8080`); PostgreSQL, RabbitMQ, Núcleo e Inscrições só em `127.0.0.1`, e o Gateway só na rede interna (FR-028).
- `flyway_schema_history` de `registrations`: `V1` (`schema`) com `success = t`.
- `scripts/s2-smoke.sh`: 37 verificações, todas ok, repetível. A réplica da atividade chegou a Inscrições sem nenhuma fila de inspeção de `core.events` (FR-020a): o `event.published.v1` do Núcleo ficou pendente sem travar o `activity.published.v1`.
- `scripts/check-secrets.sh`: 41 commits varridos, nenhuma ocorrência no histórico nem nos logs de `core`, `gateway` e `registrations`.
- `./mvnw verify` com o Compose derrubado: gateway 11 testes, core 94 e registrations 93, sem falhas.
- Dois defeitos encontrados pelos testes e corrigidos na causa: o RabbitMQ não preserva o `x-death` numa mensagem republicada pelo cliente (o contador do retry ficava preso na segunda tentativa; passou a usar o cabeçalho `x-attempt`, ADR-003), e o corpo dos problemas HTTP saía com `"errors": null`, fora do contrato (`@JsonInclude(NON_NULL)` no `ProblemDetailHandler` de Inscrições).
