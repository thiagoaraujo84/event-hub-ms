# Quickstart: validar a S4

Mesmos pré-requisitos da S2 ([quickstart da S2](../003-free-registration-atomic/quickstart.md)): Docker com Compose v2 e memória livre, `curl`, `jq` e JDK 25 só para os testes fora do Docker. Nenhuma chamada ao Asaas real: o `.env.example` aponta `ASAAS_BASE_URL` para o stub (`asaas-stub`, research R12).

## 1. Subir do zero

```bash
cp .env.example .env
docker compose down -v
docker compose up -d --build --wait
```

O `down -v` é obrigatório vindo da S3: a S4 muda os argumentos das filas de retry de Inscrições (o dead-letter passa pela exchange própria `registrations.core.retry`) e cria os usuários do broker por serviço; filas duráveis com os argumentos antigos fariam o serviço falhar ao declará-las.

Resultado esperado: nove contêineres saudáveis (os sete da S3, mais `payments` e `asaas-stub`) e o `rabbitmq-init` concluído com código 0 (usuários do broker por serviço, research R17); em `localhost:15672`, os usuários `core`, `registrations` e `payments`, cada um conectado só pelo próprio serviço. Conferir as migrações:

```bash
docker compose exec postgres psql -U registrations -d registrations -c \
  "select installed_rank, version, description, success from flyway_schema_history order by installed_rank"
docker compose exec postgres psql -U payments -d payments -c \
  "select installed_rank, version, description, success from flyway_schema_history order by installed_rank"
```

Resultado esperado: em `registrations`, `V1` a `V3` da S3 e `V4` (`paid registration`); em `payments`, `V1` (`schema`); todas com `success = t`.

## 2. Filas de inspeção

As da S2 (`debug.core-events`, `debug.registrations-events`) e uma nova para Pagamentos, só para **ler** as mensagens:

```bash
source .env
for ex in core registrations payments; do
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H 'content-type: application/json' \
    localhost:15672/api/queues/%2F/debug.$ex-events -d '{"durable":false}'
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H 'content-type: application/json' \
    localhost:15672/api/bindings/%2F/e/$ex.events/q/debug.$ex-events -d '{"routing_key":"#"}'
done
```

Leitura sem consumir: o comando do passo 2 da S3, trocando a fila.

## 3. Roteiro pela API

`scripts/s4-smoke.sh` executa o roteiro, verificando cada código HTTP e estado:

1. Como `organizer@`: criar e publicar um evento e três atividades pagas (preço `50.00`), com a janela aberta agora: A (capacidade 5), B (capacidade 1, com `waitlistEnabled`) e C (capacidade 1, sem fila). Esperar a réplica (até 30 s).
2. P1 se inscreve em A com `X-Correlation-Id: 44444444-4444-4444-8444-444444444444` → 201 `PENDING_PAYMENT` com `expiresAt` ≈ agora + 15 min; disponibilidade `reserved = 1`. Em `debug.registrations-events`: `registration.created.v1` (`PENDING_PAYMENT`) e `payment.requested.v1` (`amount` `50.00`), nenhum `registration.confirmed.v1`.
3. `GET /api/registrations/{id}/payment` como P1, repetido até 30 s → primeiro 404 ou `PENDING_CREATION` sem `invoiceUrl`, depois `CHARGE_CREATED` com `invoiceUrl`. A inscrição continua `PENDING_PAYMENT` (T03). `GET /__stub/state` do stub: um cliente com `externalReference` = id de P1 e uma cobrança com `externalReference` = id da inscrição, `billingType` `UNDEFINED` e `dueDate` = data de `expiresAt` em São Paulo.
4. Como P2: `GET` do pagamento de P1 → 404. Como `organizer@` → 403. Sem token → 401.
5. Webhook pelo Nginx/Gateway: sem `asaas-access-token` → 401; com token errado → 401; nada muda.
6. `POST /__stub/payments/{asaasId}/pay` no stub → ele envia `PAYMENT_CONFIRMED` a `http://nginx/api/webhooks/asaas` com o token. Em até 30 s: pagamento `APPROVED`, inscrição `CONFIRMED`, `reserved` continua 1 (T04). `payment.approved.v1` em `debug.payments-events`, `registration.confirmed.v1` em `debug.registrations-events`.
7. Reenviar o mesmo evento do webhook (mesmo `id`, `curl` direto) → 200, sem segundo `payment.approved.v1`; um evento de tipo `PAYMENT_OVERDUE` → 200, nada muda (T05).
8. P1 se inscreve em outra atividade paga (A2, criada no passo 1) → `GET /__stub/state`: ainda um cliente para P1, duas cobranças (T26).
9. P3 se inscreve em A → `PENDING_PAYMENT`; espera `CHARGE_CREATED`; cancela → 200 `CANCELLED`, `reserved` cai em 1; em até 30 s o pagamento fica `CANCELLED` e a cobrança aparece como removida no stub.
10. Fila paga: P4 ocupa B (`PENDING_PAYMENT`); P5 entra na fila (201 `WAITLISTED`, sem `payment.requested.v1`); P4 cancela → P5 passa a `PENDING_PAYMENT` com `expiresAt` novo; `registration.promoted.v1` (`PENDING_PAYMENT`) e `payment.requested.v1` de P5, sem `registration.confirmed.v1`.
11. C lotada sem fila → 409 `activity-full`; P1 repetindo o `POST` do passo 2 com a mesma chave → 201, mesma inscrição, agora `CONFIRMED`.
12. Chamar Pagamentos direto (`localhost:${PAYMENTS_PORT}`), sem token e com `X-User-Id` forjado → 401.

