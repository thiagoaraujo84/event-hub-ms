# Feature Specification: Inscrição paga: cobrança e confirmação (S4)

**Feature Branch**: `feature/005-paid-registration`

**Created**: 2026-11-04

**Status**: Draft

**Input**: User description: "S4 — Inscrição paga: cobrança e confirmação"

**Rastreabilidade** (PRD §12.1, constituição): RF07 (cobrança, aprovação e cancelamento da cobrança; recusa, expiração, provedor fora e pagamento tardio são da S5) · RF06 (promoção paga da lista de espera, deixada pela S3) · RN02 · RQ04, RQ06, RQ07 (parte transversal) · constituição, Princípios II a VI · ADR-002, ADR-003, ADR-004, ADR-005, ADR-006, ADR-007, ADR-008, ADR-011 · PRD §8.1, §8.2, §8.4 (itens 1 a 6, só o caminho aprovado), §8.5 (item 4) e §16 · Testes: **T03, T04, T05, T26**, e os transversais **T11, T12, T15, T21** quando tocados · Prioridade: P1 · Depende de: S2 (issue #9) e S3 (issue #10, cancelamento e promoção) · Issue: #11. Cria o serviço **Pagamentos** (primeiro código dele), estende **Inscrições** e o **Gateway**, e é a base das specs S5 e S14.

## Clarifications

### Session 2026-11-04

- Q: Uma vaga liberada em atividade paga com fila depois de `registrationClosesAt` (e antes de `startsAt`) promove alguém, se a RN08 impede um `expiresAt` além do fechamento da janela? → A: Não (opção A): ninguém é promovido, a fila continua `WAITLISTED` e a vaga fica livre. É a única exceção ao invariante "fila não vazia implica sem vaga livre" da S3, sem dano porque a janela fechada impede novas inscrições; a exceção fica registrada no ADR-007 e no PRD.

### Session 2026-11-05

- Q: O que Pagamentos faz ao processar um `payment.requested.v1` cujo `expiresAt` já passou (backlog ou retry)? → A: Opção B: com agora ≥ `expiresAt`, não chama o Keycloak nem o provedor; o pagamento fica `PENDING_CREATION`, log WARN `charge_skipped_expired`, a mensagem é confirmada (sem retry nem DLQ) e a S5 resolve pela expiração.
- Q: Ao receber o webhook de pagamento confirmado ou recebido, Pagamentos aprova só pelo conteúdo do webhook ou confere a cobrança no provedor antes? → A: Opção B: antes de aprovar, consulta a cobrança no provedor e só aprova se o estado for confirmado ou recebido e o valor for igual ao do pagamento; caso contrário, 200 sem efeito e WARN; provedor inacessível ou com erro, resposta diferente de 200 para o provedor reenviar.
- Q: A credencial única do RabbitMQ (uma mensagem `payment.approved.v1` forjada confirmaria inscrição sem pagamento) fica como risco aceito ou é corrigida na S4? → A: Opção B: corrigida na S4, com um usuário do broker por serviço (Núcleo, Inscrições, Pagamentos), cada um com escrita só na própria exchange e leitura só nas próprias filas.
- Q: A consulta do pagamento traz o link da fatura depois de `APPROVED` ou de `CANCELLED`, ou só em `CHARGE_CREATED`? → A: Opção B: em `CHARGE_CREATED` e `APPROVED` (vira o comprovante); ausente em `PENDING_CREATION` e `CANCELLED` (a cobrança foi removida no provedor).

### Session 2026-11-06

- Q: Webhook com token válido e corpo ilegível (não é JSON, ou sem `id`, tipo do evento ou, nos tipos tratados, identificador da cobrança): 200 e descarta, ou erro para o provedor guardar o evento? → A: Opção B: 400 (`validation`), nada persistido, WARN `webhook_malformed` sem o corpo; o provedor reenvia e, após 15 falhas seguidas, pausa a fila, que guarda os eventos por até 14 dias e é reativada depois da correção.

### Session 2026-11-11

- Q: Uma promoção paga perto de `registrationClosesAt` acontece mesmo com pouquíssimo tempo para pagar? → A: Opção A: sim, a regra fica `agora < registrationClosesAt`, sem prazo mínimo; o risco (prazo curto demais para a cobrança ser criada, vaga presa até a S5 e sem nova promoção depois do fechamento) é aceito e registrado.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Participante se inscreve em atividade paga e a vaga fica reservada até o pagamento (Priority: P1)

Um participante solicita inscrição em uma atividade paga com vaga. A vaga é reservada na mesma operação, a inscrição nasce `PENDING_PAYMENT` com um prazo (`expiresAt`) e o sistema pede a cobrança ao serviço Pagamentos pelo evento `payment.requested.v1`. A inscrição **não** é confirmada nesse momento.

**Why this priority**: é o início do fluxo pago ponta a ponta, item P1 que nunca é cortado (PRD §12); sem a reserva com prazo, a vaga fica presa ou se perde enquanto o participante paga (RN02).

**Independent Test**: com uma atividade paga aberta e com vaga, solicitar a inscrição e ver a resposta 201 com `PENDING_PAYMENT` e `expiresAt`, a ocupação aumentada em um e as mensagens `registration.created.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` na fila de inspeção.

**Acceptance Scenarios**:

1. **Given** uma atividade paga, conhecida, com a janela aberta e com vaga, **When** o participante solicita a inscrição, **Then** a resposta é 201 com a inscrição no estado `PENDING_PAYMENT` e o prazo `expiresAt`, e a ocupação aumenta em um na mesma operação.
2. **Given** a mesma situação, **When** a inscrição é criada, **Then** `registration.created.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` (com o valor e o prazo) ficam registrados na mesma operação, e nenhum `registration.confirmed.v1` é registrado.
3. **Given** um `REGISTRATION_TTL` de 15 minutos e uma atividade cuja janela fecha em 1 hora, **When** a inscrição é criada, **Then** `expiresAt` é o instante da criação mais 15 minutos; **Given** uma janela que fecha em 5 minutos, **Then** `expiresAt` é o fechamento da janela (RN08).
4. **Given** uma atividade paga lotada sem lista de espera, **When** o participante solicita a inscrição, **Then** a recusa é 409 `activity-full`, como na gratuita, sem inscrição, ocupação alterada nem evento.
5. **Given** uma solicitação já atendida, **When** o participante a repete com a mesma `Idempotency-Key`, **Then** recebe 201 com a mesma inscrição no estado atual (que pode já ser `CONFIRMED`), sem nova reserva nem novo evento (T16 preservado).
6. **Given** um participante com inscrição `PENDING_PAYMENT` na atividade, **When** solicita outra com chave diferente, **Then** a recusa é 409 `already-registered`.

---

### User Story 2 - Pagamentos cria a cobrança e o participante obtém o link para pagar (Priority: P1)

Pagamentos consome `payment.requested.v1`, lê os dados de cadastro do participante no Keycloak, garante um cliente no provedor (criado uma única vez por participante e reutilizado) e cria a cobrança com a inscrição como referência externa e o vencimento na data do prazo da reserva. O participante consulta o pagamento da própria inscrição e obtém o link da fatura. Criar a cobrança não confirma nada.

**Why this priority**: T03 e T26; sem a cobrança e o link, o participante não tem como pagar, e o fluxo pago não fecha.

**Independent Test**: com o stub do provedor, criar uma inscrição paga e ver, em Pagamentos, o pagamento com o identificador externo e o link persistidos, a inscrição ainda `PENDING_PAYMENT` (T03); consultar o pagamento como o dono e receber o link; criar uma segunda inscrição paga do mesmo participante e ver que o cliente no provedor foi reutilizado (T26).

**Acceptance Scenarios**:

1. **Given** um `payment.requested.v1` consumido, **When** Pagamentos conclui a criação da cobrança, **Then** o pagamento fica `CHARGE_CREATED` com o identificador externo da cobrança e o link da fatura persistidos, e a inscrição continua `PENDING_PAYMENT` (T03).
2. **Given** a cobrança criada, **When** o provedor a recebe, **Then** ela tem a inscrição como referência externa, o valor do evento, a forma de pagamento escolhida pelo pagador na fatura e o vencimento igual à data de `expiresAt` no fuso `America/Sao_Paulo`.
3. **Given** um participante sem cliente no provedor, **When** a primeira cobrança dele é criada, **Then** o cliente é criado com o participante como referência externa a partir dos dados de cadastro; **Given** um participante que já tem cliente (inclusive criado por uma tentativa anterior que não chegou a registrar o vínculo), **When** outra cobrança é criada, **Then** o cliente existente é reutilizado e nenhum cliente novo é criado (T26).
4. **Given** o mesmo `payment.requested.v1` entregue duas vezes, ou a criação interrompida depois de o provedor criar a cobrança, **When** é processado de novo, **Then** existe uma única cobrança no provedor para a inscrição e um único pagamento em Pagamentos.
5. **Given** o pagamento `CHARGE_CREATED`, **When** o dono da inscrição consulta o pagamento dela, **Then** recebe o estado do pagamento, o valor e o link da fatura; **Given** o pagamento ainda em `PENDING_CREATION`, **Then** recebe a indicação de pagamento em preparação, sem link.
6. **Given** a inscrição de outro participante, ou uma inscrição de que Pagamentos ainda não tem notícia, **When** alguém consulta o pagamento, **Then** a resposta é 404, sem distinguir os casos.

---

### User Story 3 - Pagamento aprovado confirma a inscrição (Priority: P1)

O provedor avisa Pagamentos, pelo webhook autenticado, que a cobrança foi paga. Pagamentos registra a aprovação e publica `payment.approved.v1`. Inscrições consome o resultado e confirma a inscrição, mantendo a vaga já reservada.

**Why this priority**: T04 e RN02 ("só confirma após pagamento aprovado"); é o objetivo 4 do PRD e o fecho da Saga (ADR-005).

**Independent Test**: com o stub, disparar o webhook de pagamento confirmado de uma cobrança criada e ver o pagamento `APPROVED`, `payment.approved.v1` publicado, a inscrição `CONFIRMED`, `registration.confirmed.v1` publicado e a ocupação inalterada (T04).

**Acceptance Scenarios**:

1. **Given** um pagamento `CHARGE_CREATED`, **When** chega um webhook autenticado de pagamento confirmado ou recebido, **Then** o pagamento passa a `APPROVED` e `payment.approved.v1` é registrado na mesma operação, e a resposta ao provedor é 200.
2. **Given** `payment.approved.v1` de uma inscrição `PENDING_PAYMENT` com o prazo ainda não vencido, **When** Inscrições o consome, **Then** a inscrição passa a `CONFIRMED` e `registration.confirmed.v1` é registrado na mesma operação, sem mudar a ocupação.
3. **Given** a mesma mensagem `payment.approved.v1` entregue duas vezes, **When** consumida, **Then** a inscrição é confirmada uma única vez e existe um único `registration.confirmed.v1`.
4. **Given** `payment.approved.v1` de uma inscrição que não está `PENDING_PAYMENT` (já `CONFIRMED`, `CANCELLED`), ou com o prazo já vencido, **When** consumido, **Then** a inscrição não muda, nenhum evento é registrado e o caso fica registrado em log WARN `late_payment_ignored`, com `registrationId` e `paymentId`.
5. **Given** a confirmação concluída, **When** o participante consulta a inscrição, **Then** vê `CONFIRMED`; e a consulta do pagamento mostra `APPROVED`, com o link da fatura (comprovante).

---

### User Story 4 - Webhook seguro: token inválido recusado, repetição sem efeito duplicado (Priority: P1)

O webhook é a única rota sem JWT e é autenticado pelo token configurado no provedor. Um webhook com token ausente ou errado é recusado sem efeito. Um evento repetido, ignorado ou de pagamento já resolvido responde 200 sem efeito, para que o provedor não interrompa a fila de entregas.

**Why this priority**: T05; um webhook forjado confirmaria inscrição sem pagamento, e responder erro a repetições faria o provedor parar de entregar (interrompe a fila após 15 falhas consecutivas).

**Independent Test**: enviar o webhook de aprovação sem token e com token errado e ver 401 sem efeito; reenviar o mesmo evento aprovado e ver 200 sem segundo `payment.approved.v1`; enviar um tipo de evento não tratado e ver 200 sem efeito (T05).

**Acceptance Scenarios**:

1. **Given** um webhook sem o cabeçalho de token ou com token diferente do configurado, **When** chega a Pagamentos (direto ou pelo Gateway), **Then** a resposta é 401, nada é persistido e nenhum evento é registrado.
2. **Given** um evento de webhook já processado (mesmo identificador de evento do provedor), **When** é reenviado, **Then** a resposta é 200 e não há novo efeito nem novo evento.
3. **Given** um evento autenticado de tipo não tratado nesta spec, **When** chega, **Then** a resposta é 200 e nada muda.
4. **Given** um evento autenticado de aprovação de uma cobrança desconhecida, ou de um pagamento que não está `CHARGE_CREATED`, **When** chega, **Then** a resposta é 200 e nada muda (o caso de pagamento já `CANCELLED` é da S5).
5. **Given** dois webhooks simultâneos de aprovação da mesma cobrança, com identificadores de evento diferentes (confirmado e recebido), **When** processados, **Then** o pagamento é aprovado uma única vez e existe um único `payment.approved.v1`.
6. **Given** um webhook autenticado de aprovação de um pagamento `CHARGE_CREATED`, **When** o provedor, consultado, informa a cobrança como não paga, com valor diferente do pagamento ou não encontrada, **Then** a resposta é 200, nada muda e o caso fica em log WARN; **When** o provedor não responde, **Then** a resposta não é 200 e nada é persistido, para que o provedor reenvie.
7. **Given** um webhook com token válido e corpo ilegível (não é JSON, ou sem identificador do evento, tipo do evento ou, nos tipos tratados, identificador da cobrança), **When** chega, **Then** a resposta é 400, nada é persistido e o problema fica registrado em log WARN `webhook_malformed`, sem corpo nem dado pessoal, para que o provedor guarde e reenvie o evento.

---

### User Story 5 - Cancelar inscrição paga libera a vaga e cancela a cobrança (Priority: P1)

O participante cancela uma inscrição `PENDING_PAYMENT` (ou uma paga já `CONFIRMED`) até o início da atividade, pela operação de cancelamento da S3. A vaga é liberada e a fila é promovida na mesma operação, e Pagamentos, ao consumir `registration.cancelled.v1`, cancela o pagamento: aborta a criação da cobrança se ela ainda não ocorreu, ou remove a cobrança no provedor. Cancelar inscrição paga não gera estorno.

**Why this priority**: sem isso, uma inscrição cancelada deixa uma cobrança pagável órfã no provedor; é o consumo de `registration.cancelled.v1` que a S3 atribuiu à S4 (PRD §8.2 e §8.5, item 4).

**Independent Test**: criar uma inscrição paga, esperar a cobrança, cancelar a inscrição e ver a vaga liberada, o pagamento `CANCELLED` e a cobrança removida no stub; repetir cancelando antes de Pagamentos criar a cobrança e ver que o stub nunca recebeu pedido de criação.

**Acceptance Scenarios**:

1. **Given** uma inscrição `PENDING_PAYMENT`, **When** o dono a cancela antes do início da atividade, **Then** ela passa a `CANCELLED`, a vaga é liberada, a fila é promovida na mesma operação (regras da S3) e `registration.cancelled.v1` é registrado.
2. **Given** o pagamento `CHARGE_CREATED`, **When** Pagamentos consome `registration.cancelled.v1`, **Then** a cobrança é removida no provedor e o pagamento passa a `CANCELLED`, sem evento publicado; a consulta do pagamento passa a responder `CANCELLED`, sem link.
3. **Given** o pagamento ainda `PENDING_CREATION`, **When** Pagamentos consome `registration.cancelled.v1`, **Then** o pagamento passa a `CANCELLED` e nenhuma cobrança é criada no provedor, nem depois.
4. **Given** `registration.cancelled.v1` de uma inscrição de que Pagamentos não tem notícia (mensagem fora de ordem), **When** consumido, **Then** Pagamentos registra um pagamento `CANCELLED` para ela, e o `payment.requested.v1` que chegar depois é ignorado, sem cobrança.
5. **Given** uma inscrição paga `CONFIRMED` (pagamento `APPROVED`), **When** o dono a cancela, **Then** a inscrição passa a `CANCELLED` e a vaga é liberada, mas o pagamento continua `APPROVED` e nada é removido no provedor (sem estorno, PRD §4).
6. **Given** `registration.cancelled.v1` entregue duas vezes, ou de um pagamento já `CANCELLED`, **When** consumido, **Then** não há novo efeito e o provedor não recebe nova remoção.

---

### User Story 6 - Lista de espera de atividade paga e promoção para pagamento (Priority: P2)

Uma atividade paga lotada com lista de espera aceita a inscrição em `WAITLISTED`. Quando uma vaga é liberada (cancelamento) ou criada (aumento de capacidade), o primeiro da fila é promovido a `PENDING_PAYMENT`, com novo prazo e nova solicitação de pagamento, na mesma operação que liberou ou criou a vaga.

**Why this priority**: é o ramo pago da promoção que a S3 deixou para a S4 (RF06: "paga → `PENDING_PAYMENT` com novo prazo e nova solicitação de pagamento"); P2 como o resto da lista de espera.

**Independent Test**: lotar uma atividade paga com lista de espera, pôr dois participantes na fila, cancelar uma inscrição e ver o primeiro da fila em `PENDING_PAYMENT` com `expiresAt`, a ocupação igual à capacidade e as mensagens `registration.promoted.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` do promovido.

**Acceptance Scenarios**:

1. **Given** uma atividade paga, aberta, lotada e com lista de espera, **When** um participante solicita a inscrição, **Then** a resposta é 201 com `WAITLISTED`, sem reserva e sem `payment.requested.v1`.
2. **Given** uma atividade paga lotada com fila, **When** uma vaga é liberada por cancelamento, **Then** o primeiro da fila passa a `PENDING_PAYMENT` com `expiresAt` calculado no instante da promoção (mesma regra da criação), ocupando a vaga, na mesma operação.
3. **Given** a mesma promoção, **When** os eventos são inspecionados, **Then** existem `registration.promoted.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` do promovido, com o `correlationId` da operação que liberou a vaga, e **não** existe `registration.confirmed.v1` dele.
4. **Given** uma atividade paga com fila, **When** a capacidade aumenta em N vagas, **Then** os min(N, tamanho da fila) primeiros passam a `PENDING_PAYMENT`, cada um com seu `payment.requested.v1`.
5. **Given** uma atividade cujo preço mudou depois de a fila existir, **When** alguém é promovido, **Then** a promoção segue o preço atual da atividade: gratuita leva a `CONFIRMED` (regra da S3), paga leva a `PENDING_PAYMENT` com o valor atual.
6. **Given** uma atividade paga com fila, **When** uma vaga é liberada depois do fechamento da janela de inscrição e antes do início da atividade, **Then** ninguém é promovido (a promoção paga não teria prazo válido, porque `expiresAt` não pode passar de `registrationClosesAt`, RN08): a fila continua `WAITLISTED`, a vaga fica livre e nenhum evento de promoção é registrado; um aumento de capacidade nesse período também não promove. Uma atividade gratuita continua promovendo nesse período (regra da S3).

---

### User Story 7 - Acesso protegido, dados pessoais fora do sistema, rastreável e com publicação confiável (Priority: P1)

As operações novas exigem token válido e papel adequado (exceto o webhook, autenticado pelo token do provedor). Nome, CPF/CNPJ, endereço e e-mail do participante são lidos do Keycloak só no momento de criar o cliente no provedor e não são guardados, logados nem publicados. Cada passo do fluxo pago pode ser rastreado pelo `correlationId` do pedido original e pelo `registrationId`, e os eventos de Pagamentos saem por outbox própria.

**Why this priority**: RQ06, RQ07 e T26 são P1; o dado de cadastro é pessoal e sensível (LGPD, PRD §14), e o `correlationId` precisa sobreviver ao webhook, que não tem requisição do cliente.

**Independent Test**: percorrer o fluxo pago com um `X-Correlation-Id` e achar o mesmo valor nos logs de Inscrições e de Pagamentos e em todas as mensagens; buscar nome, CPF/CNPJ, endereço e e-mail do participante de seed no banco de Pagamentos, nos logs e nas mensagens e não achar nada (T26); parar o publicador de Pagamentos, aprovar um pagamento, reiniciar e ver `payment.approved.v1` chegar (T15).

**Acceptance Scenarios**:

1. **Given** a consulta do pagamento sem token, com token inválido ou sem o papel `PARTICIPANT`, **When** chega, **Then** é recusada com 401 ou 403, e cabeçalhos de identidade forjados não mudam quem consulta (T11, T12).
2. **Given** um fluxo pago completo iniciado com um `X-Correlation-Id`, **When** os logs e as mensagens são inspecionados, **Then** o mesmo `correlationId` aparece no pedido, em `payment.requested.v1`, nos logs de Pagamentos (inclusive no webhook), em `payment.approved.v1` e em `registration.confirmed.v1`.
3. **Given** o fluxo pago completo, **When** o banco de Pagamentos, os logs de todos os serviços e as mensagens publicadas são inspecionados, **Then** não há nome, CPF/CNPJ, endereço nem e-mail do participante; Pagamentos guarda só o vínculo participante → cliente do provedor (T26).
4. **Given** cada evento novo ou alterado (`payment.requested.v1`, `payment.approved.v1`, `registration.created.v1` com `PENDING_PAYMENT`, `registration.promoted.v1` com `PENDING_PAYMENT`), **When** inspecionado, **Then** traz o envelope do ADR-008, payload só com identificadores e valores, e é válido contra o schema versionado do repositório.
5. **Given** o broker indisponível quando o pagamento é aprovado, **When** o webhook chega, **Then** a aprovação é persistida, a resposta é 200 e `payment.approved.v1` aguarda para publicação (T15, T29).
6. **Given** os segredos do provedor (chave de API e token do webhook) e da service account, **When** o repositório e os logs são inspecionados, **Then** nenhum aparece (T21).

---

### Edge Cases

- **Precedência das recusas** em `POST /api/registrations` (a da S2/S3, sem a recusa de atividade paga): atividade desconhecida (404) → janela fechada ou não aberta (422) → inscrição ativa já existente (409) → sem vaga: entra na lista se `waitlistEnabled`, senão 409. Atividade paga deixa de ser recusada com 422.
- **Prazo já vencido na criação:** `expiresAt = min(agora + REGISTRATION_TTL, registrationClosesAt)`; como a janela aberta exige agora < `registrationClosesAt` e o TTL é positivo, o prazo na criação é sempre futuro. Na promoção paga, o prazo vencido não gera recusa a ninguém: simplesmente não há promoção (FR-013).
- **Promoção paga com prazo muito curto:** sem prazo mínimo (clarificação de 2026-11-11). Uma promoção poucos minutos antes de `registrationClosesAt` gera `expiresAt = registrationClosesAt`; se Pagamentos processar o pedido depois disso, cai em `charge_skipped_expired` e o promovido não recebe link. A vaga fica ocupada até a S5 expirar a inscrição e, com a janela fechada, ninguém mais é promovido (FR-013). Risco aceito.
- **Preço da cobrança:** o valor de `payment.requested.v1` é o preço da atividade (réplica) no instante da criação ou da promoção; uma mudança de preço depois não altera inscrições existentes nem cobranças já pedidas.
- **Aprovação depois do prazo, com a inscrição ainda `PENDING_PAYMENT`:** como o job de expiração é da S5, uma inscrição pode continuar `PENDING_PAYMENT` depois de `expiresAt`. A aprovação recebida a partir de `expiresAt` não confirma (PRD §8.1: "antes de `expiresAt`"): log WARN `late_payment_ignored`, a inscrição fica como está até a S5 expirá-la, e o pagamento continua `APPROVED` em Pagamentos para tratamento manual. A trilha de auditoria é o pagamento `APPROVED` (com o `webhook_event` que o aprovou) cuja inscrição não está `CONFIRMED`; o tratamento manual cruza os dois.
- **Aprovação para inscrição `CANCELLED`:** não confirma (US3, cenário 4). A corrida do lado de Pagamentos (webhook de aprovação depois de `CANCELLED`, PRD §8.2) é da S5; nesta spec, Pagamentos responde 200 e não muda um pagamento `CANCELLED`.
- **Aprovação e cancelamento simultâneos da mesma inscrição:** exatamente um vence. Se o cancelamento vence, a aprovação é tratada como no item acima; se a aprovação vence, a inscrição fica `CONFIRMED` e o cancelamento seguinte a cancela normalmente, sem estorno.
- **Cancelamento antes de `payment.requested.v1` ser consumido:** Pagamentos registra `CANCELLED` e ignora o pedido atrasado (US5, cenário 4); nenhuma cobrança é criada.
- **Cobrança removida no provedor por fora:** o evento de remoção do provedor para pagamento já `CANCELLED` não tem efeito; nos demais estados é ignorado nesta spec (S5).
- **Webhook antes de Pagamentos persistir o identificador externo:** não ocorre em operação normal (o provedor só envia eventos de uma cobrança criada); se ocorrer, a aprovação de cobrança desconhecida responde 200 sem efeito e o provedor não reenvia, risco aceito e registrado em log.
- **Tipos de evento do webhook tratados nesta spec:** só pagamento confirmado e recebido (aprovação). Vencimento, recusa de cartão e remoção são da S5 e, até lá, respondem 200 sem efeito.
- **Dados de cadastro ausentes ou recusados pelo provedor:** o `PROFILE_INCOMPLETE` (pagamento `FAILED`, `payment.rejected.v1` e vaga liberada) é da S5, junto com os demais rejeitados. Nesta spec, a falha segue o retry e a DLQ do consumo de `payment.requested.v1`, e a inscrição continua `PENDING_PAYMENT`. Os usuários de seed têm cadastro completo.
- **Provedor fora ou lento:** retry limitado, `FAILED` e `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`) são da S5 (T17). Nesta spec, a falha segue o retry e a DLQ do consumo, e a criação é segura para repetir porque Pagamentos consulta o provedor por referência externa antes de criar cliente e cobrança (US2, cenários 3 e 4).
- **Pedido de cobrança processado depois do prazo** (backlog ou retry): com agora ≥ `expiresAt`, Pagamentos não cria a cobrança (nunca há cobrança pagável depois do prazo, nem vencimento no passado); o pagamento fica `PENDING_CREATION` e o participante vê "em preparação" até a S5 expirar a inscrição. Com agora < `expiresAt`, a data de `expiresAt` em `America/Sao_Paulo` nunca é anterior a hoje.
- **Keycloak indisponível na leitura do cadastro:** mesmo regime do item anterior; não afeta nenhuma outra operação.
- **Falha de infraestrutura** na criação da inscrição paga, no consumo de `payment.approved.v1`, no cancelamento ou na promoção paga: a operação é desfeita por inteiro (sem efeito parcial nem evento órfão), e nas rotas HTTP a resposta é 500 com o problema genérico da S2; repetir é seguro.
- **Mensagem forjada no broker:** um serviço (ou quem tiver a credencial de um serviço) que tenta publicar `payment.approved.v1` em `payments.events`, ou entregar mensagem direto na fila de outro serviço, é recusado pelo broker (FR-034); só a credencial de Pagamentos publica resultados de pagamento. O vazamento da credencial de Pagamentos ou da de administração continua permitindo forjar, risco aceito.
- **Token do webhook vazado:** um webhook forjado com o token certo não aprova nada, porque a aprovação depende da consulta da cobrança no provedor (FR-023); o efeito máximo de um forjador é gerar consultas e linhas de evento de webhook.
- **Webhook com corpo ilegível:** indica erro de leitura em Pagamentos ou mudança de formato do provedor, e atinge todos os eventos; por isso a resposta é 400 e não 200 (FR-022), para nenhuma aprovação se perder. Depois de 15 falhas seguidas o provedor pausa a fila do webhook: os eventos ficam guardados por até 14 dias e são reenviados em ordem quando a fila é reativada, depois da correção. Uma pausa mais longa que 14 dias perde eventos, risco aceito.
- **Webhook com falha interna em Pagamentos** (por exemplo, banco indisponível ou provedor inacessível na consulta da cobrança): a resposta não é 200, para que o provedor reenvie; nada fica persistido pela metade.

