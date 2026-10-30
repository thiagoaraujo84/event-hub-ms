# Feature Specification: Núcleo — eventos e atividades publicáveis (S1)

**Feature Branch**: `feature/002-core-events-activities`

**Created**: 2026-10-29

**Status**: Draft

**Input**: User description: "S1"

**Rastreabilidade** (PRD §12.1, constituição): RF02 (eventos, exceto cancelar evento, que é a S7) · RF03 (programação, exceto cancelar atividade, que é a S7) · RF01 (papéis e autorização) · RN07 · RQ06, RQ07, RQ08 (parte transversal) · ADR-002, ADR-004, ADR-006, ADR-008, ADR-009, ADR-011, ADR-012 · Testes: **T01** (parte do Núcleo), **T11, T12, T14, T15, T21, T29** · Prioridade: P1 · Depende de: nenhuma. É a base das specs S2, S11 e S12.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Organizador cria, edita e publica eventos (Priority: P1)

Um organizador autenticado, membro de uma organização, cria um evento com título, descrição pública e período. O evento nasce não publicado e só é visível aos membros da organização. O organizador pode editá-lo, publicá-lo (passando a aparecer na consulta pública). O cancelamento do evento é da S7.

**Why this priority**: sem evento publicado não há atividade, inscrição nem interface a demonstrar. É a primeira fatia vertical do sistema.

**Independent Test**: com o ambiente no ar, chamar a API como o organizador de seed: criar um evento, ver que ele não aparece na consulta pública, publicá-lo, ver que passa a aparecer, e confirmar que `event.published.v1` chegou à fila.

**Acceptance Scenarios**:

1. **Given** um organizador membro da organização O, **When** cria um evento com título, descrição, início e término válidos, **Then** o evento é criado como não publicado, associado a O, e visível apenas aos membros de O.
2. **Given** um evento não publicado, **When** o organizador o publica, **Then** o evento passa a constar da consulta pública e o evento de domínio `event.published.v1` é publicado.
3. **Given** um evento já publicado, **When** o organizador repete a publicação, **Then** a resposta é a mesma, sem novo evento de domínio.
4. **Given** um evento não publicado ou publicado, **When** o organizador altera título, descrição ou período com dados válidos, **Then** a alteração é persistida e a consulta reflete o novo valor.
5. **Given** um evento com término anterior ao início, **When** o organizador tenta criá-lo ou alterá-lo, **Then** a operação é recusada com o erro indicando o campo.
6. **Given** o escopo desta spec, **When** se busca uma operação de cancelar evento ou atividade, **Then** ela não existe aqui: o cancelamento de evento e de atividade, com a cascata sobre inscrições, é entregue junto na S7.

---

### User Story 2 - Organizador cadastra, altera e publica atividades (Priority: P1)

Dentro de um evento, o organizador cadastra atividades com título, horário, preço (zero = gratuita), capacidade, janela de inscrição e indicação de lista de espera. A atividade nasce não publicada; ao publicá-la (e enquanto o evento estiver publicado), ela fica disponível para as demais specs (inscrição). Alterar uma atividade publicada avisa o restante do sistema.

**Why this priority**: a atividade é a unidade de inscrição, preço e vaga que S2, S4 e S13 consomem.

**Independent Test**: criar uma atividade gratuita e uma paga em um evento publicado, publicá-las, ver `activity.published.v1` com o estado completo, alterar a capacidade e ver `activity.updated.v1`; enviar dados inválidos e ver os erros por campo.

**Acceptance Scenarios**:

1. **Given** um evento da organização do organizador, **When** cadastra uma atividade com dados válidos, **Then** a atividade nasce não publicada e pertence ao evento.
2. **Given** dados com término antes do início, capacidade menor que 1, preço negativo ou janela de inscrição invertida, **When** o organizador tenta salvar, **Then** a operação é recusada com um erro por campo e nada é persistido.
3. **Given** uma atividade não publicada de um evento publicado, **When** o organizador a publica, **Then** ela passa a constar da consulta pública e `activity.published.v1` é publicado com o estado completo da atividade.
4. **Given** uma atividade em evento não publicado, **When** o organizador tenta publicá-la, **Then** a operação é recusada como conflito de estado.
5. **Given** uma atividade publicada, **When** o organizador altera horário, preço, capacidade, janela ou lista de espera, **Then** `activity.updated.v1` é publicado com o estado completo e uma versão de agregado maior que a anterior.
6. **Given** uma atividade fora do período do evento, **When** o organizador tenta salvá-la, **Then** a operação é recusada com erro no campo correspondente.

