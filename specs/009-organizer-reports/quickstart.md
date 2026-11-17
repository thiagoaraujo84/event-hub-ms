# Implementação e validação de Relatórios

Status de 2026-11-14, backend implementado e validado em ambiente isolado. A branch de trabalho parte de
develop 54b127d. Referência funcional S10, issue #17.

## Entregue nesta etapa

Backup do checkout anterior em diretório externo ao Git, incluindo .env local.
Cópias adicionais preservam os documentos da develop atual antes das alterações.
Spec, plano, modelo de projeções, tarefas e OpenAPI proposto estão disponíveis.
O código em reports/ inclui migração, projeções, consumo RabbitMQ e API protegida
por JWT com autorização local. Compose/Gateway, tela e aceite com produtores Java
continuam nas tarefas de implementação.

## Validação dos artefatos

Conferir que reports.openapi.yaml é OpenAPI 3.1, que referências locais resolvem,
que os schemas JSON são válidos e que os exemplos satisfazem esses schemas.
Conferir também rota pública, 401/403/404, paginação, saúde interna, timestamps
e representação explícita da cobertura. Os resultados reais serão registrados
abaixo após a execução dessas verificações.

## Aceite a implementar

1. Preparar projeto Compose isolado ou migrar com segurança o ambiente local,
   conferindo portas, espaço, novas variáveis da S4 e ACLs. Preservar os volumes
   existentes e manter credenciais reais fora do Git.
2. Subir a topologia de Relatórios antes de criar os recursos fictícios usados
   pelo aceite. Confirmar a migração no banco reports pela alembic_version.
3. Gerar evento/atividade via Núcleo, vínculos pelo mecanismo de seed/eventos,
   inscrições, fila, promoção, cancelamento e pagamento via APIs reais.
4. Consultar a API de Relatórios pelo Gateway como organizador da organização
   e conferir os mesmos dados na tela. Provar recusas de outro organizador.
5. Reentregar mensagens e inverter sua ordem em cenário isolado. Provar
   preservação da maior versão, revogação de acesso e contagens únicas.
6. Interromper apenas Relatórios, realizar inscrição e retomar. Conferir
   convergência dos indicadores e metadados depois da recuperação.
7. Executar suíte Python real, contratos, frontend integrado, CI e busca de
   segredos, guardando evidências sanitizadas e registrando limitações.

## Resultados desta preparação

Validação em 2026-11-14 concluída com openapi-spec-validator 0.9.0 em ambiente
temporário, sem acrescentar dependência ao projeto. Comando executado na raiz:

```sh
uv tool run --from openapi-spec-validator==0.9.0 openapi-spec-validator contracts/http/reports.openapi.yaml
```

Resultado `contracts/http/reports.openapi.yaml: OK`.

Conferência adicional com PyYAML e JSON Schema 2020-12 já disponíveis no ambiente
de Notificações validou 18 referências locais, nove schemas e três exemplos de
resposta, incluindo UUIDs e timestamps. Casos inválidos de UUID, contador negativo
e página maior que 100 foram recusados pelo schema. Autenticação, saúde interna,
respostas 400/401/403/404/503 e coerência numérica do exemplo foram conferidas.

Essas evidências iniciais validam contrato e planejamento. Os resultados de
execução do backend estão nas seções seguintes. O aceite integrado com Java,
Gateway e interface continua pendente. A verificação de whitespace pelo Git passou.

## Primeira base de código validada em 2026-11-14

Implementados o pacote Python independente, uv.lock, validador dos onze tipos de
eventos previstos, tabelas locais, migração 001_reports e gravação transacional
das projeções. O decoder carrega os schemas compartilhados, valida formatos e
confere aggregateId. Erros de validação expõem somente INVALID_EVENT.

Os testes foram escritos antes dos módulos de implementação. A primeira execução
falhou na coleta por ausência de eventhub_reports.events. Após a implementação,
a suíte completa passou com PostgreSQL 17 real via Testcontainers.

Executar dentro de reports/, com Python 3.13 e Docker disponível para integração.

