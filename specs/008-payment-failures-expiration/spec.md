# Feature Specification: Recusa, expiração, provedor fora e pagamento tardio (S5)

**Feature Branch**: `feature/008-payment-failures-expiration`

**Created**: 2026-11-13

**Status**: Draft

**Input**: User description: "S5 — Recusa, expiração, provedor fora e pagamento tardio"

**Rastreabilidade** (PRD §12.1, constituição): RF07 (recusa, expiração, falha definitiva e pagamento tardio) · RN02 (expiração da reserva) · RN03 · RN08 (verificação dedicada) · RQ04, RQ06 (verificação em S5), RQ07 (parte transversal) · constituição, Princípios II a VI · ADR-005, ADR-006, ADR-007, ADR-008 · PRD §8.1, §8.2, §8.4 (itens 6, 7 e 9), §8.5 (item 4, com `registration.expired.v1`) e §16 · Testes: **T06, T07, T17, T22, T23, T31, T32**, e os transversais **T08, T11, T12, T15, T21** quando tocados · Prioridade: P1 · Depende de: S4 (issue #11) · Issue: #12. Estende **Inscrições** (job de expiração e consumo de `payment.rejected.v1`) e **Pagamentos** (webhooks de vencimento, recusa e remoção, esgotamento de tentativas, cadastro incompleto, consumo de `registration.expired.v1` e aprovação tardia). Fecha os riscos temporários que a S4 deixou para cá: reserva paga que não expira e falha do provedor que acaba na DLQ.

## Clarifications

### Session 2026-11-13

- Q: Depois de `REJECTED` ou `EXPIRED`, Pagamentos remove a cobrança no provedor, e uma aprovação que chegue depois é registrada? → A: Opção A: remove a cobrança (como no cancelamento da S4); a aprovação tardia conferida no provedor leva `REJECTED`/`EXPIRED` a `APPROVED` e publica `payment.approved.v1`, que Inscrições descarta com `late_payment_ignored`. Exige duas transições novas no PRD §8.2.
- Q: Antes de aplicar vencimento ou recusa, Pagamentos consulta a cobrança no provedor? → A: Opção A: consulta; só aplica se o provedor não informar a cobrança como confirmada nem recebida. Se ela estiver paga, 200 sem efeito, à espera do webhook de aprovação.
- Q: A consulta do pagamento informa o motivo quando ele termina em `REJECTED`, `EXPIRED` ou `FAILED`? → A: Opção A: sim, campo `reason` (`REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE`), presente só nesses três estados.
- Q: Ao expirar ou cancelar, se o provedor recusa remover a cobrança porque ela já foi paga, o que Pagamentos faz? → A: Opção A: consulta a cobrança; se paga (`CONFIRMED`/`RECEIVED`), o pagamento fica `CHARGE_CREATED`, log WARN `charge_already_paid` e a mensagem é concluída (sem retry nem DLQ); a aprovação vem pelo webhook (`CHARGE_CREATED` → `APPROVED`) e Inscrições descarta com `late_payment_ignored`.
- Q: Na aprovação tardia de um pagamento cuja cobrança foi removida no provedor, a consulta mostra o link da fatura? → A: Opção A: não; Pagamentos registra que a cobrança foi removida, e a consulta só mostra o link em `CHARGE_CREATED` e `APPROVED` com a cobrança não removida.
- Q: O que o cancelamento pelo participante responde para uma inscrição já `EXPIRED` ou `PAYMENT_REJECTED`? → A: 409 `registration-not-cancellable`, nada muda (os dois estados são terminais, PRD §8.1); decidido na implementação, quando o caso apareceu.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Reserva paga não paga expira e libera a vaga (Priority: P1)

O participante se inscreve em atividade paga e não paga. Quando o prazo da reserva (`expiresAt`) passa sem resultado de pagamento, a inscrição vai a `EXPIRED`, a vaga volta a ficar disponível (ou vai ao primeiro da fila), e Pagamentos impede que a cobrança continue pagável.

**Why this priority**: Sem expiração, toda reserva abandonada prende uma vaga para sempre (risco temporário aceito na S4). É o requisito central da RN02 e o caso mais comum de falha no fluxo pago.

**Independent Test**: Com prazo de reserva curto, criar inscrição paga, não pagar, esperar o prazo e verificar a inscrição `EXPIRED`, a ocupação reduzida, `registration.expired.v1` publicado, o pagamento `CANCELLED` e a cobrança removida no stub (T07, T31).

**Acceptance Scenarios**:

1. **Given** uma inscrição `PENDING_PAYMENT` cujo `expiresAt` passou sem resultado de pagamento, **When** o job de expiração roda, **Then** a inscrição vai a `EXPIRED`, a ocupação cai em um e `registration.expired.v1` é registrado na mesma transação.
2. **Given** a mesma situação e uma fila não vazia em atividade cuja janela ainda está aberta, **When** a inscrição expira, **Then** o primeiro da fila é promovido na mesma transação, pelas regras de promoção da S3 e da S4.
3. **Given** a mesma situação em atividade paga a partir de `registrationClosesAt`, **When** a inscrição expira, **Then** a vaga fica livre e ninguém é promovido (exceção da S4).
4. **Given** um pagamento `CHARGE_CREATED`, **When** Pagamentos consome `registration.expired.v1`, **Then** o pagamento vai a `CANCELLED` e a cobrança é removida no provedor.
5. **Given** um pagamento `PENDING_CREATION` (pedido ainda não processado ou ignorado por `charge_skipped_expired`), **When** Pagamentos consome `registration.expired.v1`, **Then** o pagamento vai a `CANCELLED` sem chamar o provedor e nenhuma cobrança é criada depois (T31).
6. **Given** que `registration.expired.v1` chega a Pagamentos antes de `payment.requested.v1`, **When** os dois são consumidos, **Then** o pagamento fica `CANCELLED` e o pedido atrasado é ignorado, sem cobrança (T31).
7. **Given** uma inscrição que deixou de ser `PENDING_PAYMENT` (confirmada, cancelada ou recusada) entre a seleção do job e a mudança, **When** o job tenta expirá-la, **Then** nada muda e nenhum evento é registrado.

---

### User Story 2 - Pagamento recusado libera a vaga sem confirmar (Priority: P1)

O provedor informa que o pagamento foi recusado ou que a cobrança venceu. Pagamentos registra o resultado e avisa Inscrições, que leva a inscrição a `PAYMENT_REJECTED` e libera a vaga.

**Why this priority**: RN03: recusa nunca confirma e sempre devolve a vaga. Sem isso, uma recusa deixa a vaga presa até a expiração.

**Independent Test**: Criar inscrição paga, disparar pelo stub o evento de recusa de cartão e verificar o pagamento `REJECTED`, `payment.rejected.v1` (`REFUSED`), a inscrição `PAYMENT_REJECTED` e a ocupação reduzida (T06).

**Acceptance Scenarios**:

1. **Given** um pagamento `CHARGE_CREATED`, **When** chega o webhook autenticado de captura de cartão recusada, **Then** o pagamento vai a `REJECTED` e `payment.rejected.v1` (`reason = REFUSED`) é registrado na mesma transação.
2. **Given** um pagamento `CHARGE_CREATED`, **When** chega o webhook autenticado de cobrança vencida, **Then** o pagamento vai a `EXPIRED` e `payment.rejected.v1` (`reason = EXPIRED`) é registrado na mesma transação.

Nos cenários 1 e 2, a transição só ocorre depois de o provedor, consultado, não informar a cobrança como confirmada nem recebida (cenário 7).

3. **Given** uma inscrição `PENDING_PAYMENT`, **When** Inscrições consome `payment.rejected.v1` (qualquer `reason`), **Then** a inscrição vai a `PAYMENT_REJECTED`, a vaga é liberada e a fila é promovida na mesma transação (com a exceção da janela fechada).
4. **Given** uma inscrição já terminal ou `CONFIRMED`, **When** chega `payment.rejected.v1`, **Then** nada muda e um log registra o descarte.
5. **Given** o mesmo webhook ou a mesma mensagem repetidos, **When** são processados de novo, **Then** não há nova transição nem novo evento.
6. **Given** um pagamento `REJECTED` ou `EXPIRED`, **When** o resultado é registrado, **Then** Pagamentos remove a cobrança no provedor, para ela não continuar pagável.
7. **Given** um webhook de vencimento ou recusa e o provedor informando a cobrança como confirmada ou recebida, **When** é processado, **Then** a resposta é 200 sem efeito e o pagamento continua `CHARGE_CREATED`, à espera do webhook de aprovação.

---

### User Story 3 - Provedor fora ou cadastro incompleto não deixa a inscrição presa (Priority: P1)

Quando o provedor ou o Keycloak está fora ou lento, Pagamentos tenta de novo com limite; a inscrição continua `PENDING_PAYMENT` e recuperável, e a cobrança nunca é duplicada. Se as tentativas se esgotam, ou o cadastro do participante é inválido, o pagamento vai a `FAILED` e a vaga é liberada.

**Why this priority**: T17 é teste P1 e hoje a falha acaba na DLQ, com a vaga presa e sem resposta ao participante.

**Independent Test**: Com o stub configurado para falhar ou atrasar, criar inscrição paga; (a) restabelecer o stub antes do fim das tentativas e verificar uma única cobrança; (b) manter a falha e verificar `FAILED`, `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`), inscrição `PAYMENT_REJECTED` e vaga liberada (T17).

