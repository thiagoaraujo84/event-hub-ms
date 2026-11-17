# Quickstart: confirmação com aviso simulado

**Status**: cenários principais executados com serviços reais; resultados e limitações ao final.

## Pré-requisitos previstos

Docker Compose para a stack e testes integrados; uv e Python 3.13 para testes locais; Bash para o wrapper do smoke. Usar usuários fictícios e segredos locais do ambiente, sem imprimir tokens. Preservar volumes existentes; não executar `down -v` como atualização de rotina.

## Comandos

Na pasta `notifications/`:

```sh
uv sync --frozen
uv run --frozen pytest
uv run --frozen ruff check .
uv run --frozen alembic upgrade head --sql   # gera SQL sem conectar ou modificar banco
uv run --frozen pytest --integration        # contêineres isolados; Docker obrigatório
```

Na raiz, depois de preparar `.env` conforme README (se ele já existir, não o sobrescrever):

```sh
docker compose up -d --build --wait
docker compose exec -T notifications python -c "import urllib.request; print(urllib.request.urlopen('http://localhost:8080/health').read().decode())"
bash scripts/s6-smoke.sh
uv run --project notifications --frozen python scripts/s6-recovery-check.py
uv run --project notifications --frozen python scripts/s6-contract-check.py
uv run --project notifications --frozen python scripts/s6-routing-check.py
uv run --project notifications --frozen python scripts/s6-check-allowlist.py
```

Conferir as migrações aplicadas (roll-forward: migração aplicada nunca é editada; correção é nova revisão):

```sh
docker compose exec -T postgres psql -U notifications -d notifications -c "select version_num from alembic_version"
```

Num broker que já tinha a S6 antes do merge com a S4, as filas de retry precisam ser recriadas (argumentos de dead-letter novos), sem `down -v`:

```sh
docker compose stop notifications
# esperar as filas notifications.registrations.retry.1..3 esvaziarem (TTL máximo 2 min) e apagá-las:
for i in 1 2 3; do curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X DELETE "localhost:15672/api/queues/%2F/notifications.registrations.retry.$i"; done
docker compose start notifications   # recria as filas; fila principal e DLQ são preservadas
```

O smoke usa as APIs Java reais e cria dados fictícios, mantendo-os para inspeção. Não inicia/para serviços automaticamente. Ver o resultado com a credencial do próprio serviço:

```sh
docker compose exec -T postgres psql -U notifications -d notifications -c "SELECT message_id, registration_id, state, delivered_at FROM notification_delivery ORDER BY created_at DESC LIMIT 10"
docker compose exec -T postgres psql -U notifications -d notifications -c "SELECT message_id, retry_index, result, failure_code FROM notification_attempt ORDER BY started_at DESC LIMIT 20"
```

Para provar T09 manualmente, parar só o consumidor, criar uma nova inscrição conforme o quickstart da S2, verificar CONFIRMED e então retomar:

```sh
docker compose stop notifications
# Criar nova inscrição pela API; s6-smoke espera a entrega e não deve rodar neste intervalo.
docker compose start notifications
```

Depois de corrigir a causa de falha, reprocessar explicitamente uma mensagem da DLQ:

```sh
docker compose exec -T notifications python -m eventhub_notifications.replay --count 1
```

O comando preserva messageId, reinicia x-attempt e só confirma a original depois da publicação confirmada. Não esvazia ou exclui filas. Uma mensagem já concluída continua deduplicada.

## Roteiro de demonstração

1. Seguir o README atualizado para configurar ambiente, construir a stack e aplicar migrações. Inscrições deve confirmar independentemente da saúde de Notificações.
2. Verificar internamente `GET http://notifications:8080/health`: 200 com apenas status UP. O host não recebe nova porta pública.
3. Pelas APIs existentes, criar/publicar evento e atividade gratuitos com janela válida; confirmar que a réplica de Inscrições está pronta. Obter token de participante pelo mecanismo de teste já adotado no repositório.
4. Criar inscrição pela API Java real. Verificar CONFIRMED, evento válido no RabbitMQ e uma entrega DELIVERED no banco de Notificações, com tentativa SUCCEEDED e processed_events na mesma confirmação transacional. Não exibir e-mail ou token.
5. Repetir a mensagem, preservando messageId: continua existindo uma entrega concluída. Repetir concorrentemente no teste automatizado.
6. Com a fila já declarada, parar somente Notificações, criar outra inscrição válida e comprovar que a inscrição confirma. Retomar o consumidor e observar a entrega pendente concluir.
7. No teste isolado, bloquear acesso do consumidor à Admin API sem derrubar Inscrições: verificar tentativas inicial + três retries, histórico e DLQ. Usar atrasos menores configuráveis no teste; produção local mantém padrões do ADR-003.
8. Restaurar acesso e reprocessar a mensagem da DLQ preservando messageId e reiniciando x-attempt. Confirmar transferência antes de remover a original da DLQ; verificar uma entrega concluída e histórico preservado.
9. Conferir correlationId/registrationId entre Java e Python; executar testes de contrato, recuperação e busca de dados pessoais/segredos.