```sh
uv sync --frozen
uv run --frozen pytest --integration -q
uv run --frozen ruff check .
uv run --frozen ruff format --check .
```

Resultados registrados nesta etapa, 41 testes passaram em 7,48 s, Ruff sem erros
e nove arquivos Python com formatação conferida. Instalação congelada conferida.
Sem --integration, os testes que precisam de Docker são explicitamente pulados.

Cobertura inclui todos os tipos suportados, envelope e payload inválidos, campos
adicionais compatíveis, duplicatas sequenciais e concorrentes, versões antigas
e iguais, estados de criação/promoção, tombstone de vínculo, pagamento anterior
à inscrição, versões independentes de pagamentos e de conflitos de capacidade,
rollback da transação antes do commit e reprocessamento posterior. A migração foi
aplicada duas vezes, preservando collection_started_at. A comparação Alembic
entre schema real e modelos não encontrou diferenças.

O teste de rollback provoca uma exceção dentro da transação. Encerramento real
do processo e as janelas de ACK ainda fazem parte de I04. JWT, Gateway, interface,
RabbitMQ e o fluxo Java–Python aguardam os testes correspondentes.

O resultado de 41 testes acima corresponde à primeira base de código. Os testes
adicionados nesta mesma data para JWT e RabbitMQ estão registrados a seguir.

Para conferir a revisão no banco próprio de Relatórios após integrar a execução,
usar a conexão configurada em REPORTS_DATABASE_URL e consultar.

```sql
SELECT version_num FROM alembic_version;
SELECT collection_started_at FROM collection_metadata WHERE id = 1;
```

No ambiente local, o Docker Desktop foi iniciado e os testes criaram seu próprio
contêiner temporário de PostgreSQL. As migrações foram aplicadas apenas nesse
banco isolado. Os arquivos .env e os bancos existentes foram preservados.

## Backend HTTP e consumidor validados em 2026-11-14

Implementados GET /api/reports/events/{eventId}, saúde interna, JWT RS256 com
cache de JWKS, consulta de vínculo local e leitura REPEATABLE READ. O endpoint
agrega todas as atividades e pagina somente sua lista. Retorna cobertura parcial,
timestamps, ocupação observada e métricas futuras null. Respostas de validação
incluem errors com campo e mensagem controlada, em RFC 9457.

O consumidor liga reports.events às onze routing keys previstas. Declara retry
e DLQ próprios, publica com confirms/mandatory e reconhece a mensagem depois do
commit ou da transferência confirmada. O provisionamento cria o usuário restrito
reports quando REPORTS_RABBITMQ_PASSWORD é fornecida. Os testes anteriores dos
demais serviços continuam podendo provisionar apenas seus usuários.

O comando de testes com --integration passou com 97 testes em 47,67 s. Foram usados
PostgreSQL 17, RabbitMQ 4.1 e Keycloak 26.5.2 reais. Os tokens de aceite da API
foram emitidos pelo Keycloak de teste. Os testes adicionais de claims, assinatura,
cache e indisponibilidade usam chaves RSA de teste e um servidor JWKS HTTP local.

Casos adicionais verificados incluem acesso entre organizações, ADMIN isolado,
headers forjados, revogação seguida de evento antigo, autenticação antes dos
parâmetros, pagamento anterior à inscrição e persistência após cancelamento.
Uma alteração e revogação concorrentes preservam o snapshot já aberto. Uma nova
consulta passa a receber 404. Paginação além do limite de bigint retorna página
vazia, preservando o offset solicitado e os totais.

No broker real, foram verificados o loop de consumo com PostgreSQL, duplicatas,
os três TTLs e quatro tentativas, erro de consulta em PostgreSQL real, DLQ de
corpo inválido, publicação sem destino, nack por fila cheia e as ACLs que impedem
publicação nas exchanges de outros serviços e na exchange padrão. Perda real da
conexão depois do commit e antes do ACK provocou reentrega segura. O ciclo de vida
da aplicação e a saúde 200/503 também foram testados.