## Requirements *(mandatory)*

### Functional Requirements

**Inscrição paga em Inscrições (RF07, RN02, ADR-005, ADR-007)**

- **FR-001**: O sistema MUST aceitar `POST /api/registrations` para atividade paga (preço maior que zero) com as mesmas regras da gratuita (atividade conhecida, janela aberta, uma inscrição ativa por participante, `Idempotency-Key`); a recusa 422 de atividade paga da S2 MUST deixar de existir.
- **FR-002**: Com vaga livre, a inscrição paga MUST nascer `PENDING_PAYMENT`, reservando a vaga na mesma transação (a ocupação aumenta em um), com `expiresAt = min(agora + REGISTRATION_TTL, registrationClosesAt)`, e responder 201. `REGISTRATION_TTL` MUST ser configurável por ambiente, com padrão de 15 minutos.
- **FR-003**: Na mesma transação, o sistema MUST registrar `registration.created.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` (`registrationId`, `participantId`, `amount` igual ao preço da atividade no instante, `expiresAt`), e MUST NOT registrar `registration.confirmed.v1`.
- **FR-004**: As respostas de inscrição (criação, consulta por id e lista das próprias) MUST trazer `expiresAt` (instante ISO 8601 em UTC, com `Z`) quando a inscrição estiver `PENDING_PAYMENT`. A disponibilidade MUST contar `PENDING_PAYMENT` na ocupação (já era a regra de `reserved` da S2).
- **FR-005**: Sem vaga, a atividade paga MUST seguir as regras da gratuita: `WAITLISTED` com `waitlistEnabled`, 409 `activity-full` sem.
- **FR-006**: Ao consumir `payment.approved.v1` de uma inscrição `PENDING_PAYMENT` cujo `expiresAt` ainda não passou (relógio do servidor, UTC), o sistema MUST mudar a inscrição para `CONFIRMED` e registrar `registration.confirmed.v1` na mesma transação, sem alterar a ocupação.
- **FR-007**: `payment.approved.v1` de uma inscrição em qualquer outro estado, ou a partir do `expiresAt`, MUST NOT mudar a inscrição nem registrar evento, e MUST gerar log WARN `late_payment_ignored` com `registrationId` e `paymentId`. Uma inscrição desconhecida MUST ser tratada como falha de consumo (retry e DLQ), porque `payment.approved.v1` nunca é publicado sem uma inscrição criada antes.
- **FR-008**: O consumo de `payment.approved.v1` MUST ser idempotente (deduplicação por `messageId`, como na S2) e MUST ser seguro contra o cancelamento simultâneo da mesma inscrição: exatamente uma das duas mudanças de estado vence, sem estado contraditório.
- **FR-009**: O cancelamento da S3 MUST valer para `PENDING_PAYMENT` (`PENDING_PAYMENT` → `CANCELLED`, PRD §8.1), com as mesmas regras de dono, prazo (`startsAt`), idempotência e recusas, liberando a vaga e promovendo a fila na mesma transação. O cancelamento de inscrição paga `CONFIRMED` segue a S3 sem mudança e não gera estorno.

