# Indicadores de inscrições e ocupação para o organizador — S10

Implementação iniciada, preparação de 2026-11-14. A implementação e seus testes de
aceite serão feitos na branch `feature/009-organizer-reports`, criada de
`origin/develop` em `54b127d`. Issue de referência [#17](https://github.com/thiagoaraujo84/event-hub-ms/issues/17).
O número 009 identifica esta pasta, e S10 identifica a entrega funcional do PRD.

## Resultado esperado

Um organizador abre a tela de indicadores de um evento de sua organização e vê
inscrições por estado, vagas ocupadas por atividade, pagamentos aprovados e o
instante da última atualização dos dados. Eventos RabbitMQ alimentam o banco
próprio de Relatórios. A consulta funciona com os registros locais do serviço.

Rastreabilidade RF11, RI01 (indicadores), RN01 (interpretação da ocupação), RN07,
RQ01, RQ03, RQ05, RQ06, RQ07 e RQ08. Aplicam-se ADR-001/002/003/004/008/009/010/011/012,
T09 (isolamento), T10 (duplicata), T11/T12 (autorização), T13 (Java–Python),
T14 (reprodução), T21 (segredos), T27 (capacidade) e T28 (revogação de vínculo).

## Entregas e dependências

O primeiro incremento usa os contratos já integrados em develop. Inclui a API,
a tela do organizador, as projeções de eventos/atividades, vínculos, inscrições
e aprovações de pagamento, infraestrutura, testes e documentação de operação.
Seu escopo é uma fatia utilizável de RF11, cuja conclusão integral permanece
condicionada aos eventos e produtores restantes.

| Indicador | Primeiro incremento | Complemento necessário |
|---|---|---|
| WAITLISTED, PENDING_PAYMENT, CONFIRMED e CANCELLED | Disponível | Eventos de Inscrições já integrados. |
| EXPIRED e PAYMENT_REJECTED | Disponível | `registration.expired.v1` (EXPIRED) e `payment.rejected.v1` (PAYMENT_REJECTED, derivado: inscrição ainda PENDING_PAYMENT com pagamento rejeitado; a S5 não publica evento de inscrição para esse estado). Não ocupam vaga. |
| Pagamentos aprovados | Disponível | `payment.approved.v1` da S4. |
| Pagamentos recusados/expirados/falhos | Indisponível, valor null | `payment.rejected.v1` da S5, com interpretação de reason. |
| Comparecimento | Indisponível, valor null | Contrato e produtor `registration.checked-in.v1` da S8. |
| Cancelamento de evento/atividade | Integração posterior | Contratos e produtores da S7. |

O contrato HTTP documenta as métricas indisponíveis e sua cobertura. Os valores
zero representam contagens efetivamente suportadas. A S5 e a S8 terão tarefas
explícitas de integração, e a interface apresentará a indisponibilidade.

## Requisitos da fatia

- FR-001 Validar JWT do Keycloak novamente no serviço e exigir a role ORGANIZER.
  O usuário vem exclusivamente de sub. ADMIN isoladamente recebe 403.
- FR-002 Autorizar cada consulta pelo vínculo local ativo entre sub e a
  organização do evento. Evento desconhecido ou alheio recebe o mesmo 404.
  Vínculo removido mantém tombstone com versão, impedindo ressurgimento por
  reentrega antiga. A decisão de acesso e os dados usam o mesmo snapshot local.
- FR-003 Consumir filas próprias duráveis, com usuário reports e permissões
  específicas. Deduplicação por messageId e atualização da projeção são atômicas.
  ACK acontece depois do commit ou da transferência confirmada para retry/DLQ.
- FR-004 Guardar o último estado de cada agregado, aplicando somente versões
  superiores. Registrar eventos antigos ou duplicados como processados sem
  alterar os indicadores. Versões de pagamentos e inscrições são independentes.
- FR-005 Calcular os totais por agregação das linhas atuais. Cada inscrição
  conta uma vez em seu estado atual. PENDING_PAYMENT e CONFIRMED ocupam vaga,
  WAITLISTED não ocupa. Inscrições distintas do mesmo participante contam
  separadamente, inclusive uma reinscrição após cancelamento.
- FR-006 Relacionar pagamentos às atividades pelo registrationId da projeção
  local. Aprovação recebida antes da inscrição é preservada e passa a compor o
  relatório quando o vínculo estiver disponível. Aprovação de pagamento não
  altera por si só o estado da inscrição. Pagamento aprovado de inscrição
  cancelada continua contado como pagamento aprovado, conforme o domínio.
- FR-007 Expor capacidade declarada pelo Núcleo e ocupação observada de forma
  separada. A capacidade do relatório não substitui a disponibilidade de
  Inscrições. Em consistência eventual, a ocupação observada pode ultrapassar
  a capacidade declarada, o que deve ser sinalizado sem truncar os números.
- FR-008 Incluir collectionStartedAt (início da coleta persistido),
  lastUpdatedAt (instante registrado na última atualização persistida relevante ao evento, ou null), generatedAt
  (snapshot da consulta) e coverage. lastUpdatedAt não comprova ausência de
  backlog, nem garante que todos os produtores estejam sincronizados.
- FR-009 O serviço representa os eventos recebidos desde sua entrada em
  operação. Publicações antigas entregues a outras filas exigem reprocessamento
  explícito pela origem para compor o histórico. O aceite usa dados fictícios
  produzidos após a declaração da topologia e informa esse alcance na UI.
- FR-010 Logs JSON com correlationId e registrationId quando disponíveis,
  códigos de erro controlados e ausência de dados pessoais ou segredos.
- FR-011 API OpenAPI com erros RFC 9457 e paginação das atividades. Os totais
  do evento usam todas as atividades conhecidas, independentemente da página.
  Autenticação e role são verificadas antes da validação dos parâmetros. O
  cabeçalho X-Correlation-Id aceita UUID, gera UUID quando ausente/inválido e
  retorna o valor nas respostas. As respostas usam Cache-Control: no-store.
- FR-012 Tela de indicadores na área do organizador, acessível pelo evento
  selecionado, com estados de carregamento, vazio, falha e dados parciais,
  instante de atualização e paginação. Tipos derivam do contrato HTTP.
- FR-013 Testar isolamento de falhas com serviço parado e inscrições ainda
  funcionando. Retomada, duplicatas, ordem trocada, falhas de banco e broker
  devem preservar os dados e permitir recuperação.

## Aceite observável

1. Dois organizadores de organizações diferentes consultam eventos próprios.
   Acesso cruzado e cabeçalhos de identidade forjados falham. Vínculo removido
   deixa de autorizar após o consumo, mesmo com member-added antigo reentregue.
2. Criação, fila, promoção, confirmação paga e cancelamento reais do Java
   convergem para a API e para a tela, com schemas de eventos originais validados.
3. created CONFIRMED e confirmed da mesma inscrição resultam em uma inscrição,
   mesmo duplicados e fora de ordem. Pagamento anterior à inscrição é relacionado
   posteriormente. Pagamento não é usado para confirmar a inscrição na projeção.
4. Cada página tem até 100 atividades. Totais são iguais nas várias páginas de
   uma mesma leitura estável. Fora do intervalo, a página é vazia.
5. Métricas sem produtor integrado permanecem null com cobertura explícita.
   Uma projeção vazia não é apresentada como retrato completo do histórico.
6. Relatórios indisponível não interrompe o fluxo de inscrição e recupera seu
   backlog depois. Contratos HTTP, JWT real, PostgreSQL/RabbitMQ/Keycloak reais
   e a tela integrada compõem a evidência do aceite.

## Situação da implementação

Foram definidos escopo, contrato HTTP proposto, dados, plano e tarefas. O pacote
reports, a migração inicial, as projeções, o consumidor RabbitMQ e a API protegida
estão implementados, com 101 testes passando, incluindo PostgreSQL, RabbitMQ e
Keycloak reais. Compose e rota do Gateway estão configurados, com imagem Python
validada e 18 testes do Gateway passando. A tela foi implementada com seis testes
locais, dentro de uma suíte frontend com 99 testes passando. O fluxo principal
Java–Python, a tela com login real e a recuperação de backlog foram validados
em stack isolada, preservando os volumes do ambiente anterior. As janelas de
queda foram verificadas com processos reais no Windows e Linux. O workflow
está preparado e validado localmente, aguardando publicação para execução no
GitHub. Reordenação de eventos Java e duplicatas foram validadas na stack
integrada. Permanecem a revisão da equipe e as dependências futuras F01–F04.
