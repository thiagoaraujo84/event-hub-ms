# Research: Cancelamento e lista de espera (S3)

A stack e os mecanismos já estão fixados no ADR-012 e nos ADR-003, 006, 007, 008 e 009, e a S2 os implementou no módulo `registrations/`. Esta pesquisa só decide o que esses documentos deixam em aberto para a S3. Não há `NEEDS CLARIFICATION` restante e nenhuma dependência nova.

## R1. Um único ponto de serialização por atividade: o bloqueio da linha de `activity_capacity`

- **Problema:** a S3 tem quatro operações que mexem na fila e nas vagas da mesma atividade: criar inscrição, cancelar, promover e aplicar `activity.updated.v1`. O invariante central é **fila não vazia implica sem vaga livre** em todo estado confirmado (FR-015, FR-018, SC-003). Um `UPDATE` condicional sozinho (ADR-007) não basta: a entrada na fila não toca em nenhuma linha quando a atividade está lotada, então não bloqueia nada.
- **A corrida que o `UPDATE` sozinho deixa passar:** W (nova inscrição) tenta reservar, não acha vaga e vai entrar na fila. Entre essas duas coisas, C (cancelamento) libera a vaga, vê a fila vazia (W ainda não foi confirmada) e comita. W então comita como `WAITLISTED`: vaga livre com gente esperando, para sempre.
- **Decisão:** toda mudança de fila ou de vagas de uma atividade acontece **com a linha dela em `activity_capacity` bloqueada** (`SELECT ... FOR NO KEY UPDATE`, a mesma força do `UPDATE` de reserva e do upsert da réplica) até o commit.
  - **Criar:** primeiro a tentativa da S2, o `UPDATE ... WHERE reserved < capacity` (caminho rápido, inalterado). Se não reservou: bloquear a linha, **tentar a reserva de novo** (outra transação pode ter liberado entre as duas) e só então, se continuar sem vaga e `waitlist_enabled`, entrar na fila. A transação segura o bloqueio até o commit, então um cancelamento concorrente espera e, quando roda, já enxerga W na fila e a promove.
  - **Cancelar** e **aplicar evento de capacidade:** já bloqueiam a linha (o `UPDATE` de liberação e o upsert), e promovem sob o mesmo bloqueio.
- **Por que `FOR NO KEY UPDATE` e não `FOR UPDATE`:** o `INSERT` em `registration` toma `FOR KEY SHARE` na linha da atividade (chave estrangeira). `FOR UPDATE` conflita com `KEY SHARE`; com duas criações segurando `KEY SHARE` e um cancelamento esperando `FOR UPDATE`, o `UPDATE` de reserva de uma delas entraria na fila atrás do cancelamento, que espera as duas: deadlock. `FOR NO KEY UPDATE` não conflita com `KEY SHARE` e é igual ao `UPDATE` de reserva.
- **Ordem de bloqueios, sempre a mesma:** linha da atividade primeiro, depois as linhas de `registration`. No cancelamento: ler a inscrição sem bloqueio (só para saber a atividade), bloquear a atividade, ler a inscrição de novo com `FOR UPDATE` (o estado pode ter mudado). A criação insere a inscrição nova (invisível aos outros) e depois bloqueia a atividade, então não segura nenhuma linha que outra transação queira.
- **Por quê:** é o mesmo princípio do ADR-007 (decidir em um único ponto, no banco), estendido à fila; sem biblioteca, sem lock consultivo, sem nível de isolamento mais alto (que traria retentativa por falha de serialização).
- **Alternativas:** `SERIALIZABLE` (retry de aplicação em toda colisão e sem ganho sobre o bloqueio explícito); lock consultivo por atividade (um segundo mecanismo, e não protege contra o upsert da réplica que já usa a linha); contar a fila em cada operação sem bloquear (a corrida acima).
- **Verificação:** o teste de concorrência de fila (R10) chama criar e cancelar em paralelo e confere o invariante ao fim de cada rodada; é ele que prova ausência de deadlock e de vaga perdida. Se falhar, o remédio é bloquear a linha também no caminho rápido da criação.

## R2. Ordem da fila: `waitlist_seq` de uma sequência, atribuída sob o bloqueio