## Evidências a registrar

Commit, versões efetivas, comandos executados, duração e resultado dos testes T09/T10/T13/T24, estados antes/depois, tamanho das filas e logs sanitizados. Inspecionar tabelas de Notificações com credencial própria; o aplicativo não consulta banco alheio. Falhas ou avisos não cobertos devem permanecer explícitos.

## Resultado local inicial, antes de instalar Docker (2026-11-10)

- Python 3.13.18 e uv 0.13.6; dependências fixadas em uv.lock.
- `uv run --frozen pytest`: 46 passaram; 5 testes de integração foram ignorados explicitamente por dependerem de Docker. Os testes locais não provam a integração real.
- Ruff passou; Alembic gerou o SQL PostgreSQL da revisão s6_001 offline, sem aplicar migração.
- `uv run --frozen pytest --integration`: recusado explicitamente porque Docker não está instalado/disponível. Nenhum teste integrado executou.
- Docker build, Compose, smoke Java–Python e busca completa de segredos em contêiner não executados. Não declarar T09/T10 integrado/T13/T24 aceitos nem RF08 concluído.

## Verificação com Docker (2026-11-10)

- Docker Desktop 4.99.0, Engine 29.9.3, Compose 5.7.0 e backend Linux/WSL 2. Armazenamento mantido no SSD C: por escolha do usuário.
- Suíte ampliada `pytest --integration`: **61 passaram**, sem testes ignorados; 103,44 s. Há um aviso de depreciação interno do helper RabbitMQ de Testcontainers. Ruff passou. Após reforçar a captura e o isolamento dos loggers nos testes, os sete testes diretamente afetados também passaram.
- Imagens de Core, Inscrições, Gateway e Notificações construídas; sete serviços de backend saudáveis. Frontend/Nginx não foram necessários; não se declara aceite da interface web.
- A porta 5432 já pertence ao PostgreSQL do Windows. O `.env` local usa POSTGRES_PORT=15432; a comunicação interna permanece em postgres:5432. Não sobrescrever `.env` existente.
- Alembic s6_001 aplicado no banco real. O bootstrap exigiu normalizar `infra/postgres/init/01-databases.sh` para LF e executar o script no cluster já criado, sem remover o volume.
- Smoke Java–Python passou na imagem final. Inscrição: `bcb6893c-248f-478a-9984-25faf72a0a09`; correlationId `db8fb8b0-d8a0-413c-92b8-3e8597bf2dfc`. Todas as cinco linhas de log dessa instância inicial foram JSON, incluindo startup do servidor.
- T09: inscrição `3ec5467a-d717-45f1-b438-c1ba19baac87` confirmou com consumidor parado e foi entregue depois de retomá-lo. T10: republicar o mesmo messageId não criou outra entrega ou tentativa de negócio.
- T24: inscrição `4ec5a0bc-aaba-4286-934c-d289cb516f7b` teve quatro falhas persistidas e foi à DLQ. Após corrigir acesso ao Keycloak e reprocessar, houve uma única entrega, cinco tentativas no histórico e um processed_events. O consumidor temporário apontava para uma porta que recusa conexões, sem derrubar o Keycloak dos demais serviços.
- O consumidor de falha foi parado e preservado (`eventhub-s6-fault-3eaad07c96`); o Compose pode identificá-lo como órfão. Não usar remove-orphans ou prune sem combinar com o usuário.
- Busca de segredos passou no histórico (57 commits), em aproximadamente 2,07 MB de arquivos atuais e nos logs. Saída redigida; cópia temporária de inspeção preservada.
- Backup anterior às correções em `C:/Users/Lands/Desktop/EventHub-backups/S6-validation-20261110-123204`, incluindo subpastas antes da mudança de porta e normalização do script PostgreSQL.
- Fechamento: promoção gratuita validada por API, com entrega única; inscrição `1e002469-9fb0-4826-9788-02da00591904`. O script de contrato capturou duas mensagens originais do Java e validou o JSON Schema, incluindo a promoção `3ff1159b-301d-4373-9024-36546e2d0208`.
- Ausência de rota: inscrição `8939a352-2bf2-43f0-b1ad-d213041cd802` confirmou e permaneceu na outbox Java com backoff; após restaurar o binding, a entrega concluiu. A fila do usuário foi preservada; o backup do binding ficou em `C:/Users/Lands/AppData/Local/Temp/eventhub-s6-binding-qbl0bnt2/binding.json`.
- Erros reais de Keycloak, nack/timeout, mensagem malformada e as três janelas de queda de processo passaram nos testes integrados. Os processos encerrados pertenciam exclusivamente ao teste; o serviço principal e os dados do usuário não foram apagados.
- Revisão de segurança restringiu a exceção `dev-` do gitleaks simultaneamente ao caminho `.env.example` e ao valor completo. Um teste de regressão com fixtures não sensíveis comprovou que o mesmo valor fora desse arquivo é detectado.
- Backup do fechamento em `C:/Users/Lands/Desktop/EventHub-backups/S6-tests-20261110-130801`. Demais avisos de RF08 continuam fora deste incremento; resumo de revisão em review.md.
