# Feature Specification: Inscrição gratuita com reserva atômica (S2)

**Feature Branch**: `feature/003-free-registration-atomic`

**Created**: 2026-11-02

**Status**: Draft

**Input**: User description: "S2"

**Rastreabilidade** (PRD §12.1, constituição): RF04 (disponibilidade, parte de Inscrições) · RF05 (solicitar e consultar; cancelar é a S3) · RF06 (capacidade; fila é a S3) · RN01, RN07 · RQ04, RQ06, RQ07 (parte transversal) · constituição, Princípios II a VI · ADR-002, ADR-003, ADR-004, ADR-006, ADR-007, ADR-008, ADR-009, ADR-011, ADR-012 · Testes: **T02, T08, T16, T28**, e os transversais **T11, T12, T15, T21** quando tocados · Prioridade: P1 · Depende de: S1. Cria o serviço **Inscrições** (primeiro código dele) e é a base das specs S3, S4, S6, S8, S10 e S13.

## Clarifications

### Session 2026-11-02

- Q: A S2 mantém a réplica local dos vínculos organizador↔organização mesmo sem operação que a use antes da S8 e da S10? → A: Sim (opção A): consome `organization.member-added.v1` e `organization.member-removed.v1`, com versão e marcador de remoção, e cobre o T28 completo, como o PRD §12.1 já prevê.
- Q: `activity.updated.v1` de uma atividade desconhecida cria a réplica? → A: Sim (opção A): `activity.published.v1` e `activity.updated.v1` fazem upsert da réplica sob a regra de versão; o evento mais novo prevalece, qualquer que seja o tipo, e o `published` tardio de versão menor é descartado.
- Q: Como a S2 impede que uma mensagem do Núcleo sem fila ligada (como `event.published.v1`) trave a entrega das seguintes, entre elas `activity.published.v1`? → A: Opção A: o publicador da outbox deixa a linha não roteável pendente, com ERROR, mas segue para as linhas seguintes e a tenta de novo no ciclo seguinte; nack e timeout do broker continuam interrompendo o lote. A correção vale para o publicador do Núcleo (código da S1, ajustado nesta spec) e para o de Inscrições; o ADR-006 é ajustado no mesmo PR.
- Q: Na repetição de um pedido já atendido, a resposta mostra o estado atual da inscrição ou o corpo original da primeira resposta? → A: Estado atual: a resposta é reconstruída da linha da inscrição (identificador, atividade, estado e instante), sem guardar o corpo original. Na S2 é idêntica à original, porque só existe `CONFIRMED`; a partir da S3 o replay pode mostrar `CANCELLED`.
- Q: Quando o Núcleo reduz a capacidade abaixo das vagas ocupadas, a réplica guarda também o valor que o organizador pediu, além da capacidade ajustada? → A: Sim (opção A): guarda a capacidade pedida (a do evento) e a capacidade efetiva, que é sempre o maior valor entre a pedida e a ocupação, recalculada a cada evento. Assim, quando a S3 liberar vagas, a efetiva volta a ser calculada a partir da pedida, sem esperar outro `activity.updated.v1`. A disponibilidade mostra a efetiva.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Participante se inscreve em uma atividade gratuita (Priority: P1)

Um participante autenticado escolhe uma atividade gratuita publicada, cujas inscrições estão abertas e que ainda tem vaga, e solicita a inscrição. A inscrição nasce confirmada, a vaga fica reservada para ele e o sistema registra, na mesma operação, os eventos de domínio `registration.created.v1` e `registration.confirmed.v1` para os demais serviços.

**Why this priority**: é o primeiro fluxo de ponta a ponta do participante e a base da inscrição paga (S4), do cancelamento (S3) e da interface (S13).

**Independent Test**: com o ambiente no ar e uma atividade gratuita publicada no Núcleo, solicitar a inscrição como o participante de seed e ver a inscrição `CONFIRMED`, a vaga ocupada na disponibilidade e as duas mensagens na fila de inspeção (T02).

**Acceptance Scenarios**:

1. **Given** uma atividade gratuita publicada, com inscrições abertas e vaga livre, **When** o participante solicita a inscrição, **Then** a resposta traz o identificador e o estado `CONFIRMED`, e a inscrição fica persistida.
2. **Given** a mesma situação, **When** a inscrição é criada, **Then** a vaga ocupada aumenta em um, na mesma operação, e `registration.created.v1` e `registration.confirmed.v1` ficam registrados para publicação.
3. **Given** uma atividade paga, **When** o participante solicita a inscrição, **Then** a solicitação é recusada com 422 e nada é criado (a inscrição paga é a S4).
4. **Given** uma atividade cujas inscrições ainda não abriram, ou já encerraram, **When** o participante solicita a inscrição, **Then** a solicitação é recusada com 422, sem reservar vaga.
5. **Given** uma atividade sem vaga livre, **When** o participante solicita a inscrição, **Then** a solicitação é recusada com 409, sem criar inscrição, mesmo que a atividade permita lista de espera (a fila é a S3).
6. **Given** um participante que já tem inscrição ativa na atividade, **When** solicita outra, com uma `Idempotency-Key` diferente, **Then** a solicitação é recusada com 409 e a ocupação não muda.
7. **Given** uma atividade que o serviço desconhece (inexistente, ainda não publicada ou ainda não replicada), **When** o participante solicita a inscrição, **Then** a resposta é 404.

