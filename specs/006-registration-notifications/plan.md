# Implementation Plan: confirmação de inscrição com aviso simulado

**Branch**: `feature/006-registration-notifications` | **Date**: 2026-11-10 | **Spec**: [spec.md](spec.md)

**Status**: primeira entrega de confirmação implementada e tarefas verificadas. Ver quickstart.md e review.md para evidências e limites; outros tipos de aviso de RF08 continuam fora do incremento.

## Fluxo e stack

Inscrições (Java) → `registrations.events` → `notifications.registrations` → consumidor Python → Keycloak → registro de entrega simulada no PostgreSQL.

Stack normativa do ADR-012: Python 3.13, FastAPI, Pydantic v2, SQLAlchemy 2, Alembic, aio-pika, uv com lockfile, pytest e Testcontainers. Não adicionar módulo Maven. Usar PostgreSQL `notifications` com usuário próprio. O canal simulado consiste no registro transacional de sucesso, sem SMTP e sem efeito externo irreversível.

Para HTTP assíncrono e PostgreSQL, a implementação precisará escolher e fixar dependências auxiliares (proposta: `httpx` e `psycopg` 3). A validação executável dos schemas propõe `jsonschema` em testes. Justificar e registrar essas escolhas antes da instalação; conferir APIs nas documentações oficiais durante a implementação, sem declarar versões verificadas por este plano.

## Estrutura prevista

```text
notifications/                       # criar junto com o primeiro código
  pyproject.toml, uv.lock, Dockerfile
  src/eventhub_notifications/
    app.py                           # FastAPI, lifespan e saúde
    server.py                        # logging JSON antes de iniciar Uvicorn
    config.py                        # ambiente e limites
    db.py, models.py                 # engine, sessões e tabelas
    schemas.py                       # envelope e confirmação (extra=ignore)
    keycloak.py                      # client credentials e resolução de e-mail
    delivery.py                      # regras e persistência do canal simulado
    messaging.py                     # topologia, consumo, confirms e retry
    logging_config.py                # JSON e contexto por mensagem
  alembic/                           # migrações incrementais
  tests/                             # unidade, integração e contrato
contracts/http/notifications.openapi.yaml
scripts/s6-smoke.sh
scripts/s6-recovery-check.py          # T09/T10/T24 na stack real
```

Separar módulos por responsabilidade sem introduzir framework de mensagens adicional. Um processo Uvicorn com um worker inicia o consumidor no lifespan; ao encerrar, cancela o consumo e fecha conexões, deixando trabalho sem ACK para reentrega. Mais réplicas são possíveis, sem depender de um único consumidor para deduplicação.

## RabbitMQ

| Objeto | Definição |
|---|---|
| Exchange de origem | `registrations.events`, topic, durável, criada pelo provisionamento do broker (`infra/rabbitmq/provision.sh`); o serviço só liga a fila a ela |
| Usuário do broker | `notifications`, só com `configure`/`write` em `notifications.*` e `read` em `notifications.*` e `registrations.events` (FR-034 da S4) |
| Exchange de retry | `notifications.registrations.retry`, direta, durável; a chave é o nome da fila de destino |
| Fila principal | `notifications.registrations`, durável |
| Binding | Somente `registration.confirmed.v1` |
| Retry 1, 2, 3 | `notifications.registrations.retry.1` a `.3`, duráveis; TTL 5000, 30000 e 120000 ms |
| Retorno do retry | Dead-letter pela `notifications.registrations.retry`, routing key `notifications.registrations` (a fila principal fica ligada a ela pelo próprio nome) |
| DLQ | `notifications.registrations.dlq`, durável, sem consumo automático |

Declarar ao iniciar as filas, a exchange de retry e as ligações; nunca a exchange de origem. Mensagens republicadas são persistentes, conservam corpo, identificadores e propriedades pertinentes e incrementam `x-attempt` (ausente = 0). Prefetch inicial 10, configurável. Não aplicar TTL à fila principal ou à DLQ.

Republicar pela `notifications.registrations.retry` com destino ao nome da fila (nunca pela exchange padrão, à qual o usuário do serviço não tem acesso), mandatory e publisher confirms; ACK da original somente após ACK de publicação sem return. Nack, return, timeout ou desconexão não concluem a transferência. Interromper temporariamente o consumo/reconectar com espera limitada, em vez de um ciclo imediato de nack/requeue. A espera operacional começa em 1 s e cresce até 30 s; não substitui o retry de negócio.

Retry de negócio: tentativa inicial com `x-attempt=0`; falha → retry 1; falha com 1 → retry 2; falha com 2 → retry 3; falha com 3 → DLQ. Contador inválido/negativo, routing key/type incompatíveis, `aggregateId` diferente de `payload.registrationId` ou `messageId` do envelope diferente da propriedade AMQP são erro de contrato e seguem para DLQ após confirmação. JSON inválido também vai diretamente para DLQ; esse desvio usa o mesmo protocolo seguro de publicação/ACK. Não salvar o corpo malformado no banco ou em logs.

**Atualização da topologia (merge com a S4):** num broker já existente, as filas `notifications.registrations.retry.*` foram criadas com dead-letter para a exchange padrão e o RabbitMQ recusa redeclará-las com os argumentos novos. Procedimento: parar Notificações, esperar as filas de retry esvaziarem (TTL máximo de 2 min), apagá-las com a credencial de administração e iniciar o serviço, que as recria; a fila principal e a DLQ não mudam de argumentos e são preservadas.