**Promoção paga (RF06, deixada pela S3)**

- **FR-010**: A promoção da fila MUST seguir o preço atual da atividade (réplica): gratuita → `CONFIRMED` (regras da S3); paga → `PENDING_PAYMENT`, ocupando a vaga, com `expiresAt` calculado no instante da promoção pela regra da FR-002.
- **FR-011**: Cada promoção paga MUST registrar, na mesma transação, `registration.promoted.v1` (estado `PENDING_PAYMENT`) e `payment.requested.v1` (com o valor atual), e MUST NOT registrar `registration.confirmed.v1`; a confirmação só vem com o pagamento (FR-006). A `aggregateVersion` da inscrição cresce a cada mudança de estado. `payment.requested.v1` não é mudança de estado: leva o `aggregateId` e a `aggregateVersion` do `registration.created.v1` ou `registration.promoted.v1` que o acompanha, e consumidores que projetam por versão MUST NOT usá-lo como estado da inscrição.
- **FR-012**: A promoção paga MUST valer para vaga liberada por cancelamento e para vagas criadas por aumento de capacidade, com as mesmas garantias de FIFO, concorrência e idempotência da S3 (FR-015 a FR-021 da S3).
- **FR-013**: A partir de `registrationClosesAt`, uma atividade paga MUST NOT promover da fila (nem por cancelamento nem por aumento de capacidade), porque o prazo resultante já teria passado (RF06, RN08): as inscrições `WAITLISTED` ficam como estão e a vaga fica livre. É a única exceção ao invariante "fila não vazia implica sem vaga livre" (FR-015 da S3) antes de `startsAt` (a partir do início, a S3 já não promove) e vale só para atividade paga com a janela fechada, em que nenhuma inscrição nova é aceita.