---

### User Story 2 - A ocupação nunca supera a capacidade, mesmo sob concorrência (Priority: P1)

Quando muitos participantes disputam as últimas vagas ao mesmo tempo, exatamente as vagas existentes são concedidas, e as demais solicitações são recusadas. Nunca há mais inscrições confirmadas do que a capacidade da atividade.

**Why this priority**: é a invariante central do sistema (RN01, RQ04; constituição, Princípio IV, não negociável) e a razão de a reserva ser decidida em um único ponto.

**Independent Test**: disparar solicitações simultâneas de participantes distintos contra uma atividade de capacidade conhecida, com N próximo e muito acima dela, e conferir que o número de inscrições confirmadas é igual à capacidade e que a ocupação informada coincide com esse número (T08).

**Acceptance Scenarios**:

1. **Given** uma atividade com capacidade C e C−1 vagas ocupadas, **When** duas solicitações de participantes distintos chegam ao mesmo tempo, **Then** exatamente uma é confirmada e a outra recebe 409.
2. **Given** uma atividade com capacidade C, **When** N solicitações simultâneas de participantes distintos chegam, com N muito maior que C, **Then** exatamente C são confirmadas, as demais são recusadas e a ocupação nunca ultrapassa C.
3. **Given** o fim de qualquer execução concorrente, **When** se comparam a ocupação informada e as inscrições confirmadas, **Then** os dois números são iguais.
4. **Given** uma solicitação recusada por falta de vaga, **When** o estado é inspecionado, **Then** não existe inscrição nem evento de domínio resultante dela.

---

### User Story 3 - Repetir a solicitação é seguro (Priority: P1)

Se o cliente repete a mesma solicitação (retry de rede, clique duplo), com a mesma `Idempotency-Key`, recebe a mesma inscrição e nada é duplicado. Um participante também não consegue ficar com duas inscrições ativas na mesma atividade.

**Why this priority**: sem isso, uma falha de rede gera inscrição duplicada e vaga perdida; é exigência do RF05 e do T16.

**Independent Test**: enviar a mesma solicitação duas vezes, em sequência e em paralelo, com a mesma chave, e conferir uma única inscrição, a mesma inscrição na resposta das duas chamadas e a ocupação aumentada em um (T16).

**Acceptance Scenarios**:

1. **Given** uma solicitação já atendida, **When** o mesmo participante repete a solicitação com a mesma chave e a mesma atividade, **Then** recebe a mesma inscrição, e a ocupação e os eventos de domínio não mudam.
2. **Given** duas solicitações idênticas simultâneas, **When** são processadas, **Then** existe uma única inscrição e as duas respostas trazem a mesma inscrição.
3. **Given** uma chave já usada pelo participante, **When** ele a reutiliza para outra atividade, **Then** a solicitação é recusada com 422 (`idempotency-key-reuse`) e nada é criado.
4. **Given** uma solicitação sem o cabeçalho `Idempotency-Key`, ou com chave malformada, **When** chega ao serviço, **Then** é recusada com 400, sem efeito.
5. **Given** a mesma chave usada por dois participantes diferentes, **When** ambos solicitam, **Then** cada um é tratado de forma independente.

---

### User Story 4 - Consultar a disponibilidade e as próprias inscrições (Priority: P1)

Antes de se inscrever, o participante consulta quantas vagas a atividade tem e quantas estão ocupadas, e a janela de inscrição. Depois, consulta a situação das próprias inscrições. Ninguém vê inscrições de outras pessoas.

**Why this priority**: a UI (S13) compõe a resposta do Núcleo (horário, preço) com esta (vagas) para decidir a inscrição (RF04), e o participante precisa ver o estado da sua inscrição (RF05).

**Independent Test**: consultar a disponibilidade de uma atividade antes e depois de uma inscrição e ver `reserved` subir; consultar a inscrição pelo identificador como dono (200) e como outro participante (404).

**Acceptance Scenarios**:

1. **Given** uma atividade conhecida, **When** qualquer usuário autenticado com ao menos um dos três papéis consulta a disponibilidade, **Then** recebe capacidade, ocupação e a janela de inscrição, sem dados de participantes.
2. **Given** uma atividade desconhecida, **When** a disponibilidade é consultada, **Then** a resposta é 404.
3. **Given** uma inscrição do participante P, **When** P a consulta pelo identificador, **Then** recebe identificador, atividade e estado.
4. **Given** uma inscrição de P, **When** outro usuário (qualquer papel, inclusive `ORGANIZER` e `ADMIN`) a consulta pelo identificador, **Then** a resposta é 404, sem revelar que ela existe.
5. **Given** um participante com inscrições, **When** lista as próprias inscrições, **Then** recebe só as dele; sem nenhuma, a lista é vazia.