O teste de logs falhou antes da configuração do logger do servidor e passou após
o ajuste. Aplicação e servidor produzem JSON com service, nível, timestamp e
contexto de correlação, com exceções sanitizadas. O teste da precedência de
autenticação também falhou antes de mover a autorização para uma dependência
FastAPI e passou após a correção.

Contrato OpenAPI revalidado com resultado OK. Ruff e formatação passaram.
Testcontainers emite um aviso de depreciação do helper de espera de seu módulo
RabbitMQ; a suíte conclui com sucesso. Encerramento real do processo nas janelas
restantes permanece em I04. O aceite completo de RF11 está em I08–I13 e F01–F04.

Para iniciar o backend, configurar REPORTS_DATABASE_URL ou DB_HOST/DB_PORT/
DB_NAME/DB_USER/DB_PASSWORD para o banco exclusivo reports. Configurar também
RABBITMQ_HOST/PORT/USER/PASSWORD, JWT_ISSUER e JWT_JWK_SET_URI. Os padrões do usuário
e banco são reports. O cache JWKS dura 300 s e a busca tem timeout de 3 s.
CONTRACTS_DIR aponta para contracts/events na raiz do checkout por padrão.
Comando em reports/, após instalar as dependências congeladas.

```sh
uv run --frozen python -m eventhub_reports.server
```

Esse ponto de entrada aplica a migração antes de iniciar o servidor na porta
8080. A configuração inválida produz erro controlado. A API recusa leituras sem
JWT válido e ORGANIZER. A saúde interna indica se banco, revisão e consumidor
estão prontos. Migrações só alteram o banco configurado para este serviço.

A busca de segredos passou no histórico de 92 commits, nos arquivos atuais
(incluindo os novos) e nos logs existentes do Compose. O primeiro comando de
logs encontrou variáveis da S4 ausentes no .env antigo. A inspeção foi repetida
com COMPOSE_ENV_FILES=.env.example apenas no processo de leitura dos logs,
preservando o .env e os contêineres existentes. Comando PowerShell na raiz.

```powershell
$env:COMPOSE_ENV_FILES = '.env.example'
bash scripts/check-secrets.sh
```

As cópias temporárias de inspeção foram preservadas pelo script. Os checklists
de requisitos, API e segurança registram revisão técnica local com referências.
P04 permanece para acompanhamento da equipe. A implementação está na cópia
local, com backups externos anteriores às alterações.

Conferência final da instalação congelada com 70 pacotes. O comando padrão
pytest concluiu com 58 testes passando e 39 de integração explicitamente pulados.
Também passou o teste de regressão existente de Notificações
test_real_ttl_budget_and_mandatory_return, com broker real e o script compartilhado
atualizado. Resultado de um teste passando em 7,93 s. Essa conferência cobre a
compatibilidade do provisionamento usado por Notificações; as suítes Java
completas e o fluxo integrado serão executados na etapa de integração.

## Empacotamento e configuração Compose/Gateway