**Pagamentos: cobrança (RF07, ADR-005, PRD §16)**

- **FR-014**: O serviço Pagamentos MUST consumir `payment.requested.v1` e registrar o pagamento no estado `PENDING_CREATION`, com `registrationId`, `participantId`, valor, `expiresAt` e o `correlationId` do evento; uma mensagem repetida MUST NOT criar outro pagamento (um pagamento por inscrição).
- **FR-015**: Para criar a cobrança, Pagamentos MUST ler nome, CPF/CNPJ e endereço do participante no Keycloak, por `participantId`, com service account própria e somente leitura, no momento da criação, e MUST NOT persistir, logar nem publicar esses dados. Só esses campos vão ao provedor, porque são os exigidos para criar o cliente e emitir a cobrança; e-mail e telefone MUST NOT ser enviados.
- **FR-016**: Pagamentos MUST garantir um único cliente no provedor por participante: usa o vínculo guardado; sem vínculo, consulta o provedor pelo participante como referência externa e só cria o cliente se não existir; guarda o vínculo `participantId` → cliente do provedor (T26). O cliente é criado com as notificações do provedor desligadas (`notificationDisabled`), para o provedor não enviar e-mail nem SMS ao participante (notificação é da S6). A referência externa do cliente é o `participantId` (`sub`), pseudônimo e único identificador do participante que sai do sistema.
- **FR-017**: Pagamentos MUST criar a cobrança com a inscrição como referência externa, o valor do pedido, forma de pagamento escolhida pelo pagador na fatura e vencimento igual à data de `expiresAt` no fuso `America/Sao_Paulo`; antes de criar, MUST consultar o provedor pela referência externa e reutilizar a cobrança existente, para que repetições não dupliquem a cobrança. Se agora ≥ `expiresAt` no processamento, Pagamentos MUST NOT ler o Keycloak nem chamar o provedor: o pagamento fica `PENDING_CREATION`, com log WARN `charge_skipped_expired` (`registrationId`), e a mensagem é concluída sem retry nem DLQ (a S5 resolve pela expiração).
- **FR-018**: Concluída a criação, o pagamento MUST passar a `CHARGE_CREATED`, com o identificador externo da cobrança e o link da fatura persistidos. A criação da cobrança MUST NOT mudar a inscrição (T03).
- **FR-019**: Falhas do provedor ou do Keycloak na criação MUST seguir o retry e a DLQ do consumo (padrão da S2), sem estado intermediário inconsistente; esgotar tentativas com `FAILED` e `payment.rejected.v1` é da S5.
- **FR-020**: O participante dono MUST obter o pagamento da própria inscrição em `GET /api/registrations/{id}/payment` (papel `PARTICIPANT`, servido por Pagamentos, autorizado pelo `participantId` do pagamento): estado, valor, `expiresAt` e o link da fatura só em `CHARGE_CREATED` e `APPROVED`; em `PENDING_CREATION`, a resposta indica pagamento em preparação, sem link; em `CANCELLED`, sem link (a cobrança foi removida no provedor ou nunca existiu). Em `CANCELLED` registrado antes do pedido de cobrança (FR-025), a resposta vem também sem `amount` e sem `expiresAt`. O link da fatura só vai ao dono. Inscrição de outro participante ou desconhecida de Pagamentos MUST resultar em 404, sem distinguir os casos; identificador que não é UUID, 400 `validation`. Ordem das recusas: 401, 403 (papel), 400, 404.