- **Decisão:** coluna `registration.waitlist_seq bigint`, preenchida com `nextval` de uma sequência `registration_waitlist_seq` no instante em que a inscrição vira `WAITLISTED` e **depois** do bloqueio da R1; nula em qualquer outro estado (`CHECK ((status = 'WAITLISTED') = (waitlist_seq IS NOT NULL))`). A fila de uma atividade é `WHERE status = 'WAITLISTED' ORDER BY waitlist_seq`, com índice único parcial `(activity_id, waitlist_seq) WHERE status = 'WAITLISTED'`.
- **Por quê:** `created_at` tem resolução de microssegundo e empata (FR-012 exige ordem sem empate); uma sequência é única. Atribuir o valor sob o bloqueio faz a ordem da sequência coincidir com a ordem de commit das entradas da mesma atividade, então "primeiro a entrar" é o primeiro que ficou visível. A sequência é global e não por atividade: só a ordem relativa dentro da atividade importa, e buracos na numeração são inofensivos.
- **Alternativas:** `created_at` com desempate pelo `id` (o `id` é UUID aleatório: o desempate seria arbitrário, mas estável; descartado porque a ordem de chegada real se perde); contador `next_waitlist_position` em `activity_capacity` (mais uma coluna quente e mais um `UPDATE`, sem ganho sobre a sequência).

## R3. Liberar e promover: uma operação só, sob o bloqueio

- **Decisão:** nova classe `WaitlistPromotion` (pacote `eventhub.registrations.waitlist`), chamada **dentro da transação** de quem liberou a vaga ou aumentou a capacidade, já com a linha da atividade bloqueada:
  1. Vagas livres: `capacity - reserved` (com `capacity` já recalculada). Zero, ou `agora >= starts_at` (R8): nada a fazer.
  2. Os primeiros `n` da fila: `SELECT id, participant_id, version FROM registration WHERE activity_id = :a AND status = 'WAITLISTED' ORDER BY waitlist_seq LIMIT :n`. Sob o bloqueio da atividade, nenhuma outra transação muda a fila, então não há `SKIP LOCKED` nem reconferência.
  3. `UPDATE registration SET status = 'CONFIRMED', waitlist_seq = NULL, version = version + 2, updated_at = now() WHERE id = ANY(:ids)` e `UPDATE activity_capacity SET reserved = reserved + :k`. O `reserved <= capacity` é garantido por `k <= n`.
  4. Para cada promovida, na ordem da fila: `registration.promoted.v1` (versão `v+1`) e `registration.confirmed.v1` (versão `v+2`) na outbox (R7). O `registrationId` entra no MDC durante cada uma (FR-024).
  - Devolve a lista das promovidas, para o teste e o log.
- **Liberação no cancelamento de `CONFIRMED`:** `UPDATE activity_capacity SET reserved = reserved - 1, capacity = GREATEST(requested_capacity, reserved - 1) WHERE activity_id = :a` (no `SET`, `reserved` é o valor antigo). A capacidade efetiva é recalculada a partir da pedida (FR-017, clarify de 2026-11-02): depois de uma redução abaixo da ocupação, liberar vaga primeiro reduz o excesso e só promove se sobrar vaga (`capacity - reserved > 0`).
- **Por quê:** mesma função para cancelamento e para aumento de capacidade; e é o ponto que a S4 e a S5 reutilizam (recusa de pagamento e expiração também liberam vaga e promovem, PRD §8.1), a S4 acrescentando o ramo pago (`PENDING_PAYMENT`). Nada disso é acionado na S3 (YAGNI): só a classe e as duas chamadas desta spec.
- **Alternativas:** promover por trigger no banco (lógica de negócio e outbox escondidas no banco); promover num job assíncrono (abre a janela de vaga livre com fila, que o invariante proíbe); promover por mensagem interna (idem, e HTTP/eventos entre serviços não se aplicam dentro do mesmo serviço).

## R4. Criar inscrição: o que muda em `RegistrationService.create`

- **Mantido da S2:** replay por chave antes de tudo, atividade desconhecida (404), paga (422), janela (422), `INSERT` com `ON CONFLICT (participant_id, idempotency_key) DO NOTHING` e índice parcial de inscrição ativa (409 `already-registered`; `WAITLISTED` já está no predicado do índice desde a S2).
- **Mudança:** depois do `INSERT` (provisoriamente `CONFIRMED`, versão 2, como hoje), a reserva falhando deixa de ser sempre 409:
  - `waitlist_enabled` (lido da linha **depois** do bloqueio da R1) falso: `activity-full`, 409, a transação desfaz tudo, como na S2.
  - Verdadeiro: `UPDATE registration SET status = 'WAITLISTED', waitlist_seq = nextval(...), version = 1`, e na outbox só `registration.created.v1` com `status` `WAITLISTED`, versão 1. Sem `registration.confirmed.v1` (FR-013).
