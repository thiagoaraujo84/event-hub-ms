# Avisos de entrada na lista de espera e cancelamento

Branch `feature/007-waitlist-cancellation-notifications`, criada em 2026-11-12 sobre
o commit d8bd4d7 do PR #27 e sincronizada com a `develop` depois do merge do PR #27
(S4: usuário `notifications` no broker, retry pela exchange `notifications.registrations.retry`).
Este incremento depende da primeira entrega da S6. Rastreia RF08 parcial, RF06, RN05, RQ03, RQ05, RQ06 e RQ07,
ADR-003/004/008/009/012 e cenários T09, T10, T13 e T24.

## Comportamento

- `registration.created.v1` com `status=WAITLISTED` gera um aviso simulado ao
  `participantId`. Os estados `CONFIRMED` e `PENDING_PAYMENT` são validados e
  reconhecidos com ACK, sem entrega ou consulta ao Keycloak. A confirmação usa
  exclusivamente `registration.confirmed.v1`.
- `registration.cancelled.v1` gera um aviso simulado ao `participantId`, tanto
  para `PARTICIPANT_REQUEST` quanto para `ACTIVITY_CANCELLED`. O produtor Java
  atual permite demonstrar o primeiro motivo. O segundo pertence à futura S7.
- Os avisos representam acontecimentos históricos. Cada `messageId` elegível
  tem uma entrega independente, mesmo com chegada fora de ordem. A versão e
  `occurredAt` são preservados. Não há projeção do estado atual nem supressão
  automática de avisos anteriores após um cancelamento.
- Uma inscrição pode receber aviso de espera, confirmação após promoção e
  cancelamento. Reentregar qualquer uma dessas mensagens não duplica seu aviso.
- O registro simulado contém tipo do evento e identificadores. Não inclui
  posição na fila, nome da atividade, promessa de vaga ou reembolso.

## Plano e dados

Reutilizar a fila `notifications.registrations`, acrescentando bindings exatos
para `created` e `cancelled`. Validar cada payload com modelos discriminados por
`type`, confrontados nos testes com os JSON Schemas compartilhados. Na entrega
direta, a routing key deve coincidir com o tipo do envelope. Retry e replay
retornam pela fila principal, preservando o tipo no corpo.

Reutilizar `notification_delivery`, `notification_attempt` e `processed_events`.
O campo `event_type` já admite os três tipos. A unicidade continua por mensagem,
sem migração de banco. Eventos `created` inelegíveis não produzem efeitos e
podem ser reconhecidos novamente de modo determinístico, sem dedupe persistida.
Falhas, quatro tentativas, DLQ, replay e resolução no Keycloak seguem a spec 006.

## Aceite

1. Validar todos os estados de created, os dois motivos de cancelled, campos
   obrigatórios, enums inválidos e campos adicionais compatíveis.
2. Demonstrar ausência de chamada ao Keycloak e de escrita de entrega para
   created CONFIRMED/PENDING_PAYMENT, incluindo retorno de retry/replay.
3. Demonstrar bindings exatos, validação de routing key, deduplicação e retry/DLQ
   dos novos eventos com RabbitMQ e PostgreSQL reais.
4. Pelo Gateway Java, criar inscrição confirmada, outra WAITLISTED, cancelar a
   primeira e observar promoção da segunda. Validar mensagens originais contra
   seus contratos e os avisos correspondentes no banco de Notificações.
5. Executar regressão Python, Ruff e busca de segredos. Registrar resultados e
   limites em `quickstart.md`.

Os contratos de eventos permanecem os publicados. Pagamentos, expiração,
destinatários de avisos gerais de eventos/atividades e canal real ficam para
incrementos posteriores. RF08 continua parcial.