---

### User Story 3 - Qualquer pessoa consulta eventos e atividades publicados (Priority: P1)

Participantes (e visitantes autenticados) consultam os eventos publicados e as atividades com horário, preço e capacidade. Rascunhos não aparecem (cancelados, quando existirem na S7, também não). A disponibilidade de vagas vem de Inscrições (S2) e não faz parte desta spec.

**Why this priority**: é a metade do Núcleo do T01 e a porta de entrada da jornada do participante (S13).

**Independent Test**: com um evento e atividades publicados e um rascunho, consultar como participante de seed e ver somente os publicados; consultar o rascunho por identificador e receber "não encontrado".

**Acceptance Scenarios**:

1. **Given** eventos publicados e não publicados, **When** um participante lista eventos, **Then** recebe só os publicados.
2. **Given** atividades publicadas de um evento publicado, **When** um participante as consulta, **Then** recebe horário, preço, capacidade, janela de inscrição e indicador de lista de espera, sem nenhum dado de participantes.
3. **Given** um evento ou atividade não publicado, **When** um não membro o consulta por identificador, **Then** a resposta é "não encontrado", sem revelar a existência.
4. **Given** um membro da organização, **When** consulta os eventos e atividades da organização, **Then** vê todos os estados.

---

### User Story 4 - Acesso protegido por autenticação, papel e organização (Priority: P1)

Toda operação, exceto a consulta pública de itens publicados (que ainda exige usuário autenticado), recusa requisições sem token válido, com papel insuficiente ou de organização alheia. A recusa acontece na entrada do sistema e de novo no Núcleo, que não confia em cabeçalhos de identidade enviados pelo cliente.

**Why this priority**: RN07 e RQ07 são P1 e todas as outras specs herdam essa fundação.

**Independent Test**: chamar uma operação protegida sem token, com token inválido ou expirado, como participante e como organizador de outra organização, e conferir 401 ou 403 em cada caso; repetir a chamada ao Núcleo diretamente, contornando a entrada, e obter a mesma recusa.

**Acceptance Scenarios**:

1. **Given** uma requisição sem token ou com token inválido ou expirado, **When** chega a uma operação protegida, **Then** é recusada com 401 (T11).
2. **Given** um usuário com papel `PARTICIPANT`, **When** tenta criar ou alterar evento ou atividade, **Then** é recusado com 403 (T12).
3. **Given** um organizador de outra organização, **When** tenta alterar ou publicar evento ou atividade da organização O, **Then** é recusado e nada muda (T12).
4. **Given** uma requisição com cabeçalhos de identidade forjados e sem token válido, **When** chega diretamente ao Núcleo, **Then** é recusada.
5. **Given** um `ADMIN` que não é membro da organização O, **When** tenta editar eventos de O, **Then** é recusado (o administrador não edita eventos de outras organizações).

---

### User Story 5 - Administrador gerencia organizações e vínculos (Priority: P1)

O administrador cria organizações e vincula ou desvincula organizadores a elas. O vínculo organizador↔organização é dado do Núcleo, define quem administra os eventos de cada organização e é publicado para os serviços que autorizam organizadores (Inscrições e Relatórios).

**Why this priority**: sem o vínculo, o organizador não consegue criar evento (RN07). Os dados de seed cobrem o uso inicial; a operação e os eventos `organization.*` são o que S2 replica.

**Independent Test**: como `ADMIN`, criar uma organização, vincular um organizador e ver `organization.member-added.v1`; como esse organizador, listar as próprias organizações e criar um evento; desvincular e ver que a criação passa a ser recusada.

**Acceptance Scenarios**:

1. **Given** um `ADMIN`, **When** cria uma organização com nome válido, **Then** ela passa a existir e pode receber membros.
2. **Given** uma organização e um usuário com papel `ORGANIZER`, **When** o `ADMIN` os vincula, **Then** o usuário passa a administrar os eventos da organização e `organization.member-added.v1` é publicado.
3. **Given** um vínculo existente, **When** o `ADMIN` o remove, **Then** o usuário perde o acesso e `organization.member-removed.v1` é publicado.
4. **Given** um organizador, **When** lista as próprias organizações, **Then** recebe só aquelas de que é membro.
5. **Given** um usuário sem papel `ADMIN`, **When** tenta criar organização ou vincular membros, **Then** é recusado com 403.

---

### User Story 6 - Eventos de domínio publicados de forma confiável e versionada (Priority: P1)

