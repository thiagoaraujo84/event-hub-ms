# Plano de implementação dos indicadores do organizador

Preparação de 2026-11-14, sobre develop 54b127d. Backend implementado e validado
com dependências reais. Integração pública, tela e aceite completo pendentes.

## Stack e limites

Python 3.13, uv com lockfile, FastAPI/Pydantic v2, SQLAlchemy 2 e Alembic,
psycopg, aio-pika e pytest/Testcontainers conforme ADR-012. Autenticação por
PyJWT com PyJWKClient conforme ADR-004. Confirmar as APIs e as versões oficiais
na implementação antes de acrescentar dependências. Reutilizar as convenções
de Notificações, adaptando suas responsabilidades ao serviço de leitura.

O diretório reports será criado com o primeiro código da fatia. Banco reports,
usuário próprio e revisão Alembic inicial, com migrações roll-forward. O serviço
usa seu próprio banco para consultas, vínculo de organização e projeções.

## Eventos do primeiro incremento

| Exchange | Routing keys exatas | Uso |
|---|---|---|
| core.events | event.published.v1 | Identificação do evento e organização. |
| core.events | activity.published.v1, activity.updated.v1 | Atividade, evento, organização e capacidade declarada. |
| core.events | organization.member-added.v1, organization.member-removed.v1 | Autorização com versão por vínculo e tombstone. |
| registrations.events | registration.created.v1, registration.promoted.v1, registration.confirmed.v1, registration.cancelled.v1 | Estado local por inscrição. |
| registrations.events | activity.capacity-conflict.v1 | Último conflito observado, separado da versão e capacidade do Núcleo. |
| payments.events | payment.approved.v1 | Estado local por pagamento e vínculo posterior à inscrição. |

payment.requested.v1 é comando exclusivo de Pagamentos, conforme ADR-003.
As próximas routing keys serão integradas com S5, S7 e S8. Seus contratos serão
lidos da branch integrada, com testes do produtor e consumidor. Wildcards não
substituem a definição dos eventos suportados.

## Topologia e transações

Uma fila reports.events recebe os bindings das três exchanges. Retry próprio
reports.events.retry (exchange direct), filas reports.events.retry.1 a .3 com
TTL padrão 5 s, 30 s e 120 s, e reports.events.dlq. O provisionamento declara as
exchanges de origem. O usuário reports configura/publica apenas recursos
reports.*, e lê suas filas e as três exchanges necessárias para bindings.

Uma mensagem é validada, e em uma transação são feitas a deduplicação, a
atualização condicional por versão e a atualização de metadados. Inserções e
upserts concorrentes precisam preservar a maior versão. Sem FK para projeções
ainda ausentes, mensagens reordenadas são aceitas e relacionadas por consulta.
Mensagem malformada segue política documentada de DLQ sem log do corpo. Falha
transitória segue retry com confirms/mandatory antes do ACK. Fechar canal após
falha deixa a original recuperável. Testar crash antes/depois do commit e antes
do ACK, reaproveitando a estratégia dos testes Python existentes.

O orçamento é uma tentativa inicial e três retries. x-attempt ausente vale 0;
aceitam-se somente inteiros de 0 a 3. Corpo, identificadores, origem/routing key
incompatíveis ou índice inválido vão diretamente à DLQ. Falhas SQL seguem as
filas de retry e a quarta falha segue à DLQ. Falha de transferência mantém a
original sem ACK, fecha a conexão e reconecta com espera exponencial de 1 a 30 s.
Os dados de negócio e processed_events são confirmados antes do ACK de sucesso.
Logs usam códigos controlados, IDs e contexto, preservando o corpo da mensagem
somente na fila de destino. A API retorna correlationId em X-Correlation-Id,
gera UUID para entrada ausente/inválida e envia Cache-Control: no-store.

## Consulta e segurança

Rota proposta GET /api/reports/events/{eventId}, com limit e offset para a lista
de atividades. O resumo agrega todas as projeções locais do evento. Executar a
autorização e as consultas em transação de leitura com snapshot consistente
(PostgreSQL REPEATABLE READ), evitando totais e página de instantes distintos.
Revogações passam a valer nas consultas cujo snapshot começa depois do commit
de remoção. Uma consulta já iniciada pode terminar com o snapshot anterior.

Keycloak fornece JWKS pelo endereço interno, e iss usa a URL pública do realm.
Validar assinatura, expiração, emissor e sub, extrair realm_access.roles e exigir
ORGANIZER. Seguir a política de aud do ADR-004. Cache de JWKS evita dependência
de uma chamada a cada consulta. Falha de atualização das chaves deve falhar
fechada, com resposta sanitizada. Não consultar a Admin API nem perfis pessoais.
O algoritmo permitido é RS256. São obrigatórios exp, iss e sub UUID. O cache de
JWKS dura 300 s e a busca tem timeout de 3 s, fora do loop assíncrono da API.
Token inválido recebe 401 e falha de conexão ao buscar chaves recebe 503.

GET /health é interno, com 200/503 conforme banco, migrações e consumidor.
Quando broker desconecta, consultas às projeções já armazenadas podem continuar,
mas a saúde indica falta de prontidão para receber eventos. O contrato registra
o instante de atualização sem prometer watermark ou tempo máximo de convergência.

## Integração necessária na implementação

- Acrescentar serviço reports ao Compose com configuração por ambiente e
  healthcheck, sem dependência reversa de core, registrations ou payments.
- Acrescentar REPORTS_RABBITMQ_PASSWORD ao exemplo de ambiente e ao
  provisionamento, usando os mesmos testes de ACL usados pela S4/S6.
- Gateway roteia /api/reports/** para reports antes dos fallbacks necessários.
- Frontend adiciona a tela de indicadores do evento com tipos gerados a partir
  do OpenAPI, exibindo cobertura, escopo temporal e atualização.
- CI próprio do serviço executa estilo, contratos e integração. A evidência
  Java–Python e a UI real serão registradas separadamente no quickstart.

## Dados anteriores e preparação local

O broker não mantém um histórico global para novas filas. Projeção inicial
vazia recebe apenas mensagens roteadas depois de criada. O aceite cria recursos
após declarar a topologia. Um histórico anterior completo exigirá um mecanismo
de replay/exportação de eventos oferecido pelas origens, definido com a equipe,
sem consulta direta aos bancos alheios nem reconstrução silenciosa por fixtures.

A cópia local anterior usava a infraestrutura anterior à S4. Preservar .env e
volumes. Antes do aceite integrado, conferir as novas variáveis e ACLs e os
argumentos das filas. Um projeto Compose isolado pode ser usado para a nova
validação, com portas escolhidas sem colisão e espaço conferido. Limpeza de dados
do usuário exige a autorização específica já solicitada por ele.