**Pagamentos: webhook e aprovação (RF07, ADR-005, PRD §16.2)**

- **FR-021**: `POST /api/webhooks/asaas` MUST ser a única rota sem JWT, autenticada pelo cabeçalho `asaas-access-token` comparado ao token configurado (`ASAAS_WEBHOOK_TOKEN`) byte a byte, sem aparar nem normalizar, em tempo constante; token ausente ou diferente MUST resultar em 401, sem efeito. Só `POST` no caminho exato dispensa o JWT; outro método ou variação do caminho continua exigindo JWT.
- **FR-022**: O webhook MUST deduplicar pelo identificador do evento do provedor e persistir o resultado antes de responder; evento repetido, de tipo não tratado, de cobrança desconhecida ou de pagamento fora de `CHARGE_CREATED` MUST responder 200 sem efeito. Corpo ilegível com token válido (não é JSON, ou sem identificador do evento, tipo do evento ou, nos tipos tratados, identificador da cobrança) MUST responder 400 `validation`, sem persistir nada, com log WARN `webhook_malformed` sem o corpo; o mesmo vale para identificador do evento com mais de 200 caracteres ou tipo com mais de 100. O corpo é lido como JSON seja qual for o `Content-Type`. Campos desconhecidos MUST ser ignorados. A verificação do token MUST vir antes da leitura do corpo (401 antes de 400). Falha interna MUST NOT responder 200.
- **FR-023**: Os eventos do provedor de pagamento confirmado e de pagamento recebido (`PAYMENT_CONFIRMED`, `PAYMENT_RECEIVED`), para um pagamento `CHARGE_CREATED`, MUST disparar a consulta da cobrança no provedor (o pagamento local é achado pelo identificador da cobrança, `payment.id`; a `externalReference` do corpo é ignorada); só se o provedor informar a cobrança como confirmada ou recebida (`CONFIRMED`, `RECEIVED`) e com valor igual ao do pagamento, o sistema MUST levar o pagamento a `APPROVED` e registrar `payment.approved.v1` (`registrationId`, `paymentId`, `amount`) na mesma transação, com o `correlationId` guardado no pagamento. Se o provedor informar outro estado ou outro valor, ou não encontrar a cobrança (404), o webhook MUST responder 200 sem efeito, com log WARN `webhook_not_confirmed` (`registrationId`, estado e valor informados, sem dado pessoal); se a consulta falhar (provedor inacessível, erro 5xx ou tempo esgotado), a resposta MUST NOT ser 200 e nada fica persistido, para o provedor reenviar. O conteúdo do webhook nunca basta para aprovar. Os demais tipos (vencimento, recusa, remoção) são da S5 e, nesta spec, são ignorados com 200, sem consulta ao provedor.
- **FR-024**: `APPROVED` MUST ser definitivo: nenhum webhook posterior o altera. Aprovações simultâneas da mesma cobrança MUST produzir uma única transição e um único `payment.approved.v1`.