Toda mudança de estado relevante do Núcleo (evento, atividade, vínculo) registra, na mesma transação, o evento de domínio a publicar. O publicador entrega ao broker, só marca como publicado após a confirmação e retoma o que ficou pendente após reinício. Cada evento tem contrato executável e versão de agregado crescente.

**Why this priority**: toda integração entre serviços é por eventos (ADR-003, ADR-008); a falha aqui contamina S2 a S11.

**Independent Test**: parar o publicador, criar e publicar um evento, reiniciar e ver a mensagem chegar; simular nack e mensagem não roteável e ver a linha permanecer pendente (T15, T29); validar cada payload contra o schema correspondente.

**Acceptance Scenarios**:

1. **Given** uma mudança de estado válida, **When** a transação é confirmada, **Then** o evento de domínio correspondente fica registrado atomicamente com a mudança; se a mudança falhar, nenhum evento é registrado.
2. **Given** eventos pendentes e o publicador reiniciado, **When** ele volta, **Then** publica todos os pendentes (T15).
3. **Given** o broker que recusa (nack) ou não roteia uma mensagem, **When** o publicador tenta entregá-la, **Then** a linha permanece pendente e só é marcada como publicada após a confirmação (T29).
4. **Given** qualquer evento publicado, **When** inspecionado, **Then** traz o envelope do ADR-008 (`messageId`, `type`, `occurredAt`, `correlationId`, `aggregateId`, `aggregateVersion`), payload sem dados pessoais e válido segundo o schema versionado do repositório.
5. **Given** duas alterações sucessivas da mesma atividade, **When** os eventos são comparados, **Then** o segundo tem `aggregateVersion` maior e ambos carregam o estado completo.

---

### User Story 7 - Ambiente reproduzível, observável e sem segredos expostos (Priority: P1)

Quem clona o repositório sobe o ambiente seguindo o README, com dados de exemplo (organizações, vínculos, usuários por papel), e acompanha o fluxo por logs estruturados com `correlationId` propagado da requisição para os eventos. Nenhuma credencial fica no repositório nem nos logs.

**Why this priority**: RQ06, RQ07 e RQ08 são P1 e as convenções estabelecidas aqui valem para todos os serviços seguintes.

**Independent Test**: partindo de um clone limpo, seguir o README até a API responder (T14); criar um evento e achar o mesmo `correlationId` nos logs da entrada, do Núcleo e na mensagem publicada; rodar a busca automatizada de segredos (T21).

**Acceptance Scenarios**:

1. **Given** um clone limpo, **When** o README é seguido, **Then** a pilha sobe, o Núcleo responde saudável e os usuários e organizações de seed existem (T14).
2. **Given** uma requisição sem `X-Correlation-Id`, **When** passa pela entrada, **Then** um identificador é gerado e aparece nos logs do Núcleo e no evento publicado; se o cabeçalho vier preenchido, é mantido.
3. **Given** uma operação executada, **When** os logs são lidos, **Then** são linhas JSON com `correlationId` e registram erros, eventos registrados e publicados.
4. **Given** o repositório e os logs de uma execução completa, **When** a busca automatizada de segredos roda, **Then** não encontra credenciais, nem dados pessoais nos logs (T21).

---

### Edge Cases

- Publicar ao mesmo tempo, de dois pedidos concorrentes, o mesmo evento ou atividade: uma única transição e um único evento de domínio.
- Alterar a capacidade de uma atividade publicada para um valor menor do que as vagas já ocupadas: o Núcleo aceita (não conhece reservas) e publica o estado completo; o tratamento do conflito é de Inscrições (S2/S3, T27).
- Alterar o período de um evento de modo que atividades existentes fiquem fora dele: recusado com erro de validação.
- Evento ou atividade inexistente, ou rascunho de outra organização: "não encontrado", sem distinguir os dois casos.
- Token válido de usuário sem nenhum dos três papéis: tratado como papel insuficiente.
- Remover o único vínculo de um organizador com eventos em andamento: os eventos permanecem, só ele perde o acesso.
- Broker indisponível na hora da operação: a operação de negócio é concluída e os eventos aguardam na outbox.
- Reinício do Núcleo no meio da publicação de um lote: nenhum evento é perdido, e a entrega repetida é tolerada pelos consumidores (idempotência).

## Requirements *(mandatory)*

### Functional Requirements

**Eventos (RF02)**

