# Quickstart: validar a S1

## Pré-requisitos

- Docker com Compose v2.
- `curl` e `jq`.
- JDK 25 só para rodar os testes fora do Docker. O Maven Wrapper dispensa instalar o Maven.

## 1. Subir do zero (T14)

```bash
cp .env.example .env
docker compose down -v          # garante banco e realm limpos
docker compose up -d --build --wait
```

Resultado esperado: `postgres`, `rabbitmq`, `keycloak`, `core`, `gateway` e `nginx` ficam saudáveis. As migrações do Núcleo rodam, incluindo o seed das organizações e dos vínculos.

Para conferir quais migrações foram aplicadas:

```bash
docker compose exec postgres psql -U core -d core -c \
  "select installed_rank, version, description, success, installed_on from flyway_schema_history order by installed_rank"
```

Resultado esperado: `V1` (`schema`) e `V2` (`seed dev data`) com `success = t`.

## 2. Fila de inspeção

Na S1 ainda não há consumidores. Sem uma fila ligada, as mensagens voltam como não roteáveis e ficam pendentes na outbox (T29, research R6). Para ver os eventos chegando, crie uma fila de inspeção:

```bash
source .env
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H 'content-type: application/json' \
  localhost:15672/api/queues/%2F/debug.core-events -d '{"durable":false}'
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H 'content-type: application/json' \
  localhost:15672/api/bindings/%2F/e/core.events/q/debug.core-events -d '{"routing_key":"#"}'
```

Resultado esperado: em poucos segundos, a fila recebe as duas mensagens `organization.member-added.v1` do seed.

## 3. Roteiro pela API

O script `scripts/s1-smoke.sh` obtém tokens dos usuários de seed e executa o roteiro abaixo, verificando cada código HTTP:

1. Sem token, `GET /api/events` → 401. Com token inválido → 401 (T11).
2. Como `organizer@`: `GET /api/me/organizations` → só "Organização Demo".
3. Como `organizer@`: criar evento → 201 `DRAFT`. Como `participant@`, o mesmo evento → 404, e ele não aparece em `GET /api/events`.
4. Publicar o evento → 200 `PUBLISHED`. Publicar de novo → 200, sem nova mensagem. `event.published.v1` aparece na fila de inspeção.
5. Criar atividade com `registrationClosesAt` depois de `startsAt` → 400, com erro no campo.
6. Criar uma atividade gratuita válida e publicá-la → `activity.published.v1` com o estado completo.
7. Alterar a capacidade → `activity.updated.v1` com `aggregateVersion` maior.
8. Repetir a criação de um evento com a mesma `Idempotency-Key` e o mesmo corpo → 201 com a mesma resposta e um único evento na listagem; mesma chave com corpo diferente → 422.
9. Como `participant@`, criar evento → 403. Como `organizer2@`, publicar ou alterar a atividade da Demo → 403 (T12).
10. Chamar o Núcleo direto, sem passar pelo Gateway (`curl localhost:8081/api/events`, porta só em loopback, `CORE_PORT`), com `X-User-Id` forjado e sem token → 401 (FR-016).

A trava de edição depois de `registrationOpensAt` (409) é validada pelos testes de integração com relógio controlado, não pelo roteiro.

O roteiro cobre também 404 (e não 403) para `organizer2@`, `participant@` e `admin@` tentando publicar ou alterar um rascunho da Demo, e 403 para os três quando o recurso já está publicado. Também cobre `participant@` criando atividade em evento `DRAFT` da Demo → 404 e `organizer2@` criando evento na Demo → 403.

Para obter tokens, o script usa um cliente de teste criado pela Admin API do Keycloak. O realm versionado não é alterado.

## 4. Correlação e logs (RQ06)

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'X-Correlation-Id: 11111111-1111-4111-8111-111111111111' \
  localhost:8080/api/events >/dev/null
docker compose logs gateway core | grep 11111111-1111-4111-8111-111111111111
```

Resultado esperado: linhas JSON do Gateway e do Núcleo com esse `correlationId`. Nas operações de escrita, o mesmo valor aparece no campo `correlationId` da mensagem publicada.

## 5. Testes automatizados

```bash
./mvnw verify            # unidade + integração (Testcontainers: PostgreSQL, RabbitMQ, Keycloak)
scripts/check-secrets.sh # T21: gitleaks no repositório + busca nos logs do Compose
```

Resultado esperado:
- Os testes T11, T12, T15 e T29, a atomicidade da outbox, a publicação concorrente e as validações de contrato (eventos e OpenAPI) passam.
- `check-secrets.sh` termina com zero ocorrências.

Referências: [data-model.md](data-model.md), [contracts/README.md](contracts/README.md).

## Resultado da verificação (2026-10-31)

- `docker compose down -v && docker compose up -d --build --wait` do zero: 7 min 14 s na primeira execução, com download de imagens e build das duas imagens Java (limite de 15 min, T14/SC-006). Sem cache de build e com o healthcheck correto, a subida leva cerca de 30 s.
- `scripts/s1-smoke.sh`: todos os passos 1 a 10 e o `correlationId` ponta a ponta passaram, em 6,6 s no total (SC-001: passos 3, 4 e 6 muito abaixo de 2 min).
- `scripts/check-secrets.sh`: nenhuma ocorrência. O gitleaks detecta um token plantado e o script falha com `.env` versionado.