- **Por quê o `UPDATE` do estado em vez de decidir antes do `INSERT`:** a precedência da S2 (409 `already-registered` antes de 409 de lotação) vem do `INSERT` falhar no índice parcial; decidir o estado antes obrigaria a reproduzir essa checagem. O `UPDATE` na mesma transação, na mesma linha, é invisível a outros e não toca nenhum índice que importe (o índice parcial inclui `CONFIRMED` e `WAITLISTED`).
- **Resposta:** 201 com o estado `WAITLISTED`. A repetição da mesma chave reconstrói a resposta da linha (estado atual, FR-009 da S2), então mostra `CONFIRMED` depois da promoção.
- **Alternativas:** `INSERT` já com o estado certo e checagem prévia de inscrição ativa por `SELECT` (reintroduz a corrida que o índice resolve); resposta 202 para `WAITLISTED` (o OpenAPI da S2 já trata 201 como "inscrição criada", e o corpo mostra o estado).

## R5. Cancelamento: rota, decisões e ordem

- **Rota:** `POST /api/registrations/{registrationId}/cancel`, sem corpo (PRD §8.5), 200 com a inscrição. A rota do Gateway (`/api/registrations/**`) já cobre o caminho. `SecurityConfig` ganha o `requestMatchers(POST, "/api/registrations/*/cancel").hasRole("PARTICIPANT")` **antes** do `/api/**` genérico (o `GET` continua aberto aos três papéis).
- **Corpo:** ignorado, não lido (não há `@RequestBody`, nem `consumes`); `Content-Type` não é exigido.
- **Ordem (FR-001, FR-004 a FR-006):**
  1. Identificador não UUID: 400 `validation` (como o `GET`).
  2. Ler a inscrição por `id` e `participant_id = sub`: ausente: 404, sem distinguir inexistente de alheia.
  3. Bloquear a atividade e reler a inscrição com `FOR UPDATE` (R1).
  4. `CANCELLED`: 200 com a inscrição, sem efeito (idempotente por estado, sem `Idempotency-Key`). Decidido **antes** do prazo.
  5. `agora >= starts_at`: 422 `cancellation-closed`, sem efeito.
  6. `CONFIRMED`: marcar `CANCELLED` (versão +1), liberar vaga e promover (R3). `WAITLISTED`: marcar `CANCELLED` (versão +1), `waitlist_seq = NULL`, sem tocar vagas.
  7. `registration.cancelled.v1` com `reason` `PARTICIPANT_REQUEST`, na outbox, **antes** dos eventos da promoção (a ordem da outbox é a ordem de gravação, e o cancelamento é a causa).
- **Estados fora da S3:** `PENDING_PAYMENT`, `PAYMENT_REJECTED` e `EXPIRED` não são produzidos nesta spec; se aparecessem (não aparecem), o cancelamento os recusaria com 409 `not-cancellable`. Esse tipo de problema **não** entra no contrato agora (YAGNI); a S4 o define junto do cancelamento de `PENDING_PAYMENT`.
- **Repetição simultânea:** a segunda requisição espera o bloqueio da atividade (passo 3), relê a inscrição já `CANCELLED` e cai no passo 4: uma liberação, um evento (FR-004, SC-004).
- **Alternativas:** `DELETE /api/registrations/{id}` (o PRD §8.5 já fixou o `POST .../cancel`, e a inscrição não é apagada: continua consultável como `CANCELLED`); exigir `Idempotency-Key` (o estado terminal já dá a idempotência, e a S2 só exigiu a chave onde há criação).

## R6. Aumento de capacidade promove: dentro do consumidor da réplica

