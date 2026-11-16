# Feature Specification: Interface web B — jornada do participante (S13)

**Feature Branch**: `feature/008-participant-web-ui`

**Created**: 2026-11-13

**Status**: Draft

**Input**: User description: "S13 — Interface web B: jornada do participante (issue #20). Fatia do Frontend Web (RI01) para o participante: consultar eventos e atividades publicados com a disponibilidade de vagas, inscrever-se em atividade gratuita e acompanhar o estado da inscrição (CONFIRMED, WAITLISTED etc.). Atividade lotada exibe indisponibilidade. Aceite: T34 (teste de ponta a ponta no navegador contra o stack real). Depende de S2 (já entregue). PRD §12.1, matriz §15."

**Rastreabilidade** (PRD §12.1, constituição): RI01 (jornada principal, parte do participante: listar eventos e atividades, inscrever-se, ver o estado) · RF04 (consulta pela interface; as regras são da S2) · RF05 e RF06 (inscrição gratuita e entrada na lista de espera pela interface; as regras são da S2 e da S3) · RN01 e RN07 (lado da interface) · ADR-004, ADR-007 (a reserva é decidida em Inscrições), ADR-010, ADR-012 · Testes: **T34** (aceite); toca T11 e T12 (o backend recusa sem autenticação e com papel errado), que valem como critério de aceite transversal · Prioridade: P1 · Depende de: S2 (#9), entregue; usa também a S3 (#10), entregue, para a lista de espera.

## Clarifications

### Session 2026-11-13

- Q: O que a S13 faz com atividades pagas? → A: lista-as com preço e disponibilidade, mas só oferece a inscrição em atividades gratuitas; a inscrição paga, o link da fatura, a atualização por consulta e o cancelamento são da S14 (T35).
- Q: A lista de espera entra na S13? → A: sim. Atividade gratuita lotada com lista de espera oferece entrar na fila, e a inscrição aparece como `WAITLISTED`; lotada sem lista de espera aparece como indisponível. Sair da fila é cancelamento, que é da S14.
- Q: Como o T34 obtém uma atividade lotada vista por um participante não inscrito nela? → A: um segundo participante fixo no seed do realm, `participant2@eventhub.local` (`sub` = `00000000-0000-4000-8000-000000000005`), no padrão do `organizer2@`; um participante lota a atividade (capacidade 1) e o outro vê a indisponibilidade. O mesmo par prova o isolamento entre participantes (SC-006).
- Q: A programação mostra atividades que já começaram ou terminaram? → A: as próximas e as em andamento aparecem normalmente; as já terminadas (término no passado) ficam numa seção recolhida "Encerradas", sem ação de inscrição. Vale também para eventos cujo término já passou.
- Q: Onde ficam a programação e "Minhas inscrições" na navegação, e quem vê o atalho? → A: a página inicial, para quem está autenticado, é a programação; o cabeçalho ganha o atalho "Minhas inscrições", visível só a quem tem o papel `PARTICIPANT` (mesmo padrão do atalho do organizador).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Consultar eventos, atividades e disponibilidade (Priority: P1)

Uma pessoa autenticada abre a programação, vê os eventos publicados e, em cada evento, as atividades publicadas com horário, preço (gratuita ou valor em reais), vagas livres e janela de inscrição. Uma atividade sem vagas aparece como lotada; uma atividade fora da janela mostra se as inscrições ainda não abriram ou já encerraram.

**Why this priority**: é a primeira metade do T34 e o ponto de entrada de toda a jornada do participante; sem ela, nada mais é alcançável pela interface.

**Independent Test**: com o organizador de seed, publicar um evento com uma atividade gratuita com vagas, uma gratuita lotada e uma paga; entrar como `participant@eventhub.local` e conferir que os três aparecem com horário, preço e disponibilidade corretos, e que a lotada aparece como indisponível.

**Acceptance Scenarios**:

1. **Given** uma pessoa autenticada, **When** abre a programação, **Then** vê os eventos publicados ordenados pelo início, e nenhum evento em rascunho ou cancelado.
2. **Given** um evento publicado, **When** a pessoa o abre, **Then** vê suas atividades publicadas com título, início, término, preço, vagas livres em relação à capacidade e janela de inscrição.
3. **Given** uma atividade com todas as vagas ocupadas e sem lista de espera, **When** é exibida, **Then** aparece como lotada e indisponível para inscrição.
4. **Given** uma atividade cujas inscrições ainda não abriram ou já encerraram, **When** é exibida, **Then** a interface mostra a situação com a data correspondente e não oferece a inscrição.
5. **Given** uma atividade recém-publicada cuja disponibilidade ainda não chegou a Inscrições, **When** é exibida, **Then** aparece com a disponibilidade "em atualização" e opção de recarregar, em vez de erro ou de vagas inventadas.
6. **Given** uma pessoa não autenticada, **When** abre o endereço de um evento da programação, **Then** é levada ao login e volta a esse evento depois de autenticar; na página inicial, vê as boas-vindas e a opção de entrar, e depois de entrar vê a programação.
7. **Given** eventos ou atividades cujo término já passou, **When** a programação é exibida, **Then** eles aparecem apenas na seção recolhida "Encerradas", sem ação de inscrição.

---

### User Story 2 - Inscrever-se em atividade gratuita e ver a confirmação (Priority: P1)

O participante escolhe uma atividade gratuita com vaga e inscrições abertas, confirma a inscrição e vê o estado `CONFIRMED` (apresentado como "Confirmada"). Se a atividade lotou enquanto ele decidia, vê a recusa com o motivo e a disponibilidade atualizada.

**Why this priority**: é a segunda metade do T34 e o fluxo central da S2 visto pela interface.

**Independent Test**: como `participant@eventhub.local`, inscrever-se na atividade gratuita com vagas, ver "Confirmada" e a vaga a menos; tentar de novo e ver que a interface mostra a inscrição existente em vez de criar outra.

**Acceptance Scenarios**:

1. **Given** um participante e uma atividade gratuita com vaga e inscrições abertas, **When** escolhe inscrever-se e confirma, **Then** vê a inscrição como confirmada, e as vagas livres da atividade diminuem em uma.
2. **Given** um participante já inscrito (confirmado ou na fila) em uma atividade, **When** a vê, **Then** a interface mostra o estado da inscrição dele no lugar da ação de inscrever-se.
3. **Given** uma atividade que lotou depois de exibida, sem lista de espera, **When** o participante tenta inscrever-se, **Then** vê que a atividade está lotada, e a disponibilidade exibida é atualizada.
4. **Given** uma falha de rede durante a inscrição, **When** o participante tenta de novo, **Then** no máximo uma inscrição existe ao final, e a interface mostra o estado dela.
5. **Given** uma pessoa autenticada sem o papel `PARTICIPANT` (organizador ou administrador), **When** vê uma atividade, **Then** a interface não oferece a inscrição; se o backend recusar uma tentativa, mostra acesso negado.
6. **Given** uma atividade paga, **When** é exibida, **Then** aparece com o preço e a disponibilidade, sem a ação de inscrição, com a indicação de que a inscrição paga ainda não está disponível pela interface.

---

### User Story 3 - Entrar na lista de espera de atividade gratuita lotada (Priority: P2)

Em uma atividade gratuita lotada com lista de espera habilitada, o participante pode entrar na fila e vê sua inscrição como `WAITLISTED` ("Na lista de espera"). Quando uma vaga é liberada e ele é promovido, a interface passa a mostrá-lo como confirmado na próxima consulta.

**Why this priority**: a lista de espera é P2 no PRD (RF06, S3), mas o backend já existe e o fluxo é o desfecho natural de "inscrever-se em atividade lotada".

**Independent Test**: lotar uma atividade gratuita com lista de espera, entrar na fila como outro participante e ver "Na lista de espera"; liberar a vaga por API (cancelamento) e, ao recarregar, ver "Confirmada".

**Acceptance Scenarios**:

1. **Given** uma atividade gratuita lotada com lista de espera, **When** é exibida, **Then** a ação oferecida é entrar na lista de espera, não "inscrever-se".
2. **Given** essa atividade, **When** o participante entra na lista e confirma, **Then** vê a inscrição como "Na lista de espera".
3. **Given** um participante na fila que foi promovido, **When** abre ou recarrega a tela, **Then** vê a inscrição como confirmada.

---

### User Story 4 - Acompanhar minhas inscrições (Priority: P1)

O participante abre "Minhas inscrições" e vê todas as suas inscrições, da mais recente para a mais antiga, com a atividade, o evento, o horário e o estado de cada uma, em português.

**Why this priority**: "ver o estado" é critério do RI01 e do T34; também é a tela em que a S14 acrescentará pagamento e cancelamento.

**Independent Test**: depois das histórias 2 e 3, abrir "Minhas inscrições" e conferir as inscrições com os estados corretos; entrar como outro participante e não ver nenhuma delas.

**Acceptance Scenarios**:

1. **Given** um participante com inscrições, **When** abre "Minhas inscrições", **Then** vê cada uma com o título da atividade, o evento, o início e o estado, da mais recente para a mais antiga.
2. **Given** um participante sem inscrições, **When** abre a tela, **Then** vê uma mensagem de lista vazia com o caminho para a programação.
3. **Given** inscrições em qualquer estado do PRD §8.1 (inclusive os que só a S14 ou o backend produzem, como cancelada, expirada ou pagamento recusado), **When** exibidas, **Then** cada estado tem um rótulo próprio em português.
4. **Given** uma inscrição cuja atividade não aparece mais na programação (por exemplo, cancelada), **When** exibida, **Then** a inscrição continua listada com o estado e a indicação de que a atividade não está mais disponível.
5. **Given** dois participantes, **When** cada um abre a tela, **Then** vê apenas as próprias inscrições.
6. **Given** uma pessoa autenticada sem o papel `PARTICIPANT`, **When** vê o cabeçalho, **Then** não vê o atalho "Minhas inscrições".

---

### Edge Cases

- Inscrições ou Núcleo fora do ar ou lentos: a tela afetada mostra erro com opção de tentar de novo; a programação continua visível se só a disponibilidade falhar, com a disponibilidade marcada como indisponível no momento.
- Duplo clique em "inscrever-se": a ação fica bloqueada enquanto o pedido está em andamento, e o mesmo pedido repetido não cria outra inscrição.
- A janela de inscrição abre ou fecha enquanto a tela está aberta: a decisão é do backend; a interface mostra a recusa ("ainda não abertas" ou "encerradas") e atualiza a atividade.
- Participante já inscrito tenta de novo por outra aba: a interface mostra que ele já tem inscrição na atividade e exibe o estado atual.
- A disponibilidade exibida é uma leitura que pode estar alguns segundos atrasada: a interface não promete vaga; a decisão final é a resposta da inscrição.
- Atividade cujo evento foi cancelado ou despublicado depois de exibida: a inscrição é recusada pelo backend como atividade inexistente, e a interface mostra que ela não está mais disponível.
- Datas exibidas no fuso horário do navegador.
- Pessoa com os papéis `PARTICIPANT` e `ORGANIZER`: vê a área do organizador e também pode inscrever-se.

## Requirements *(mandatory)*

### Functional Requirements

**Consulta (RF04)**

- **FR-001**: A interface MUST oferecer a pessoas autenticadas uma programação com os eventos publicados, ordenados pelo início, e, por evento, as atividades publicadas, também ordenadas pelo início.
- **FR-001a**: Eventos e atividades cujo término já passou MUST aparecer separados numa seção "Encerradas", recolhida por padrão, sem ação de inscrição; os demais (futuros e em andamento) aparecem na lista principal. A separação usa o término informado pelo Núcleo e o relógio do navegador, apenas para exibição.
- **FR-002**: Cada atividade MUST exibir título, início, término, preço (gratuita quando zero; senão o valor em reais), capacidade, vagas livres e janela de inscrição.
- **FR-003**: A disponibilidade MUST vir de Inscrições e ser composta pela interface com os dados do Núcleo, sem nenhuma chamada entre serviços (RF04, ADR-003).
- **FR-004**: A interface MUST indicar como indisponível uma atividade lotada sem lista de espera e uma atividade fora da janela de inscrição, dizendo o motivo (lotada, ainda não abertas com a data de abertura, ou encerradas).
- **FR-005**: Quando a disponibilidade de uma atividade publicada ainda não existir em Inscrições, a interface MUST mostrá-la como "em atualização", com opção de recarregar, e MUST NOT oferecer a inscrição até obtê-la.
- **FR-006**: A programação MUST exigir login e, depois dele, devolver a pessoa à página que tentou abrir. Para quem está autenticado, a página inicial MUST ser a programação; para quem não está, continua a página de boas-vindas com a opção de entrar.

**Inscrição (RF05, RF06)**

- **FR-007**: A interface MUST oferecer a inscrição apenas a quem tem o papel `PARTICIPANT`, apenas em atividade gratuita, com inscrições abertas, sem inscrição ativa da pessoa nela e com disponibilidade conhecida.
- **FR-008**: Para atividade gratuita com vaga, a ação MUST ser "inscrever-se"; para atividade gratuita lotada com lista de espera, MUST ser "entrar na lista de espera"; ambas pedem confirmação antes de enviar.
- **FR-009**: Cada intenção de inscrição MUST usar uma chave de idempotência própria, reutilizada nas novas tentativas do mesmo pedido, para que falhas de rede ou cliques repetidos resultem em no máximo uma inscrição.
- **FR-010**: Depois da resposta, a interface MUST exibir o estado devolvido (confirmada ou na lista de espera) e atualizar a disponibilidade da atividade.
- **FR-011**: A interface MUST traduzir as recusas do backend em mensagens próprias: atividade lotada, inscrição já existente, inscrições ainda não abertas, inscrições encerradas e atividade não encontrada; nesses casos, MUST recarregar a atividade e o estado da pessoa.
- **FR-012**: Atividades pagas MUST aparecer com preço e disponibilidade, mas sem a ação de inscrição nesta spec; a inscrição paga é da S14.
- **FR-013**: A interface MUST mostrar, em cada atividade exibida, o estado da inscrição ativa da pessoa nela, se houver, no lugar da ação de inscrever-se.

**Minhas inscrições**

- **FR-014**: A interface MUST oferecer "Minhas inscrições", com atalho no cabeçalho visível só a quem tem o papel `PARTICIPANT`, e com todas as inscrições da pessoa autenticada, da mais recente para a mais antiga, cada uma com atividade, evento, início e estado.
- **FR-015**: Todos os estados do PRD §8.1 (`WAITLISTED`, `PENDING_PAYMENT`, `CONFIRMED`, `PAYMENT_REJECTED`, `EXPIRED`, `CANCELLED`) MUST ter rótulo próprio em português, mesmo os que esta spec não produz.
- **FR-016**: Uma inscrição cuja atividade não está mais na programação MUST continuar listada, com o estado e a indicação de que a atividade não está mais disponível.
- **FR-017**: A interface MUST atualizar o estado ao abrir ou recarregar a tela; a atualização automática por consulta periódica é da S14.

**Segurança, erros e contrato**

- **FR-018**: A interface MUST tratar "não autenticado" e "sem permissão" do backend em todas as telas desta spec, com mensagem própria para cada um, sem considerar a checagem da interface suficiente (RN07).
- **FR-019**: A interface MUST NOT exibir nem guardar dados de outros participantes; a disponibilidade mostra só contagens.
- **FR-020**: Toda operação usada pelas telas desta spec MUST constar dos contratos HTTP do repositório (Núcleo e Inscrições) e ser exercitável por chamada direta à API (RI01); as respostas usadas nos testes MUST ser validadas contra esses contratos.
- **FR-021**: O dublê de desenvolvimento, se usado, MUST seguir os contratos e MUST NOT estar ativo na imagem do ambiente integrado; testes contra ele não valem como aceite.
- **FR-022**: O aceite do T34 MUST ser obtido por teste de ponta a ponta no navegador contra o stack real (entrada pública, Gateway, Núcleo, Inscrições e provedor de identidade), sem dublê.
- **FR-023**: A interface MUST NOT conter regra de negócio que decida a reserva; vagas e janela exibidas só orientam, e a decisão é sempre a resposta de Inscrições (ADR-007, ADR-010).

### Key Entities *(include if feature involves data)*

- **Evento publicado**: título, descrição pública, início e término. Dado do Núcleo.
- **Atividade publicada**: pertence a um evento; título, início, término, preço, capacidade, janela de inscrição e indicador de lista de espera. Dado do Núcleo.
- **Disponibilidade**: por atividade, a capacidade efetiva, as vagas ocupadas e a janela de inscrição, lidas da réplica de Inscrições; pode atrasar alguns segundos em relação ao Núcleo.
- **Inscrição**: da pessoa autenticada; identificador, atividade, estado (PRD §8.1) e criação. Dado de Inscrições; a interface a compõe com a atividade e o evento do Núcleo para exibir.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: O T34 passa no navegador contra o stack real: o participante de seed consulta a programação, vê a disponibilidade, inscreve-se em uma atividade gratuita e vê "Confirmada", e uma atividade de capacidade 1 lotada pelo segundo participante de seed aparece para ele como indisponível. Passa em 3 execuções seguidas a partir de um ambiente recém-criado.
- **SC-002**: Um participante autenticado, partindo da página inicial, encontra uma atividade gratuita e conclui a inscrição em menos de 1 minuto.
- **SC-003**: Em 20 cliques repetidos ou novas tentativas após falha de rede no mesmo pedido de inscrição, existe exatamente uma inscrição ao final.
- **SC-004**: 100% das operações usadas pelas telas desta spec estão nos contratos e são executáveis por chamada direta à API; 100% das respostas usadas nos testes são válidas segundo os contratos.
- **SC-005**: Para cada recusa listada no FR-011, a interface mostra a mensagem própria, sem dar a inscrição como feita.
- **SC-006**: Nenhuma tela desta spec mostra identificador, nome ou e-mail de outro participante (verificado no teste de ponta a ponta com dois participantes).

## Assumptions

- **Consulta autenticada**: o contrato do Núcleo exige autenticação para listar eventos e atividades publicados; a programação não é anônima. Qualquer um dos três papéis consulta; só `PARTICIPANT` inscreve-se (contrato de Inscrições).
- **Atividades pagas**: listadas sem a ação de inscrição; a S14 habilita a inscrição paga, o link da fatura, a atualização por consulta e o cancelamento (T35). Se o participante já tiver inscrição paga feita pela API, a interface mostra o estado dela normalmente.
- **Cancelar e sair da fila** são da S14; a S13 não oferece cancelamento.
- **Composição de dados**: a lista de inscrições traz só o identificador da atividade; título, horário e evento vêm da programação do Núcleo. Não há operação nova no backend nem mudança de contrato; se o planejamento encontrar falta de operação, ela é tratada como mudança de contrato, com PRD, ADR e matriz no mesmo PR.
- **Atraso da réplica**: a disponibilidade de uma atividade recém-publicada pode faltar por alguns segundos (no máximo 30 s em operação normal, contrato de Inscrições).
- **Usuários de seed** do realm (`participant@`, `participant2@`, `organizer@`, `admin@eventhub.local`) são usados no teste de ponta a ponta, sem credenciais reais. O `participant2@eventhub.local` (`00000000-0000-4000-8000-000000000005`, papel `PARTICIPANT`, com os atributos obrigatórios de perfil fictícios) é acrescentado ao realm por esta spec.
- **Restrições já decididas**: a interface da S12 (login PKCE, cabeçalho, tratamento de erros, componentes HeroUI v3, exportação estática servida pelo Nginx) é reaproveitada; ADR-004, ADR-010 e ADR-012 não são rediscutidos.
- **Documentação**: a S13 não muda comportamento de backend; o PR atualiza a matriz de rastreabilidade (PRD §15) para registrar o T34 coberto e a lista de usuários de seed do PRD §5.2 com o `participant2@`.
