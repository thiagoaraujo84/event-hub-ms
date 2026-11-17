# Feature Specification: Interface web C — pagamento e cancelamento pelo participante (S14)

**Feature Branch**: `feature/010-participant-payment-cancel-ui`

**Created**: 2026-11-14

**Status**: Draft

**Input**: User description: "S14 — Interface web C: pagamento e cancelamento pelo participante (issue #21; RI01; teste T35; depende de S3 e S4). Na interface web, o participante se inscreve em atividade paga: a inscrição aparece como PENDING_PAYMENT com o link da fatura do Asaas, e só passa a CONFIRMED depois do resultado do pagamento (payment.approved via Saga), sem a UI presumir aprovação. O participante cancela a própria inscrição pela UI (gratuita ou paga, em qualquer estado cancelável, inclusive na lista de espera), vendo o resultado e a liberação da vaga. Reaproveita as telas da S13 ("Minhas inscrições", página do evento)."

**Rastreabilidade** (PRD §12.1, constituição): RI01 (jornada principal, parte do participante: pagamento e cancelamento) · RF05 e RF06 (inscrição paga e lista de espera pela interface; as regras são da S3 e da S4) · RF07 (pagamento pelo Asaas visto pela interface; a Saga é da S4) · RN02 (só confirma após pagamento aprovado), RN04 (cancelamento libera a vaga), RN07 (lado da interface), RN08 (prazo exibido) · ADR-005 (Saga orquestrada por Inscrições), ADR-007, ADR-010, ADR-012 · Testes: **T35** (aceite); toca T11 e T12 (o backend recusa sem autenticação e com papel errado), critério de aceite transversal · Prioridade: P1 · Depende de: S3 (#10) e S4 (#11), entregues; S13 (#20), entregue, cujas telas são estendidas.

## Clarifications

### Session 2026-11-14

- Q: No T35 contra o ambiente local, o que acontece quando o participante abre o link da fatura? → A: o stub do Asaas ganha uma página de fatura mínima no endereço do link (valor, vencimento e botão "Pagar"); o teste abre o link em nova aba, paga por essa página, e o stub envia o webhook como hoje. A jornada inteira é feita no navegador.
- Q: No T35, qual inscrição o participante cancela pela interface? → A: uma segunda inscrição paga, cancelada enquanto aguarda pagamento: a interface mostra "Cancelada", a vaga volta a aparecer livre e o link antigo da fatura passa a mostrar fatura inexistente na página do dublê. A inscrição paga já confirmada permanece confirmada.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Inscrever-se em atividade paga e chegar à fatura (Priority: P1)

O participante escolhe uma atividade paga com vaga e inscrições abertas, vê o preço e o aviso de que a vaga fica reservada até um prazo, confirma a inscrição e vê o estado "Aguardando pagamento" com o prazo da reserva. Assim que a cobrança é gerada, a interface mostra o link da fatura, que abre a página de pagamento do provedor. Enquanto a cobrança está sendo gerada, a interface diz isso, em vez de mostrar link vazio ou erro.

**Why this priority**: é a primeira metade do T35 e o único caminho pela interface para a inscrição paga, parte P1 do RI01.

**Independent Test**: como `participant@eventhub.local`, inscrever-se numa atividade paga com vagas, ver "Aguardando pagamento" com o prazo e, em poucos segundos, o link da fatura; conferir que a vaga da atividade aparece ocupada.

**Acceptance Scenarios**:

1. **Given** um participante e uma atividade paga com vaga e inscrições abertas, **When** a vê, **Then** a ação oferecida é inscrever-se, com o preço em reais.
2. **Given** essa atividade, **When** o participante escolhe inscrever-se, **Then** a confirmação mostra o preço e avisa que a vaga fica reservada por tempo limitado e só é confirmada após o pagamento.
3. **Given** a inscrição enviada, **When** a resposta chega, **Then** a interface mostra "Aguardando pagamento" com o prazo da reserva, e as vagas livres diminuem em uma.
4. **Given** uma inscrição aguardando pagamento cuja cobrança ainda não foi gerada, **When** exibida, **Then** a interface mostra "gerando cobrança" e passa a mostrar o link da fatura sozinha, sem o participante recarregar, assim que ele existir.
5. **Given** o link da fatura exibido, **When** o participante o abre, **Then** a página de pagamento do provedor abre em nova aba, e a tela da inscrição continua aberta.
6. **Given** uma atividade paga lotada com lista de espera, **When** o participante entra na fila, **Then** vê "Na lista de espera", sem cobrança; se for promovido, passa a ver "Aguardando pagamento" com prazo e link, como no cenário 3.

---

### User Story 2 - Ver a confirmação só depois do resultado do pagamento (Priority: P1)

Com a inscrição aguardando pagamento, o participante paga a fatura no provedor e volta à interface. A inscrição continua "Aguardando pagamento" até o resultado chegar ao sistema; quando chega, a interface passa a mostrar "Confirmada" sozinha. A interface nunca dá a inscrição como confirmada por conta própria, nem por o participante ter clicado no link. Se o resultado for recusa ou se o prazo passar, mostra o desfecho correspondente.

**Why this priority**: é a segunda metade do T35 e o ponto em que uma interface ingênua erraria (RN02): confirmar sem o resultado do pagamento.

**Independent Test**: com uma inscrição paga aguardando pagamento e a tela aberta, abrir o link da fatura, pagar pela página de fatura do provedor (no ambiente de teste, a do dublê) e ver, na aba da interface, sem recarregar, o estado mudar para "Confirmada"; antes da aprovação, ver que ele não muda, mesmo depois de abrir o link.

**Acceptance Scenarios**:

1. **Given** uma inscrição aguardando pagamento, **When** o participante abre o link da fatura e volta sem pagar, **Then** o estado continua "Aguardando pagamento".
2. **Given** uma inscrição aguardando pagamento com a tela aberta, **When** o pagamento é aprovado, **Then** a interface mostra "Confirmada" em até 30 segundos, sem recarregar a página, e deixa de mostrar o prazo.
3. **Given** uma inscrição que passou a confirmada, **When** exibida, **Then** a interface continua mostrando o link da fatura como comprovante, se existir.
4. **Given** uma inscrição aguardando pagamento cujo prazo passou ou cujo pagamento foi recusado, **When** o sistema registra o desfecho, **Then** a interface mostra "Expirada" ou "Pagamento recusado", sem link de pagamento e sem ação de cancelar, e a vaga volta a aparecer livre.
5. **Given** o participante saiu da tela e voltou depois do resultado, **When** abre "Minhas inscrições" ou a página do evento, **Then** vê o estado atual.

---

### User Story 3 - Cancelar a própria inscrição (Priority: P1)

O participante cancela uma inscrição sua que esteja confirmada, aguardando pagamento ou na lista de espera, a partir de "Minhas inscrições" ou da página do evento. Antes de cancelar, vê o que acontece: a vaga é liberada (ou ele sai da fila) e, em atividade paga já paga, não há estorno pelo sistema. Depois, vê a inscrição como "Cancelada" e a vaga de volta à disponibilidade.

**Why this priority**: o cancelamento pela interface é critério do T35 e do RI01 (P1); sair da fila foi adiado da S13 para cá.

**Independent Test**: como participante, cancelar uma inscrição gratuita confirmada, uma paga aguardando pagamento e uma na lista de espera; ver cada uma como "Cancelada" e a disponibilidade da atividade atualizada; tentar cancelar depois do início da atividade e ver a recusa.

**Acceptance Scenarios**:

1. **Given** uma inscrição própria confirmada, aguardando pagamento ou na lista de espera, numa atividade que ainda não começou, **When** exibida, **Then** a interface oferece cancelar.
2. **Given** a ação de cancelar, **When** o participante a escolhe, **Then** vê uma confirmação que diz o efeito: liberar a vaga, ou sair da lista de espera; numa inscrição paga confirmada, avisa também que não há estorno pelo sistema; numa inscrição aguardando pagamento, avisa que a cobrança deixa de valer.
3. **Given** a confirmação aceita, **When** a resposta chega, **Then** a inscrição aparece como "Cancelada", sem ação de cancelar nem link de pagamento, e a disponibilidade da atividade é atualizada.
4. **Given** uma inscrição paga cancelada enquanto aguardava pagamento, **When** o participante reabre o link antigo da fatura, **Then** o provedor mostra que a fatura não existe mais (no ambiente de teste, a página do dublê, FR-021a), em até 30 segundos depois do cancelamento.
5. **Given** uma atividade que já começou, **When** a inscrição é exibida, **Then** a interface não oferece cancelar; se o backend recusar uma tentativa feita perto do início, mostra que o cancelamento não é mais possível porque a atividade começou.
6. **Given** uma inscrição já cancelada noutra aba, **When** o participante tenta cancelar de novo, **Then** a interface mostra "Cancelada", sem erro.
7. **Given** uma inscrição em estado terminal (cancelada, expirada ou com pagamento recusado), **When** exibida, **Then** não há ação de cancelar.
8. **Given** um participante que cancelou, **When** volta à atividade e ela tem vaga e inscrições abertas, **Then** pode inscrever-se de novo.

---

### User Story 4 - Ver a liberação da vaga e a promoção da fila (Priority: P2)

Depois de um cancelamento, quem está na lista de espera daquela atividade é promovido. O participante promovido, ao abrir ou manter aberta a tela, vê a nova situação: confirmada em atividade gratuita, ou aguardando pagamento com prazo e link em atividade paga.

**Why this priority**: a promoção é decidida pelo backend (S3, S4) e só precisa aparecer corretamente; o valor visível do cancelamento para os demais.

**Independent Test**: lotar uma atividade paga de capacidade 1 com `participant2@`, colocar `participant@` na fila, cancelar como `participant2@` e ver, como `participant@`, a inscrição passar a "Aguardando pagamento" com prazo e link.

**Acceptance Scenarios**:

1. **Given** um participante na fila com a tela aberta, **When** é promovido, **Then** a interface mostra o novo estado sozinha, em até 30 segundos.
2. **Given** um participante promovido numa atividade paga, **When** vê a inscrição, **Then** vê o prazo e, quando gerado, o link da fatura, como na história 1.

---

### Edge Cases

- Cobrança demorando a ser gerada (provedor lento ou fora): a interface continua mostrando "gerando cobrança" com o prazo da reserva; não mostra erro enquanto a inscrição estiver aguardando pagamento, e mostra o desfecho quando ele vier.
- Pagamentos fora do ar: a inscrição e o estado continuam visíveis; só o link aparece como indisponível no momento, com opção de tentar de novo.
- Duplo clique em "cancelar" ou em "inscrever-se": a ação fica bloqueada enquanto o pedido está em andamento; cancelar de novo é inofensivo, e a inscrição usa a mesma chave por intenção da S13.
- Cancelamento e aprovação do pagamento ao mesmo tempo: a interface mostra o estado que o backend devolver; se o cancelamento vencer, mostra "Cancelada" (o pagamento tardio é tratado fora da interface, PRD §8.4 item 9).
- Prazo da reserva passando com a tela aberta: a interface não decide a expiração; ao ver o prazo vencido, continua consultando e mostra "Expirada" quando o backend registrar.
- Várias inscrições aguardando pagamento ao mesmo tempo: cada uma mostra seu prazo e seu link.
- Consulta automática: só enquanto houver na tela inscrição aguardando pagamento ou na fila, e para quando a pessoa sai da tela; erros passageiros na consulta não apagam o estado já exibido.
- Datas e prazos exibidos no fuso horário do navegador.

## Requirements *(mandatory)*

### Functional Requirements

**Inscrição paga (RF05, RF07)**

- **FR-001**: A interface MUST oferecer a inscrição em atividade paga nas mesmas condições da gratuita (papel `PARTICIPANT`, inscrições abertas, sem inscrição ativa da pessoa e com disponibilidade conhecida): "inscrever-se" com vaga, "entrar na lista de espera" se lotada com fila.
- **FR-002**: A confirmação da inscrição paga MUST mostrar o preço em reais e avisar que a vaga é reservada por tempo limitado e só é confirmada após o pagamento aprovado.
- **FR-003**: A inscrição paga MUST reutilizar a chave de idempotência por intenção da S13, com as mesmas mensagens de recusa.
- **FR-004**: Uma inscrição aguardando pagamento MUST exibir o prazo da reserva devolvido pelo backend e, quando existir, o link da fatura, que abre em nova aba.
- **FR-005**: Enquanto a cobrança não tiver link, a interface MUST mostrar que a cobrança está sendo gerada, e não erro nem link vazio.
- **FR-006**: O link da fatura MUST vir de Pagamentos, pela consulta do pagamento da própria inscrição; a interface MUST NOT montar nem guardar links de pagamento.
- **FR-007**: Uma inscrição confirmada que teve pagamento MUST continuar mostrando o link da fatura como comprovante, se Pagamentos o devolver.

**Confirmação pelo resultado (RN02)**

- **FR-008**: A interface MUST mostrar "Confirmada" apenas quando Inscrições devolver o estado `CONFIRMED`; abrir o link, voltar do provedor ou o prazo não alteram o estado exibido.
- **FR-009**: Enquanto a tela exibir inscrição aguardando pagamento ou na lista de espera, a interface MUST consultar o estado periodicamente e mostrar a mudança em até 30 segundos depois de ela ocorrer no backend, sem recarregar a página; a consulta MUST parar quando não houver mais inscrição nesses estados ou a pessoa sair da tela.
- **FR-010**: Os desfechos `PAYMENT_REJECTED` e `EXPIRED` MUST aparecer com seus rótulos, sem link de pagamento e sem ação de cancelar, e a disponibilidade da atividade MUST ser atualizada.

**Cancelamento (RN04)**

- **FR-011**: A interface MUST oferecer cancelar em inscrições próprias `CONFIRMED`, `PENDING_PAYMENT` e `WAITLISTED` cuja atividade ainda não começou, em "Minhas inscrições" e na página do evento; MUST NOT oferecê-lo em estados terminais nem depois do início.
- **FR-012**: O cancelamento MUST pedir confirmação que descreve o efeito: libera a vaga (confirmada ou aguardando pagamento), sai da fila (lista de espera); para inscrição paga confirmada, que não há estorno pelo sistema; para inscrição aguardando pagamento, que a cobrança deixa de valer.
- **FR-013**: Depois do cancelamento, a interface MUST mostrar o estado devolvido e atualizar a disponibilidade da atividade; repetir o cancelamento de inscrição já cancelada MUST resultar em "Cancelada", sem erro.
- **FR-014**: A interface MUST traduzir as recusas do cancelamento: atividade já começou e inscrição não encontrada; nesses casos, MUST recarregar o estado da inscrição.
- **FR-015**: Depois de cancelar, a pessoa MUST poder inscrever-se de novo na mesma atividade pela interface, se houver vaga e a janela estiver aberta.

**Segurança, erros e contrato**

- **FR-016**: A interface MUST tratar "não autenticado" e "sem permissão" de Inscrições e de Pagamentos em todas as telas desta spec, sem considerar a checagem da interface suficiente (RN07).
- **FR-017**: Uma falha de Pagamentos MUST afetar só o link: a inscrição e o estado continuam visíveis, com o link marcado como indisponível no momento e opção de tentar de novo.
- **FR-018**: A interface MUST NOT exibir dados de pagamento ou de inscrição de outros participantes.
- **FR-019**: Toda operação usada pelas telas desta spec MUST constar dos contratos HTTP do repositório (Núcleo, Inscrições e Pagamentos) e ser exercitável por chamada direta à API (RI01); as respostas usadas nos testes MUST ser validadas contra esses contratos.
- **FR-020**: O dublê de desenvolvimento, se estendido, MUST seguir os contratos e MUST NOT estar ativo na imagem do ambiente integrado; testes contra ele não valem como aceite.
- **FR-021**: O aceite do T35 MUST ser obtido por teste de ponta a ponta no navegador contra o stack real (entrada pública, Gateway, Núcleo, Inscrições, Pagamentos e provedor de identidade), com o dublê do provedor de pagamento do ambiente de testes. O pagamento MUST ser feito no navegador: o teste abre o link da fatura em nova aba e paga pela página de fatura do dublê, que dispara o mesmo aviso de pagamento que o provedor real envia.
- **FR-021a**: O dublê do provedor MUST servir, no endereço do link da fatura que ele gera, uma página mínima com o valor, o vencimento e a ação de pagar; para cobrança desconhecida ou já removida, MUST mostrar que a fatura não existe. Essa página é infraestrutura de teste, não contrato público, e não existe no provedor real com esse formato.
- **FR-022**: A interface MUST NOT conter regra que decida confirmação, expiração ou cancelamento; prazo, vagas e o início da atividade exibidos só orientam, e a decisão é sempre a resposta do backend (ADR-005, ADR-007, ADR-010).

### Key Entities *(include if feature involves data)*

- **Inscrição**: da pessoa autenticada; identificador, atividade, estado (PRD §8.1), criação e, só aguardando pagamento, o prazo da reserva. Dado de Inscrições.
- **Pagamento da inscrição**: estado da cobrança (PRD §8.2), valor, prazo e link da fatura (presente só com a cobrança gerada ou aprovada). Dado de Pagamentos, lido por inscrição, só pelo dono.
- **Atividade publicada e disponibilidade**: como na S13; o início da atividade orienta a oferta do cancelamento.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: O T35 passa no navegador contra o stack real: o participante de seed inscreve-se numa atividade paga, vê "Aguardando pagamento" e o link da fatura, abre a fatura em nova aba e vê o estado inalterado antes de pagar, paga pela página de fatura do dublê do provedor e vê "Confirmada" na aba da interface sem recarregar a página, e, numa segunda atividade paga, inscreve-se e cancela pela interface enquanto aguarda pagamento, vendo "Cancelada", a vaga liberada e, ao reabrir o link antigo, a fatura como inexistente; a inscrição confirmada continua confirmada. Passa em 3 execuções seguidas a partir de um ambiente recém-criado.
- **SC-002**: Em 100% das execuções do T35, a interface não mostra "Confirmada" antes de o backend registrar a aprovação.
- **SC-003**: Depois de uma mudança de estado no backend (aprovação, promoção, expiração), a tela aberta a mostra em até 30 segundos em 100% das execuções dos testes de ponta a ponta.
- **SC-004**: Um participante, partindo da página do evento, conclui a inscrição paga e chega à página de pagamento do provedor em menos de 1 minuto; cancela uma inscrição a partir de "Minhas inscrições" em menos de 30 segundos.
- **SC-005**: 100% das operações usadas pelas telas desta spec estão nos contratos e são executáveis por chamada direta à API; 100% das respostas usadas nos testes são válidas segundo os contratos.
- **SC-006**: Para cada recusa listada no FR-014 e para a falha de Pagamentos (FR-017), a interface mostra a mensagem própria, sem dar o cancelamento como feito e sem esconder a inscrição.

## Assumptions

- **Backend pronto**: inscrição paga, cancelamento (inclusive de `PENDING_PAYMENT` e `WAITLISTED`), consulta do pagamento com o link e promoção existem desde a S3 e a S4; esta spec não muda backend nem contratos. Se o planejamento encontrar falta de operação, ela é tratada como mudança de contrato, com PRD, ADR e matriz no mesmo PR.
- **Desfechos negativos**: `PAYMENT_REJECTED` e `EXPIRED` são produzidos pela S5, já em `develop` (PR #35); a interface só os exibe, com os rótulos já criados na S13. O T35 não depende deles; os cenários da história 2 sobre recusa e expiração são verificados com o dublê de desenvolvimento nos testes de componente e, no stack real, pelos roteiros da S5.
- **Atualização automática**: consulta periódica (sem canal de envio do servidor), com intervalo de poucos segundos, só nas telas com inscrição aguardando pagamento ou na fila. Atualização por envio do servidor está fora de escopo.
- **Página de pagamento**: é do provedor (Asaas Sandbox na demonstração; nos testes e no Compose local, a página mínima do dublê, FR-021a); a interface só a abre. Retorno automático do provedor para a interface está fora de escopo.
- **Estorno**: fora do sistema (PRD §4); a interface só avisa.
- **Usuários de seed**: `participant@` e `participant2@eventhub.local` da S13, sem credenciais reais.
- **Restrições já decididas**: telas, cabeçalho, chave por intenção, tratamento de erros e componentes da S12 e da S13 são reaproveitados; ADR-004, ADR-005, ADR-010 e ADR-012 não são rediscutidos.
- **Documentação**: a S14 não muda comportamento de backend; o PR atualiza a matriz de rastreabilidade (PRD §15) para registrar o T35 coberto.