**Acceptance Scenarios**:

1. **Given** o provedor responde com tempo esgotado, falha de conexão, erro 5xx ou 429 na criação, **When** Pagamentos processa o pedido, **Then** tenta de novo com backoff, em número limitado e configurável de tentativas, e a inscrição permanece `PENDING_PAYMENT`.
2. **Given** que a tentativa anterior esgotou o tempo depois de o provedor criar a cobrança, **When** Pagamentos tenta de novo, **Then** encontra a cobrança pela referência externa e não cria outra (T17).
3. **Given** que as tentativas se esgotam, **When** a última falha, **Then** o pagamento vai a `FAILED` e `payment.rejected.v1` (`reason = PROVIDER_UNAVAILABLE`) é registrado na mesma transação, sem a mensagem ir à DLQ.
4. **Given** que o Keycloak está indisponível na leitura do cadastro, **When** Pagamentos processa o pedido, **Then** segue o mesmo regime do item 1 e do item 3.
5. **Given** um participante sem nome ou sem CPF/CNPJ no cadastro (ou inexistente no Keycloak), ou cujos dados o provedor recusa como inválidos, **When** Pagamentos processa o pedido, **Then** o pagamento vai a `FAILED` imediatamente, sem novas tentativas, e `payment.rejected.v1` (`reason = PROFILE_INCOMPLETE`) é registrado.
6. **Given** que o prazo da reserva passa durante as tentativas, **When** chega a próxima tentativa, **Then** Pagamentos não chama mais o provedor (`charge_skipped_expired`, da S4) e a expiração resolve a inscrição (US1).

