# Research: Recusa, expiração, provedor fora e pagamento tardio (S5)

Decisões de desenho da S5 sobre o código da S4 (`registrations/`, `payments/`, `common/`, `asaas-stub/`). Nenhuma dependência nova.

## R1. Job de expiração em Inscrições

- **Decision:** `ExpirationJob` com `@Scheduled(fixedDelay = eventhub.registration.expiration-interval, padrão 10s)` (o agendamento já está ligado por `OutboxConfig`). A cada execução, seleciona sem bloqueio até `eventhub.registration.expiration-batch` (padrão 100) ids com `status = 'PENDING_PAYMENT' AND expires_at <= agora`, em ordem de `expires_at`, e processa cada um numa transação própria (`TransactionTemplate`): lê a atividade da inscrição, bloqueia a atividade (`FOR NO KEY UPDATE`), relê a inscrição com `FOR UPDATE`, confere de novo `PENDING_PAYMENT` e `expires_at <= agora`, muda para `EXPIRED`, libera a vaga (`releaseSeat`), grava `registration.expired.v1` e chama `WaitlistPromotion.promote` (que já respeita a exceção da janela fechada paga). Uma falha numa inscrição gera log ERROR e o job segue para a próxima; ela volta na execução seguinte. Índice parcial novo `registration (expires_at) WHERE status = 'PENDING_PAYMENT'`.
- **Rationale:** é o mesmo caminho e a mesma ordem de bloqueios do cancelamento (ADR-007, R1 da S3), então a concorrência com cancelamento, aprovação e recusa já está resolvida pela releitura sob bloqueio. Execuções sobrepostas (várias instâncias) não expiram duas vezes, porque a segunda encontra a inscrição fora de `PENDING_PAYMENT`. Com intervalo de 10 s e lote de 100, a SC-001 (60 s) sobra.
- **Alternatives considered:** `FOR UPDATE SKIP LOCKED` no lote (inverteria a ordem de bloqueio atividade → inscrição; desnecessário com um nó); ShedLock ou Quartz (dependência nova sem necessidade); expirar no consumo de `payment.*` ou por mensagem atrasada no broker (TTL por mensagem, mais um mecanismo para a mesma coisa).

## R2. `correlationId` da inscrição promovida

- **Decision:** a promoção (`WaitlistPromotion`) passa a gravar em `registration.correlation_id` o `correlationId` da causa (o do MDC, o mesmo que vai no `payment.requested.v1`). O job usa `registration.correlation_id` no MDC antes de logar e de gravar `registration.expired.v1`.
- **Rationale:** a FR-020 e o ADR-006 pedem o `correlationId` da inscrição no job; para a promovida, o pagamento já carrega o da causa (veio no `payment.requested.v1`), e as duas pontas precisam do mesmo valor para T32. Hoje a coluna só é escrita na criação e não é lida por ninguém.
- **Alternatives considered:** guardar os dois (original e da causa): coluna a mais sem leitor.

## R3. Recusa em Inscrições

- **Decision:** `PaymentResults.reject(registrationId, paymentId)`: lê a inscrição sem bloqueio só para achar a atividade, bloqueia a atividade, relê a inscrição com bloqueio; se `PENDING_PAYMENT` (com ou sem prazo vencido), vai a `PAYMENT_REJECTED` (versão + 1, sem evento de inscrição), libera a vaga e promove; em outro estado, log INFO `payment_rejected_ignored`. Inscrição desconhecida: exceção, retry e DLQ (como a aprovação). `CoreEventsListener` ganha o caso `payment.rejected.v1`; `registrations.core` ganha a ligação `payments.events:payment.rejected.v1` (`application.yml`). O `RegistrationRepository.markCancelled` vira `markStatus(id, status)`, usado por cancelamento, recusa e expiração.
- **Rationale:** a aprovação bloqueia só a inscrição; a recusa bloqueia atividade e depois inscrição, como o cancelamento: não há ciclo e quem pega a inscrição primeiro vence. A versão sem evento deixa um salto na sequência, o que o ADR-008 já admite (aplica-se se maior).
- **Alternatives considered:** evento `registration.payment-rejected.v1` (não existe no catálogo do PRD §9; Notificações e Relatórios consomem `payment.rejected.v1`).

## R4. Webhooks de vencimento, recusa e remoção

