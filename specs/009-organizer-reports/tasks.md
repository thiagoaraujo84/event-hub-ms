# Tarefas da S10 — indicadores do organizador

Implementação iniciada em 2026-11-14. Esta lista cobre a preparação e o primeiro incremento, com
dependências para completar RF11. Tarefas abertas não representam implementação.

- [x] P01 Conferir develop, contratos existentes, PRs #34/#35 e issue #17.
- [x] P02 Preservar backup e criar branch própria de develop 54b127d.
- [x] P03 Definir spec, plano, modelo de dados e contrato HTTP proposto.
- [x] P05 Validar OpenAPI 3.1, referências, schemas, exemplos e limites do contrato.
- [x] P06 Criar os checklists de requisitos, API e segurança seguindo a organização das specs anteriores.
- [x] P07 Revisar e preencher os checklists com referências aos requisitos, registrando lacunas e correções.
- [ ] P04 Revisar com a equipe as propostas de rota, cobertura de métricas e
  alcance histórico registradas neste planejamento.
- [x] I01 Escrever testes de projeção antes do código e observar falha para
  duplicata, ordem trocada, tombstone de vínculo e versões independentes.
- [x] I02 Criar reports com stack ADR-012, lockfile e migração Alembic inicial.

Evidências em quickstart.md. Projeções e consumo já passaram em PostgreSQL e
RabbitMQ reais. Os checklists registram revisão técnica local dos requisitos.
O acompanhamento da equipe permanece em P04.

- [x] I03 Implementar consumo transacional e deduplicação dos eventos previstos.
- [x] I04 Testar e implementar retry, DLQ, ACLs do broker e recuperação após queda
  antes/depois do commit e antes do ACK, com broker e banco reais.
- [x] I05 Testar JWT e isolamento por organização com Keycloak real, incluindo
  token inválido, role insuficiente, headers forjados e vínculo removido (T11/12/28).
- [x] I06 Implementar API conforme reports.openapi.yaml, snapshot consistente,
  paginação, metadados, métricas indisponíveis e RFC 9457.
- [x] I07 Implementar saúde, logs JSON e configuração por ambiente sem segredos.
- [x] I08 Integrar reports, usuário do broker, ambiente e Gateway ao Compose.
  Conferir migração local sem excluir os dados existentes.
  - [x] I08a Criar imagem não-root com contratos e inicialização por migração.
  - [x] I08b Configurar serviço, ambiente, usuário do broker e rota pública.
  - [x] I08c Validar Compose e inicialização da imagem contra banco/broker reais.
  - [x] I08e Validar rota e regressões com a suíte do Gateway, 18 testes passando.
  - [x] I08d Preparar e validar a stack isolada integrada preservando os dados locais.
- [x] I09 Escrever testes da UI e criar a tela do organizador com tipos gerados,
  atualização, estados vazios, erro, paginação e cobertura parcial.
  Evidência local e visual em quickstart.md. Complementos Java–Python permanecem em I10d.
- [x] I10 Validar ponta a ponta usando produtores Java e dependências reais,
  inscrição gratuita e paga, promoção, cancelamento e pagamento anterior à inscrição.
  - [x] I10a Validar criação/publicação Java, inscrição gratuita, fila, promoção e cancelamento pelo Gateway.
  - [x] I10b Validar reserva paga, cobrança no stub, webhook e confirmação refletidos no relatório.
  - [x] I10c Conferir a tela com login real por PKCE e dados reais da stack isolada.
  - [x] I10d Completar o cenário reordenado de pagamento anterior à inscrição no fluxo integrado.
- [x] I11 Demonstrar que parar Relatórios preserva inscrições e que retomar
  processa backlog sem alterar contagens por duplicata (T09/10/13).
  - [x] I11a Confirmar inscrição real durante parada e convergência do backlog após retomada.
  - [x] I11b Completar injeção de duplicatas no roteiro da stack integrada; deduplicação já coberta em banco/broker reais.
- [x] I12 Acrescentar CI de Relatórios e conferir contratos, estilo e segredos.
  Workflow validado localmente. Execução no GitHub aguarda publicação da branch.
- [x] I13 Registrar no quickstart resultados executados, comandos, limites,
  recursos de demonstração criados e cobertura de RF11/RI01.
- [ ] F01 (parcial: estados da inscrição feitos, ver abaixo) Após integração da S5, definir recusa/expiração/falha de pagamento,
  estados finais de inscrição e corrida de aprovação tardia com as versões
  independentes. Consumir contratos compartilhados e validar no Java–Python.
  - Feito (PR da S10, após a S5 em develop): `registration.expired.v1` e `payment.rejected.v1` consumidos;
    EXPIRED e PAYMENT_REJECTED viram contagens reais (`coverage.registrationFailures` = true);
    PAYMENT_REJECTED é derivado na consulta e a aprovação tardia não o desfaz; testes em
    `reports/tests` (unitário, projeção e API) e migração `002_s5_outcomes`.
  - Falta: contagens de pagamentos recusados/expirados/falhos (`payments.refused|expired|failed`,
    `coverage.paymentFailures` segue false) e a validação Java–Python com os produtores reais da S5.
- [ ] F02 Após S8, integrar check-in e comparecimento, com versão independente
  para presença quando o contrato exigir. O schema definitivo orientará a regra.
- [ ] F03 Após S7, integrar cancelamento de evento/atividade e tombstones.
- [ ] F04 Definir replay das origens se a equipe exigir indicadores completos
  de dados criados antes da entrada em operação de Relatórios.

P04 é revisão normal do planejamento. O desenvolvimento autorizado pode avançar
pelas decisões propostas enquanto a equipe acompanha o diff, ajustando decisões
quando houver retorno. Aceite integral de RF11 exige as integrações previstas.

## Phase 1: Convergence

- [x] T001 Atualizar `docs/PRD.md` (RF11 e, se citado, §12.1/§15 para a S10) para dizer que `EXPIRED` e `PAYMENT_REJECTED` já são contagens reais, derivadas de `registration.expired.v1` e `payment.rejected.v1`, e que só as contagens de falha de pagamento e o comparecimento seguem pendentes, conferindo que o diagrama C4 e o ADR não contradizem o texto per PRD §15, constituição I (partial)