**Pagamentos: cancelamento (RF07, PRD §8.2, ADR-005 item 6)**

- **FR-025**: Ao consumir `registration.cancelled.v1`, Pagamentos MUST levar o pagamento a `CANCELLED`: em `PENDING_CREATION`, sem chamar o provedor e sem criar a cobrança depois; em `CHARGE_CREATED`, removendo a cobrança no provedor; para um `registrationId` desconhecido, registrando um pagamento `CANCELLED`, e o `payment.requested.v1` que chegar depois MUST ser ignorado. `CANCELLED` MUST NOT publicar evento.
- **FR-026**: `registration.cancelled.v1` para pagamento `APPROVED` ou já `CANCELLED` MUST NOT ter efeito (sem estorno, PRD §4). O consumo MUST ser idempotente e seguro contra a criação da cobrança em andamento: uma cobrança criada para um pagamento que acabou `CANCELLED` MUST ser removida, nunca deixada pagável.

**Eventos, contratos, segurança e operação (ADR-003, ADR-004, ADR-006, ADR-008, ADR-011, RQ06, RQ07)**

- **FR-034**: Cada serviço que usa o broker (Núcleo, Inscrições, Pagamentos) MUST se conectar com credencial própria, com privilégio mínimo: publicar só na exchange de eventos do próprio serviço e nos recursos do próprio retry, consumir só das próprias filas e nenhuma permissão de administração. Nenhum serviço MUST conseguir publicar em exchange de outro serviço nem entregar mensagem direto na fila de outro serviço (inclusive pela exchange padrão). Uma credencial de administração separada fica só para provisionar o broker e para inspeção local, e MUST NOT ser usada pelos serviços. A tentativa de publicar fora do permitido MUST ser recusada pelo broker.