- **Decision:** `WebhookProcessing` passa a tratar:
  - `PAYMENT_OVERDUE` → `EXPIRED`/`EXPIRED`, `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` → `REJECTED`/`REFUSED`, só em `CHARGE_CREATED`: consulta `GET /payments/{id}`; se `CONFIRMED`/`RECEIVED`, resultado `NOT_APPLIED` e WARN `webhook_not_applied`; se 404, `NOT_APPLIED`; senão `DELETE /payments/{id}` (404 é sucesso), `markFailed(id, status, reason)` e `payment.rejected.v1` na outbox, tudo na transação do webhook.
  - `PAYMENT_DELETED`: `IGNORED` em `CANCELLED`; nos demais, `IGNORED` com WARN `charge_deleted_externally`. Sem consulta.
  - aprovação: aceita `CHARGE_CREATED`, `CANCELLED`, `REJECTED` e `EXPIRED`; nos três últimos, WARN `late_payment_recorded` antes de aprovar.
  - O `payment.id` passa a ser obrigatório no corpo também para vencimento e recusa (400 sem ele).
  - `webhook_event.result` ganha `REJECTED`, `EXPIRED` e `NOT_APPLIED` (migração V2).
- **Rationale:** a remoção síncrona dentro da transação do webhook é o mesmo padrão da aprovação (consulta síncrona, falha → 502, nada persistido, o Asaas reenvia), e garante que nunca existe `REJECTED`/`EXPIRED` com a cobrança pagável (spec FR-009, ajustada nesta fase). Como a consulta acabou de funcionar, a remoção falhar é raro. Se a cobrança foi paga entre a consulta e a remoção, o Asaas recusa a remoção, a resposta é 502 e o reenvio vê a cobrança paga (`NOT_APPLIED`), seguido do webhook de aprovação.
- **Alternatives considered:** remoção assíncrona (tarefa pendente na tabela, publicada pela outbox para a própria fila): mais um mecanismo e um estado intermediário só para não atrasar o resultado em caso de falha do provedor, que já está falhando; publicar sem remover (rejeitado na clarificação Q1).

## R5. Classificação das falhas na criação da cobrança

- **Decision:** duas exceções em `payments/.../payment`:
  - `ProviderUnavailableException`: `ResourceAccessException` (conexão, tempo esgotado) ou status 5xx/429, do Asaas (`AsaasClient`) ou do Keycloak (`PayerProfiles`, inclusive na obtenção do token).
  - `ProfileIncompleteException`: Keycloak 404 (usuário inexistente), nome ou CPF/CNPJ ausentes no cadastro (validados antes de chamar o Asaas), ou Asaas 400 em `POST /customers`.
  - Os demais erros (4xx de configuração, erro interno) continuam como hoje.
- **Rationale:** o PRD (§8.2) só leva a `FAILED` por indisponibilidade ou cadastro; um erro de configuração não é indisponibilidade e não deve virar `PROVIDER_UNAVAILABLE` silenciosamente: vai à DLQ com ERROR, e a expiração libera a vaga. O endereço é opcional porque o Asaas não o exige e o RF07 diz "endereço informado quando disponível" (spec FR-014 ajustada nesta fase).
- **Alternatives considered:** tratar todo erro do provedor como indisponibilidade (esconde configuração errada).

## R6. Esgotamento das tentativas sem DLQ

- **Decision:** `ConsumerRetry` (em `common/`) ganha `boolean lastAttempt(Message)` (tentativas já feitas ≥ número de atrasos). Em `RegistrationEventsListener`, depois do rollback da transação principal:
  - `ProfileIncompleteException` → `ChargeFailure.fail(..., PROFILE_INCOMPLETE)` numa transação nova, sem retry;
  - `ProviderUnavailableException` na última tentativa → `ChargeFailure.fail(..., PROVIDER_UNAVAILABLE)`;
  - senão `retry.fail(message, e)`.
  - `ChargeFailure.fail` marca o `messageId` como processado, registra o pagamento `PENDING_CREATION` se não existir (a transação anterior foi desfeita), bloqueia a linha e, só se ainda `PENDING_CREATION`, vai a `FAILED` com `failure_reason` e grava `payment.rejected.v1`; em outro estado (cancelado no meio), nada (FR-015).
  - Se o próprio `ChargeFailure` falhar (banco), a mensagem volta ao `retry.fail`, que manda à DLQ.
  - Os atrasos ficam os de hoje (`5s,30s,2m`, cerca de 2,6 min, configuráveis por `EVENTHUB_CONSUMER_RETRY_DELAYS`), abaixo do TTL padrão de 15 min.