- **Decisão:** `ActivityReplica.apply` já aplica o upsert numa instrução, sob o bloqueio da linha (S2, R3). Quando o upsert **foi aplicado** (não descartado por versão), chama `WaitlistPromotion` na mesma transação (a do `TransactionTemplate` do `CoreEventsListener`, que também grava `processed_events`). A capacidade efetiva já vem recalculada (`GREATEST(pedida, reserved)`), então `capacity - reserved` é o número de vagas novas livres; só promove se houver fila.
- **Idempotência (FR-021):** mensagem repetida cai no `processed_events` antes de chegar à réplica; evento de versão antiga é descartado pelo upsert (retorno vazio), e a promoção só roda no ramo aplicado. Falha no meio desfaz tudo, inclusive a promoção e as linhas da outbox, e a reentrega recomeça (retry e DLQ da S2).
- **Correlação:** o `correlationId` do envelope do Núcleo já vai ao MDC no `CoreEventsListener` e é o que `OutboxWriter` grava (FR-024).
- **Conflito de capacidade e promoção são excludentes:** redução abaixo da ocupação deixa `capacity = reserved` (nada livre); aumento deixa vagas livres. Os dois nunca acontecem no mesmo evento.
- **Alternativa:** consumidor separado para promover depois do upsert (abre a janela de vaga livre com fila e duplica a deduplicação).

## R7. Eventos, versões e contratos

- **`aggregateVersion` por inscrição** (cresce a cada mudança de estado, ADR-008, FR-013, FR-020):

  | Caminho | Eventos (versão) |
  |---|---|
  | Confirmada na criação (S2) | `created` (1, `CONFIRMED`), `confirmed` (2) |
  | Entra na fila | `created` (1, `WAITLISTED`) |
  | Promovida | `promoted` (v+1, `CONFIRMED`), `confirmed` (v+2); v = versão antes (1 se veio da fila) |
  | Cancelada | `cancelled` (v+1, `PARTICIPANT_REQUEST`) |

  A coluna `registration.version` guarda a última versão emitida: 2 ao confirmar na criação, 1 ao entrar na fila, e sobe como na tabela.
- **Clarify de 2026-11-04:** a promoção publica `registration.promoted.v1` **e** `registration.confirmed.v1`, nessa ordem, na mesma transação.
- **Contratos novos** (já escritos em `contracts/events/`, validados nos testes): `registration.cancelled.v1` (`reason`: `PARTICIPANT_REQUEST` ou `ACTIVITY_CANCELLED`, este produzido pela S7) e `registration.promoted.v1` (`status`: `CONFIRMED` ou `PENDING_PAYMENT`, este da S4). Os valores futuros já constam porque o PRD §8.8 e §9 os fixam, e acrescentar depois um valor a um enum fechado quebraria consumidores estritos.
- **Compatibilidade (a pergunta que o spec deixou ao plano):** nada a emendar. O schema de `registration.created.v1` da S2 já aceitava `WAITLISTED` no `status` (só a descrição dizia que a S2 só produz `CONFIRMED`, e foi atualizada), e o enum de `status` do OpenAPI já listava os seis estados do PRD §8.1. A S3 produz valores que o contrato já previa; nenhum consumidor existe até a S6 de qualquer forma. O OpenAPI sobe a **0.2.0** (acréscimo compatível: operação nova, `201` pode trazer `WAITLISTED`, tipo de problema novo).
- **Payload:** só identificadores e o `reason`/`status` (sem dados pessoais, constituição VI).

## R8. Tempo, janela e preço na promoção

- **Relógio:** o `Clock` injetado do serviço (como na janela da S2), passado a `WaitlistPromotion` e ao cancelamento, para os testes fixarem o instante. Nenhum `now()` do banco decide regra de negócio.
- **Início da atividade (FR-005, FR-019):** o cancelamento é recusado com `agora >= starts_at`; a promoção não ocorre com `agora >= starts_at` (a fila fica como está).
- **Janela de inscrição:** a promoção ignora `registration_opens_at`/`registration_closes_at` (FR-019): a pessoa pediu dentro dela. Por isso a criação na fila exige janela aberta (precedência da S2, inalterada), a promoção não.
- **Preço alterado depois:** se uma atividade com fila passa de gratuita a paga por `activity.updated.v1`, a promoção a `CONFIRMED` continua valendo, em linha com a regra da S2 de que alterações de preço não afetam inscrições existentes (spec da S2, edge cases). A promoção paga (`PENDING_PAYMENT`, prazo, `payment.requested.v1`) é da S4, que decidirá o que fazer com uma fila criada antes de a atividade virar paga. Risco registrado (abaixo), não tratado aqui.