---

### User Story 4 - Pagamento tardio nunca confirma e fica rastreável (Priority: P1)

Como o vencimento do provedor tem precisão de dia, a cobrança pode ser paga depois que a reserva expirou ou foi cancelada. Esse pagamento nunca confirma a inscrição, mas fica registrado em Pagamentos como `APPROVED` para tratamento manual.

**Why this priority**: Confirmar uma inscrição cuja vaga já foi dada a outro quebra a RN01; perder o registro de um pagamento recebido é dinheiro sem rastro.

**Independent Test**: Expirar (ou cancelar) uma inscrição paga e, antes de Pagamentos remover a cobrança, disparar pelo stub a aprovação; verificar a inscrição inalterada, o log `late_payment_ignored` em Inscrições e o pagamento `APPROVED` em Pagamentos (T23).

**Acceptance Scenarios**:

1. **Given** um pagamento `CANCELLED`, `REJECTED` ou `EXPIRED` e o provedor confirmando a cobrança como paga e com o valor certo, **When** chega o webhook de aprovação, **Then** o pagamento vai a `APPROVED` e `payment.approved.v1` é registrado, com log WARN `late_payment_recorded` (`registrationId`, `paymentId`); a consulta do pagamento mostra `APPROVED` sem link da fatura, porque a cobrança foi removida.
2. **Given** uma inscrição `EXPIRED` ou `CANCELLED`, **When** Inscrições consome `payment.approved.v1`, **Then** a inscrição não muda, nenhum evento é registrado e há log WARN `late_payment_ignored` (`registrationId`, `paymentId`).
3. **Given** um pagamento `APPROVED`, **When** chega `registration.expired.v1` ou `registration.cancelled.v1`, **Then** o pagamento continua `APPROVED` (sem estorno).
4. **Given** um pagamento `CANCELLED`, **When** chega o webhook de remoção da cobrança, **Then** nada muda (200).

---

### User Story 5 - Prazo da reserva nunca ultrapassa a janela da atividade (Priority: P2)

O prazo da reserva e o vencimento da cobrança respeitam o limite da atividade, inclusive perto do fechamento da janela. A regra já é calculada desde a S4; aqui ela ganha a verificação dedicada.