- **FR-001**: O sistema MUST permitir que um organizador membro de uma organização crie um evento com título, descrição pública, início e término, associado a essa organização e inicialmente não publicado.
- **FR-002**: O sistema MUST permitir editar título, descrição e período de um evento.
- **FR-003**: O sistema MUST permitir publicar um evento não publicado; a publicação MUST ser idempotente e publicar `event.published.v1` uma única vez.
- **FR-004**: Cancelar evento NÃO faz parte desta spec (S7, com `event.cancelled.v1`); o estado cancelado existe no modelo e no contrato HTTP, mas nenhuma operação da S1 o produz.
- **FR-005**: O sistema MUST recusar evento com término não posterior ao início, título ou descrição vazios.

**Atividades (RF03)**

- **FR-006**: O sistema MUST permitir cadastrar uma atividade vinculada a um evento, com título, início, término, preço (zero = gratuita), capacidade, abertura e encerramento da janela de inscrição e indicador `waitlistEnabled`, inicialmente não publicada.
- **FR-007**: O sistema MUST recusar atividade com término não posterior ao início, capacidade menor que 1, preço negativo, janela de inscrição invertida ou fora do período da atividade, ou período fora do evento, retornando erros por campo.
- **FR-008**: O sistema MUST permitir editar uma atividade e publicar `activity.updated.v1` quando ela estiver publicada.
- **FR-009**: O sistema MUST permitir publicar uma atividade apenas se o evento estiver publicado; a operação MUST ser idempotente e publicar `activity.published.v1` com o estado completo.
- **FR-010**: Cancelar uma atividade NÃO faz parte desta spec (S7, com `activity.cancelled.v1`).

**Consulta (RF02, RF03, T01)**

- **FR-011**: O sistema MUST listar e detalhar eventos e atividades publicados para qualquer usuário autenticado, sem dados de participantes.
- **FR-012**: O sistema MUST ocultar de não membros rascunhos e, a partir da S7, itens cancelados, respondendo "não encontrado".
- **FR-013**: O sistema MUST permitir que membros da organização consultem todos os eventos e atividades dela, em qualquer estado.

**Autenticação, papéis e organização (RF01, RN07, RQ07)**

- **FR-014**: O sistema MUST recusar com 401 qualquer operação protegida sem token válido (T11).
- **FR-015**: O sistema MUST distinguir `PARTICIPANT`, `ORGANIZER` e `ADMIN` e recusar com 403 a operação de papel insuficiente ou de organização alheia (T12).
- **FR-016**: O Núcleo MUST validar o token e aplicar a autorização de domínio por conta própria, sem confiar em cabeçalhos de identidade enviados pelo cliente (ADR-004).
- **FR-017**: Um `ADMIN` MUST NOT editar eventos de organizações das quais não é membro.

**Organizações e vínculos (RF01)**

- **FR-018**: O sistema MUST permitir que um `ADMIN` crie organizações e vincule e desvincule usuários `ORGANIZER`, publicando `organization.member-added.v1` e `organization.member-removed.v1`.
- **FR-019**: O sistema MUST permitir que um usuário autenticado liste as organizações de que é membro.
- **FR-020**: O ambiente MUST trazer organizações, vínculos e usuários de seed fictícios para cada papel.

**Eventos de domínio, contratos e confiabilidade (ADR-006, ADR-008)**

- **FR-021**: Cada mudança que gera evento MUST registrá-lo na outbox na mesma transação da mudança.
- **FR-022**: O publicador MUST marcar uma linha como publicada somente após a confirmação do broker, manter pendente em caso de nack ou mensagem não roteável e retomar os pendentes após reinício (T15, T29).
- **FR-023**: Todo evento MUST seguir o envelope do ADR-008 e o payload do PRD §9, e os eventos `activity.*` e `organization.*` MUST carregar o estado completo do agregado com `aggregateVersion` crescente.
- **FR-024**: O repositório MUST conter o JSON Schema de cada evento produzido pelo Núcleo (`contracts/events/`), validado nos testes do produtor.
- **FR-025**: O contrato HTTP do Núcleo MUST ser descrito em OpenAPI e MUST ser reconciliado com o contrato que a S12 publicou (`contracts/http/core.openapi.yaml`); qualquer divergência é resolvida no mesmo PR, com PRD, ADR e matriz de rastreabilidade atualizados.
- **FR-026**: O Núcleo MUST expor uma verificação de saúde.

**Observabilidade, segurança e operação (RQ06, RQ07, RQ08)**

