# Tarefas da S10 — indicadores do organizador

Status planejado. Esta lista cobre a preparação e o primeiro incremento, com
dependências para completar RF11. Tarefas abertas não representam implementação.

- [x] P01 Conferir develop, contratos existentes, PRs #34/#35 e issue #17.
- [x] P02 Preservar backup e criar branch própria de develop 54b127d.
- [x] P03 Definir spec, plano, modelo de dados e contrato HTTP proposto.
- [x] P05 Validar OpenAPI 3.1, referências, schemas, exemplos e limites do contrato.
- [ ] P04 Revisar com a equipe as propostas de rota, cobertura de métricas e
  alcance histórico registradas neste planejamento.
- [ ] I01 Escrever testes de projeção antes do código e observar falha para
  duplicata, ordem trocada, tombstone de vínculo e versões independentes.
- [ ] I02 Criar reports com stack ADR-012, lockfile e migração Alembic inicial.
- [ ] I03 Implementar consumo transacional e deduplicação dos eventos previstos.
- [ ] I04 Testar e implementar retry, DLQ, ACLs do broker e recuperação após queda
  antes/depois do commit e antes do ACK, com broker e banco reais.
- [ ] I05 Testar JWT e isolamento por organização com Keycloak real, incluindo
  token inválido, role insuficiente, headers forjados e vínculo removido (T11/12/28).
- [ ] I06 Implementar API conforme reports.openapi.yaml, snapshot consistente,
  paginação, metadados, métricas indisponíveis e RFC 9457.
- [ ] I07 Implementar saúde, logs JSON e configuração por ambiente sem segredos.
- [ ] I08 Integrar reports, usuário do broker, ambiente e Gateway ao Compose.
  Conferir migração local sem excluir os dados existentes.
- [ ] I09 Escrever testes da UI e criar a tela do organizador com tipos gerados,
  atualização, estados vazios, erro, paginação e cobertura parcial.
- [ ] I10 Validar ponta a ponta usando produtores Java e dependências reais,
  inscrição gratuita e paga, promoção, cancelamento e pagamento anterior à inscrição.
- [ ] I11 Demonstrar que parar Relatórios preserva inscrições e que retomar
  processa backlog sem alterar contagens por duplicata (T09/10/13).
- [ ] I12 Acrescentar CI de Relatórios e conferir contratos, estilo e segredos.
- [ ] I13 Registrar no quickstart resultados executados, comandos, limites,
  recursos de demonstração criados e cobertura de RF11/RI01.
- [ ] F01 Após integração da S5, definir recusa/expiração/falha de pagamento,
  estados finais de inscrição e corrida de aprovação tardia com as versões
  independentes. Consumir contratos compartilhados e validar no Java–Python.
- [ ] F02 Após S8, integrar check-in e comparecimento, com versão independente
  para presença quando o contrato exigir. O schema definitivo orientará a regra.
- [ ] F03 Após S7, integrar cancelamento de evento/atividade e tombstones.
- [ ] F04 Definir replay das origens se a equipe exigir indicadores completos
  de dados criados antes da entrada em operação de Relatórios.

P04 é revisão normal do planejamento. O desenvolvimento autorizado pode avançar
pelas decisões propostas enquanto a equipe acompanha o diff, ajustando decisões
quando houver retorno. Aceite integral de RF11 exige as integrações previstas.
