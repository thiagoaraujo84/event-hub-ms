# Checklist de qualidade dos requisitos — Relatórios (S10)

Criado em 2026-11-14. Referências [spec](../spec.md), [plano](../plan.md),
[modelo de dados](../data-model.md) e [tarefas](../tasks.md).

Segue a organização das specs anteriores. Cada marcação registra revisão da
qualidade dos requisitos. A execução e a evidência dos testes ficam em tasks.md
e quickstart.md. As referências da revisão estão ao final deste arquivo.

## Escopo e clareza

- [x] REQ001 O resultado esperado descreve o que o organizador consegue consultar e sua relação com RF11/RI01.
- [x] REQ002 A primeira entrega e as dependências S5, S7 e S8 estão delimitadas e coerentes com os contratos integrados.
- [x] REQ003 As métricas disponíveis, indisponíveis e seus valores null estão definidos sem ambiguidade.
- [x] REQ004 A contagem por inscrição, incluindo reinscrições, e os estados que ocupam vaga estão definidos.
- [x] REQ005 Capacidade declarada, ocupação observada e capacidade excedida têm interpretação explícita.

## Consistência e casos excepcionais

- [x] REQ006 Duplicatas, versões antigas, concorrência e chegada fora de ordem têm resultados verificáveis.
- [x] REQ007 Aprovação anterior à inscrição e versões independentes de pagamento/inscrição estão contempladas.
- [x] REQ008 Aprovação de pagamento preservada após cancelamento e ausência de confirmação implícita estão especificadas.
- [x] REQ009 Início da coleta, alcance histórico parcial, última atualização e geração da consulta têm significado definido.
- [x] REQ010 Revogação de vínculo, tombstone e consistência do snapshot de autorização estão especificados.

## Aceite e rastreabilidade

- [x] REQ011 Os cenários de aceite cobrem consulta própria, acesso cruzado, paginação, dados vazios e cobertura parcial.
- [x] REQ012 Os critérios incluem produtor Java, PostgreSQL, RabbitMQ, Keycloak e interface reais.
- [x] REQ013 Falha de Relatórios, retomada e processamento do backlog têm critérios observáveis.
- [x] REQ014 Cada requisito possui tarefa de implementação ou integração futura identificável.
- [x] REQ015 Pendências e decisões propostas estão visíveis para a revisão da equipe.

## Referências da revisão técnica local

Revisado em 2026-11-14. REQ001–005 correspondem ao resultado esperado, à tabela
de entregas e a FR-005/007. REQ006–010 correspondem a FR-002/004/006/008/009
e às regras do modelo de dados. REQ011–015 correspondem ao aceite observável,
a I01–I13 e às integrações futuras F01–F04. A revisão da equipe está em P04.
