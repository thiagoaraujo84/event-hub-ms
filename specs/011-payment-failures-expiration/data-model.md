# Data Model: Recusa, expiração, provedor fora e pagamento tardio (S5)

Só o que muda em relação à S4 ([data-model da S4](../005-paid-registration/data-model.md)). Migrações roll-forward (constituição).

## Inscrições (`registrations`)

### Migração `V5__expiration.sql`

```sql
CREATE INDEX registration_pending_expires_idx ON registration (expires_at) WHERE status = 'PENDING_PAYMENT';
```

Os estados `PAYMENT_REJECTED` e `EXPIRED` já existem no `CHECK` (V1); `expires_at` fica como histórico depois de `PENDING_PAYMENT` (V4).

### `registration` — transições novas

| De | Para | Gatilho | Vaga | Outbox (mesma transação) |
|---|---|---|---|---|
| `PENDING_PAYMENT` | `EXPIRED` | job, `expires_at <= agora` (R1) | libera; promove (exceto paga com janela fechada) | `registration.expired.v1` + eventos da promoção |
| `PENDING_PAYMENT` | `PAYMENT_REJECTED` | `payment.rejected.v1`, qualquer `reason`, com ou sem prazo vencido (R3) | libera; promove (mesma exceção) | só os eventos da promoção |

- `version` cresce em um nas duas; em `PAYMENT_REJECTED` não há evento de inscrição (salto admitido pelo ADR-008).
- `correlation_id`: na promoção, passa a ser o da causa (R2); o job e a recusa logam com ele.
- `payment.rejected.v1` em outro estado: sem efeito (`payment_rejected_ignored`). `payment.approved.v1` em `EXPIRED`/`PAYMENT_REJECTED`: `late_payment_ignored` (regra da S4).
- Ordem de bloqueio nas duas: `activity_capacity` (`FOR NO KEY UPDATE`) e depois `registration` (`FOR UPDATE`), como o cancelamento.

## Pagamentos (`payments`)

### Migração `V2__failures.sql`

```sql
ALTER TABLE payment ADD COLUMN failure_reason varchar(30)
    CHECK (failure_reason IN ('REFUSED', 'EXPIRED', 'PROVIDER_UNAVAILABLE', 'PROFILE_INCOMPLETE'));
ALTER TABLE payment ADD COLUMN charge_removed_at timestamptz;
ALTER TABLE payment ADD CONSTRAINT payment_failure_reason_ck
    CHECK (status NOT IN ('REJECTED', 'EXPIRED', 'FAILED') OR failure_reason IS NOT NULL);

ALTER TABLE webhook_event DROP CONSTRAINT webhook_event_result_check;
ALTER TABLE webhook_event ADD CONSTRAINT webhook_event_result_check
    CHECK (result IN ('APPROVED', 'REJECTED', 'EXPIRED', 'IGNORED', 'UNKNOWN_CHARGE', 'NO_EFFECT', 'NOT_CONFIRMED',
                      'NOT_APPLIED'));
```

O nome da restrição de `webhook_event.result` é o gerado pelo PostgreSQL na V1 (`webhook_event_result_check`); o teste de schema confere.

### `payment` — transições novas

| De | Para | Gatilho | Provedor | Outbox |
|---|---|---|---|---|
| `CHARGE_CREATED` | `EXPIRED` | webhook `PAYMENT_OVERDUE`, cobrança não paga no provedor | remove a cobrança | `payment.rejected.v1` (`EXPIRED`) |
| `CHARGE_CREATED` | `REJECTED` | webhook `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED`, cobrança não paga | remove a cobrança | `payment.rejected.v1` (`REFUSED`) |
| `PENDING_CREATION` | `FAILED` | tentativas esgotadas por indisponibilidade do Asaas ou do Keycloak | nada | `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`) |
| `PENDING_CREATION` | `FAILED` | cadastro incompleto ou recusado | nada | `payment.rejected.v1` (`PROFILE_INCOMPLETE`) |
| `CANCELLED`, `REJECTED`, `EXPIRED` | `APPROVED` | webhook de aprovação confirmado no provedor (aprovação tardia) | consulta | `payment.approved.v1` |
| `PENDING_CREATION`, `CHARGE_CREATED` | `CANCELLED` | `registration.expired.v1` (como `registration.cancelled.v1` na S4) | aborta ou remove | nenhuma |
| `CHARGE_CREATED` | `CHARGE_CREATED` | `registration.expired.v1` ou `registration.cancelled.v1` com a remoção recusada e a cobrança paga no provedor | consulta | nenhuma (WARN `charge_already_paid`; o webhook aprova depois) |

- `failure_reason` gravado com `REJECTED`, `EXPIRED` e `FAILED`; mantido se o pagamento for depois a `APPROVED`.
- `charge_removed_at` gravado sempre que a cobrança é removida no provedor (`CHARGE_CREATED` → `CANCELLED`, `REJECTED` ou `EXPIRED`); a consulta só mostra `invoiceUrl` em `CHARGE_CREATED`/`APPROVED` com `charge_removed_at` nulo (clarificação de 2026-11-13).
- `REJECTED` e `EXPIRED` mantêm `asaas_payment_id` (a aprovação tardia acha o pagamento por ele); `FAILED` não tem.
- `version` cresce em um a cada transição; `aggregateVersion` dos eventos `payment.*` é essa versão.
- `APPROVED` continua definitivo.

### `webhook_event.result`

| Resultado | Quando |
|---|---|
| `REJECTED`, `EXPIRED` | transição aplicada |
| `NOT_APPLIED` | vencimento ou recusa com a cobrança paga ou não encontrada no provedor |
| `IGNORED` | também `PAYMENT_DELETED` |

## Eventos

| Evento | Produtor | `aggregateId` / versão | Payload | Schema |
|---|---|---|---|---|
| `registration.expired.v1` | Inscrições | `registrationId` / versão da inscrição | `registrationId`, `activityId`, `participantId` | `contracts/events/registration.expired.v1.json` (novo) |
| `payment.rejected.v1` | Pagamentos | `paymentId` / versão do pagamento | `registrationId`, `paymentId`, `reason` | `contracts/events/payment.rejected.v1.json` (novo) |

## Configuração

| Propriedade | Serviço | Padrão | Uso |
|---|---|---|---|
| `eventhub.registration.expiration-interval` | Inscrições | `10s` | intervalo do job (R1) |
| `eventhub.registration.expiration-batch` | Inscrições | `100` | inscrições por execução |
| `eventhub.consumer.retry-delays` | Pagamentos | `5s,30s,2m` (já existe) | tentativas da criação antes de `FAILED` (R6) |
| `eventhub.consumer.bindings` | ambos | + `payments.events:payment.rejected.v1` (Inscrições), + `registrations.events:registration.expired.v1` (Pagamentos) | as permissões do broker (FR-034 da S4) já cobrem as duas ligações |