Persistência e AMQP não têm transação distribuída. Queda entre republicação e ACK pode duplicar mensagens e tentativas; isso é aceito e coberto por deduplicação. O limite de três retries vale para a cadeia de retry de negócio, não para reentregas por falha de infraestrutura. A topologia TTL segue o ADR-003 e não promete durabilidade de produção contra todas as falhas do broker durante dead-lettering.

## Transações, concorrência e quedas

1. Validar a mensagem. Consultar `processed_events`; se concluída, ACK sem consultar Keycloak.
2. Em transação curta, criar a entrega pendente com `ON CONFLICT DO NOTHING` e inserir tentativa `STARTED`; commit antes da chamada HTTP. Reconsultar conclusão quando necessário.
3. Resolver destinatário fora de transação de banco. Duas reentregas concorrentes podem fazer a mesma leitura no Keycloak; ela não é uma entrega externa.
4. Em sucesso, abrir transação e bloquear a linha da entrega (`FOR UPDATE`). Reconsultar `processed_events`. Se já concluída, marcar a tentativa como `DUPLICATE`; senão registrar `DELIVERED`, tentativa `SUCCEEDED` e `processed_events` atomicamente. Só então ACK.
5. Em falha, atualizar tentativa e estado sob o mesmo bloqueio; nunca rebaixar `DELIVERED`. Se outro processamento já concluiu, ACK; caso contrário, commit do histórico e transferência confirmada para retry/DLQ.
6. Se o banco falhar, não confirmar a original. Uma tentativa `STARTED` deixada por queda é evidência de interrupção; a reentrega cria outra tentativa, sem inventar resultado para a anterior.

A entrega é o registro de sucesso protegido pela transação e unicidade. Não há envio antes do commit. Queda depois do commit e antes do ACK é resolvida pela consulta de `processed_events`. Se um canal real for acrescentado, este desenho deverá ser revisto: unicidade no banco, sozinha, não impede duplicação de efeitos externos.

## Keycloak e configuração

Usar `KEYCLOAK_BASE_URL=http://keycloak:8080/auth`, realm `eventhub` e cliente `notifications-service`. Obter token por client credentials no endpoint do realm e consultar `/admin/realms/eventhub/users/{participantId}`. Usar o campo `email`, obrigatório e não vazio; não usar endereço recebido no evento. Não persistir token ou e-mail.

Timeout HTTP inicial: conexão 2 s, leitura/escrita/pool 5 s; publish confirm 5 s. Uma chamada de resolução por tentativa, sem retry HTTP ilimitado. Inicialmente obter token por tentativa para simplificar a recuperação; cache não é requisito. Erros de autenticação, usuário ausente, e-mail ausente e indisponibilidade deixam código sanitizado e seguem o orçamento de retry.

Variáveis previstas: `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `KEYCLOAK_BASE_URL`, `KEYCLOAK_REALM`, `KEYCLOAK_CLIENT_ID`, `KEYCLOAK_CLIENT_SECRET`, `CONSUMER_PREFETCH`, `RETRY_DELAYS_MS` e limites de timeout. Construir URLs com APIs estruturadas; não concatenar segredos em URLs exibidas em logs.

## Saúde e integração local

`GET /health`, interno, sem autenticação: 200 `{"status":"UP"}` se banco acessível, migrações aplicadas e consumidor conectado com topologia declarada; 503 `{"status":"DOWN"}` caso contrário. "Topologia declarada" é filas e exchange de retry declaradas e a fila ligada à `registrations.events` do provisionamento; sem essa exchange o consumidor não fica pronto e a saúde é 503. Keycloak indisponível provoca falha de entrega e retry, mas não torna o processo morto nem bloqueia o consumo. Não expor detalhes, dados de entrega ou credenciais. OpenAPI contratual ao lado dos contratos existentes; desabilitar documentação interativa e rotas HTTP extras em execução.

Adicionar `notifications` ao Compose somente na implementação: porta interna 8080, sem porta publicada, sem nova rota no Gateway ou Nginx. Nenhum serviço do caminho da inscrição deve depender da saúde de Notificações. Migrações devem concluir antes do consumo; mudanças futuras são roll-forward, sem editar migração aplicada. Dockerfile independente, imagem Python 3.13 slim e dependências fixadas no lockfile. A documentação deve distinguir construção independente de execução integrada com dependências.

## Verificação e conformidade

- T09: consumidor parado, inscrição Java confirma, recuperação entrega; cobrir fila previamente existente e ausência inicial de binding sem outras rotas.
- T10: repetição sequencial/concorrente, commit antes do ACK, queda antes do commit e reprocessamento da DLQ sem duplicação.
- T24: Keycloak real, inclusive conta sem e-mail e indisponibilidade; quatro tentativas de negócio e DLQ. Injetar falhas controladas sem depender só de mocks.
- T13: API Java real → outbox → RabbitMQ real → Python → Keycloak real → PostgreSQL real; validar mensagem pelo JSON Schema compartilhado, não apenas pelo modelo Pydantic.
- Falhas adicionais: perda de banco, publish return/nack/timeout, reinício durante transferência e contrato inválido. Verificar ausência de ACK prematuro e ausência de loop imediato.
- Saúde/OpenAPI, logs correlacionados e busca de segredos/dados pessoais. `uv sync --frozen` e execução de testes deverão ser reproduzíveis; lockfile só será gerado na implementação.

O desenho mantém banco por serviço, mensageria assíncrona, canal simulado, contratos versionados e testes antes do código de negócio. HTTP ao Keycloak é a integração expressa no ADR-004, fora do caminho crítico da inscrição. Não altera o catálogo de RF08 nem declara todos os avisos entregues. No PR de implementação, atualizar README, ADRs afetados, matriz e diagrama se necessário, preservando o status parcial de RF08.