---

### User Story 5 - O serviço mantém réplicas locais das atividades e dos vínculos, tolerando eventos fora de ordem (Priority: P1)

O serviço decide a reserva sem consultar o Núcleo. Para isso, mantém cópias locais de capacidade, preço e janela de cada atividade, e dos vínculos organizador↔organização, construídas a partir dos eventos do Núcleo. Os eventos podem chegar repetidos ou fora de ordem; o estado final da réplica é sempre o do evento mais novo.

**Why this priority**: sem a réplica, ninguém consegue se inscrever, e um evento fora de ordem que corrompa a capacidade quebra a invariante da US2 (ADR-009, ADR-008).

**Independent Test**: publicar `activity.published.v1` e ver a atividade aceitar inscrição; reprocessar um `activity.updated.v1` antigo depois de um novo e conferir que a réplica não regride; consumir `organization.member-removed.v1` antes de `member-added.v1` e conferir que o vínculo não é ressuscitado (T28).

**Acceptance Scenarios**:

1. **Given** uma atividade publicada no Núcleo, **When** `activity.published.v1` é consumido, **Then** a atividade passa a aceitar inscrição, com a capacidade, o preço e a janela do evento.
2. **Given** uma réplica na versão v, **When** chega um evento da mesma atividade com versão menor ou igual a v, **Then** ele é descartado sem erro e a réplica não muda.
3. **Given** um `activity.updated.v1` novo já aplicado, **When** um antigo é reprocessado depois, **Then** o estado final é o do novo (T28).
3a. **Given** uma atividade ainda desconhecida, **When** `activity.updated.v1` chega antes do `activity.published.v1` (que tem versão menor), **Then** a réplica é criada com o estado do `updated`, o `published` tardio é descartado e o estado final é o do `updated` (T28).
4. **Given** `organization.member-removed.v1` consumido antes de `organization.member-added.v1` do mesmo vínculo, **When** ambos foram processados, **Then** o vínculo está ausente, e o evento antigo não o ressuscita (T28).
5. **Given** a mesma mensagem entregue duas vezes, **When** o consumidor a processa, **Then** o efeito acontece uma única vez.
6. **Given** uma alteração de capacidade para um valor maior que a ocupação atual, **When** `activity.updated.v1` é consumido, **Then** a capacidade da réplica passa a ser o novo valor, e novas inscrições respeitam o novo limite.
7. **Given** uma alteração de capacidade para um valor menor que a ocupação atual, **When** `activity.updated.v1` é consumido, **Then** a capacidade efetiva passa a ser igual à ocupação e a capacidade pedida continua guardada, é registrado um aviso (WARN), `activity.capacity-conflict.v1` é publicado, nenhuma inscrição existente é afetada e o consumo não falha (ADR-007).
8. **Given** o serviço parado enquanto o Núcleo publica eventos, **When** ele volta, **Then** consome os que ficaram na fila e as réplicas convergem.

---

### User Story 6 - Acesso protegido, rastreável e com publicação confiável de eventos (Priority: P1)

Toda operação do serviço exige token válido e papel adequado, valida o token por conta própria e não confia em cabeçalhos de identidade do cliente. Cada solicitação de inscrição pode ser rastreada, do pedido HTTP aos eventos publicados, por um `correlationId` e pelo `registrationId`. Os eventos saem de forma confiável e sobrevivem a reinício e a indisponibilidade do broker.

**Why this priority**: RN07, RQ06 e RQ07 são P1; os eventos de Inscrições são consumidos por Pagamentos, Notificações e Relatórios nas specs seguintes (ADR-006).

**Independent Test**: chamar `POST /api/registrations` sem token, com token inválido, como `ORGANIZER` e como `ADMIN`, e conferir 401 ou 403; criar uma inscrição enviando um `X-Correlation-Id` e achar o mesmo valor nos logs e na mensagem publicada; parar o publicador, inscrever, reiniciar e ver as mensagens chegarem (T15).

**Acceptance Scenarios**:

