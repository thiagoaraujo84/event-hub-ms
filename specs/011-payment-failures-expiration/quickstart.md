# Quickstart: validar a S5

Mesmos pré-requisitos da S4 ([quickstart da S4](../005-paid-registration/quickstart.md)): Docker com Compose v2, `curl`, `jq` e JDK 25 para os testes fora do Docker. Nenhuma chamada ao Asaas real.

## 1. Testes automatizados

```bash
docker compose down        # libera memória para os Testcontainers
./mvnw verify
```

Resultado esperado: tudo verde. Os ITs da S5 provam, com PostgreSQL, RabbitMQ e Keycloak reais, o stub por HTTP e relógio controlado:

| Teste | Onde | O que prova |
|---|---|---|
| T07 | Inscrições | job expira `PENDING_PAYMENT` vencida, libera a vaga, promove, grava `registration.expired.v1`; não expira o que mudou de estado; execuções sobrepostas expiram uma vez |
| T06 | Pagamentos e Inscrições | recusa e vencimento pelo webhook (com consulta e remoção no stub) → `payment.rejected.v1` → `PAYMENT_REJECTED` e vaga liberada; cobrança paga no stub → `NOT_APPLIED` |
| T17 | Pagamentos | stub com 5xx/tempo esgotado e recuperação → uma cobrança; falha em todas as tentativas → `FAILED` + `PROVIDER_UNAVAILABLE`, nada na DLQ; Keycloak fora → mesmo regime; cadastro sem CPF e 400 do stub em `/customers` → `PROFILE_INCOMPLETE` sem retry |
| T22 | Inscrições e Pagamentos | `expiresAt = registrationClosesAt` perto do fechamento; `dueDate` em São Paulo às 22h30 (teste da S4, marcado como T22); 422 de inscrição paga depois do fechamento |
| T23 | Pagamentos e Inscrições | aprovação depois de `CANCELLED`, `REJECTED` e `EXPIRED` → `APPROVED` + `late_payment_recorded`; Inscrições não confirma (`late_payment_ignored`) |
| T31 | Pagamentos | `registration.expired.v1` em `PENDING_CREATION` e antes do `payment.requested.v1` → `CANCELLED`, nenhuma cobrança |
| T32 | ambos | logs do job, do webhook e dos consumos com o `correlationId` do pedido (e o da causa, na promovida) |
| T08 estendido | Inscrições | expiração, aprovação, recusa, cancelamento e inscrições concorrentes: ocupação = `PENDING_PAYMENT` + `CONFIRMED` ≤ capacidade |

Contratos: os testes validam `registration.expired.v1` e `payment.rejected.v1` contra `contracts/events/` e a consulta do pagamento contra `payments.openapi.yaml` v0.2.0 (detalhes em [contracts/README.md](contracts/README.md)).

## 2. Subir o Compose

```bash
cp .env.example .env       # se ainda não existe
docker compose up -d --build --wait
docker compose exec postgres psql -U registrations -d registrations -c \
  "select version, description, success from flyway_schema_history order by installed_rank"
docker compose exec postgres psql -U payments -d payments -c \
  "select version, description, success from flyway_schema_history order by installed_rank"
```

Resultado esperado: `V5` (`expiration`) em `registrations` e `V2` (`failures`) em `payments`, com `success = t`. Não precisa de `down -v` vindo da S4: nenhuma fila muda de argumento, só ganha ligação.

## 3. Roteiro pela API

`scripts/s5-smoke.sh` roda antes `scripts/s4-smoke.sh` (que roda as regressões da S2 e da S3), porque o passo 3 abaixo reinicia o stub, que perde o estado em memória; depois executa, com as filas de inspeção criadas pelo roteiro da S4:

