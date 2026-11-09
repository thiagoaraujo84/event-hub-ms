# Quickstart: validar a S3

Mesmos pré-requisitos da S2 ([quickstart da S2](../003-free-registration-atomic/quickstart.md)): Docker com Compose v2 e memória livre, `curl`, `jq` e JDK 25 só para os testes fora do Docker.

## 1. Subir do zero

```bash
cp .env.example .env
docker compose down -v
docker compose up -d --build --wait
```

Resultado esperado: os sete contêineres saudáveis. Conferir as migrações de Inscrições:

```bash
docker compose exec postgres psql -U registrations -d registrations -c \
  "select installed_rank, version, description, success from flyway_schema_history order by installed_rank"
```

Resultado esperado: `V1` (`schema`), `V2` (`outbox next attempt`) e `V3` (`waitlist`), todas com `success = t`.

## 2. Filas de inspeção

As mesmas do passo 2 do quickstart da S2 (`debug.core-events` e `debug.registrations-events`). Para ler as mensagens de Inscrições sem consumi-las:

```bash
source .env
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H 'content-type: application/json' \
  localhost:15672/api/queues/%2F/debug.registrations-events/get \
  -d '{"count":20,"ackmode":"ack_requeue_true","encoding":"auto"}' | jq '.[].payload | fromjson | {type, aggregateVersion, payload}'
```

## 3. Roteiro pela API

O script `scripts/s3-smoke.sh` reaproveita os participantes do `s2-smoke.sh` (mais um, pela Admin API do Keycloak) e executa o roteiro abaixo, verificando cada código HTTP:

1. Como `organizer@`: criar e publicar um evento e uma atividade gratuita de capacidade 2, com `waitlistEnabled` e a janela aberta agora, e outra, de capacidade 1, sem `waitlistEnabled`. Esperar a réplica (até 30 s).
2. Participantes P1 e P2 se inscrevem na primeira atividade → 201 `CONFIRMED`; `reserved = 2`.
3. P3 e P4 se inscrevem → 201 `WAITLISTED`, nessa ordem; `reserved` continua 2 (T18, entrada na fila). `registration.created.v1` com `status` `WAITLISTED` e sem `registration.confirmed.v1`.
4. P3 repete o `POST` com a mesma chave → 201, mesma inscrição, `WAITLISTED`. P3 com outra chave → 409 `already-registered`.
5. Na atividade sem fila (capacidade 1), o segundo participante se inscreve depois do primeiro → 409 `activity-full`.
6. P1 cancela (`POST /api/registrations/{id}/cancel`) → 200 `CANCELLED`. `GET` da inscrição de P3 → `CONFIRMED` (promovido); a de P4 continua `WAITLISTED`; `reserved = 2` (T18). Em `debug.registrations-events`: `registration.cancelled.v1` (`PARTICIPANT_REQUEST`), depois `registration.promoted.v1` e `registration.confirmed.v1` de P3, com versões consecutivas.
7. P1 repete o cancelamento → 200, sem novo evento. O organizador (token de outro papel) tentando cancelar a inscrição de P2 → 403; outro participante, 404. Sem token → 401.
8. P4 (na fila) cancela → 200 `CANCELLED`; `reserved` continua 2; nenhuma promoção.
9. A atividade está lotada de novo (P2 e P3 `CONFIRMED`). P5 se inscreve → 201 `WAITLISTED`. `organizer@` aumenta a capacidade de 2 para 3 → em até 30 s P5 passa a `CONFIRMED`, `reserved = 3` (T27, aumento).
10. Atividade que já começou: o script cria uma atividade com início em ~30 s e inscrição aberta, inscreve alguém e espera passar do início: o cancelamento recebe 422 `cancellation-closed` (cobertura completa por teste com relógio fixo; aqui só a prova de ponta a ponta).
11. Chamar Inscrições direto, sem Gateway, com `X-User-Id` forjado e sem token → 401 (FR-023 da S2).

A concorrência da fila (criações e cancelamentos em paralelo), a idempotência paralela do cancelamento e o invariante "fila não vazia implica sem vaga" são provados pelos testes de integração, com carga que o roteiro manual não reproduz.

## 4. Correlação e logs (RQ06)

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  -H 'X-Correlation-Id: 33333333-3333-4333-8333-333333333333' \
  localhost:8080/api/registrations/$RID/cancel >/dev/null
docker compose logs gateway registrations | grep 33333333-3333-4333-8333-333333333333
```

Resultado esperado: linhas JSON do Gateway e de Inscrições com esse `correlationId`; as de Inscrições trazem o `registrationId` do cancelado e, se houve promoção, o do promovido. As mensagens `registration.cancelled.v1`, `registration.promoted.v1` e `registration.confirmed.v1` em `debug.registrations-events` trazem o mesmo `correlationId`.

## 5. Testes automatizados

```bash
docker compose down
./mvnw verify
scripts/check-secrets.sh
```

Resultado esperado:
- Passam o T18 (cancelar com fila e promoção FIFO), o T27 (aumento promove; a redução da S2 continua), a concorrência de fila, a idempotência do cancelamento, a segurança do cancelamento (T11, T12), a outbox dos eventos novos (T15, T29) e as validações de contrato (eventos e OpenAPI 0.2.0).
- `check-secrets.sh` termina com zero ocorrências.

## Resultado da verificação (2026-11-04)

- `docker compose down -v && docker compose up -d --build --wait` do zero: os sete contêineres ficam saudáveis.
- `flyway_schema_history` de `registrations`: `V1` (`schema`), `V2` (`outbox next attempt`) e `V3` (`waitlist`), todas com `success = t`.
- `scripts/s2-smoke.sh` (regressão): todas as verificações ok.
- `scripts/s3-smoke.sh`: 42 verificações, todas ok, inclusive a promoção por cancelamento (eventos de P3 em `debug.registrations-events`: `created` 1, `promoted` 2, `confirmed` 3), o aumento de capacidade promovendo em até 30 s e o 422 `cancellation-closed` de ponta a ponta.
- `scripts/check-secrets.sh`: 51 commits varridos, nenhuma ocorrência no histórico nem nos logs do Compose.
- `./mvnw verify` com o Compose derrubado: gateway 12 testes, core 96 e registrations 146, sem falhas.
- O Docker local (cerca de 3 GB de RAM e 7,2 GB de disco) fez o Keycloak dos testes estourar o tempo de subida em algumas rodadas e chegou a ficar sem disco; liberar o cache de build resolveu o disco. Não é defeito do código, mas é o primeiro suspeito quando um `*IT` falha no `static` do `IntegrationTestBase`.

Referências: [data-model.md](data-model.md), [contracts/README.md](contracts/README.md), [research.md](research.md).