1. **Given** uma requisição sem token ou com token inválido ou expirado, **When** chega a qualquer operação protegida, **Then** é recusada com 401 (T11).
2. **Given** um usuário sem o papel `PARTICIPANT` (`ORGANIZER`, `ADMIN` ou sem papel), **When** tenta solicitar uma inscrição, **Then** é recusado com 403 e nada é criado (T12).
3. **Given** cabeçalhos de identidade forjados e nenhum token válido, **When** a requisição chega diretamente ao serviço, contornando o Gateway, **Then** é recusada.
4. **Given** uma inscrição criada com um `X-Correlation-Id`, **When** os logs e as mensagens são inspecionados, **Then** o mesmo `correlationId` aparece nos logs do Gateway e de Inscrições e nas duas mensagens publicadas, e o `registrationId` aparece nos logs da operação.
5. **Given** uma inscrição criada, **When** o evento é inspecionado, **Then** traz o envelope do ADR-008, `aggregateVersion` crescente por inscrição, payload só com identificadores e válido contra o schema do repositório.
6. **Given** o publicador reiniciado, **When** ele volta, **Then** publica todos os eventos pendentes; nack ou mensagem não roteável mantêm a linha pendente até o confirm do broker (T15, T29).
6a. **Given** uma linha pendente que o broker devolve como não roteável (sem fila ligada) à frente de outras linhas, **When** o publicador roda, **Then** as linhas seguintes são publicadas e marcadas, a não roteável continua pendente com ERROR e é tentada de novo depois do backoff (`next_attempt_at`), sem esconder as linhas novas; a atividade publicada no Núcleo chega a Inscrições mesmo sem nenhuma fila de inspeção ligada.
7. **Given** o broker indisponível durante a inscrição, **When** o participante solicita, **Then** a inscrição é concluída e os eventos aguardam para publicação.

---

### Edge Cases

- **Idempotência vem primeiro:** repetir uma solicitação já atendida (mesma chave e mesma atividade) devolve a resposta original mesmo que, entre as duas chamadas, a janela tenha encerrado ou a atividade tenha lotado.
- **Ordem geral das recusas** em `POST /api/registrations`: sem token ou token inválido (401) → papel (403) → `Content-Type` (415) → cabeçalho e corpo (400) → as regras de negócio abaixo.
- **Precedência das recusas** para uma solicitação nova e bem formada: atividade desconhecida (404) → atividade paga (422) → janela fechada ou não aberta (422) → inscrição ativa já existente (409) → sem vaga (409). Os dois 409 são distinguidos pelo tipo do problema.
- **Corpo inválido:** JSON malformado, campo desconhecido, `activityId` ausente ou que não seja UUID → 400 `validation`; `Content-Type` diferente de `application/json` → 415.
- **Mesma chave, duas solicitações concorrentes e diferentes** (atividades distintas): uma é atendida e a outra recebe 422 `idempotency-key-reuse`, sem efeito parcial.
- **Solicitação logo após a publicação da atividade:** a réplica pode ainda não ter o evento; o resultado é 404 até o consumo (consistência eventual, ADR-009), e a mesma solicitação funciona depois.
- **Atividade replicada, mas que ainda não está no `activity.updated.v1` mais novo:** a decisão usa a réplica atual; a reserva em si é sempre decidida de forma atômica no serviço (RF04).
- **Falha do consumo de um evento de réplica:** a mensagem é reentregue; se esgotar, vai para a fila de mensagens mortas (ADR-003) e a inscrição já feita não é afetada.
- **Redução de capacidade abaixo da ocupação:** nenhuma inscrição é cancelada; só a capacidade efetiva da réplica fica igual à ocupação, e a pedida continua guardada para a S3 recalcular a efetiva quando liberar vagas (US5, cenário 7).
- **Aumento de capacidade:** só atualiza o limite; a promoção da lista de espera é da S3.
- **Atividade com lista de espera habilitada:** o indicador é replicado, mas não tem efeito na S2: sem vaga, a resposta é 409.
- **Inscrição já feita e atividade depois alterada ou cancelada no Núcleo:** alterações de horário e preço não afetam inscrições existentes; o cancelamento da atividade e seu efeito sobre as inscrições é a S7.
- **Reinício do serviço no meio da publicação de um lote:** nenhum evento é perdido; a entrega repetida é tolerada pelos consumidores (idempotência).
- **Dado pessoal:** nenhum nome, CPF/CNPJ, endereço ou e-mail é recebido, guardado, logado ou publicado; o participante é identificado só pelo `sub` do token. Identificadores (`sub` e ids de domínio) são permitidos (constituição, Princípio VI).
- **Enumeração de recursos:** a diferença entre 403 (sem papel) e 404 (inscrição alheia ou inexistente) segue a FR-012 e a FR-023; não há garantia de tempo de resposta constante (fora do escopo do protótipo, como na S1), e os ids são UUIDs aleatórios.

## Requirements *(mandatory)*

### Functional Requirements

**Solicitação de inscrição (RF05, RF06, RN01)**

