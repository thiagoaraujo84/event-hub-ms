# Preparação e validação planejada de Relatórios

Status de 2026-11-14, preparação do serviço. A branch de trabalho parte de
develop 54b127d. Referência funcional S10, issue #17.

## Entregue nesta etapa

Backup do checkout anterior em diretório externo ao Git, incluindo .env local.
Cópias adicionais preservam os documentos da develop atual antes das alterações.
Spec, plano, modelo de projeções, tarefas e OpenAPI proposto estão disponíveis.
Nesta etapa o serviço, a tela e as migrações são tarefas de implementação.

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

Essas evidências são validações de contrato e planejamento. Os cenários de
execução acima ainda serão implementados e executados com o primeiro código do
serviço. A verificação final de whitespace pelo Git passou.