**Why this priority**: RN08 é invariante já implementado; falta a prova (T22).

**Independent Test**: Atividade paga com `registrationClosesAt` poucos minutos à frente, menor que o TTL: verificar `expiresAt = registrationClosesAt`, vencimento igual à data de `expiresAt` em `America/Sao_Paulo`, e recusa 422 da inscrição depois do fechamento (T22).

**Acceptance Scenarios**:

1. **Given** uma atividade paga cujo `registrationClosesAt` é anterior a agora + TTL, **When** o participante se inscreve, **Then** `expiresAt` é igual a `registrationClosesAt`.
2. **Given** uma inscrição feita à noite no horário de Brasília, **When** a cobrança é criada, **Then** o vencimento é a data de `expiresAt` no fuso `America/Sao_Paulo`, não em UTC.
3. **Given** uma atividade paga com a janela fechada, **When** o participante tenta se inscrever, **Then** a resposta é 422 e nada é reservado.

---

### User Story 6 - Um mesmo identificador de correlação segue o fluxo até o fim (Priority: P2)

Quem investiga um incidente segue a inscrição paga do pedido HTTP até o desfecho (expiração, recusa ou falha), nos logs e nos eventos dos dois serviços, por um único `correlationId`.

**Why this priority**: T32 e RQ06 têm a verificação marcada para esta spec.

**Independent Test**: Para cada desfecho (expiração por job, recusa por webhook, falha por esgotamento), filtrar os logs dos dois serviços pelo `correlationId` do pedido original e encontrar as linhas de cada etapa (T32).

**Acceptance Scenarios**:

1. **Given** uma inscrição paga criada com um `correlationId`, **When** o job a expira, **Then** o log da expiração e `registration.expired.v1` trazem esse `correlationId`, e o log de Pagamentos ao cancelar a cobrança também.
2. **Given** um webhook de recusa ou vencimento, **When** é processado, **Then** o log do webhook, `payment.rejected.v1` e o log de Inscrições ao aplicar a recusa trazem o `correlationId` guardado no pagamento.
3. **Given** uma inscrição promovida da fila, **When** ela expira ou é recusada, **Then** vale o `correlationId` da causa da promoção (S3).

---

### Edge Cases

- **Corrida entre expiração, aprovação, recusa e cancelamento da mesma inscrição:** exatamente uma mudança de estado vence; as demais encontram a inscrição fora de `PENDING_PAYMENT` e não têm efeito (aprovação perdedora gera `late_payment_ignored`). A vaga nunca é liberada duas vezes.
- **Aprovação que chega depois de `expiresAt` com a inscrição ainda `PENDING_PAYMENT`** (o job ainda não rodou): não confirma (regra da S4); o job a expira em seguida e o pagamento continua `APPROVED`.
- **Recusa que chega depois de `expiresAt` com a inscrição ainda `PENDING_PAYMENT`:** a inscrição vai a `PAYMENT_REJECTED` (a recusa não depende do prazo); o job não a encontra mais.
- **`payment.rejected.v1` para inscrição desconhecida:** falha de consumo (retry e DLQ), como `payment.approved.v1` na S4, porque o resultado nunca é publicado sem a inscrição existir.
- **Webhook de vencimento ou recusa para pagamento fora de `CHARGE_CREATED`:** 200 sem efeito.
- **Webhook de remoção para pagamento fora de `CANCELLED`** (cobrança removida por fora do sistema): 200 sem efeito, com log WARN `charge_deleted_externally` (`registrationId`); a expiração resolve a inscrição.
- **Várias instâncias de Inscrições ou execução do job sobreposta:** cada inscrição expira uma única vez, com um único `registration.expired.v1`.
- **Falha do job no meio de um lote:** inscrições já expiradas ficam expiradas (cada uma na própria transação); as demais são retomadas na próxima execução.
- **Pagamento `FAILED` por tempo esgotado depois de o provedor ter criado a cobrança:** Pagamentos não sabe o identificador da cobrança e o provedor está fora. Risco aceito: a cobrança pode ficar pagável até vencer; uma aprovação dela chega como cobrança desconhecida (200 sem efeito, regra da S4) e o caso é tratado manualmente pelo pagamento `FAILED` e pela referência externa no provedor.
- **Cadastro removido do Keycloak** (usuário inexistente na leitura): tratado como `PROFILE_INCOMPLETE`.
- **Provedor recusa a remoção da cobrança** (já paga ou já removida): a remoção de cobrança já removida é sucesso; na expiração ou no cancelamento, a de cobrança já paga deixa o pagamento `CHARGE_CREATED` (WARN `charge_already_paid`, mensagem concluída sem DLQ) à espera do webhook de aprovação, que o leva a `APPROVED` sem confirmar a inscrição (FR-016); no webhook de vencimento ou recusa, segue a FR-009 (502, e o reenvio encontra a cobrança paga).

