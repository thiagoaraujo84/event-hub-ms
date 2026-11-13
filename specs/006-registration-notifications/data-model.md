# Data Model: entrega simulada de confirmação

**Status**: migração aplicada em PostgreSQL real, com testes de conclusão atômica, deduplicação e recuperação. Banco exclusivo `notifications`, PostgreSQL 17; migrações Alembic incrementais.

## notification_delivery

| Campo | Tipo / restrição | Finalidade |
|---|---|---|
| message_id | uuid PK | Unicidade pela mensagem recebida. |
| event_type | varchar(100), obrigatório | `registration.confirmed.v1`. |
| registration_id, activity_id, participant_id | uuid, obrigatórios | Identificadores do payload; sem FK entre bancos. |
| correlation_id | uuid, obrigatório | Rastreabilidade. |
| aggregate_version | bigint, positivo | Versão recebida; não é filtro de projeção. |
| occurred_at | timestamptz, obrigatório | Instante do acontecimento de origem. |
| state | varchar, obrigatório | `PENDING`, `RETRY_PENDING`, `DEAD_LETTER_PENDING`, `DEAD_LETTERED`, `DELIVERED`. |
| created_at, updated_at | timestamptz, obrigatórios | Instantes UTC. |
| delivered_at | timestamptz, anulável | Preenchido somente com sucesso. |

Uma mensagem corresponde a um aviso de confirmação. Um participante pode ter várias inscrições e cada inscrição pode ter outros tipos de aviso no futuro; não criar unicidade global por participante ou inscrição.

Transições: `PENDING` → `RETRY_PENDING` → nova tentativa; falha final → `DEAD_LETTER_PENDING` → `DEAD_LETTERED` após confirmação da publicação; sucesso → `DELIVERED` a partir de qualquer estado não concluído. Reprocessamento manual permite nova tentativa após DLQ. `DELIVERED` é terminal e nunca rebaixado por falha concorrente. Registrar `DEAD_LETTERED` depois da publicação é melhor esforço; se essa gravação falhar, não ACK e tolerar transferência duplicada. O estado local não é prova exclusiva da presença de uma mensagem numa fila.

## notification_attempt

| Campo | Tipo / restrição | Finalidade |
|---|---|---|
| id | uuid PK | Identidade da execução; reentregas podem compartilhar x-attempt. |
| message_id | uuid FK local | Entrega relacionada. |
| retry_index | integer, 0 a 3 | Valor x-attempt desta execução; não impor unicidade. |
| started_at | timestamptz | Persistido antes da resolução do destinatário. |
| finished_at | timestamptz, anulável | Nulo se interrompida antes de registrar resultado. |
| result | varchar | `STARTED`, `SUCCEEDED`, `FAILED`, `DUPLICATE`. |
| failure_code | varchar(64), anulável | Código controlado, sem mensagem bruta da exceção. |

Códigos possíveis (lista fechada): `KEYCLOAK_UNAVAILABLE` (indisponibilidade, erro de rede, timeout ou erro HTTP inesperado), `KEYCLOAK_AUTH_FAILED` (token recusado), `RECIPIENT_NOT_FOUND` e `RECIPIENT_EMAIL_MISSING`. Não armazenar corpo HTTP, token, e-mail ou stack trace. Índice por `(message_id, started_at)`.

## processed_events

| Campo | Tipo / restrição | Finalidade |
|---|---|---|
| message_id | uuid PK e FK local | Mensagem concluída. |
| processed_at | timestamptz | Commit do processamento de negócio. |

Inserção na mesma transação da entrega `DELIVERED` e tentativa `SUCCEEDED`. Falha e DLQ não inserem registro, permitindo recuperação posterior. Mensagem já processada é reconhecida sem nova consulta ao Keycloak.

## Invariantes

- Uma única entrega e no máximo uma tentativa `SUCCEEDED` por mensagem; garantir também por índice único parcial em `notification_attempt(message_id) WHERE result = 'SUCCEEDED'`.
- `DELIVERED` exige `delivered_at`; demais estados não o preenchem.
- Não persistir endereço resolvido, credenciais ou payload bruto. Mensagens inválidas ficam na DLQ, sem linha de negócio incompleta inventada.
- Bloqueio da entrega somente nas transações curtas de finalização; não manter transação aberta durante HTTP ou espera de publish confirm.
- Validação e deduplicação não garantem ordenação entre avisos diferentes. Esta fatia só consome confirmação.