## R9. Segurança, roteamento e observabilidade

- **Autorização:** `POST .../cancel` exige `PARTICIPANT` (403 para `ORGANIZER`, `ADMIN` ou sem papel); a propriedade do recurso vem da consulta por `participant_id = sub` (404 para alheia). Nenhum cabeçalho de identidade é lido (FR-023 da S2).
- **Gateway e Nginx:** sem mudança de rota; o `RoutingIT` ganha um caso para o caminho `.../cancel`, que prova a rota existente.
- **Logs:** uma linha INFO por cancelamento (`registrationId`) e por promoção (`registrationId` do promovido). O `registrationId` do cancelamento já vem no MDC; a promoção o põe no MDC por inscrição e o restaura. Recusas 401, 403 e 422 seguem o WARN da S2 (o `ProblemDetailHandler` da S2 já registra WARN para 422, então o `cancellation-closed` não exige mudança de código; só o teste o confere).
- **Sem dado pessoal:** nenhum campo novo guarda ou publica dado pessoal.

## R10. O que os testes têm de provar (e com que carga)

Todos em PostgreSQL, RabbitMQ e Keycloak reais, com tokens reais (como na S2), test-first.

| Teste | Prova |
|---|---|
| T18 (cancelar `CONFIRMED` com fila) | o primeiro da fila vira `CONFIRMED`, a ocupação continua igual à capacidade, os dois eventos da promoção e o de cancelamento saem em ordem |
| FIFO com K na fila e M vagas liberadas | os `min(K, M)` primeiros, na ordem de entrada |
| Cancelar `WAITLISTED` | sai da fila, ocupação intacta, ordem relativa mantida |
| Entrada na fila, 409 sem `waitlistEnabled`, 422 antes da decisão de fila | FR-010, precedência da S2 |
| Replay do `POST` depois da promoção | mesma inscrição, estado `CONFIRMED` |
| Cancelar duas vezes, em sequência e em paralelo | uma liberação, um evento (SC-004) |
| Cancelar depois de `startsAt` (relógio fixo) | 422 `cancellation-closed`, sem efeito |
| Cancelar alheia, inexistente, sem papel, sem token | 404, 404, 403, 401 |
| T27, aumento: `min(N, K)` promovidos; lista vazia só sobe a capacidade | FR-016 |
| T27 + S2: reduzir abaixo da ocupação, cancelar, não promove | FR-017 |
| Evento de capacidade repetido e fora de ordem | nenhuma promoção duplicada (FR-021) |
| **Concorrência de fila:** N criações e M cancelamentos em paralelo, N muito acima da capacidade | `CONFIRMED` nunca supera a capacidade, `reserved` = `CONFIRMED`, e ao fim de cada rodada `reserved = capacity` se a fila não está vazia (SC-003) |
| Cancelar e reinscrever o mesmo participante em paralelo | sem deadlock e sem inscrição duplicada |
| Contratos | os três eventos novos e o `created` com `WAITLISTED` validam contra o schema; as respostas, contra o OpenAPI 0.2.0 |
| Outbox | os eventos de cancelamento e promoção sobrevivem a reinício e nack (T15, T29, reaproveitando os testes da S2 com as linhas novas) |

## R11. Riscos

- **Deadlock na ordem de bloqueios (R1):** analisado em papel; provado pelo teste de concorrência. Se aparecer, o remédio é bloquear a atividade logo no início da criação, ao custo de serializar o caminho rápido (que a reserva já serializa na mesma linha).
- **Fila criada antes de a atividade virar paga (R8):** a S3 promove a `CONFIRMED`; a S4 decide. Não há caso na S3, porque a atividade paga recusa a criação.
- **Linha quente por atividade:** continua o custo do ADR-007, agora também para cancelamentos; `ponytail:` já presente.
- **Sem limite de taxa:** um participante pode entrar e sair da fila repetidamente (risco aceito do protótipo, herdado da S2).
- **Divergência de documentação a tratar no mesmo PR (constituição I):** o PRD §8.5 e a tabela de §9 só citam `registration.promoted.v1` na promoção; a clarificação acrescenta `registration.confirmed.v1`, e o `reason` do cancelamento (`PARTICIPANT_REQUEST`) ainda não está no PRD §9.