- **FR-001**: O sistema MUST permitir que um participante autenticado (`PARTICIPANT`) solicite inscrição em uma atividade informando só o identificador da atividade, e MUST exigir o cabeçalho `Idempotency-Key` (1 a 100 caracteres ASCII imprimíveis sem espaço, 0x21–0x7E); ausente ou malformado → 400 `validation`, sem efeito. O participante nunca vem do cliente: um campo de identidade no corpo (por exemplo `participantId`) é campo desconhecido e resulta em 400, e query e cabeçalhos de identidade são ignorados (FR-023). A chave é obrigatória aqui porque o RF05 a exige, ao contrário das criações do Núcleo, onde ela é opcional.
- **FR-002**: Para uma atividade gratuita publicada, com inscrições abertas e vaga livre, o sistema MUST criar a inscrição já no estado `CONFIRMED` e ocupar uma vaga, tudo em uma única operação atômica; o participante da inscrição é o `sub` do token.
- **FR-003**: O sistema MUST recusar com 422 a solicitação para atividade paga (preço maior que zero), e com 422 a solicitação fora da janela (antes de `registrationOpensAt` ou a partir de `registrationClosesAt`), sem reservar vaga nem criar inscrição. A janela é `[registrationOpensAt, registrationClosesAt)` pelo relógio do servidor, em UTC, sem tolerância. Os tipos de problema são `paid-activity-not-supported`, `registration-not-open` e `registration-closed`.
- **FR-004**: O sistema MUST recusar com 409 a solicitação quando não há vaga livre, sem criar inscrição, inclusive quando a atividade tem `waitlistEnabled` (a lista de espera é a S3). Tipo de problema `activity-full`.
- **FR-005**: O sistema MUST permitir no máximo uma inscrição ativa por participante e atividade; nova solicitação com outra chave, enquanto houver inscrição ativa, é recusada com 409, tipo `already-registered` (distinto do `activity-full` da lotação). A unicidade MUST ser garantida no armazenamento, não só na aplicação.
- **FR-006**: A reserva MUST ser decidida de forma atômica no armazenamento do serviço: a ocupação MUST NOT superar a capacidade, e o número de inscrições que ocupam vaga MUST ser igual à ocupação, inclusive sob solicitações simultâneas (RN01, ADR-007). Uma restrição no armazenamento MUST servir de rede de segurança contra ocupação negativa ou acima da capacidade.
- **FR-007**: Uma solicitação recusada MUST NOT deixar inscrição, ocupação alterada nem evento de domínio.
- **FR-008**: Atividade desconhecida (inexistente, não publicada ou ainda não replicada) → 404. Os três motivos são indistinguíveis de propósito: o serviço não revela se a atividade existe mas ainda não foi publicada ou replicada.

**Idempotência (RF05, T16)**

- **FR-009**: Repetir uma solicitação já atendida (mesmo participante, mesma chave e mesma atividade) MUST devolver 201 com a mesma inscrição (mesmo identificador e mesma atividade, com o estado atual), sem nova inscrição, nova ocupação ou novo evento, e MUST ser decidido antes das demais checagens de estado da atividade (janela, lotação). Isso vale também para repetições simultâneas. Repetir o pedido com a mesma chave é seguro depois de timeout ou de erro 5xx.
- **FR-010**: Mesma chave do mesmo participante com atividade diferente MUST ser recusada com 422, tipo `idempotency-key-reuse`. A chave vale por participante: o mesmo valor usado por outro participante é independente.

**Consulta (RF04, RF05)**

- **FR-011**: O sistema MUST expor a disponibilidade de uma atividade (capacidade efetiva, ocupação e janela de inscrição) a qualquer usuário autenticado com ao menos um dos três papéis, sem dados de participantes; atividade desconhecida → 404. O valor reflete a réplica local e MAY atrasar em relação ao Núcleo logo após uma alteração, no máximo 30 segundos em operação normal (SC-004). No contrato a ocupação é o campo `reserved`.
- **FR-012**: O sistema MUST permitir que o participante consulte uma inscrição própria pelo identificador e liste as próprias inscrições, da mais recente para a mais antiga e sem paginação (o volume por usuário é pequeno); inscrição de outro usuário (qualquer papel) ou inexistente → 404, sem distinguir os casos.
- **FR-013**: A inscrição MUST seguir exclusivamente as transições do PRD §8.1; nesta spec só existe a criação direta em `CONFIRMED`. Qualquer outra transição não é oferecida.

**Réplicas locais e consumo de eventos (ADR-008, ADR-009, T28)**

