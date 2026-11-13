# Implementation notes — S6, primeira entrega

**Date**: 2026-11-10. Preparação e validação integrada registradas nesta data.

## Dependências auxiliares

Stack principal segue ADR-012. `httpx` implementa cliente HTTP assíncrono com timeouts e transporte controlável em testes; `psycopg[binary]` 3 fornece driver PostgreSQL assíncrono sem exigir compilador/libpq local; SQLAlchemy usa seu dialect psycopg. `jsonschema[format]` e PyYAML são somente de desenvolvimento, para validar contratos JSON e ler OpenAPI. `testcontainers[rabbitmq]` acrescenta pika apenas como dependência dos helpers de teste; o consumidor de produção continua aio-pika. Ruff é apenas análise estática/formatação. Uvicorn executa a aplicação ASGI.

As versões efetivamente resolvidas ficam em `notifications/uv.lock`, gerado por uv 0.13.6. Python 3.13.18 foi disponibilizado via uv sem substituir o Python global. Não adicionar cliente SMTP ou FastStream.

## Referências primárias consultadas

- FastAPI lifespan: https://fastapi.tiangolo.com/advanced/events/
- SQLAlchemy asyncio e sessões por tarefa: https://docs.sqlalchemy.org/en/20/orm/extensions/asyncio.html
- Psycopg async e exigência de loop Selector no Windows: https://www.psycopg.org/psycopg3/docs/advanced/async.html
- aio-pika publisher confirms: https://docs.aio-pika.com/rabbitmq-tutorial/7-publisher-confirms.html
- Topologia e contador: ADR-003 e `registrations/.../ConsumerTopology.java`, `ConsumerRetry.java` da base examinada.

## Limites e evidências

Na preparação inicial, não havia Docker nem WSL disponíveis. Após a instalação pelo usuário, a suíte Testcontainers foi executada com PostgreSQL 17, RabbitMQ 4.1 e Keycloak 26.5.2 reais. O smoke produziu inscrição pelo Java e entrega pelo Python. `scripts/s6-recovery-check.py` comprovou consumidor parado sem impedir inscrição, retomada, duplicata sem segundo efeito, falha de acesso ao Keycloak com quatro tentativas persistidas, DLQ e recuperação manual. O teste usa um endereço de Keycloak que recusa conexões somente no consumidor temporário; não derruba a autenticação da stack nem substitui testes de todas as falhas possíveis da Admin API.

No Windows, os testes precisaram converter a porta de Testcontainers para texto antes de criar o ambiente de subprocesso e escolher SelectorEventLoop pelo hook de pytest-asyncio. O script PostgreSQL tinha CRLF no checkout e foi normalizado para LF, conforme `.gitattributes`. Como o cluster havia sido criado e o script falhado antes de criar os bancos, os bancos faltantes foram criados no volume existente, sem apagá-lo. O host já tinha outro PostgreSQL em 5432; a porta externa tornou-se configurável via POSTGRES_PORT e o `.env` local usa 15432, preservando a porta interna 5432.

O primeiro build esgotou o espaço do C:. O usuário liberou espaço e escolheu manter o Docker no SSD. Reiniciar Docker e WSL recuperou a montagem sem reset ou exclusão de arquivos/volumes. Imagens e dados permaneceram no C:.

`check-secrets.sh` passou a tratar worktrees (metadados Git fora da pasta), caminhos do Git Bash e CRLF no `.env`; verifica também arquivos novos não ignorados pelo Git. Mounts de inspeção são read-only e cópias temporárias de análise são preservadas.

O cancelamento do processo interrompe a tarefa de consumo e fecha o canal; mensagens sem ACK são reentregues. Não há espera indefinida no shutdown nem promessa de terminar uma chamada HTTP durante desligamento. Tentativas STARTED interrompidas ficam preservadas para diagnóstico.

DLQ e retry mantêm semântica de entrega pelo menos uma vez, conforme ADR-003. Não há transação distribuída nem garantia exactly-once entre PostgreSQL e RabbitMQ. No fechamento, `process_probe.py` permitiu encerrar processos próprios nas três janelas críticas e provar rollback/reentrega com PostgreSQL e RabbitMQ reais. Finalizadores concorrentes não rebaixaram DELIVERED nem produziram segundo sucesso. Nack, timeout, corpo inválido e falha de conexão ao banco também foram exercitados. O lookup de destinatário é controlado somente nos testes de janelas de queda; lookup real e seus erros são cobertos separadamente com Keycloak real.

O teste operacional de falta de rota retira apenas o binding de confirmação e o restaura em finally, sem apagar a fila do usuário. O retorno mandatory resultante é o mesmo caso de mensagem não roteável que a ausência de fila provoca; destino inexistente também é exercitado isoladamente no broker. Não há alegação de que a fila do usuário foi removida/recriada.

O fechamento também restringiu `.gitleaks.toml`: caminho e valor precisam corresponder juntos à exceção de desenvolvimento, conforme o formato de allowlist AND documentado na configuração oficial do gitleaks (https://github.com/gitleaks/gitleaks/blob/master/config/gitleaks.toml). O teste `s6-check-allowlist.py` usa uma regra adicional apenas nas fixtures temporárias não sensíveis para provar a fronteira, sem enfraquecer regras do projeto.
