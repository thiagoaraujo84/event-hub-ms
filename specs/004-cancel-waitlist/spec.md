# Feature Specification: Cancelamento e lista de espera (S3)

**Feature Branch**: `feature/004-cancel-waitlist`

**Created**: 2026-11-04

**Status**: Draft

**Input**: User description: "s3 https://github.com/thiagoaraujo84/event-hub-ms/issues/10"

**Rastreabilidade** (PRD §12.1, constituição): RF05 (cancelar) · RF06 (lista de espera) · RN04 · RQ04, RQ06, RQ07 (parte transversal) · constituição, Princípios II a VI · ADR-003, ADR-006, ADR-007, ADR-008, ADR-009 · PRD §8.1 e §8.5 · Testes: **T18, T27** (só o aumento de capacidade e a promoção da fila; a redução é da S2), e os transversais **T11, T12, T15, T21** quando tocados · Prioridade: **P1** (cancelamento) / **P2** (lista de espera) · Depende de: S2 (issue #9) · Issue: #10. Estende o serviço **Inscrições**, criado na S2, e é a base das specs S4 (a promoção de inscrição paga), S7 e S14.

## Clarifications

### Session 2026-11-04

- Q: Ao promover da fila para `CONFIRMED`, o sistema publica só `registration.promoted.v1` ou também `registration.confirmed.v1`? → A: Os dois (opção B), na mesma transação: `registration.promoted.v1` (com `status` `CONFIRMED`) e depois `registration.confirmed.v1`, com `aggregateVersion` consecutivas na inscrição. Quem conta ou notifica pela confirmação não precisa tratar a promoção como caso especial.
- Q: Uma atividade com lista de espera deve ter um tamanho máximo para a fila? → A: Não (opção A): a fila não tem limite, e isso é um risco aceito do protótipo, escrito em Assumptions (a fila como alvo de abuso: contas descartáveis e entrar e sair repetidamente). Não há recusa nova nem configuração de tamanho; reavaliar se o protótipo for além do ambiente local.
- Q: Quando o cancelamento ou a entrada na fila não conclui por falha de infraestrutura (por exemplo, o bloqueio da atividade no banco estoura), o que o cliente recebe? → A: 500 com o problema genérico da S2 (sem pilha, SQL ou nome de tabela), sem efeito parcial, e repetir a mesma solicitação é seguro (opção A); nenhum status ou tipo de problema novo.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Participante cancela a própria inscrição e a vaga volta (Priority: P1)

Um participante com inscrição `CONFIRMED` em uma atividade que ainda não começou cancela a inscrição. A inscrição passa a `CANCELLED`, a vaga é liberada na mesma operação e o sistema registra o evento de domínio `registration.cancelled.v1` para os demais serviços.

**Why this priority**: cancelar é parte do RF05 e a liberação da vaga é a regra RN04; sem ela, quem desiste continua ocupando lugar e a ocupação informada deixa de refletir a realidade.

**Independent Test**: com uma atividade gratuita lotada de inscrições confirmadas, cancelar uma delas como o participante dono, e ver o estado `CANCELLED`, a ocupação na disponibilidade reduzida em um e a mensagem `registration.cancelled.v1` na fila de inspeção.

**Acceptance Scenarios**:

1. **Given** uma inscrição `CONFIRMED` do participante P em atividade que ainda não começou, **When** P a cancela, **Then** a resposta traz a inscrição no estado `CANCELLED` e a inscrição fica persistida nesse estado.
2. **Given** a mesma situação, **When** o cancelamento é concluído, **Then** a ocupação da atividade diminui em um, na mesma operação, e `registration.cancelled.v1` fica registrado para publicação.
3. **Given** uma atividade com capacidade C e C inscrições confirmadas, **When** uma é cancelada e não há ninguém na lista de espera, **Then** a disponibilidade mostra uma vaga livre e uma nova solicitação de outro participante é confirmada.
4. **Given** uma inscrição `CANCELLED`, **When** o mesmo participante solicita nova inscrição na mesma atividade (com outra `Idempotency-Key`), **Then** a solicitação é tratada como nova: a inscrição cancelada não conta como ativa e não impede a nova.

---

### User Story 2 - Cancelar é seguro: só o dono, só até o início, e repetir não duplica (Priority: P1)

Só o participante dono cancela a inscrição, e só até o início da atividade. Repetir o cancelamento (retry de rede, clique duplo) não libera outra vaga nem publica outro evento. Cancelamentos simultâneos da mesma inscrição produzem um único efeito.

**Why this priority**: sem isso, um retry libera duas vagas (overbooking, RN01) e qualquer usuário poderia cancelar a inscrição de outro; é exigência do RF05 e da constituição (Princípio III).

**Independent Test**: cancelar a mesma inscrição duas vezes, em sequência e em paralelo, e conferir uma única liberação de vaga e uma única mensagem de cancelamento; cancelar a inscrição de outro participante e receber 404; cancelar depois do início da atividade e receber 422.

**Acceptance Scenarios**:

1. **Given** uma inscrição já cancelada, **When** o dono repete o cancelamento, **Then** a resposta é 200 com a inscrição `CANCELLED`, e a ocupação e os eventos de domínio não mudam.
2. **Given** duas solicitações de cancelamento simultâneas da mesma inscrição, **When** são processadas, **Then** a vaga é liberada uma única vez, existe uma única mensagem `registration.cancelled.v1` e as duas respostas trazem a inscrição `CANCELLED`.
3. **Given** uma atividade que já começou (a partir de `startsAt`), **When** o dono tenta cancelar uma inscrição ainda ativa, **Then** a solicitação é recusada com 422, e a inscrição e a ocupação não mudam.
4. **Given** uma inscrição de P, **When** outro participante (`PARTICIPANT`) tenta cancelá-la, **Then** a resposta é 404, sem revelar que ela existe e sem efeito; e `ORGANIZER` e `ADMIN`, que não têm o papel `PARTICIPANT`, recebem 403 antes de qualquer consulta, também sem efeito.
5. **Given** um identificador de inscrição inexistente, **When** alguém tenta cancelá-lo, **Then** a resposta é 404.
6. **Given** uma requisição sem token válido, ou de usuário sem o papel `PARTICIPANT`, **When** tenta cancelar, **Then** é recusada com 401 ou 403, sem efeito (T11, T12).
7. **Given** um identificador de inscrição que não é UUID, **When** alguém tenta cancelá-lo, **Then** a resposta é 400 (`validation`), sem efeito.

---

### User Story 3 - Participante entra na lista de espera de uma atividade lotada (Priority: P2)

Quando a atividade está lotada e tem lista de espera habilitada, a solicitação de inscrição entra na lista em vez de ser recusada. A inscrição nasce `WAITLISTED`, não ocupa vaga e guarda a ordem de chegada. Sem lista de espera habilitada, a lotação continua resultando em 409, como na S2.

**Why this priority**: é a parte P2 do RF06 (primeira no corte de escopo depois dos itens de relatório, certificado e check-in), mas é o que dá sentido à promoção das histórias seguintes.

**Independent Test**: lotar uma atividade com `waitlistEnabled`, solicitar a inscrição com um participante a mais e ver a inscrição `WAITLISTED`, a ocupação inalterada e `registration.created.v1` com o estado `WAITLISTED`.

**Acceptance Scenarios**:

1. **Given** uma atividade gratuita, aberta, lotada e com lista de espera habilitada, **When** um participante solicita a inscrição, **Then** a resposta é 201 com o estado `WAITLISTED`, a inscrição fica persistida e a ocupação não muda.
2. **Given** a mesma situação, **When** a inscrição entra na lista, **Then** `registration.created.v1` com o estado `WAITLISTED` fica registrado na mesma operação, e nenhum evento de confirmação é registrado.
3. **Given** uma atividade lotada sem lista de espera, **When** um participante solicita a inscrição, **Then** a solicitação é recusada com 409 (`activity-full`), como na S2.
4. **Given** um participante já na lista de espera (ou com qualquer inscrição ativa) da atividade, **When** solicita outra inscrição com chave diferente, **Then** a solicitação é recusada com 409 (`already-registered`).
5. **Given** uma solicitação já atendida que entrou na lista, **When** o participante repete a mesma solicitação com a mesma `Idempotency-Key`, **Then** recebe 201 com a mesma inscrição, no estado atual (que pode já ser `CONFIRMED` se foi promovida), sem nova inscrição nem novo evento.
6. **Given** uma atividade paga, ou fora da janela de inscrição, **When** o participante solicita a inscrição, **Then** continua recusado com 422, antes de qualquer decisão de lotação ou de fila.
7. **Given** um participante na lista de espera, **When** consulta a inscrição pelo identificador ou lista as próprias inscrições, **Then** vê o estado `WAITLISTED`.

---

### User Story 4 - O cancelamento promove o primeiro da fila (Priority: P2)

Quando uma vaga é liberada por cancelamento e há gente na lista de espera, a vaga vai para o primeiro da fila (FIFO), na mesma operação do cancelamento, sem janela em que outra solicitação possa tomar a vaga na frente. Cancelar uma inscrição que está na lista de espera só a tira da fila.

**Why this priority**: é a regra RN04 e o teste T18; é o motivo de existir a lista de espera.

**Independent Test**: atividade lotada com três participantes na lista, em ordem; cancelar uma inscrição confirmada e ver que o primeiro da lista passou a `CONFIRMED`, os outros dois continuam na fila e a ocupação segue igual à capacidade (T18).

**Acceptance Scenarios**:

1. **Given** uma atividade gratuita lotada e com participantes na lista de espera, **When** uma inscrição `CONFIRMED` é cancelada, **Then** o participante que entrou primeiro na lista passa a `CONFIRMED`, e a ocupação continua igual à capacidade.
2. **Given** a mesma situação, **When** o cancelamento é concluído, **Then** o cancelamento e a promoção ficam registrados na mesma operação: nunca existe estado persistido em que a vaga está livre e há alguém esperando.
3. **Given** vários participantes na lista, **When** vagas são liberadas uma a uma, **Then** são promovidos exatamente na ordem em que entraram na lista.
4. **Given** uma atividade com lista de espera vazia, **When** uma inscrição é cancelada, **Then** a vaga fica livre, sem promoção.
5. **Given** uma inscrição `WAITLISTED`, **When** o dono a cancela, **Then** ela passa a `CANCELLED`, sai da fila, a ocupação não muda, `registration.cancelled.v1` é registrado, e os participantes seguintes mantêm a ordem relativa.
6. **Given** um novo pedido de inscrição chegando ao mesmo tempo que um cancelamento, **When** ambos são processados, **Then** a vaga liberada vai para o primeiro da fila (se houver fila) e o novo pedido entra no fim da fila ou é confirmado só se ainda houver vaga e ninguém esperando.
7. **Given** a promoção concluída, **When** os eventos da operação são inspecionados, **Then** existem `registration.promoted.v1` (com o estado `CONFIRMED`) e `registration.confirmed.v1` da inscrição promovida, nessa ordem, com `aggregateVersion` consecutivas, o participante promovido e o `correlationId` da operação que liberou a vaga.

---

### User Story 5 - Aumentar a capacidade promove da lista de espera (Priority: P2)

Quando o organizador aumenta a capacidade de uma atividade (evento `activity.updated.v1` do Núcleo), as vagas novas são oferecidas à lista de espera, em FIFO, até preenchê-las ou esvaziar a fila. A redução abaixo das vagas ocupadas continua tratada como na S2 (capacidade efetiva, conflito e aviso), e a capacidade efetiva volta a ser calculada a partir da pedida quando vagas são liberadas.

**Why this priority**: completa o T27 (a metade da S3) e o RF06; sem isso, vagas criadas pelo organizador ficariam ociosas com gente esperando.

**Independent Test**: lotar uma atividade com três na lista, aumentar a capacidade em dois e ver os dois primeiros da lista confirmados, o terceiro ainda esperando e a ocupação igual à nova capacidade (T27).

**Acceptance Scenarios**:

1. **Given** uma atividade lotada com K participantes na lista, **When** a capacidade pedida aumenta em N vagas, **Then** os min(N, K) primeiros da lista passam a `CONFIRMED`, na ordem de entrada, e a capacidade efetiva e a ocupação refletem o novo valor.
2. **Given** um aumento de capacidade e uma lista vazia, **When** o evento é consumido, **Then** só a capacidade é atualizada (as vagas ficam livres para novas solicitações).
3. **Given** o mesmo evento de capacidade entregue duas vezes, ou um evento mais antigo reprocessado depois, **When** é consumido, **Then** o efeito acontece uma única vez e nenhuma promoção é repetida (T28 da S2 preservado).
4. **Given** uma atividade cuja capacidade foi reduzida abaixo da ocupação (capacidade efetiva maior que a pedida), **When** uma inscrição é cancelada, **Then** a capacidade efetiva é recalculada como o maior valor entre a pedida e a ocupação, e só há promoção se, depois do recálculo, restar vaga livre; caso contrário a vaga liberada apenas reduz o excesso e ninguém é promovido.
5. **Given** a promoção por aumento de capacidade concluída, **When** os eventos são inspecionados, **Then** há um par `registration.promoted.v1` e `registration.confirmed.v1` por participante promovido, com `aggregateVersion` crescente por inscrição.
6. **Given** uma atividade com `waitlistEnabled` alterado de ligado para desligado depois que já há gente na fila, **When** o evento é consumido, **Then** quem já está na lista continua nela e continua sendo promovido em FIFO, mas novas solicitações lotadas passam a receber 409.
7. **Given** uma atividade que já começou e tem gente na lista, **When** a capacidade aumenta, **Then** ninguém é promovido, as inscrições `WAITLISTED` ficam como estão e a capacidade é atualizada.

---

### User Story 6 - Acesso protegido, rastreável e com publicação confiável de eventos (Priority: P1)

As operações novas exigem token válido e papel adequado, validam o token por conta própria e não confiam em cabeçalhos de identidade. Cada cancelamento e cada promoção podem ser rastreados, do pedido HTTP (ou do evento do Núcleo) aos eventos publicados, por um `correlationId` e pelo `registrationId`. Os eventos saem de forma confiável, pela mesma outbox da S2.

**Why this priority**: RN07, RQ06 e RQ07 são P1, e `registration.cancelled.v1` é consumido por Pagamentos (S4) para abortar ou remover cobranças.

**Independent Test**: cancelar com um `X-Correlation-Id`, e achar o mesmo valor nos logs e nas mensagens publicadas; promover pela fila e achar o `registrationId` do promovido nos logs; parar o publicador, cancelar, reiniciar e ver as mensagens chegarem (T15).

**Acceptance Scenarios**:

1. **Given** uma requisição de cancelamento sem token, com token inválido ou de usuário sem `PARTICIPANT`, **When** chega ao serviço, **Then** é recusada com 401 ou 403, e cabeçalhos de identidade forjados não mudam quem cancela (T11, T12).
2. **Given** um cancelamento com um `X-Correlation-Id`, **When** os logs e as mensagens são inspecionados, **Then** o mesmo `correlationId` aparece nos logs do Gateway e de Inscrições e nas mensagens publicadas, e o `registrationId` aparece nos logs da operação.
3. **Given** uma promoção causada por cancelamento ou por aumento de capacidade, **When** os logs são inspecionados, **Then** o `registrationId` do promovido e o `correlationId` da causa aparecem na operação.
4. **Given** cada evento novo (`registration.cancelled.v1`, o evento de promoção), **When** inspecionado, **Then** traz o envelope do ADR-008, payload só com identificadores e válido contra o schema versionado do repositório.
5. **Given** o broker indisponível durante o cancelamento ou a promoção, **When** a operação ocorre, **Then** ela é concluída e os eventos aguardam para publicação (T15, T29).

---

### Edge Cases

- **Idempotência vem primeiro no cancelamento:** repetir o cancelamento de uma inscrição já `CANCELLED` devolve 200 com o estado atual, mesmo que, entre as duas chamadas, a atividade tenha começado.
- **Ordem das recusas** em `POST /api/registrations/{id}/cancel`: sem token válido (401) → papel (403) → identificador que não é UUID (400) → inscrição inexistente ou de outro usuário (404) → inscrição já `CANCELLED` (200, sem efeito) → atividade já iniciada (422) → cancelamento.
- **Precedência das recusas** em `POST /api/registrations` (inalterada em relação à S2): atividade desconhecida (404) → paga (422) → janela fechada ou não aberta (422) → inscrição ativa já existente, incluindo `WAITLISTED` (409) → sem vaga: entra na lista se `waitlistEnabled`, senão 409.
- **Lista de espera de atividade paga:** a S3 não cria `WAITLISTED` em atividade paga, porque a S2 recusa atividade paga antes da decisão de lotação (422); a lista e a promoção de inscrição paga (com `PENDING_PAYMENT`, prazo e `payment.requested.v1`) são da S4.
- **Preço alterado depois de a fila existir:** a atividade nunca tem fila paga na S3 (a criação paga é recusada). Se o preço mudar depois por `activity.updated.v1`, as inscrições existentes não são afetadas (regra da S2) e a promoção continua levando a `CONFIRMED`; a promoção de inscrição paga é da S4, que decide o caso.
- **Atividade que começou:** não há cancelamento a partir de `startsAt`; a promoção por aumento de capacidade não ocorre depois do início (não há mais o que frequentar), e as inscrições `WAITLISTED` ficam como estão.
- **Promoção e janela de inscrição:** a promoção não depende da janela `[registrationOpensAt, registrationClosesAt)`, porque o participante pediu a inscrição dentro dela; vale só a regra do início da atividade acima.
- **Fila e concorrência:** com fila não vazia, uma vaga nunca fica visível como livre fora da transação que a promove; uma solicitação nova nunca passa na frente de quem já espera.
- **Capacidade efetiva maior que a pedida (S2):** liberar vagas primeiro reduz o excesso; promove-se só quando, depois de recalcular a efetiva a partir da pedida, houver vaga livre (US5, cenário 4).
- **Cancelamento já sem efeito de promoção:** cancelar a inscrição `WAITLISTED` do primeiro, do meio ou do último da fila não promove ninguém e não altera a ocupação.
- **Cancelamento de atividade e expiração:** o cancelamento da atividade (que cancela em massa sem promover) é a S7; a expiração e a recusa de pagamento (que também liberam vaga e promovem) são da S4 e da S5. A S3 deixa o mecanismo de liberar e promover reutilizável, mas nenhuma dessas causas é acionada aqui.
- **Falha de infraestrutura no cancelamento ou na entrada na fila** (inclusive espera de bloqueio no banco que estoura): a resposta é 500 com o problema genérico (FR-024 da S2), sem efeito parcial; repetir é seguro porque o cancelamento é idempotente por estado e o `POST` é idempotente pela `Idempotency-Key`. Não há status novo (clarificação de 2026-11-04).
- **Falha do consumo de um evento de capacidade:** segue o retry e a DLQ da S2; a promoção só vale quando a transação do consumo é confirmada, e uma reentrega não promove duas vezes.
- **Dado pessoal:** nenhum nome, CPF/CNPJ, endereço ou e-mail é recebido, guardado, logado ou publicado; o participante é identificado só pelo `sub`. A posição na fila não é exposta a ninguém além do que o estado `WAITLISTED` já mostra.

## Requirements *(mandatory)*

### Functional Requirements

**Cancelamento (RF05, RN04)**

- **FR-001**: O sistema MUST permitir que o participante dono (`PARTICIPANT`) cancele a própria inscrição ativa em `POST /api/registrations/{id}/cancel`, sem corpo, até o início da atividade; a inscrição passa a `CANCELLED` (estado terminal). O participante nunca vem do cliente: é o `sub` do token (FR-023 da S2). O cancelamento válido responde 200 com a inscrição no estado `CANCELLED` (mesmo formato da S2).
- **FR-002**: O cancelamento de uma inscrição `CONFIRMED` MUST liberar a vaga (a ocupação diminui em um) na mesma transação em que o estado muda, e MUST registrar `registration.cancelled.v1` na mesma transação (Transactional Outbox). Um cancelamento nunca deixa a ocupação negativa.
- **FR-003**: O cancelamento de uma inscrição `WAITLISTED` MUST mudar o estado para `CANCELLED` sem alterar a ocupação, e MUST registrar `registration.cancelled.v1`. Os demais da fila MUST manter a ordem relativa.
- **FR-004**: Repetir o cancelamento de uma inscrição já `CANCELLED` MUST devolver 200 com a inscrição `CANCELLED`, sem nova liberação de vaga, sem novo evento e sem promoção, mesmo em repetições simultâneas. A decisão MUST vir antes da checagem do início da atividade.
- **FR-005**: O sistema MUST recusar com 422 o cancelamento, a partir de `startsAt` da atividade (pelo relógio do servidor, em UTC, sem tolerância), de uma inscrição ainda ativa, tipo de problema `cancellation-closed`, sem alterar nada. O 422 segue a família das recusas por tempo da S2 (`registration-closed`, `registration-not-open`); o 409 fica reservado a conflito de estado ou de vaga.
- **FR-006**: Usuário sem o papel `PARTICIPANT` MUST receber 403 (inclusive `ORGANIZER` e `ADMIN`), e sem token válido, 401 (FR-023 da S2). Para quem tem o papel, a inscrição de outro participante ou inexistente MUST resultar em 404, sem distinguir os casos e sem efeito. Um identificador de inscrição que não é UUID MUST resultar em 400 `validation`, sem efeito. Operações e papéis da S3:

  | Operação | Papel exigido | Propriedade | Recusa |
  |---|---|---|---|
  | `POST /api/registrations` | `PARTICIPANT` | a inscrição é do `sub`; agora também pode nascer `WAITLISTED` | 401, 403 (e as da S2) |
  | `POST /api/registrations/{id}/cancel` | `PARTICIPANT` | só o dono | 401, 403, 400, 404 (alheia ou inexistente), 422 |
  | `GET /api/registrations`, `GET /api/registrations/{id}`, `GET /api/activities/{id}/availability` | qualquer um dos três | inalterada (S2) | inalterada (S2) |
- **FR-007**: O cancelamento MUST seguir exclusivamente as transições do PRD §8.1 existentes nesta spec (`CONFIRMED` → `CANCELLED` e `WAITLISTED` → `CANCELLED`); a inscrição `CANCELLED` MUST NOT contar como ativa, de modo que o participante pode se inscrever de novo na mesma atividade. Outras transições (`PENDING_PAYMENT`, `PAYMENT_REJECTED`, `EXPIRED`) não existem na S3.
- **FR-008**: `registration.cancelled.v1` MUST trazer um `reason` que distinga o cancelamento pelo participante do cancelamento da atividade (`ACTIVITY_CANCELLED`, S7). Nesta spec o único motivo produzido é o do participante.
- **FR-009**: Cancelamentos simultâneos de inscrições distintas da mesma atividade, e de uma mesma inscrição, MUST NOT produzir overbooking nem liberação dupla; a ocupação MUST ser igual ao número de inscrições que ocupam vaga ao fim de qualquer execução concorrente.

**Lista de espera (RF06, RN04)**

- **FR-010**: Quando a atividade (gratuita, conhecida e com a janela aberta) não tem vaga livre e `waitlistEnabled` é verdadeiro, o sistema MUST criar a inscrição no estado `WAITLISTED` e responder 201, sem ocupar vaga; sem `waitlistEnabled`, MUST continuar recusando com 409 `activity-full` (FR-004 da S2). A precedência das recusas da S2 MUST ser mantida.
- **FR-011**: Uma inscrição `WAITLISTED` MUST contar como ativa para a unicidade de uma inscrição ativa por participante e atividade (FR-005 da S2), garantida no armazenamento. A repetição da mesma solicitação (mesma chave e atividade) MUST devolver a mesma inscrição com o estado atual, inclusive depois da promoção (FR-009 da S2).
- **FR-012**: A lista de espera de cada atividade MUST ser ordenada pela ordem de entrada (FIFO), sem empates ambíguos: duas entradas simultâneas têm uma ordem definida e estável.
- **FR-013**: Ao criar uma inscrição `WAITLISTED`, o sistema MUST registrar `registration.created.v1` com `status` `WAITLISTED` na mesma transação, e MUST NOT registrar `registration.confirmed.v1`. A `aggregateVersion` cresce a cada mudança de estado da inscrição.
- **FR-014**: Recusa por falta de vaga sem lista de espera continua sem deixar inscrição, ocupação alterada nem evento (FR-007 da S2).

**Promoção (RF06, RN04, T18, T27)**

- **FR-015**: Quando uma vaga é liberada por cancelamento de uma inscrição `CONFIRMED` e há inscrições `WAITLISTED` na atividade, o sistema MUST promover a primeira da fila (FIFO) a `CONFIRMED` na mesma transação do cancelamento, ocupando a vaga liberada. Nunca MUST existir estado persistido com vaga livre e fila não vazia.
- **FR-016**: Quando o consumo de `activity.updated.v1` aumenta a capacidade efetiva e há inscrições `WAITLISTED`, o sistema MUST promover, em FIFO e na mesma transação da atualização da réplica, tantas inscrições quantas as vagas novas, limitado ao tamanho da fila (T27, parte do aumento).
- **FR-017**: A capacidade efetiva MUST ser recalculada como o maior valor entre a capacidade pedida e a ocupação sempre que a ocupação mudar, de modo que, depois de uma redução abaixo da ocupação (S2), liberar vagas reduz primeiro o excesso; só há promoção se, depois do recálculo, restar vaga livre. O limite `reserved <= capacity` MUST valer em todo momento.
- **FR-018**: A promoção MUST NOT superar a capacidade e MUST promover no máximo uma inscrição por vaga liberada; a mesma vaga MUST NOT ser dada a duas inscrições, nem a uma solicitação nova passando à frente da fila, mesmo sob concorrência (RN01, ADR-007).
- **FR-019**: A promoção MUST NOT depender da janela de inscrição; MUST NOT ocorrer depois do início da atividade. Quem já está na fila quando `waitlistEnabled` passa a falso continua na fila e continua sendo promovido; novos pedidos lotados passam a receber 409.
- **FR-020**: Cada promoção MUST registrar, na mesma transação, `registration.promoted.v1` (com `status` `CONFIRMED`) e `registration.confirmed.v1`, nessa ordem, com `aggregateVersion` consecutivas e maiores que a da inscrição antes da promoção (a de `promoted` menor que a de `confirmed`, como na FR-019 da S2). O payload de cada um é o do PRD §9. Os consumidores aplicam a regra de versão do ADR-008: a entrega invertida de `promoted` e `confirmed` não muda o estado final, porque a versão do `confirmed` é maior.
- **FR-021**: A promoção e o consumo de eventos de capacidade MUST ser idempotentes: uma mensagem repetida (mesmo `messageId`) ou de versão antiga MUST NOT promover de novo (FR-015 e FR-016 da S2).

**Eventos, contratos e operação (ADR-006, ADR-008, RQ06, RQ07)**

- **FR-022**: Todo evento novo (`registration.cancelled.v1`, `registration.promoted.v1`) e o `registration.confirmed.v1` emitido na promoção MUST seguir o envelope do ADR-008 e o payload do PRD §9, sem dados pessoais além de identificadores, e MUST validar contra um JSON Schema versionado em `contracts/events/`. O schema de `registration.created.v1` MUST aceitar o estado `WAITLISTED`.
- **FR-023**: O contrato HTTP em `contracts/http/registrations.openapi.yaml` MUST descrever a operação de cancelamento, o estado `WAITLISTED` nas respostas e os novos tipos de problema, com erros RFC 9457, e MUST ser validado nos testes; a versão (`info.version`) segue o semver da FR-022 da S2.
- **FR-024**: O `X-Correlation-Id` MUST ser propagado do pedido de cancelamento para os logs e as mensagens da outbox; na promoção causada por um evento do Núcleo, MUST valer o `correlationId` desse evento. Logs MUST ser JSON, com `correlationId` e `registrationId`, sem token, corpo, dado pessoal nem texto livre do cliente (FR-024 da S2). Cada cancelamento e cada promoção MUST gerar uma linha INFO. As recusas 401, 403 e 422 (`cancellation-closed`) MUST ser registradas em WARN com `correlationId`, `sub` (quando houver, só se for UUID), rota e status (FR-024 da S2). Um evento do Núcleo sem `correlationId` UUID válido é falha de consumo (retry e DLQ, FR-016a da S2): a promoção nunca inventa um `correlationId` no lugar.
- **FR-025**: A outbox, o publicador, o consumo com retry e DLQ, as réplicas e a segurança (JWT validado no serviço, papéis, 404 para inscrição alheia) MUST ser os da S2, sem novo mecanismo.
- **FR-026**: O Gateway já roteia `/api/registrations/**` para Inscrições; a rota do cancelamento MUST funcionar sem mudança de roteamento, e o Nginx MUST continuar sem encaminhar `/actuator`.
- **FR-027**: Uma falha inesperada de infraestrutura no cancelamento, na entrada na fila ou na promoção MUST desfazer toda a operação (sem efeito parcial nem evento órfão) e, nas rotas HTTP, responder 500 com o problema genérico, sem pilha, SQL nem nome de tabela; a repetição da mesma solicitação MUST ser segura.
- **FR-028**: As consultas das próprias inscrições (`GET /api/registrations` e `GET /api/registrations/{id}`) MUST mostrar os estados `WAITLISTED` e `CANCELLED` (a inscrição cancelada não é apagada e segue na lista, na ordem da S2); a inscrição de outro usuário continua 404 (FR-012 da S2).
- **FR-029**: Nenhuma rota MUST expor a posição ou o tamanho da fila de uma atividade; o único sinal é o `status` `WAITLISTED` da própria inscrição, e a disponibilidade continua sem contar a fila (`reserved` não inclui `WAITLISTED`).
- **FR-030**: A promoção MUST agir como o próprio serviço, sem identidade de usuário: nenhum token, cabeçalho ou campo do cliente a influencia, e ela é rastreada pelo `correlationId` da causa e pelo `registrationId` do promovido.
- **FR-031**: A trilha de auditoria do cancelamento e da promoção são os logs estruturados (FR-024) e os eventos da outbox (quem: `participantId`; quando: `occurredAt`; motivo: `reason`; causa: `correlationId`), sem tabela de auditoria separada. Na outbox, `registration.cancelled.v1` MUST ser gravado antes dos eventos da promoção que ele causa.
- **FR-032**: A documentação normativa MUST ser atualizada no mesmo PR (constituição I, PRD §15): PRD §8.5 e §9 (a promoção publica `registration.promoted.v1` e `registration.confirmed.v1`; `reason` do cancelamento), ADR-007 (serialização da fila) e a matriz de rastreabilidade.

### Key Entities *(include if feature involves data)*

- **Inscrição**: a da S2, agora com os estados `CONFIRMED`, `WAITLISTED` e `CANCELLED`. `WAITLISTED` guarda a ordem de entrada na lista; `CANCELLED` é terminal. Só `CONFIRMED` ocupa vaga nesta spec.
- **Lista de espera (por atividade)**: a sequência ordenada das inscrições `WAITLISTED` de uma atividade; não é uma estrutura separada do ponto de vista do negócio, é a ordem de entrada das inscrições nesse estado.
- **Capacidade da atividade (réplica)**: a da S2 (capacidade pedida, capacidade efetiva, ocupação, preço, janela, `waitlistEnabled`, versão e agora também o início da atividade, já replicado); a efetiva é recalculada a partir da pedida quando a ocupação muda.
- **Mensagem de saída (outbox)**: a da S2, agora também com `registration.cancelled.v1`, `registration.promoted.v1`, `registration.confirmed.v1` (na promoção) e `registration.created.v1` com estado `WAITLISTED`.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Em 100% dos cancelamentos válidos de inscrição `CONFIRMED`, a leitura de disponibilidade seguinte à resposta já mostra a vaga liberada (ou ocupada pelo promovido), sem esperar nenhum evento (T18).
- **SC-002**: Em 100% das execuções com K participantes na lista e M vagas liberadas, exatamente os min(K, M) primeiros, na ordem de entrada, passam a `CONFIRMED`, e os demais continuam na fila na mesma ordem (T18).
- **SC-003**: Em 100% das execuções concorrentes (cancelamentos, novos pedidos e aumentos de capacidade, com N muito acima da capacidade), as inscrições `CONFIRMED` nunca superam a capacidade, a ocupação informada coincide com o número delas, e com fila não vazia a ocupação é igual à capacidade ao fim de cada operação confirmada (T08 estendido). Observável pela API: a disponibilidade mostra `reserved` igual a `capacity` enquanto houver participantes com a inscrição em `WAITLISTED`.
- **SC-004**: Em 100% das repetições do cancelamento (sequenciais e simultâneas) a vaga é liberada uma única vez e existe uma única mensagem `registration.cancelled.v1`.
- **SC-005**: Depois que o Núcleo aumenta a capacidade de uma atividade com fila, as promoções correspondentes terminam em até 30 segundos em operação normal (consistência eventual, ADR-009) e nunca são repetidas por reentrega (T27).
- **SC-006**: 100% das tentativas de cancelar sem token, com token inválido, sem o papel `PARTICIPANT` ou a inscrição de outro participante são recusadas (401, 403 ou 404), diretamente no serviço e pelo Gateway (T11, T12).
- **SC-007**: 100% dos eventos produzidos nesta spec validam contra o schema versionado e não contêm dados pessoais; um mesmo `correlationId` permite achar o caminho do pedido (ou do evento do Núcleo) até os eventos publicados; a busca de segredos não encontra ocorrência (T21).
- **SC-008**: Depois de parar e reiniciar o publicador, 100% dos eventos de cancelamento e de promoção pendentes são entregues, e nenhum é marcado como publicado sem o confirm do broker (T15, T29).

## Assumptions

- **Escopo gratuito:** a S3 só trata inscrições gratuitas. Atividade paga continua recusada com 422 (S2); `PENDING_PAYMENT`, `expiresAt`, `payment.requested.v1`, a promoção de inscrição paga e o cancelamento de `PENDING_PAYMENT` são da S4. O estado `WAITLISTED` só existe em atividade gratuita.
- **Cancelar não gera estorno:** não há pagamento nesta spec, e o PRD §4 já exclui reembolso; o cancelamento de inscrição paga e confirmada entra com a S4/S5.
- **Cancelamento é idempotente por estado**, sem `Idempotency-Key` (a operação não cria nada; o estado `CANCELLED` terminal torna a repetição segura), no mesmo espírito da publicação idempotente da S1 (PRD §8.7). O corpo da requisição é vazio.
- **Participante cancelado pode se inscrever de novo** na mesma atividade (a unicidade só vale para inscrições ativas, PRD §8.1 e ADR-007), como uma inscrição nova e uma nova entrada no fim da fila.
- **Promoção não se limita pela janela de inscrição, mas encerra no início da atividade:** o participante pediu a inscrição dentro da janela, e depois de `startsAt` não há cancelamento nem o que promover.
- **`waitlistEnabled` desligado depois** não esvazia a fila: as inscrições já aceitas continuam e são promovidas; só novos pedidos mudam de comportamento.
- **Posição na fila:** não é exposta; o participante vê o estado `WAITLISTED`. Mostrar a posição ou o tamanho da fila fica fora do escopo (YAGNI), a menos que uma spec de interface (S14) a peça.
- **Papéis:** só `PARTICIPANT` cancela; `ORGANIZER` e `ADMIN` recebem 403 e não cancelam inscrições de terceiros (o cancelamento em massa pela atividade é a S7).
- **O motivo do cancelamento pelo participante** tem um valor próprio no `reason` (nome definido no plano), distinto de `ACTIVITY_CANCELLED` (S7).
- **Estado do contrato:** nenhum schema de evento muda: o enum de `status` de `registration.created.v1` e o das respostas HTTP já previam `WAITLISTED` (decidido no plano, research R7). Só o OpenAPI sobe para a 0.2.0 (acréscimo compatível: operação nova, `201` pode trazer `WAITLISTED`, tipo de problema novo); `registration.cancelled.v1` e `registration.promoted.v1` são schemas novos.
- **Reuso da S2:** outbox, publicador, consumo com retry em filas TTL e DLQ, deduplicação por `messageId`, regra de versão das réplicas, segurança, correlação e logs vêm prontos; esta spec acrescenta comportamento, não infraestrutura.
- **Consistência eventual:** a promoção por aumento de capacidade acontece depois que o evento do Núcleo é consumido (ADR-009); a promoção por cancelamento é imediata, na mesma transação.
- **Riscos aceitos do protótipo:** os da S2 se mantêm (por exemplo, o `aud` do token não é verificado, a credencial única do RabbitMQ, sem limite de taxa nem proteção contra ocupação em massa da fila, sem retenção de dados). Em particular, a fila é um alvo de abuso aceito: sem limite de taxa, um participante pode entrar e sair dela repetidamente, e contas descartáveis podem enchê-la; a fila não tem tamanho máximo (clarificação de 2026-11-04) e nenhuma recusa nem configuração a protege no protótipo. As linhas `WAITLISTED` e `CANCELLED` também não expiram.
- **Consumidores dos eventos novos** (PRD §9): `registration.cancelled.v1` é consumido por Pagamentos (S4, aborta ou remove a cobrança), Notificações (S6, avisa) e Relatórios (S10); `registration.promoted.v1` e o `registration.confirmed.v1` da promoção, por Notificações (S6, avisa o promovido) e Relatórios (S10). A S3 só garante o contrato e a publicação; o consumo é das specs citadas.
- **Terminologia:** "fila" e "lista de espera" são sinônimos (as inscrições `WAITLISTED` de uma atividade, em ordem de entrada); "ocupação" é o campo `reserved` do contrato de disponibilidade e conta só as inscrições que ocupam vaga.
- **Fora do escopo:** pagamento e promoção paga (S4, S5), notificações (S6), cancelamento de evento e de atividade (S7), check-in (S8), certificados (S9), relatórios (S10) e interface (S14).