- **FR-014**: O serviço MUST manter réplica local de cada atividade (capacidade pedida, capacidade efetiva, ocupação, preço, janela de inscrição, `waitlistEnabled` e versão) a partir de `activity.published.v1` e `activity.updated.v1`, sem consultar o Núcleo por HTTP, e de cada vínculo organizador↔organização a partir de `organization.member-added.v1` e `organization.member-removed.v1`.
- **FR-014a**: `activity.published.v1` e `activity.updated.v1` MUST criar a réplica da atividade quando ela ainda não existe e atualizá-la quando existe (upsert), ambos sob a regra de versão da FR-015: o evento mais novo prevalece, qualquer que seja o tipo, e o de versão menor ou igual é descartado.
- **FR-015**: Todo consumidor MUST aplicar um evento de réplica somente se a `aggregateVersion` for maior que a local e descartá-lo sem erro caso contrário; remoções MUST ser guardadas como marcadores com a versão, para um evento antigo não ressuscitar o dado.
- **FR-016**: Todo consumidor MUST ser idempotente: uma mensagem repetida (mesmo `messageId`) MUST NOT produzir efeito duplicado. Campos desconhecidos no evento MUST ser ignorados.
- **FR-016a**: Um evento consumido com payload inválido ou incoerente (campo obrigatório ausente, tipo errado, capacidade menor que 1, janela de inscrição invertida) MUST ser tratado como falha de consumo: retry com os atrasos de 5 s, 30 s e 2 min e, esgotadas as três tentativas, a fila de mensagens mortas (ADR-003); o evento nunca é aplicado parcialmente. O log da falha traz só `messageId`, `type` e o nome da exceção, sem o payload.
- **FR-017**: Ao consumir `activity.updated.v1` com capacidade menor que a ocupação atual, o serviço MUST guardar a capacidade pedida e ajustar a capacidade efetiva para a ocupação (a efetiva é sempre o maior valor entre a pedida e a ocupação, recalculada a cada evento), registrar WARN, publicar `activity.capacity-conflict.v1` (com `aggregateId` igual ao `activityId` e `aggregateVersion` igual à versão do evento `activity.*` do Núcleo que causou o conflito) e NÃO falhar o consumo nem alterar inscrições existentes. Com capacidade maior, MUST apenas atualizar a pedida e a efetiva (a promoção da fila é a S3). Quando a S3 liberar vagas, a efetiva volta a ser recalculada a partir da pedida.
- **FR-018**: A ocupação da réplica MUST ser preservada ao aplicar eventos da atividade: um evento do Núcleo MUST NOT zerar nem reduzir as vagas já ocupadas.

**Eventos de domínio e confiabilidade (ADR-006, ADR-008)**

- **FR-019**: Cada inscrição criada MUST registrar `registration.created.v1` e `registration.confirmed.v1` na mesma transação da reserva (Transactional Outbox); `aggregateId` é o `registrationId` e a `aggregateVersion` cresce a cada mudança de estado da inscrição; `registration.created.v1` MUST ter versão menor que a de `registration.confirmed.v1`. Na S2, `registration.created.v1` traz `status` `CONFIRMED` e versão 1, e `registration.confirmed.v1` traz versão 2. Falha ao gravar a outbox desfaz a reserva e a inscrição (FR-007).
- **FR-020**: O publicador MUST marcar uma linha como publicada somente após a confirmação do broker, manter pendente em nack ou mensagem não roteável e retomar os pendentes após reinício (T15, T29).
- **FR-020a**: Uma linha que o broker devolve como não roteável (mensagem devolvida com `mandatory`, sem fila ligada à chave de roteamento) MUST permanecer pendente (com ERROR), mas MUST NOT impedir a publicação das linhas seguintes, nem mesmo quando houver mais linhas não roteáveis que o tamanho do lote (cada uma só volta ao lote depois de um backoff por linha); nack, timeout e falha de conexão continuam interrompendo o lote. A regra vale para o publicador de Inscrições e para o do Núcleo (código da S1, corrigido nesta spec), de modo que `activity.published.v1` chegue a Inscrições sem depender de uma fila de inspeção ou de um consumidor para `event.published.v1`.
- **FR-021**: Todo evento publicado MUST seguir o envelope do ADR-008 e o payload do PRD §9 (sem dados pessoais além de identificadores), e MUST validar contra o JSON Schema versionado em `contracts/events/`. O repositório MUST conter o schema de cada evento produzido (`registration.created.v1`, `registration.confirmed.v1`, `activity.capacity-conflict.v1`).
- **FR-022**: O contrato HTTP do serviço MUST ser descrito em OpenAPI 3.1 em `contracts/http/`, com erros RFC 9457 e `errors[{field, message}]` em validação, e MUST ser validado nos testes. Os códigos de status de cada operação são os do OpenAPI, que é normativo, assim como os corpos de resposta e os tipos de problema. A versão (`info.version`) segue semver: acréscimo compatível sobe o minor; mudança incompatível sobe o major e exige atualizar os consumidores no mesmo PR.

**Segurança, rastreabilidade e operação (RF01, RN07, RQ06, RQ07, RQ08)**

- **FR-023**: Toda rota (exceto a verificação de saúde) MUST exigir token válido (401) e o serviço MUST validá-lo por conta própria, sem confiar em cabeçalhos de identidade do cliente (ADR-004). O token só é aceito se assinado por uma chave do JWKS do realm `eventhub`, com `iss` igual à URL pública do realm e `exp`/`nbf` válidos (tolerância de relógio padrão da biblioteca); token de outro realm → 401; um `sub` que não seja UUID → 401. A audiência (`aud`) não é verificada (risco aceito, ADR-004). Os papéis vêm de `realm_access.roles` e se somam: quem tem `PARTICIPANT` pode se inscrever, ainda que tenha também outro papel. A autorização de domínio é o papel mais a propriedade do recurso (FR-012). Em `POST /api/registrations` a ordem é: 401, depois 403 (papel), depois 415 e 400, depois as regras de negócio.

  | Operação | Papel exigido | Propriedade | Recusa |
  |---|---|---|---|
  | `GET /actuator/health` | nenhum | | |
  | `POST /api/registrations` | `PARTICIPANT` | a inscrição é do `sub` | 401, 403 |
  | `GET /api/registrations` | qualquer um dos três | só as do `sub` | 401, 403 |
  | `GET /api/registrations/{id}` | qualquer um dos três | só do dono | 401, 403, 404 (alheia ou inexistente) |
  | `GET /api/activities/{id}/availability` | qualquer um dos três | nenhuma (dado público) | 401, 403, 404 |

  Usuário sem papel algum recebe 403 em todas as rotas, exceto a de saúde.