O cancelamento antes do pedido de cobrança, a corrida entre criação e cancelamento, a aprovação simultânea ao cancelamento, a promoção com a janela fechada, as falhas do provedor e do Keycloak e a concorrência são provados pelos testes de integração, com o relógio e o stub controlados.

## 4. Correlação, logs e dados pessoais (RQ06, RQ07, T26)

```bash
docker compose logs gateway registrations payments | grep 44444444-4444-4444-8444-444444444444
```

Resultado esperado: linhas JSON dos três serviços com esse `correlationId`, inclusive as do webhook em Pagamentos; `payment.requested.v1`, `payment.approved.v1` e `registration.confirmed.v1` da inscrição de P1 trazem o mesmo `correlationId`.

Dados pessoais (os do usuário de smoke P1, criado com nome `S Smoke`, CPF `52998224725` e endereço `Rua A`):

```bash
docker compose exec postgres pg_dump -U payments payments | grep -Ei '52998224725|Rua A|Smoke|@eventhub' || echo "nenhum"
docker compose logs | grep -Ei '52998224725|Rua A' || echo "nenhum"
```

Resultado esperado: `nenhum` nos dois; as filas de inspeção também não têm esses valores.

## 5. Testes automatizados

```bash
docker compose down
./mvnw verify
scripts/check-secrets.sh
```

Resultado esperado:
- Passam T03, T04, T05 e T26, a promoção paga e a exceção da janela fechada, a aprovação concorrente ao cancelamento, o cancelamento em Pagamentos (inclusive antes do pedido e durante a criação), os transversais T11, T12, T15 e T21 tocados pela S4 e as validações de contrato (eventos novos, OpenAPI de Inscrições 0.3.0 e de Pagamentos 0.1.0). As regressões da S2 e da S3 continuam passando.
- `check-secrets.sh` termina com zero ocorrências, inclusive para `ASAAS_API_KEY`, `ASAAS_WEBHOOK_TOKEN` e `PAYMENTS_CLIENT_SECRET`.

## 6. Demonstração com o Asaas Sandbox (manual, fora dos testes)

No `.env`: `ASAAS_BASE_URL=https://api-sandbox.asaas.com/v3`, `ASAAS_API_KEY` da conta Sandbox e `ASAAS_WEBHOOK_TOKEN` igual ao configurado no webhook do Sandbox, que aponta para um túnel público até `/api/webhooks/asaas` (PRD §16.3). Pagamentos recusa subir com a URL de produção (`api.asaas.com`).

Referências: [data-model.md](data-model.md), [contracts/README.md](contracts/README.md), [research.md](research.md).

## Resultados (2026-11-13)

- `./mvnw clean verify` (Compose derrubado): 362 testes, 0 falhas — `common` 5, `asaas-stub` 7, `gateway` 15, `core` 96, `registrations` 166, `payments` 73.
- `docker compose up -d --build --wait` com o `.env.example` (projeto separado, volumes novos): nove contêineres saudáveis e `rabbitmq-init` com código 0.
- Migrações: `registrations` V1 a V4 (`paid registration`) e `payments` V1 (`schema`), todas `success = t`.
- `scripts/s4-smoke.sh`: os 13 passos da S4 e as regressões `s2-smoke.sh` e `s3-smoke.sh` passaram (145 verificações, "TUDO OK").
- `scripts/check-secrets.sh`: gitleaks sem vazamentos no histórico e nenhuma ocorrência de dado pessoal ou segredo nos logs do Compose.
- Convergência (T084–T090): `s4-smoke.sh` passou a conferir o `dueDate` em São Paulo (146 verificações, "TUDO OK"); `payments` com 75 testes (broker fora durante a aprovação e Keycloak travado, agora com timeouts no token e na Admin API); `asaas-stub` com 8 (identificadores únicos entre reinícios).
- O `s2-smoke.sh` deixou de tratar qualquer 200 em `/actuator/health` como vazamento: desde a S12, rotas desconhecidas caem no app web (HTML); a verificação agora é que o JSON do actuator não sai pelo Nginx.
