# Projeções de leitura de Relatórios

Modelo inicial implementado em reports/, com tabelas criadas pela migração
Alembic 001_reports. Banco exclusivo reports. Os nomes abaixo são locais ao serviço.

| Tabela | Chave | Dados principais |
|---|---|---|
| event_projection | event_id | organization_id, event_version quando houver evento de origem, updated_at. |
| activity_projection | activity_id | event_id, organization_id, declared_capacity, source_version, occurred_at, updated_at. |
| organization_member_projection | organization_id + user_id | active, source_version, occurred_at, updated_at. |
| registration_projection | registration_id | activity_id, status, source_version, occurred_at, updated_at. |
| payment_projection | payment_id | registration_id, status APPROVED no primeiro incremento, source_version, occurred_at, updated_at. |
| capacity_conflict_projection | activity_id | triggering_activity_version, requested_capacity, applied_capacity, reserved_at_conflict, occurred_at, updated_at. |
| processed_events | message_id | event_type, processed_at. |
| collection_metadata | chave única | collection_started_at, persistido na inicialização. |

Identificadores UUID, versões bigint positivas e timestamps UTC. Constraints
locais validam status e números não negativos. Índices em activity.event_id,
registration.activity_id e payment.registration_id. Não há FK obrigatória
entre projeções cujas mensagens podem chegar reordenadas, nem FK entre bancos.
O participantId dos contratos de inscrição é validado na entrada, mas sua
persistência é dispensável para estes indicadores agregados.

## Regras de atualização

- Deduplicação e aplicação da projeção acontecem na mesma transação.
- Versão maior atualiza. Menor ou igual não altera a linha de negócio, mas a
  mensagem é reconhecida como processada para interromper sua reentrega.
- Vínculo removido é mantido com active=false. Um vínculo removido de versão 4
  não volta a autorizar com um member-added de versão 3.
- Inscrição recebe o status de created/promoted, CONFIRMED de confirmed e
  CANCELLED de cancelled. São versões do agregado inscrição.
- Pagamento aprovado usa aggregateId=paymentId. Sua versão só ordena o
  pagamento. A inscrição continua sendo atualizada pelos próprios eventos.
- Atividade e seu conflito têm fontes distintas. O conflito preserva a versão
  da atividade que o provocou em coluna separada, sem bloquear um activity.updated
  da mesma versão. reserved_at_conflict é histórico, não a ocupação atual.
- event.published associa evento à organização. Atividade recebida primeiro
  pode estabelecer essa associação por eventId/organizationId. Versões de
  atividade nunca são comparadas com a versão do agregado evento.
- Metadados e projeções entram no mesmo commit. Duplicata não altera o
  lastUpdatedAt dos dados de negócio. updated_at é registrado pelo PostgreSQL
  durante a gravação e fica visível após o commit, separado do occurredAt do
  produtor. Ele não representa o timestamp físico exato do commit.

## Semântica das consultas

Inscrições por estado são contadas por registration_id. totalObserved soma
todos os estados suportados. OccupiedSeats conta CONFIRMED + PENDING_PAYMENT.
waitlisted conta WAITLISTED. Reinscrições têm IDs próprios e preservam a
inscrição cancelada para a contagem histórica por estado.

Pagamentos aprovados são contados por payment_id, ligados ao evento por
registration_id → activity_id → event_id. Pagamentos sem inscrição local são
mantidos para o vínculo posterior. Aprovação não é equivalente a inscrição
confirmada, e o cancelamento da inscrição não apaga a aprovação de pagamento.

O total do evento agrega todas as atividades conhecidas. A página de atividades
usa ordenação estável por UUID, limit entre 1 e 100 e offset >= 0. lastUpdatedAt
é o maior updated_at das projeções relevantes do evento, incluindo pagamentos
que já puderam ser relacionados. Uma associação posterior exige considerar o
instante do commit que tornou o pagamento visível naquele relatório.

O relatório representa a coleta iniciada em collection_started_at. O primeiro
incremento usa null para contagens de EXPIRED, PAYMENT_REJECTED, desfechos
negativos de pagamentos e check-in, com coverage indicando indisponibilidade.
As próximas migrações e contratos definirão a extensão de status com os eventos
da S5/S8. Toda migração aplicada será preservada, com correções roll-forward.