## Requirements *(mandatory)*

### Functional Requirements

**Expiração em Inscrições (RN02, RN03, ADR-005, ADR-007)**

- **FR-001**: Inscrições MUST executar periodicamente um job que leva a `EXPIRED` toda inscrição `PENDING_PAYMENT` com `expiresAt` menor ou igual a agora (relógio do servidor, UTC), liberando a vaga e registrando `registration.expired.v1` (`registrationId`, `activityId`, `participantId`) na mesma transação. O intervalo do job MUST ser configurável por ambiente, com padrão que cumpra a SC-001.
- **FR-002**: A expiração MUST seguir as regras de concorrência e ordem de bloqueio da ADR-007 (linha da atividade antes das inscrições) e MUST promover o primeiro da fila na mesma transação, pelas regras da S3 e da S4, inclusive a exceção de atividade paga a partir de `registrationClosesAt`.
- **FR-003**: A expiração MUST ser segura contra a aprovação, a recusa e o cancelamento simultâneos da mesma inscrição e contra execuções sobrepostas do job: exatamente uma transição vence, sem liberar a vaga duas vezes e sem evento duplicado.
- **FR-004**: Cada inscrição MUST expirar na própria transação, para que uma falha não desfaça as expirações já feitas; cada expiração MUST gerar log INFO com `registrationId` e o `correlationId` da inscrição.

**Recusa em Inscrições (RN03)**

- **FR-023**: O cancelamento pelo participante de uma inscrição `EXPIRED` ou `PAYMENT_REJECTED` MUST responder 409 `registration-not-cancellable`, sem mudar nada (estados terminais, PRD §8.1); a ordem das decisões do cancelamento fica 401, 403, 400, 404, 200 (já `CANCELLED`), 409, 422 (`cancellation-closed`).

- **FR-005**: Ao consumir `payment.rejected.v1` de uma inscrição `PENDING_PAYMENT`, Inscrições MUST levá-la a `PAYMENT_REJECTED`, seja qual for o `reason` e mesmo depois de `expiresAt`, liberando a vaga e promovendo a fila na mesma transação (FR-002). `PAYMENT_REJECTED` não tem evento próprio no catálogo (PRD §9): consumidores acompanham pelo `payment.rejected.v1`; a `aggregateVersion` da inscrição cresce.
- **FR-006**: `payment.rejected.v1` de inscrição em outro estado MUST NOT ter efeito, com log INFO `payment_rejected_ignored` (`registrationId`, `paymentId`, estado). Inscrição desconhecida MUST ser falha de consumo (retry e DLQ). O consumo MUST ser idempotente por `messageId`.

**Webhooks de vencimento, recusa e remoção em Pagamentos (RF07, PRD §8.2)**