- **FR-024**: O `X-Correlation-Id` MUST ser propagado do pedido HTTP para os logs, para a inscrição e para as mensagens da outbox, e a resposta MUST devolver o valor usado; um valor ausente ou que não seja UUID é substituído por um UUID novo. Logs MUST ser JSON, com `correlationId` e `registrationId` nas operações de inscrição, e MUST NOT conter token, valor de `Idempotency-Key`, corpo de requisição, dado pessoal nem texto livre vindo do cliente (só identificadores validados como UUID e o `type` do evento). Respostas de erro MUST NOT expor pilha, SQL ou nomes de tabela; erro inesperado responde 500 com um problema genérico. Respostas 401, 403 e 422 `idempotency-key-reuse` são registradas em WARN com `correlationId`, `sub` (quando houver), rota e status.
- **FR-025**: O serviço MUST ser dono exclusivo dos próprios dados, com credenciais de banco próprias e sem ler o banco do Núcleo (constituição, Princípio II); suas migrações seguem a regra de migrações da constituição.
- **FR-026**: O serviço MUST expor verificação de saúde sem autenticação, só com `status`, e subir do zero pelo Compose, com os dados de seed do Núcleo e do Keycloak, seguindo o README (T14); segredos só por variáveis de ambiente (T21); valores fictícios com prefixo `dev-` só no `.env.example` (FR-029 da S1). Só `health` fica exposto no actuator, e os demais endpoints ficam desligados.
- **FR-027**: O Gateway MUST rotear as operações do serviço, com a rota de disponibilidade (`/api/activities/*/availability`) declarada antes da rota de atividades do Núcleo, e o Nginx MUST NOT encaminhar `/actuator`.
- **FR-028**: Só o Nginx é público. As portas de PostgreSQL, RabbitMQ, Núcleo e Inscrições, quando publicadas no host para depuração, MUST estar ligadas apenas a loopback (`127.0.0.1`); o Gateway e o `/actuator` ficam só na rede interna do Compose.

### Key Entities *(include if feature involves data)*

- **Inscrição**: liga um participante (identificado só pelo `sub`) a uma atividade; tem estado (nesta spec, só `CONFIRMED`), `correlationId`, versão de agregado e instante de criação. Guarda também a chave de idempotência do pedido que a criou, única por participante, o que permite devolver a mesma inscrição na repetição. No máximo uma inscrição ativa por participante e atividade.
- **Capacidade da atividade (réplica)**: cópia local, por atividade, de capacidade pedida pelo Núcleo, capacidade efetiva (o maior valor entre a pedida e a ocupação), ocupação (`reserved` no contrato), preço, janela de inscrição, `waitlistEnabled` e versão do último evento aplicado. A ocupação é do serviço; o restante vem do Núcleo.
- **Vínculo organizador↔organização (réplica)**: cópia local do vínculo, com versão e marcador de remoção. Nesta spec é mantida (T28), mas ainda não é consultada por nenhuma operação.
- **Mensagem de saída (outbox)**: registro atômico de um evento de domínio a publicar, com envelope, estado da entrega e versão do agregado.
- **Evento processado**: registro dos `messageId` já consumidos, para deduplicar entregas repetidas.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Com a atividade publicada, um participante autenticado se inscreve e vê a inscrição confirmada, usando só a API documentada, em menos de 2 minutos a partir de um token já obtido.
- **SC-002**: Em 100% das execuções de concorrência (incluindo N próximo e N muito acima da capacidade), o número de inscrições confirmadas é igual à capacidade, a ocupação informada coincide com esse número e nunca a supera (T08).
- **SC-003**: Em 100% das repetições da mesma solicitação (sequenciais e simultâneas) existe uma única inscrição, todas as respostas trazem a mesma inscrição e a ocupação sobe em um (T16).
- **SC-004**: Depois que o Núcleo publica ou altera uma atividade, a inscrição passa a respeitar o novo estado em até 30 segundos em operação normal (consistência eventual, ADR-009).
- **SC-005**: Em 100% das reordenações e repetições de eventos testadas, as réplicas terminam no estado do evento mais novo, e a ocupação nunca fica abaixo do número de inscrições que ocupam vaga (T28).
- **SC-006**: 100% das tentativas sem token, com token malformado, expirado ou de outro realm, ou com papel insuficiente (inclusive sem papel algum) são recusadas, tanto pelo Gateway quanto diretamente pelo serviço (T11, T12).
- **SC-007**: 100% dos eventos produzidos em uma execução completa validam contra o schema versionado e não contêm dados pessoais; a busca automatizada de segredos não encontra ocorrência no repositório (histórico completo) nem nos logs de `core`, `gateway` e `registrations`; as imagens ficam fora da busca (risco aceito, ver Assumptions) (T21).
- **SC-008**: Um mesmo `correlationId` permite achar, em uma única busca nos logs e nas mensagens, o caminho do pedido de inscrição até os eventos publicados (RQ06).
- **SC-009**: Depois de parar e reiniciar o publicador, 100% dos eventos pendentes são entregues, e nenhum evento é marcado como publicado sem a confirmação do broker (T15, T29).