1. **Expiração (T07, T31, T32):** atividade paga com `registrationClosesAt` cerca de 70 s à frente, capacidade 1 com fila. A se inscreve com `X-Correlation-Id` fixo → `PENDING_PAYMENT` com `expiresAt = registrationClosesAt`; B entra na fila. Esperar `CHARGE_CREATED`. Em até 60 s depois do prazo: A `EXPIRED`, `reserved = 0`, B continua `WAITLISTED` (janela fechada, paga), `registration.expired.v1` em `debug.registrations-events`, pagamento `CANCELLED` e cobrança removida no stub; cancelar A responde 409 (`registration-not-cancellable`); `docker compose logs registrations payments` mostra o `correlationId` na expiração e no cancelamento da cobrança.
2. **Recusa e vencimento (T06):** C se inscreve em outra atividade paga; com `CHARGE_CREATED`, `POST /__stub/payments/{id}/events/PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` → em até 30 s pagamento `REJECTED` com `reason = REFUSED` e sem link, inscrição `PAYMENT_REJECTED`, vaga de volta, cobrança removida. Com D e `PAYMENT_OVERDUE` → `EXPIRED`/`EXPIRED`.
3. **Provedor fora (T17):** `docker compose stop asaas-stub`; E se inscreve → `PENDING_PAYMENT`; em até 3 min (tentativas de 5 s, 30 s e 2 min) pagamento `FAILED` com `reason = PROVIDER_UNAVAILABLE`, inscrição `PAYMENT_REJECTED`, vaga liberada, `payments.registrations.dlq` vazia. `docker compose start asaas-stub` no fim.

Ao religar o stub, o roteiro apaga `asaas_customer` no banco de Pagamentos: o stub perdeu os clientes em memória e, sem isso, Pagamentos reaproveitaria os do banco e a rodada seguinte não os acharia no stub. Vindo de um `.env` apontado ao Sandbox, apague a tabela antes da primeira rodada (os ids do Sandbox não existem no stub).

A aprovação tardia não entra no roteiro: o stub, como o Asaas, não deixa pagar uma cobrança removida. Ela fica provada nos testes de integração (`WebhookLateApprovalIT`, `PaymentApprovalIT`), com o estado da cobrança ajustado no stub.

A recuperação antes do fim das tentativas, o Keycloak fora, o cadastro incompleto, a corrida entre os desfechos, a remoção recusada de cobrança paga e o prazo em São Paulo ficam nos testes de integração, com relógio e stub controlados.

## 4. Segredos e dados pessoais

```bash
scripts/check-secrets.sh
```

Resultado esperado: sem ocorrência, inclusive nos logs gerados pelos caminhos de falha (T21).

## 5. Evidências da validação final (T056)

Execução de 2026-11-17, sobre o commit `5d07210`, com `ASAAS_BASE_URL` apontando para o stub.

| Verificação | Resultado |
|---|---|
| `docker compose down && ./mvnw verify` | `BUILD SUCCESS` em 6 min 59 s; common, gateway, core, registrations, asaas-stub e payments verdes; 433 testes nas linhas "Tests run" dos módulos, sem falha nem erro |
| `docker compose up -d --build --wait` | 11 serviços saudáveis (o Nginx não tem healthcheck) |
| `scripts/s5-smoke.sh` (roda antes o da S4, com os da S2 e da S3) | 182 verificações `ok`, 0 `FALHA`, `S5 OK`, saída 0 |
| `scripts/check-secrets.sh` | gitleaks sem vazamento no histórico (108 commits) nem nos arquivos; logs do Compose: nenhuma ocorrência |

Limites:

- Os logs `charge_already_paid`, `webhook_not_applied`, `late_payment_recorded` e `payment_rejected_ignored` não apareceram nos logs do Compose durante o smoke (0 ocorrências); esses caminhos ficam provados pelos testes de integração, e o `check-secrets.sh` não os viu em contêiner.
- O smoke usa o stub: a recusa de cartão e o comportamento real do Asaas ficam para a demonstração com o Sandbox (PRD §16.3).
- O log de acesso do Nginx passou a registrar o caminho sem a query string (`infra/nginx/default.conf`): as consultas do smoke ao admin do Keycloak levavam o e-mail de teste na URL e o `check-secrets.sh` as apontava.
