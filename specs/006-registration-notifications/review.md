# Revisão da primeira entrega de confirmação — S6

Inscrições já confirma pelo serviço Java; este incremento acrescenta o aviso simulado assíncrono em Python. Consome somente `registration.confirmed.v1`, inclusive após promoção gratuita, resolve o destinatário no Keycloak e registra entrega/tentativas no banco próprio. Não envia e-mail real nem conclui todos os avisos de RF08.

## Comportamento entregue

- FastAPI com saúde interna, SQLAlchemy/Alembic, aio-pika e dependências fixadas em uv.lock.
- Efeito simulado e processed_events na mesma transação, com deduplicação por messageId.
- Retry de 5 s/30 s/120 s e DLQ com confirmação da transferência antes do ACK da original.
- Nenhuma dependência reversa de Notificações no caminho da inscrição; nenhuma nova rota pública.
- Logs JSON com identificadores e sem e-mail, token, senha ou corpo recebido.
- Operação no Compose, replay manual e roteiros reproduzíveis de sucesso/falha.

## Validação executada

- 61 testes Python passaram com contêineres reais, incluindo usuário/e-mail ausente, segredo incorreto, timeout, nack, destino inexistente, corpo inválido e falha de conexão ao banco.
- Encerramento real de processos de teste antes do commit, depois do commit/antes do ACK e depois da republicação/antes do ACK; recuperação sem perda ou segundo sucesso.
- Finalização concorrente e falha concorrente não rebaixam DELIVERED.
- Smoke Java → RabbitMQ → Python → Keycloak/PostgreSQL; promoção gera uma única entrega.
- Mensagens originais do Java capturadas e validadas no JSON Schema compartilhado.
- Consumidor parado não impede confirmação; ausência de binding deixa mensagem recuperável na outbox e restauração conclui a entrega.
- Ruff, sintaxe Bash e busca redigida de segredos em histórico/arquivos/logs passaram. O guard da allowlist comprova exceção restrita ao .env.example. Há um aviso não bloqueante de depreciação no helper externo de RabbitMQ.

## Alterações de suporte revisadas

POSTGRES_PORT torna configurável apenas a porta externa, preservando o padrão 5432 e permitindo 15432 no ambiente local que já tem PostgreSQL instalado. A comunicação interna continua em 5432. O script de bootstrap do checkout foi normalizado para LF, conforme .gitattributes.

A busca de segredos foi adaptada para worktrees e Git Bash, inclui arquivos novos não ignorados e todos os logs do Compose, e monta fontes read-only. `.gitleaks.toml` antes liberava o padrão dev- sem limitar o arquivo; agora exige caminho e valor completo simultaneamente. Backups e snapshots de inspeção permanecem fora do Git.

## Limites e revisão para publicação

Cancelamento, entrada em lista de espera, pagamentos e avisos sem destinatário definido não fazem parte deste incremento. Não há garantia exactly-once entre banco e broker; a unicidade testada é do efeito simulado. Frontend/Nginx e a suíte Java completa não foram revalidados nesta mudança; as imagens Java foram construídas e usadas nos testes ponta a ponta.

Arquivos .env, ambiente virtual, caches, dados Docker e backups não devem entrar no commit. Não remover volumes ou o contêiner de diagnóstico preservado sem autorização. A publicação no GitHub e o merge exigem uma etapa separada.