- **FR-027**: Todo evento novo ou alterado (`payment.requested.v1`, `payment.approved.v1`; `registration.created.v1` e `registration.promoted.v1` com `PENDING_PAYMENT`) MUST seguir o envelope do ADR-008 e o payload do PRD §9, sem dados pessoais além de identificadores, e MUST validar contra JSON Schema versionado em `contracts/events/`, nos testes do produtor e do consumidor. `payment.approved.v1` tem `aggregateId` = `paymentId`: Inscrições acha a inscrição pelo `registrationId` do payload, e o evento não alimenta réplica por versão. Com `PENDING_PAYMENT`, `registration.created.v1` e `registration.promoted.v1` deixam de implicar vaga confirmada: consumidores (hoje nenhum além de Inscrições; Notificações e Relatórios no futuro) MUST decidir pelo `status`.
- **FR-028**: Pagamentos MUST usar Transactional Outbox própria com publisher confirms (ADR-006) e consumo com deduplicação por `messageId`, retry e DLQ, nos mesmos moldes de Inscrições, e MUST ter banco próprio (ADR-002), sem ler o banco de outro serviço.
- **FR-029**: Os contratos HTTP MUST ser descritos em OpenAPI 3.1 com erros RFC 9457 e validados nos testes: o de Inscrições (`PENDING_PAYMENT`, `expiresAt`, fim da recusa de atividade paga) sobe de versão; o de Pagamentos (`contracts/http/payments.openapi.yaml`) nasce com a consulta do pagamento e o webhook.
- **FR-030**: O Gateway MUST rotear `/api/registrations/{id}/payment` para Pagamentos (com precedência sobre `/api/registrations/**`, que continua indo para Inscrições) e `/api/webhooks/asaas` para Pagamentos sem exigir JWT; todas as demais rotas continuam exigindo JWT. Pagamentos MUST validar o JWT por conta própria na consulta do pagamento e não confiar em cabeçalhos de identidade.
- **FR-031**: O `correlationId` MUST ser propagado do pedido HTTP para `payment.requested.v1`, persistido no pagamento e usado no log do webhook, em `payment.approved.v1` e no `registration.confirmed.v1` resultante; na promoção paga, vale o `correlationId` da causa (S3). Logs MUST ser JSON com `correlationId` e `registrationId`, sem token, corpo do webhook, segredo nem dado pessoal; o link da fatura MUST NOT ir para logs nem para eventos. Corpo, mensagem e detalhes de resposta de erro do provedor e do Keycloak MUST NOT ir para logs nem para cabeçalhos de mensagem (retry, DLQ); só o status HTTP e o código de erro do provedor. Cada criação de cobrança, aprovação, confirmação e cancelamento de pagamento MUST gerar uma linha INFO; webhook com token inválido, WARN (sem o token recebido).
- **FR-032**: Credenciais do provedor (`ASAAS_API_KEY`, `ASAAS_WEBHOOK_TOKEN`), da service account e do broker (uma por serviço, FR-034) MUST vir de variáveis de ambiente, nunca versionadas, logadas nem incluídas em imagens; o protótipo MUST NOT chamar o ambiente de produção do provedor: Pagamentos MUST recusar subir com `ASAAS_BASE_URL` no host `api.asaas.com`, ou com `ASAAS_WEBHOOK_TOKEN` vazio ou com menos de 32 caracteres. Testes automatizados MUST usar um stub do provedor (PRD §13), nunca o Sandbox real.
- **FR-033**: A documentação normativa MUST ser atualizada no mesmo PR (constituição I, PRD §15): PRD (fim da recusa de atividade paga na precedência; §8.4 até o item 6; RF06 e §8.1 com a exceção da FR-013), ADR-007 (a exceção da FR-013 ao invariante da fila), ADR-003 (credencial do broker por serviço, FR-034), diagrama C4 (Pagamentos implementado, rotas do Gateway) e matriz de rastreabilidade; e o CLAUDE.md (serviço Pagamentos e o roteiro de smoke da S4).

### Key Entities *(include if feature involves data)*