- **FR-007**: O webhook de cobrança vencida (`PAYMENT_OVERDUE`) para um pagamento `CHARGE_CREATED` MUST levá-lo a `EXPIRED` e registrar `payment.rejected.v1` (`reason = EXPIRED`) na mesma transação; o de captura de cartão recusada (`PAYMENT_CREDIT_CARD_CAPTURE_REFUSED`), a `REJECTED` com `reason = REFUSED`. Antes de aplicar, Pagamentos MUST consultar a cobrança no provedor (achada pelo identificador da cobrança, como na S4): se o provedor a informar como confirmada ou recebida (`CONFIRMED`, `RECEIVED`; só o estado decide, sem comparar valor), MUST responder 200 sem efeito, com log WARN `webhook_not_applied` (`registrationId`, estado informado); se não a encontrar (404), também 200 sem efeito, com o mesmo log e estado `NOT_FOUND`; se a consulta falhar (inacessível, 5xx ou tempo esgotado), a resposta MUST ser 502 e nada fica persistido. Em estado diferente de `CHARGE_CREATED`, 200 sem efeito e sem consulta.
- **FR-008**: O webhook de remoção da cobrança (`PAYMENT_DELETED`) MUST NOT ter efeito em pagamento `CANCELLED`; nos demais estados, MUST responder 200 sem efeito e com log WARN `charge_deleted_externally`. O evento de remoção não exige o identificador da cobrança no corpo (sem ele, 200 sem efeito, nunca 400).
- **FR-009**: Ao ir a `REJECTED` ou `EXPIRED`, Pagamentos MUST remover a cobrança no provedor, com o mesmo tratamento da remoção no cancelamento da S4 (remoção de cobrança já removida é sucesso), na mesma operação que registra o resultado: se a remoção falhar, a resposta ao webhook MUST ser 502 e nada fica persistido, para o provedor reenviar (o resultado nunca fica registrado com a cobrança ainda pagável).
- **FR-010**: O webhook de aprovação para um pagamento `CANCELLED`, `REJECTED` ou `EXPIRED` MUST seguir a verificação da S4 (consulta da cobrança no provedor, estado confirmado ou recebido e valor igual) e, confirmado, MUST levar o pagamento a `APPROVED` e registrar `payment.approved.v1` na mesma transação, com log WARN `late_payment_recorded` (PRD §8.2: corrida `CANCELLED` → `APPROVED` e as transições novas `REJECTED` → `APPROVED` e `EXPIRED` → `APPROVED`, que esta spec acrescenta). Inscrições aplica a regra da S4 (`late_payment_ignored`).
- **FR-011**: Webhooks continuam com as regras da S4: token antes do corpo, deduplicação pelo identificador do evento, 200 para eventos ignorados, repetidos ou já processados, 401 só para token inválido, falha interna nunca responde 200.

**Falha na criação da cobrança em Pagamentos (RF07, PRD §8.4 item 7, §16.2)**

- **FR-012**: Tempo esgotado, falha de conexão, erro 5xx ou 429 do provedor ou do Keycloak (inclusive na obtenção do token da service account) na criação MUST ser repetido com backoff, com número de tentativas e backoff configuráveis por ambiente (padrão: três novas tentativas, depois de 5 s, 30 s e 2 min, terminando antes do TTL padrão de 15 min); a inscrição permanece `PENDING_PAYMENT`. Antes de recriar cliente ou cobrança, Pagamentos MUST consultar o provedor pela referência externa (S4), para não duplicar.
- **FR-013**: Esgotadas as tentativas, Pagamentos MUST levar o pagamento de `PENDING_CREATION` a `FAILED` e registrar `payment.rejected.v1` (`reason = PROVIDER_UNAVAILABLE`) na mesma transação, e a mensagem MUST ser concluída sem ir à DLQ. As demais falhas (erro interno, ou erro 4xx do provedor ou do Keycloak que não seja de cadastro, como credencial errada) continuam no retry e na DLQ do consumo, e a expiração libera a vaga.
- **FR-014**: Cadastro ausente ou incompleto no Keycloak (sem nome ou sem CPF/CNPJ, os campos que o provedor exige, ou usuário inexistente; o endereço vai quando existe, PRD RF07), ou dados recusados pelo provedor como inválidos (erro 400 de validação na criação do cliente), MUST levar o pagamento a `FAILED` imediatamente, sem novas tentativas, com `payment.rejected.v1` (`reason = PROFILE_INCOMPLETE`). O log MUST trazer só o código de erro, nunca os dados.
- **FR-015**: O pagamento só vai a `FAILED` se ainda estiver `PENDING_CREATION`; se um cancelamento ou expiração já o levou a `CANCELLED`, o esgotamento MUST NOT ter efeito: sem evento, com log INFO, e a mensagem é concluída.

**Expiração em Pagamentos (PRD §8.2, §8.5 item 4)**

- **FR-016**: Pagamentos MUST consumir `registration.expired.v1` com o mesmo tratamento de `registration.cancelled.v1` da S4: `PENDING_CREATION` → `CANCELLED` sem chamar o provedor; `CHARGE_CREATED` → `CANCELLED` removendo a cobrança; `registrationId` desconhecido → pagamento `CANCELLED` e o `payment.requested.v1` atrasado ignorado (T31); `APPROVED`, `CANCELLED`, `REJECTED`, `EXPIRED` e `FAILED` sem efeito. Se o provedor recusar a remoção, Pagamentos MUST consultar a cobrança: paga (`CONFIRMED`/`RECEIVED`), o pagamento fica `CHARGE_CREATED`, com log WARN `charge_already_paid` (`registrationId`), e a mensagem é concluída sem retry nem DLQ; não paga, a falha segue o retry. A regra vale também para `registration.cancelled.v1` (muda a S4, que mandava à DLQ). O consumo MUST ser idempotente e seguro contra a criação da cobrança em andamento (FR-026 da S4).