Incluídos reports/Dockerfile, serviço reports no docker-compose.yml, senha
REPORTS_RABBITMQ_PASSWORD no exemplo de ambiente e no rabbitmq-init, e rota
/api/reports/** no Gateway. Relatórios usa seu banco e usuário reports. O
Gateway recebe REPORTS_URL. Sua inicialização e os serviços de inscrição seguem
independentes da saúde de Relatórios. A saúde Python fica interna, sem porta
publicada no host e sem encaminhamento de /health pelo Gateway.

Validação de configuração e construção executadas com sucesso na raiz.

```sh
docker compose --env-file .env.example config --quiet
docker build -f reports/Dockerfile -t eventhub-reports:local .
```

A imagem inclui contratos JSON, migrações e dependências congeladas de produção.
O processo roda com UID 10002. O teste do serviço empacotado passou com PostgreSQL
e RabbitMQ reais em contêineres isolados. Confirmou inicialização pelo comando
de produção, /health 200, recusa 401 sem token e execução com usuário sem root.
No Docker Desktop/Windows, reproduzir em PowerShell a partir de reports/.

```powershell
$env:REPORTS_TEST_IMAGE = 'eventhub-reports:local'
uv run --frozen pytest tests/test_broker_integration.py::test_packaged_service_starts_with_real_database_and_broker --integration -q
```

Esse teste usa host.docker.internal e portas efêmeras de dependências de teste.
Sem REPORTS_TEST_IMAGE, ele é explicitamente pulado. Resultado executado de um
teste passando em 15,93 s. Os bancos e os contêineres antigos foram preservados.

O teste de roteamento do Gateway falhou com 404 antes de incluir a rota. O
controle de /health segue a recusa 403 já existente no Gateway. Os testes do
Gateway usam Keycloak real e upstream HTTP de inspeção. O teste da imagem usa
o serviço Python real. A ligação ponta a ponta dos produtores Java ao relatório
público continua em I10, junto com o aceite da interface.

Neste Windows, o JDK 25 foi executado em contêiner, com cache Maven próprio
eventhub-reports-maven-cache. O log de verificação fica em
gateway/target/reports-gateway-validation.log. O .env local antigo ainda precisa
da preparação para S4/Relatórios prevista em I08. A execução do Compose completo
e essa preparação permanecem pendentes. Os comandos desta etapa validaram a
configuração usando .env.example e dependências isoladas de teste.

Resultado da suíte Java do Gateway, 18 testes passaram, com zero falhas e zero
erros. CorrelationIdIT executou três, GatewaySecurityIT quatro, RoutingIT oito e
ReportsRoutingIT três testes. Verificados roteamento de Relatórios com token e
correlationId, 401 sem token e bloqueio de /health. O upstream de inspeção segue
o padrão dos testes existentes do Gateway. O serviço Python empacotado foi
verificado separadamente no teste real da imagem descrito acima.

A execução final de toda a suíte Python com REPORTS_TEST_IMAGE configurada
concluiu com 98 testes passando em 51,84 s, incluindo o serviço empacotado.
Ruff, formatação e verificação de whitespace passaram.

## Tela e preparação do ambiente isolado

Implementada /organizer/reports?id={eventId}, acessível pelo link no detalhe do
evento e protegida pelo layout ORGANIZER existente. O cliente compartilha token,
renovação de sessão e tratamento de erros com o cliente do Núcleo. O contrato
reports.openapi.yaml gera reports.schema.d.ts. gen:types e check:types abrangem
Núcleo e Relatórios. A conferência usa a API existente de openapi-typescript em
memória, com os arquivos temporários de inspeção dispensados.

A tela apresenta contagens por estado, pagamentos, check-ins indisponíveis,
ocupação, capacidade, alcance histórico, instantes e paginação. Os totais do
evento permanecem na troca de página. O botão Atualizar recarrega a página
corrente. Atividades são identificadas por seus UUIDs, conforme o contrato de
Relatórios, que fornece esses identificadores. Uma falha ou projeção ainda
desconhecida usa o tratamento central de erros da área do organizador.

Escritos testes antes do componente, com falha inicial por ausência do módulo.
Após a implementação, seis testes da tela passaram, dentro de 99 testes do
frontend em 15 arquivos. Incluem compatibilidade do exemplo com o JSON Schema,
paginação e atualização, Bearer, erro/retry, ausência de atividades e 404.
Lint, TypeScript e comparação de tipos passaram. O build de produção exportou
/organizer/reports estaticamente. check:no-mock confirmou ausência de MSW no
build. Os testes da tela usam respostas controladas e aguardam o aceite real
com produtores Java, Gateway e navegador. Validação visual permanece pendente.

O pacote Next.js instalado não contém node_modules/next/dist/docs. Foram
consultadas as páginas oficiais de useSearchParams e exportação estática, e
preservado o padrão local de Client Component com Suspense.

Criado o projeto Docker eventhub-reports-acceptance, com volumes, rede e portas
separados. Sua configuração e credenciais fictícias ficam fora do Git em
C:/Users/Lands/Desktop/Developer/EventHub-backups/Reports-acceptance-20261114-183747/acceptance.env.
O arquivo foi gerado a partir do exemplo, com portas livres e credenciais
aleatórias. O .env de uso anterior permanece preservado. Comando executado na raiz.

```powershell
docker compose -p eventhub-reports-acceptance --env-file ../EventHub-backups/Reports-acceptance-20261114-183747/acceptance.env up -d --build --wait --wait-timeout 180 reports keycloak
```

Resultado de Relatórios, Keycloak, PostgreSQL e RabbitMQ saudáveis. O job
rabbitmq-init concluiu com sucesso. Esses quatro serviços permanecem em execução
para a próxima etapa de aceite. Núcleo, Inscrições, Pagamentos, Gateway, frontend
e Nginx ainda aguardam inicialização neste projeto isolado. O consumidor de
Relatórios já possui sua fila antes da criação dos dados de aceite pelos
produtores. Os contêineres anteriores foram preservados.

## Recuperação do disco e aceite público executado

Em 2026-11-14, a construção paralela da stack consumiu os 4,19 GB então livres
no C: e deixou o Docker indisponível. O usuário autorizou mover node_modules
para o D:. A pasta foi preservada em
D:/EventHub-build-cache/frontend-node_modules-20261114-193655. Uma junction no
caminho original permite continuar usando as dependências. A movimentação
liberou 1,74 GB inicialmente. Depois da recuperação e do aceite, restaram cerca
de 1,19 GB no C:. Os fontes permanecem no checkout original.

O Docker Desktop foi reiniciado após a liberação. Os JARs das imagens Java da
compilação interrompida estavam inválidos. Uma compilação Maven única com JDK
25 e forceCreation concluiu com sucesso, e todos os arquivos foram conferidos
com ZipFile.testzip. As imagens de aceite foram remontadas a partir desses
artefatos verificados. O frontend foi empacotado a partir de frontend/out,
exportação de produção validada na etapa anterior. Os contextos de recuperação
ficam em D:/EventHub-build-cache/acceptance-recovery. Os Dockerfiles versionados
do projeto foram preservados. A construção integral original com --build não
foi concluída neste computador; a stack de aceite usa essas imagens recuperadas.
Uma futura construção integral precisa de espaço suficiente e cache íntegro.

A stack foi iniciada com --no-build. Relatórios, Núcleo, Inscrições, Pagamentos,
stub Asaas, Gateway, frontend, PostgreSQL, RabbitMQ e Keycloak ficaram saudáveis.
Nginx está em execução, atendendo em http://localhost:57549. O job de provisionamento
do broker concluiu. Os volumes do ambiente anterior foram preservados.

Criado scripts/s10-smoke.py, usando APIs HTTP reais e o stub local do Asaas.
Reprodução a partir da raiz com o ambiente Python de Relatórios e Docker no PATH.

```powershell
reports/.venv/Scripts/python.exe scripts/s10-smoke.py --env-file ../EventHub-backups/Reports-acceptance-20261114-183747/acceptance.env --recovery-project eventhub-reports-acceptance
```

O roteiro cria dados fictícios novos em cada execução. Clientes de teste,
participantes e eventos das tentativas anteriores foram mantidos. As contas são
criadas com os atributos obrigatórios do realm. O campo HTTP da inscrição é id;
registrationId identifica essa inscrição no envelope dos eventos. O roteiro
espera a propagação assíncrona, incluindo o 404 inicial de um pagamento ainda
desconhecido. Nenhuma credencial é impressa no resultado.

Aceite concluído com criação/publicação de evento e atividades via Núcleo,
inscrição gratuita confirmada, segunda inscrição em WAITLISTED, cancelamento
da primeira e promoção da segunda. A atividade paga produziu PENDING_PAYMENT,
uma cobrança no stub, webhook HTTP 200, aprovação e confirmação. O relatório
público convergiu para três inscrições, duas confirmadas, uma cancelada e um
pagamento aprovado. Recusou 401 sem token e 403 ao participante.

No cenário adicional, apenas Relatórios foi parado. Uma nova atividade e uma
inscrição gratuita foram criadas normalmente. A inscrição foi confirmada.
Após reiniciar Relatórios, o backlog convergiu para quatro inscrições, três
confirmadas, uma cancelada e um pagamento aprovado, com uma vaga ocupada por
atividade. Evidências sanitizadas ficam nos arquivos s10-result-20261114-194428.json
e s10-result-20261114-194630.json, ao lado de acceptance.env, fora do Git.

No navegador, o organizador entrou pelo login real do Keycloak com Authorization
Code + PKCE. O link no detalhe do evento abriu o relatório com os mesmos totais
da API. O botão Atualizar renovou generatedAt. Após a retomada, a tela mostrou
quatro inscrições e os totais correspondentes. A evidência visual está em
C:/Users/Lands/.codex/visualizations/2026/11/02/01a19c8e-bc73-7061-afbf-4cef832014f9/eventhub-reports-recovered.jpg.
A aba foi mantida para consulta do usuário. A stack isolada permanece em execução.

Permanecem as janelas de encerramento real de processo de I04, os cenários
integrados complementares de reordenação/duplicata, o CI de I12 e as dependências
futuras S5/S7/S8. RF11 continua parcial. Ruff e whitespace foram conferidos após
acrescentar o roteiro de aceite.

## CI e encerramento real de processos

Adicionado .github/workflows/reports-ci.yml. O workflow é acionado por PRs e por
push em develop/main para mudanças relevantes de Relatórios, frontend, Gateway,
contratos e infraestrutura. Usa permissões contents: read e checkout sem
persistência de credenciais. Mantém as versões de Python/uv e os SHAs de Actions
já adotados pelo projeto. A sintaxe, as expressões e os comandos passaram no
actionlint oficial. Triggers, jobs e permissões também foram conferidos por YAML.

Os três jobs cobrem backend, frontend e aceite integrado. O backend instala o
lockfile, confere Ruff/OpenAPI/Compose, constrói a imagem de produção e executa
pytest com PostgreSQL, RabbitMQ, Keycloak e serviço empacotado reais. A busca
de segredos examina os arquivos versionados do commit. O frontend usa Node 24,
confere tipos gerados, lint, testes e build sem MSW. O aceite inicia Relatórios
antes dos produtores Java, sobe a stack e executa s10-smoke.py com stop/resume.
Os dados e credenciais desse job vêm do exemplo fictício de desenvolvimento e
do ambiente efêmero do runner. O workflow permanece local até publicar a branch.
A execução efetiva dos jobs no GitHub ainda está pendente.

Adicionados três testes de encerramento abrupto usando tests/process_probe.py.
O teste pai inicia um processo próprio, aguarda o sinal FAULT_WINDOW e encerra
somente esse processo. No Windows, encerra sua árvore pelo PID recém-criado;
no Linux, usa kill no filho. O processo pausa antes do commit, depois do commit
e antes do ACK, ou depois do publisher confirm do retry e antes do ACK. A última
janela usa uma falha real de consulta PostgreSQL para provocar a transferência.

Após o encerramento, o broker reentrega a mensagem sem ACK. O consumidor normal
conclui a projeção, com uma linha e um processed_events para o messageId. No caso
de republicação, a original e a cópia de retry são consumidas com deduplicação.
O timestamp da linha já confirmada permanece inalterado após reentrega. Esses
testes foram executados inicialmente sem o auxiliar, falharam e depois passaram.

Resultado da suíte Windows, 101 testes passaram em 59,18 s. No Linux/Python 3.13,
com checkout somente para leitura e ambiente virtual temporário do contêiner,
os mesmos 101 testes passaram em 77,18 s, incluindo o teste da imagem de produção.
A conferência adicional dos 14 testes do broker no Windows passou em 22,24 s.
Permanece apenas o aviso de depreciação do helper de espera do Testcontainers.

O script compartilhado de provisionamento é copiado para o broker pela API do
Docker nos testes de Relatórios. Assim, o daemon recebe o mesmo conteúdo do
repositório, inclusive quando está fora do contêiner que roda pytest. No Linux,
o teste da imagem mapeia host.docker.internal para host-gateway para alcançar as
portas publicadas das dependências. O caminho do Windows usa a resolução do
Docker Desktop já existente. Os testes de queda compartilham o par isolado de
PostgreSQL/RabbitMQ do módulo, com IDs próprios e dados fictícios.

Busca de segredos repetida com sucesso em 92 commits, arquivos atuais e logs
da stack isolada. Cópia de inspeção preservada pelo script. Ruff e formatação
passaram em 24 arquivos Python, incluindo s10-smoke.py. O backup anterior desta
etapa está em D:/EventHub-build-cache/reports-ci-backup-20261114-195231.
Permanecem os cenários integrados adicionais I10d/I11b, revisão da equipe e
dependências futuras. RF11 permanece parcial.

## Reordenação e duplicatas de eventos Java na stack integrada

Executado o roteiro completo com --reorder em 2026-11-14. Resultado sanitizado
em s10-result-20261114-200903.json, no diretório externo de acceptance.env.
O relatório final apresentou cinco inscrições observadas, quatro confirmadas,
uma cancelada e dois pagamentos aprovados.

```powershell
uv run --project reports --frozen python scripts/s10-smoke.py --env-file ../EventHub-backups/Reports-acceptance-20261114-183747/acceptance.env --recovery-project eventhub-reports-acceptance --reorder
```

O auxiliar scripts/s10_event_replay.py usa os envelopes realmente publicados
pelos produtores Java. Com Relatórios parado, transfere as mensagens para uma
fila durável reports.events.acceptance.<UUID>, confirmando a cópia antes do ACK.
Preserva um checkpoint externo com o nome da fila e os eventos. As filas de
preservação são mantidas. O código restaura mensagens retidas em caso de falha,
com publicação confirmada antes do ACK, e o roteiro retoma Relatórios no finally.
O cenário é restrito ao projeto eventhub-reports-acceptance.

O evento payment.approved foi entregue primeiro. Uma consulta somente de leitura
ao banco próprio de Relatórios comprovou o pagamento projetado e a inscrição
ainda ausente. A consulta HTTP preservou os totais anteriores. Em seguida,
activity.published e registration.confirmed foram entregues antes de
registration.created, e o relatório convergiu corretamente para a versão nova.

Cada envelope capturado foi depois publicado mais duas vezes, com os mesmos
IDs e corpos. O roteiro aguardou o avanço dos ACKs e a ausência de mensagens
prontas ou sem ACK, pela API de gerenciamento do RabbitMQ. A comparação do
relatório antes/depois permaneceu idêntica em todos os campos, incluindo
lastUpdatedAt, com generatedAt atualizado pela nova consulta.

O job de aceite do workflow agora executa --reorder. O auxiliar entra nos
filtros de alterações e nas verificações de estilo/formatação. actionlint,
Ruff e formatação passaram. A stack continua saudável após o teste. O resultado
inclui a parada/retomada e os fluxos de inscrição, fila, promoção e pagamento
das etapas anteriores. I10 e I11 foram concluídas para o primeiro incremento.
Execução remota do CI, revisão da equipe e dependências futuras permanecem
pendentes. As alterações continuam locais, aguardando publicação da branch.


## Estados EXPIRED e PAYMENT_REJECTED (F01, parcial)

Após a S5 entrar em develop, Relatórios passou a consumir `registration.expired.v1` e `payment.rejected.v1`.

- `uv run --frozen ruff check .` e `ruff format --check .`: sem ocorrências.
- `uv run --frozen pytest`: 59 passaram, 46 pulados (integração).
- `uv run --frozen pytest --integration` (PostgreSQL, Keycloak e RabbitMQ em contêiner): 104 passaram, 1 pulado.
- Frontend: `check:types` confere nos três contratos; `npm test` 185/185.

Limite: os eventos usados nos testes seguem os schemas compartilhados, mas não vêm dos produtores Java. A validação
Java–Python com a S5 real e a contagem de falhas de pagamento (`payments.refused|expired|failed`) seguem pendentes.