- **Rationale:** reaproveita o retry por filas TTL existente e só troca o destino final no caso que o PRD define; a contagem de tentativas já está no cabeçalho `x-attempt`.
- **Alternatives considered:** retry em memória dentro do consumidor (prende o consumidor único por minutos); consumir a DLQ para converter em `FAILED` (mais uma fila e um consumidor).

## R7. Expiração em Pagamentos

- **Decision:** `payments.registrations` ganha a ligação `registrations.events:registration.expired.v1`; o listener encaminha para o mesmo `PaymentCancellation.handle` (cancelamento e expiração têm o mesmo efeito no PRD §8.2). Estados `REJECTED`, `EXPIRED` e `FAILED` caem no "sem efeito" existente. Remoção recusada pelo provedor (`AsaasException` 4xx diferente de 404) em `PaymentCancellation`: consulta `getPayment`; se `CONFIRMED`/`RECEIVED`, não muda o pagamento (`CHARGE_CREATED`), WARN `charge_already_paid` e conclui; senão relança (retry). Vale para cancelamento e expiração (clarificação de 2026-11-13).
- **Rationale:** T31 e a parte de Pagamentos da US1 já são o comportamento da S4 para cancelamento; muda só a entrada.
- **Alternatives considered:** classe nova `PaymentExpiration` (código duplicado).

## R8. `reason` no pagamento e na consulta

- **Decision:** coluna `failure_reason varchar(30)` com `CHECK` dos quatro valores e `CHECK (status NOT IN ('REJECTED','EXPIRED','FAILED') OR failure_reason IS NOT NULL)`; mantida como histórico se o pagamento depois for `APPROVED` (aprovação tardia), mas a consulta só a mostra em `REJECTED`, `EXPIRED` e `FAILED`. Contrato `payments.openapi.yaml` v0.2.0.
- **Decision (link):** coluna `charge_removed_at`, gravada em toda remoção de cobrança (`PaymentCancellation` e webhook de vencimento ou recusa); `PaymentController` mostra `invoiceUrl` só em `CHARGE_CREATED`/`APPROVED` com ela nula.
- **Rationale:** clarificações de 2026-11-13 (`reason` na consulta; sem link na aprovação tardia, porque o link de cobrança removida pode não abrir).

## R9. Stub do Asaas

- **Decision:** `AsaasStub` ganha `deliverEvent(chargeId, eventType)` (e a rota de controle `POST /__stub/payments/{id}/events/{type}` para o smoke), que envia ao webhook um evento com `id` novo; `setCharge` já permite deixar a cobrança `OVERDUE` ou paga antes. As falhas usam o `failNext`/`failNextAfterEffect`/`delayNext` existentes (inclusive `POST /v3/customers` com 400 para cadastro recusado e `DELETE /v3/payments/{id}` com 500 para remoção falha).
- **Rationale:** o stub já tem a infraestrutura de falhas; só falta disparar tipos de evento além da aprovação.

## R10. Testes de indisponibilidade do Keycloak

- **Decision:** nos ITs de Pagamentos, o Keycloak fora é simulado apontando `eventhub.keycloak.admin-url` de um contexto de teste para uma porta fechada (conexão recusada, imediata) e, para tempo esgotado, para o próprio stub com `delayNext` maior que o `read-timeout` reduzido do teste. O Keycloak real continua para o caminho feliz e para o usuário sem CPF (criado no realm de teste).
- **Rationale:** pausar o contêiner compartilhado do Keycloak quebraria a validação de JWT dos outros testes do módulo.

## R11. Verificações dedicadas (T22, T32) e smoke

- **Decision:** T22 com relógio fixo em Inscrições (atividade com `registrationClosesAt` antes de agora + TTL; inscrição depois do fechamento → 422) e em Pagamentos (inscrição às 23h30 de São Paulo → `dueDate` do mesmo dia). T32 com captura de log JSON nos ITs (job, webhook, consumo) filtrando pelo `correlationId` do pedido, e no smoke pelos logs do Compose. `scripts/s5-smoke.sh` provoca a expiração sem mexer no TTL: cria atividade paga com `registrationClosesAt` a cerca de 1 min, o que faz `expiresAt = registrationClosesAt` (RN08), e cobre recusa e provedor fora pelo controle do stub.
- **Rationale:** o smoke roda contra o Compose padrão (`REGISTRATION_TTL` de 15 min) sem reconfiguração.