**Prazo (RN08, T22)**

- **FR-017**: A regra de prazo da S4 MUST continuar valendo e ganhar teste dedicado: `expiresAt = min(agora + TTL, registrationClosesAt)`, vencimento igual à data de `expiresAt` em `America/Sao_Paulo`, inscrição a partir de `registrationClosesAt` recusada com 422. O TTL MUST poder ser reduzido por ambiente para os testes de expiração (T07).

**Eventos, contratos e operação (ADR-006, ADR-008, RQ06, RQ07)**

- **FR-018**: `registration.expired.v1` e `payment.rejected.v1` MUST seguir o envelope do ADR-008 e o payload do PRD §9 (`payment.rejected.v1`: `registrationId`, `paymentId`, `reason` em `REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE`), sem dados pessoais, e MUST validar contra JSON Schema novo em `contracts/events/`, nos testes do produtor e do consumidor. `registration.expired.v1` tem `aggregateId` = `registrationId` e a versão da inscrição; `payment.rejected.v1` tem `aggregateId` = `paymentId` e a versão do pagamento, como `payment.approved.v1`, de modo que um `payment.rejected.v1` seguido de `payment.approved.v1` tardio do mesmo pagamento tem versões crescentes e quem projeta o pagamento aplica pela versão (ADR-008). Nesta spec, os consumidores validados são Inscrições (`payment.rejected.v1`) e Pagamentos (`registration.expired.v1`); Notificações e Relatórios validam quando passarem a consumir.
- **FR-019**: Pagamentos MUST registrar quando remove a cobrança no provedor (cancelamento, expiração, vencimento, recusa), e a consulta MUST mostrar o link da fatura só em `CHARGE_CREATED` e `APPROVED` com a cobrança não removida (a aprovação tardia não traz link). A consulta MUST informar os estados `REJECTED`, `EXPIRED` e `FAILED` sem link da fatura e com o campo `reason` (`REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE`), presente só nesses três estados; o contrato HTTP de Pagamentos sobe de versão; o de Inscrições já tem `PAYMENT_REJECTED` e `EXPIRED`, e MUST ser conferido.
- **FR-020**: O `correlationId` da inscrição (pedido original ou causa da promoção) MUST aparecer no log do job, em `registration.expired.v1`, no log de Pagamentos ao cancelar a cobrança; o guardado no pagamento, no log dos webhooks, em `payment.rejected.v1` e no log de Inscrições ao aplicar a recusa (T32). Cada transição nova MUST gerar uma linha INFO; descartes de resultado tardio, WARN. Logs MUST seguir as restrições da S4 (sem token, corpo do webhook, link da fatura, segredo nem dado pessoal).
- **FR-021**: `payment.rejected.v1` MUST chegar à fila de entrada de Inscrições e `registration.expired.v1` à fila de Pagamentos, pelas ligações que cada consumidor declara para a própria fila, sem permissão nova no broker (as de FR-034 da S4 já bastam).
- **FR-022**: A documentação normativa MUST ser atualizada no mesmo PR (constituição I, PRD §15): PRD (§8.4 sem a nota "da S5", estado do RF07, §8.2 com `REJECTED`/`EXPIRED` → `APPROVED` e a remoção da cobrança nesses estados, §8.4 item 9), ADR afetado, diagrama C4, matriz de rastreabilidade, CLAUDE.md e um roteiro de smoke da S5 que cubra expiração, recusa e provedor fora contra o Compose.

### Key Entities *(include if feature involves data)*