- **FR-027**: A entrada MUST gerar `X-Correlation-Id` quando ausente e mantê-lo quando presente; o Núcleo MUST propagá-lo para os logs e para a outbox (ADR-011).
- **FR-028**: Os logs MUST ser estruturados (JSON) com `correlationId` e MUST NOT conter segredos nem dados pessoais (nome, CPF/CNPJ, endereço, e-mail).
- **FR-029**: Segredos MUST vir de variáveis de ambiente e MUST NOT estar no repositório nem nos logs (T21).
- **FR-030**: O ambiente MUST subir do zero seguindo o README, com `.env.example` sem segredos reais (T14).

### Key Entities *(include if feature involves data)*

- **Organização**: entidade responsável por eventos; tem identificador e nome.
- **Vínculo organização↔usuário (membro)**: relaciona um usuário `ORGANIZER` a uma organização; define quem administra os eventos dela.
- **Evento**: pertence a uma organização; tem título, descrição pública, início, término e estado (não publicado, publicado; cancelado só a partir da S7).
- **Atividade**: pertence a um evento; tem título, horário, preço (zero = gratuita), capacidade, janela de inscrição, `waitlistEnabled` e estado (não publicada, publicada, cancelada).
- **Mensagem de saída (outbox)**: registro atômico de um evento de domínio a publicar, com o envelope, o estado da entrega e a versão do agregado.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Um organizador cria e publica um evento e uma atividade em menos de 2 minutos, usando só a API documentada.
- **SC-002**: 100% das tentativas sem token, com token inválido, com papel insuficiente ou de organização alheia são recusadas, tanto pela entrada quanto diretamente pelo Núcleo (T11, T12).
- **SC-003**: 100% dos eventos de domínio produzidos pelo Núcleo em uma execução completa validam contra o schema versionado e não contêm dados pessoais.
- **SC-004**: Após reinício do publicador, 100% dos eventos pendentes são publicados, e nenhuma linha é marcada como publicada sem confirmação do broker (T15, T29).
- **SC-005**: Rascunhos aparecem em 0% das consultas de não membros.
- **SC-006**: Uma pessoa externa sobe o ambiente a partir de um clone limpo, seguindo apenas o README, em até 15 minutos (T14).
- **SC-007**: Para 100% das operações de escrita de uma execução completa, é possível achar o mesmo `correlationId` nos logs da entrada, do Núcleo e no evento publicado.
- **SC-008**: A busca automatizada por segredos e dados pessoais em repositório e logs retorna 0 ocorrências (T21).

## Assumptions

- Esta é a primeira spec com código: cria o serviço Núcleo, o Gateway e a infraestrutura de contratos e logs; nenhuma outra pasta de serviço é criada (constituição, PRD §12.1).
- O PRD §12.1 e a matriz de rastreabilidade passam RF02 (cancelar) para a S7 no mesmo PR; a S7 cancela evento e atividade juntos, porque ambos dependem da cascata sobre inscrições (§8.8).
- O número da pasta da spec (`002`) acompanha o da branch porque `001` já é a S12 (branch remota `feature/001-organizer-web-ui`); o plano de specs do PRD identifica as fatias por S1 a S14, não pelo número da pasta.
- A S12 publicou um contrato HTTP do Núcleo "a alinhar com a S1"; a S1 o adota como ponto de partida (organizações do usuário, eventos, atividades, publicação, erros no formato de problema HTTP). As operações que a S12 não usa (editar, cancelar evento, consulta pública, administração de organizações) são acrescentadas ao contrato nesta spec. A ordem de integração entre as duas branches é livre; quem entrar depois reconcilia.
- A consulta pública (`GET /api/activities`) retorna os dados do Núcleo; a disponibilidade de vagas (T01, segunda metade) é entregue pela S2 e a composição das duas respostas é do cliente (RF04).
- Publicar um evento não publica suas atividades; cada atividade é publicada à parte, e só em evento publicado.
- Alterações em atividades publicadas valem para novas inscrições; o efeito sobre inscrições existentes é tratado em S2 e S3.
- O papel `ADMIN` cria organizações e vínculos, mas não age como organizador de organização da qual não é membro (PRD §5.1).
- Dados pessoais e credenciais ficam só no Keycloak; o Núcleo guarda apenas o `sub` do usuário.
- O realm do Keycloak, a infraestrutura local (PostgreSQL, RabbitMQ, Nginx) e os usuários de seed por papel já existem no repositório; a spec acrescenta as organizações e vínculos de seed do Núcleo e os clientes de que o Gateway e o Núcleo precisarem.
- Cancelamento de evento e de atividade (S7), cadastro com validação de CPF/CNPJ (S11), inscrições (S2 em diante), notificações (S6) e interfaces (S12 a S14) estão fora desta spec.