## Assumptions

- **Escopo gratuito:** atividade paga é recusada com 422; a cobrança e o estado `PENDING_PAYMENT` são da S4. O estado `CONFIRMED` é o único que a S2 produz, e `expiresAt` e `payment.requested.v1` não existem aqui.
- **Sem lista de espera:** lotação sempre resulta em 409, mesmo com `waitlistEnabled`; `WAITLISTED`, promoção por FIFO e cancelamento são da S3. O ajuste de capacidade para baixo (conflito) é tratado aqui porque o consumo de `activity.updated.v1` é desta spec e não pode falhar (ADR-007); o aumento só atualiza o limite, e a promoção da fila e o resto do T27 ficam na S3.
- **Papéis:** só `PARTICIPANT` se inscreve (PRD §5.1: o `ADMIN` não age como participante; o organizador, nesta spec, não se inscreve). Organizador e `ADMIN` não consultam inscrições de terceiros; a consulta por organizador é da S8 e da S10.
- **Réplica de vínculos:** confirmada na clarificação de 2026-11-02. É consumida nesta spec para cobrir o T28 e porque a S1 já publica `organization.member-added.v1`; nenhuma operação a usa até a S8 (check-in) e a S10 (relatórios).
- **Consistência eventual:** uma atividade só aceita inscrição depois que o evento do Núcleo for consumido (ADR-009). O pedido antes disso recebe 404.
- **Seed:** o serviço não precisa de dados de seed próprios; as atividades e os vínculos chegam pelos eventos do Núcleo. Usuários de seed e Compose seguem o realm e o `.env.example` da S1.
- **Eventos da inscrição:** a criação direta em `CONFIRMED` emite os dois eventos na mesma transação; os valores exatos das versões são definidos no plano, respeitando a ordem da FR-019.
- **Correção no Núcleo:** a FR-020a obriga a mexer no publicador da outbox do Núcleo (S1), que hoje para o lote na primeira linha não roteável. É a única mudança de comportamento do Núcleo nesta spec; o ADR-006 é ajustado no mesmo PR.
- **Riscos aceitos do protótipo** (ambiente local, um único domínio de confiança; PRD §4 deixa fora produção e alta disponibilidade):
  - O `aud` do token não é verificado: um token válido do realm é aceito por qualquer serviço (ADR-004).
  - Há uma credencial única do RabbitMQ para todos os serviços, e o consumidor confia que todo publicador da `core.events` é o Núcleo, sem autenticidade nem integridade por mensagem.
  - O usuário do banco é o dono dele e roda as migrações; não há usuário de migração separado do de execução.
  - O tráfego entre Nginx, Gateway, serviços, broker e banco é HTTP ou TCP sem TLS.
  - Não há limite de taxa nem proteção contra contas descartáveis ou ocupação em massa de vagas, e os tamanhos máximos de corpo e de cabeçalhos são os padrões do servidor.
  - Chaves de idempotência, `processed_events`, outbox e DLQ não expiram nem têm política de retenção ou exclusão (LGPD); guardam só identificadores.
  - Token revogado ou usuário desativado vale até o `exp` do token.
  - O `check-secrets.sh` é o único controle de cadeia de suprimentos; não há varredura de imagens nem de dependências.
  - Não há metas de latência nem de vazão (RQ02 é P2).
  - CORS não se aplica: o navegador usa a mesma origem pelo Nginx (ADR-004).
  - Falha do Gateway ou de Inscrições aparece como 502 ou 503 da infraestrutura, fora do escopo desta spec.
  - O contrato de `organization.member-removed.v1` é do Núcleo e evolui pelo ADR-008, embora nenhum serviço o produza no protótipo.
  - O PRD RF06 manda entrar em `WAITLISTED` quando lotada e `waitlistEnabled`; até a S3 a resposta é 409.
- **Fora do escopo:** cancelamento e fila (S3), pagamento (S4, S5), notificações (S6), cancelamento de atividade (S7), check-in (S8), certificados (S9), relatórios (S10) e interface (S13). Dependências existentes: o Núcleo (S1) publica `activity.*` e `organization.*`, o Keycloak emite os tokens, e o RabbitMQ e o PostgreSQL já estão no Compose.