- **Inscrição** (Inscrições): a da S3, agora também `PENDING_PAYMENT`, com `expiresAt`. `PENDING_PAYMENT` ocupa vaga.
- **Pagamento** (Pagamentos): um por inscrição; guarda `registrationId`, `participantId`, valor, `expiresAt`, estado (`PENDING_CREATION`, `CHARGE_CREATED`, `APPROVED`, `CANCELLED` nesta spec; `REJECTED`, `EXPIRED` e `FAILED` entram na S5), identificador externo da cobrança, link da fatura e `correlationId`.
- **Vínculo de cliente no provedor** (Pagamentos): `participantId` → identificador do cliente no provedor; único por participante; nenhum dado de cadastro.
- **Evento de webhook recebido** (Pagamentos): identificador do evento do provedor, para deduplicação, com o resultado do processamento.
- **Mensagens de saída (outbox)**: em Inscrições, `payment.requested.v1` e os eventos de inscrição com `PENDING_PAYMENT`; em Pagamentos, `payment.approved.v1`.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Em 100% das inscrições pagas, a inscrição só chega a `CONFIRMED` depois de um pagamento aprovado pelo webhook autenticado; criar a cobrança nunca confirma (T03, T04).
- **SC-002**: Em operação normal, o link da fatura fica disponível ao participante em até 30 segundos após a resposta da inscrição, e a inscrição aparece `CONFIRMED` em até 30 segundos após o webhook de aprovação (consistência eventual, ADR-005). Operação normal: contêineres saudáveis, provedor (ou stub) sem falha e filas sem backlog; a medição começa na resposta do `POST` e no envio do webhook.
- **SC-003**: 100% dos webhooks sem token ou com token errado são recusados sem efeito; 100% das repetições do mesmo evento respondem 200 sem novo efeito nem novo evento (T05).
- **SC-004**: Para N inscrições pagas do mesmo participante, existe exatamente um cliente no provedor; para cada inscrição, no máximo uma cobrança, mesmo com mensagens repetidas (T26).
- **SC-005**: A busca de nome, CPF/CNPJ, endereço e e-mail dos participantes de seed no banco de Pagamentos, nos logs de todos os serviços, nas mensagens publicadas e nas filas de retry e DLQ não encontra ocorrência; a busca de segredos também não (T21, T26).
- **SC-009**: Com as credenciais de cada serviço, 100% das tentativas de publicar na exchange de outro serviço ou de entregar direto na fila de outro serviço são recusadas pelo broker, e o fluxo pago completo funciona sem nenhum serviço usar a credencial de administração.
- **SC-006**: Em 100% dos cancelamentos de inscrição paga, nenhuma cobrança fica pagável no provedor depois que Pagamentos consome com sucesso o cancelamento, inclusive quando o cancelamento chega antes do pedido de cobrança.
- **SC-007**: Em execuções concorrentes de inscrições pagas e gratuitas, cancelamentos e aprovações, a ocupação nunca supera a capacidade e coincide com o número de inscrições `PENDING_PAYMENT` mais `CONFIRMED` (T08 estendido); com fila não vazia, não há vaga livre, exceto em atividade paga com a janela fechada (FR-013) e a partir de `startsAt` (S3).
- **SC-008**: Um mesmo `correlationId` permite seguir o fluxo pago do pedido HTTP até a confirmação, passando por Pagamentos e pelo webhook; 100% dos eventos produzidos validam contra o schema versionado; depois de parar e reiniciar o publicador de Pagamentos, 100% dos eventos pendentes são entregues (T15).

## Assumptions

- **Divisão com a S5:** a S4 entrega o caminho aprovado e o cancelamento da cobrança. Recusa (`PAYMENT_REJECTED`), expiração por job (`EXPIRED`, `registration.expired.v1`), provedor fora com esgotamento de tentativas (`FAILED`, `PROVIDER_UNAVAILABLE`), cadastro incompleto (`PROFILE_INCOMPLETE`), pagamento tardio do lado de Pagamentos (`CANCELLED` → `APPROVED`) e a verificação de T17, T22, T23, T31 e T32 são da S5. Até a S5, uma inscrição `PENDING_PAYMENT` sem pagamento continua ocupando a vaga depois de `expiresAt`, risco aceito e temporário.
- **Regra do prazo implementada aqui, verificada na S5:** a S4 já calcula `expiresAt` e o vencimento da cobrança pela RN08, porque a cobrança precisa de vencimento; o teste dedicado T22 é da S5.
- **Stub do provedor:** testes automatizados e o roteiro de smoke usam um stub que simula clientes, cobranças, remoção e dispara webhooks; o Asaas Sandbox real fica para a demonstração, com túnel público (PRD §16.3). Nenhum teste chama o Sandbox.
- **Cadastro no Keycloak:** o realm já tem os atributos obrigatórios (nome, CPF/CNPJ, endereço) e o cliente confidencial de Pagamentos com service account somente leitura; os usuários de seed têm cadastro completo com CPF fictício válido. A validação dos dígitos do CPF/CNPJ é da S11.
- **Valor e moeda:** o valor é o preço da atividade em reais, com duas casas decimais, copiado da réplica no instante da criação ou da promoção.
- **Consulta do pagamento antes de Pagamentos saber da inscrição:** responde 404 (Pagamentos não tem como autorizar uma inscrição que ainda não conhece); a interface trata como "em preparação" e consulta de novo (S14).
- **Sem estorno:** cancelar inscrição paga, confirmada ou não, não devolve valor (PRD §4); o pagamento aprovado continua `APPROVED`.
- **Papéis:** só `PARTICIPANT` consulta o pagamento e só o da própria inscrição; `ORGANIZER` e `ADMIN` recebem 403. Os papéis se somam como na S2 (FR-023 da spec 003): quem tem `PARTICIPANT` consulta, ainda que tenha outro papel.
- **Reuso:** outbox, publicador, consumo com retry e DLQ, deduplicação, segurança, correlação e logs de Pagamentos seguem os de Inscrições; o banco `payments` e as variáveis do provedor e da service account já existem no Compose e no `.env.example`.
- **Riscos aceitos do protótipo:** os da S2 e da S3 se mantêm, exceto a credencial única do broker, que a S4 troca por uma por serviço (FR-034); sem TLS no broker, as credenciais continuam trafegando em claro na rede interna do Compose. Somam-se: a reserva paga não expira até a S5; a promoção paga perto do fechamento da janela pode deixar a vaga sem uso (edge case "Promoção paga com prazo muito curto"); o webhook de cobrança desconhecida responde 200 e não é reenviado; o stub não reproduz todas as respostas do provedor real, então o Sandbox é exercitado só na demonstração; a rota do webhook não tem limite de taxa (tentativas de adivinhar o token só geram WARN); não há lista de IPs do provedor, porque o túnel muda a origem e a aprovação já depende da consulta ao provedor (FR-023); trocar o token do webhook exige reiniciar Pagamentos, e os 401 do intervalo são reenviados pelo provedor; a service account (`view-users`) lê qualquer usuário do realm; `payment` e `webhook_event` não têm política de retenção; remoção de cobrança que esgota as tentativas vai à DLQ e deixa a cobrança pagável até o reprocessamento manual (ERROR no log). O túnel público da demonstração MUST ser HTTPS, porque o token vai em cabeçalho.
- **Compartilhamento com o provedor:** nome, CPF/CNPJ e endereço vão ao Asaas, que atua como operador da cobrança; é tratamento previsto no PRD §14 (LGPD), limitado aos campos da FR-015.
- **Fora do escopo:** tudo o que a primeira linha atribui à S5, notificações (S6), cancelamento de atividade e remoção em massa de cobranças (S7) e interface de pagamento (S14).
