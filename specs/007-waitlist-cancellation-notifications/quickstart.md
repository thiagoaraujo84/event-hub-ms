# Validação do segundo incremento S6

## Preparação

Este incremento usa o código do PR #27, já na `develop`, como base; num broker que
já tinha a S6 antes do merge com a S4, recrie as filas de retry conforme o quickstart da spec 006. A branch é
`feature/007-waitlist-cancellation-notifications`. Os contratos `created`,
`cancelled` e `confirmed` são os JSON Schemas já publicados em `contracts/events/`.

Na pasta `notifications`, com as dependências de desenvolvimento instaladas:

```sh
uv run --frozen pytest --integration -q --tb=short
uv run --frozen ruff check .
uv run --frozen ruff format --check .
```

Os testes integrados iniciam contêineres próprios de PostgreSQL, RabbitMQ e
Keycloak. O teste `test_notices_integration.py` usa PostgreSQL e RabbitMQ reais
e controla somente a resolução do destinatário para provocar falhas. O aceite
abaixo usa também o Keycloak real e o produtor Java real.

## Aceite Java–Python

Na raiz do projeto, com `.env` local já configurado e espaço livre conferido:

```sh
docker compose build notifications
docker compose up -d --no-build --wait postgres rabbitmq keycloak core registrations gateway notifications
uv run --project notifications --frozen python scripts/s6-contract-check.py --notices
bash scripts/s6-smoke.sh
bash scripts/check-secrets.sh
```

O roteiro cria um evento, uma atividade gratuita com capacidade 1 e lista de
espera habilitada, uma inscrição confirmada e um participante fictício na fila.
Aguarda o aviso de espera, cancela a inscrição confirmada e verifica o aviso de
cancelamento e a confirmação da inscrição promovida. Uma fila temporária de
inspeção captura as cinco mensagens `created`/`cancelled`/`confirmed` produzidas
pelo Java e as valida nos schemas originais. O consumidor continua independente.

A consulta de entrega no smoke agora filtra também por `event_type`, pois uma
inscrição pode ter avisos de acontecimentos diferentes. Cada tipo deve ter uma
entrega e uma tentativa de sucesso. O fluxo anterior sem opções continua válido.

## Resultados em 2026-11-12

- Testes novos foram escritos antes da implementação. Os dez casos de aceitação
  dos novos eventos falharam com o consumidor anterior e passaram após a mudança.
- Suíte integrada completa, 79 testes passaram em 106,18 s. Um aviso de
  depreciação pertence ao Testcontainers RabbitMQ.
- O teste novo comprova bindings reais, ausência de entrega para created
  CONFIRMED/PENDING_PAYMENT, três tipos de aviso na mesma inscrição, duplicata de
  cancelamento, consumo fora de ordem e quatro tentativas de espera até DLQ,
  seguidas de replay com o mesmo messageId e entrega concluída.
- Build da imagem de Notificações concluído usando o cache instalado.
- Aceite `--notices` passou. Cinco mensagens Java validadas no JSON Schema,
  registro de espera, cancelamento e confirmação após promoção comprovados.
  Inscrição promovida da execução: `091ffcee-df51-4cce-8ae2-09e90924a03e`.
- Smoke anterior, sem opções, passou para a confirmação direta. Ruff passou
  para todos os arquivos Python do serviço e o roteiro alterado, com 29 arquivos
  formatados. `git diff --check` passou.
- Busca de segredos passou nos 58 commits, nos arquivos atuais incluindo novos
  arquivos e nos logs completos do Compose. Os sete serviços de backend estavam
  saudáveis ao concluir. O C: tinha 5,78 GB livres após as verificações.

O motivo ACTIVITY_CANCELLED é coberto pelo contrato e pelos testes de consumo.
O produtor da S7 ainda é uma dependência futura. O frontend e a suíte Java
completa não fazem parte da validação deste incremento. Os avisos continuam
simulados e representam acontecimentos, inclusive quando entregues fora de ordem.

## Operação e dados existentes

As filas de retry, a DLQ e o replay manual são os da spec 006. Ao iniciar, o
consumidor acrescenta os dois bindings à fila durável existente. Isso pode
processar eventos antigos ainda pendentes na outbox do produtor. Eventos que já
foram publicados antes de existir uma rota não são reconstruídos automaticamente.
Não há migração nova. A revisão aplicada permanece `s6_001`, e os registros de
confirmação existentes continuam válidos. Para conferir a revisão:

```sh
docker compose exec -T postgres sh -c 'PGPASSWORD="$NOTIFICATIONS_DB_PASSWORD" psql -h 127.0.0.1 -U notifications -d notifications -c "SELECT version_num FROM alembic_version"'
```

O teste usa dados fictícios novos. Recursos de demonstração permanecem no
ambiente local, assim como os dados e volumes anteriores.