- **Inscrição** (Inscrições): a da S4; passa a chegar a `EXPIRED` (pelo job) e a `PAYMENT_REJECTED` (pelo resultado). O `expiresAt` fica como histórico.
- **Pagamento** (Pagamentos): o da S4, com os estados `REJECTED`, `EXPIRED` e `FAILED`, o motivo da recusa e o registro de cobrança removida no provedor; um pagamento `CANCELLED`, `REJECTED` ou `EXPIRED` pode ir a `APPROVED` (aprovação tardia).
- **Mensagens de saída (outbox)**: em Inscrições, `registration.expired.v1`; em Pagamentos, `payment.rejected.v1`.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% das inscrições `PENDING_PAYMENT` sem resultado estão `EXPIRED`, com a vaga liberada, em até 60 segundos contados do `expiresAt`, em operação normal (contêineres saudáveis, provedor ou stub sem falha e filas sem backlog, como na SC-002 da S4) (T07).
- **SC-002**: A inscrição aparece `PAYMENT_REJECTED` e a vaga volta a ficar disponível em até 30 segundos contados da entrega do webhook de recusa ou vencimento, em operação normal (mesma definição da SC-001) (T06).
- **SC-003**: Com o provedor fora durante parte das tentativas, cada inscrição tem no máximo uma cobrança depois da recuperação; com o provedor fora durante todas as tentativas, a vaga é liberada e a inscrição sai de `PENDING_PAYMENT` sem nenhuma mensagem na DLQ (T17).
- **SC-004**: Em 100% dos pagamentos aprovados depois da expiração ou do cancelamento, a inscrição não é confirmada e o pagamento fica `APPROVED` em Pagamentos, com o log de descarte em Inscrições (T23).
- **SC-005**: Em 100% dos casos, nenhuma cobrança não paga continua pagável no provedor depois que Pagamentos consome a expiração ou o cancelamento (inclusive quando chegam antes do pedido de cobrança) ou registra a recusa ou o vencimento pelo webhook; a cobrança já paga fica como está, à espera da aprovação (T31, RN08).
- **SC-006**: Em execuções concorrentes de inscrições, cancelamentos, aprovações, recusas e expirações, a ocupação nunca supera a capacidade e coincide com o número de inscrições `PENDING_PAYMENT` mais `CONFIRMED`; com fila não vazia, não há vaga livre, salvo as exceções da S3 e da S4 (T08 estendido).
- **SC-007**: Para cada desfecho (expiração, recusa, falha), um único `correlationId` encontra as linhas de log das duas pontas e o evento correspondente (T32); 100% dos eventos produzidos validam contra o schema versionado.
- **SC-008**: A busca de dados pessoais dos participantes de seed e de segredos nos logs, nas mensagens publicadas e nas filas de retry e DLQ não encontra ocorrência, inclusive nos caminhos de falha e de cadastro incompleto (T21).

## Assumptions

- **Base da S4:** cobrança, aprovação conferida no provedor, cancelamento da cobrança, `late_payment_ignored` em Inscrições, `charge_skipped_expired` e a consulta por referência externa antes de criar já existem e não mudam de comportamento, exceto onde esta spec diz.
- **`PAYMENT_REJECTED` sem evento de inscrição:** segue o catálogo do PRD §9; Notificações e Relatórios, quando tratarem recusa, consomem `payment.rejected.v1`.
- **Stub do provedor:** o stub da S4 ganha os cenários de recusa de cartão, vencimento, remoção, tempo esgotado, indisponibilidade e dados de cliente inválidos (PRD §16.3). Nenhum teste chama o Sandbox.
- **Cadastro incompleto nos testes:** um usuário de teste sem um dos atributos obrigatórios é criado no realm de teste; os usuários de seed continuam com cadastro completo.
- **Mapeamento de eventos do provedor:** segue o RF07 (`PAYMENT_OVERDUE` → expirado; `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` → recusado; `PAYMENT_DELETED` sem efeito). Não verificamos se, com `billingType = UNDEFINED`, a recusa de cartão no checkout do provedor emite esse evento ou só deixa o pagador tentar de novo; a demonstração no Sandbox confirma.
- **Vencimento do provedor depois da expiração:** como o vencimento é a data de `expiresAt` e o provedor só marca vencida no dia seguinte, o job de expiração normalmente chega antes; o webhook de vencimento funciona como rede de segurança.
- **Motivo para o participante:** a consulta da inscrição (Inscrições) não traz motivo de `EXPIRED` ou `PAYMENT_REJECTED`; o motivo está na consulta do pagamento (`reason`).
- **Tempos de espera das chamadas externas:** valem os da S4 para o Asaas e o Keycloak (5 s de conexão, 10 s de leitura), também na consulta e na remoção feitas pelo webhook.
- **Sem estorno:** pagamento tardio continua `APPROVED` para tratamento manual (PRD §4, §8.4 item 9).
- **Fora do escopo:** avisos de expiração e recusa ao participante (RF08, S6), cancelamento de atividade (S7), interface de pagamento (S14), estorno e reconciliação automática com o provedor.
