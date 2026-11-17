# Feature Specification: Núcleo — eventos e atividades publicáveis (S1)

**Feature Branch**: `feature/002-core-events-activities`

**Created**: 2026-10-29

**Status**: Draft

**Input**: User description: "S1"

**Rastreabilidade** (PRD §12.1, constituição): RF02 (eventos, exceto cancelar evento, que é a S7) · RF03 (programação, exceto cancelar atividade, que é a S7) · RF01 (papéis e autorização) · RN07 · RQ06, RQ07, RQ08 (parte transversal) · ADR-002, ADR-004, ADR-006, ADR-008, ADR-003, ADR-011, ADR-012 · Testes: **T01** (parte do Núcleo), **T11, T12, T14, T15, T21, T29** · Prioridade: P1 · Depende de: nenhuma. É a base das specs S2, S11 e S12.

## Clarifications

### Session 2026-10-29

- Q: A S1 entrega API do `ADMIN` para organizações e vínculos, ou eles vêm só do seed? → A: Só do seed (opção B). O seed grava `organization.member-added.v1` na outbox; não há API do `ADMIN` na S1.
- Q: A janela de inscrição é obrigatória e o encerramento vai no máximo até o início da atividade? → A: Sim (opção A): `registrationOpensAt` e `registrationClosesAt` obrigatórios, com abertura < encerramento ≤ início da atividade; PRD (RF03, RN08) ajustado.
- Q: Depois de publicada, quais campos da atividade continuam editáveis? → A: Opção C: edição livre até a abertura das inscrições (`registrationOpensAt`); a partir dela, só capacidade e encerramento das inscrições; PRD (RF03) ajustado.

### Session 2026-10-30

- Q: Organizador de outra organização que altera ou publica um rascunho: 404 ou 403? → A: Opção A: rascunho de outra organização → 404 em qualquer operação; recurso publicado de outra organização → 403.
- Q: `POST` de criação de evento e de atividade aceita `Idempotency-Key` para evitar duplicata em retry? → A: Sim (opção B): cabeçalho opcional; mesma chave do mesmo usuário repete a resposta original sem criar outro recurso.
- Q: O critério "nenhuma credencial no repositório" aceita os valores fictícios do `.env.example`? → A: Sim (opção A): valores fictícios de desenvolvimento, com prefixo `dev-`, são aceitos só no `.env.example`; segredo real ou um `.env` real no repositório conta como ocorrência.
- Q: Token válido sem nenhum dos três papéis pode usar as consultas públicas? → A: Não (opção A): 403 em todas as rotas, inclusive nas consultas de publicados.
- Q: `X-Correlation-Id` inválido é substituído ou recusado? → A: Substituído (opção A): valor ausente ou que não seja UUID vira um UUID novo, sem erro; valor UUID válido é mantido.
- Q: Status HTTP ao editar ou publicar recurso cancelado? → A: 409 (opção A): conflito de estado; membros continuam lendo o recurso cancelado e não membros recebem 404.
- Q: Mesma `Idempotency-Key` com pedido diferente: 422 ou 409? → A: 422 (opção A), tipo de problema `idempotency-key-reuse`.
- Q: Usuário sem o papel `ORGANIZER` (`PARTICIPANT` ou `ADMIN`) que altera ou publica um rascunho: 404 ou 403? → A: Opção A: a regra de visibilidade vem antes do papel; rascunho (e cancelado, a partir da S7) que o chamador não é membro para ver → 404 em qualquer escrita; papel insuficiente → 403 só em recurso publicado e em criações.
- Q: `Idempotency-Key` malformada: recusar com 400 ou ignorar a chave? → A: Opção A: 400 (tipo `validation`), nada é criado; chave válida = 1 a 100 caracteres ASCII imprimíveis sem espaço (0x21–0x7E).
- Q: Não membro (inclusive `PARTICIPANT`) que cria atividade em evento ainda rascunho: 404 ou 403? → A: Opção A: 404, porque o evento pai é o recurso alterado e a visibilidade vem antes do papel; evento pai publicado → 403 para papel insuficiente ou organização alheia.
- Q: `ORGANIZER` que cria evento em organização existente da qual não é membro: 403 ou 404? → A: Opção A: 403; 404 só se a organização não existe.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Organizador cria, edita e publica eventos (Priority: P1)

Um organizador autenticado, membro de uma organização, cria um evento com título, descrição pública e período. O evento nasce não publicado e só é visível aos membros da organização. O organizador pode editá-lo e publicá-lo (passando a aparecer na consulta pública). O cancelamento do evento é da S7.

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
2. **Given** dados com término antes do início, capacidade menor que 1, preço negativo, janela de inscrição ausente, invertida ou com encerramento depois do início da atividade, **When** o organizador tenta salvar, **Then** a operação é recusada com um erro por campo e nada é persistido.
3. **Given** uma atividade não publicada de um evento publicado, **When** o organizador a publica, **Then** ela passa a constar da consulta pública e `activity.published.v1` é publicado com o estado completo da atividade.
4. **Given** uma atividade em evento não publicado, **When** o organizador tenta publicá-la, **Then** a operação é recusada como conflito de estado.
5. **Given** uma atividade publicada cujas inscrições ainda não abriram, **When** o organizador altera qualquer campo com dados válidos, **Then** `activity.updated.v1` é publicado com o estado completo e uma versão de agregado maior que a anterior.
6. **Given** uma atividade publicada cujas inscrições já abriram, **When** o organizador altera capacidade ou encerramento das inscrições com dados válidos, **Then** a alteração é aceita e `activity.updated.v1` é publicado.
7. **Given** uma atividade publicada cujas inscrições já abriram, **When** o organizador tenta alterar título, horário, preço, abertura das inscrições ou lista de espera, **Then** a operação é recusada como conflito de estado (409) e nada muda.
8. **Given** uma atividade fora do período do evento, **When** o organizador tenta salvá-la, **Then** a operação é recusada com erro no campo correspondente.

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

Toda operação, inclusive a consulta pública de itens publicados (que exige usuário autenticado com ao menos um dos três papéis), recusa requisições sem token válido, com papel insuficiente ou de organização alheia. A recusa acontece na entrada do sistema e de novo no Núcleo, que não confia em cabeçalhos de identidade enviados pelo cliente.

**Why this priority**: RN07 e RQ07 são P1 e todas as outras specs herdam essa fundação.

**Independent Test**: chamar uma operação protegida sem token, com token inválido ou expirado, como participante e como organizador de outra organização, e conferir 401 ou 403 em cada caso; repetir a chamada ao Núcleo diretamente, contornando a entrada, e obter a mesma recusa.

**Acceptance Scenarios**:

1. **Given** uma requisição sem token ou com token inválido ou expirado, **When** chega a uma operação protegida, **Then** é recusada com 401 (T11).
2. **Given** um usuário com papel `PARTICIPANT`, **When** tenta criar evento ou atividade, ou alterar ou publicar um evento ou atividade publicado, **Then** é recusado com 403; se o recurso é um rascunho, a resposta é 404 (T12).
3. **Given** um organizador de outra organização, **When** tenta alterar ou publicar evento ou atividade da organização O, **Then** é recusado e nada muda: 403 se o recurso está publicado, 404 se é rascunho (T12).
4. **Given** uma requisição com cabeçalhos de identidade forjados e sem token válido, **When** chega diretamente ao Núcleo, **Then** é recusada.
5. **Given** um `ADMIN` que não é membro da organização O, **When** tenta editar eventos de O, **Then** é recusado, com 403 se o evento está publicado e 404 se é rascunho (o administrador não edita eventos de outras organizações).

---

### User Story 5 - Organizador vê as próprias organizações, vindas do seed (Priority: P1)

Organizações e vínculos organizador↔organização vêm dos dados de seed do Núcleo; não há operação de administração nesta spec. O seed registra cada vínculo como `organization.member-added.v1` na outbox, para que os serviços que autorizam organizadores (Inscrições e Relatórios) construam suas réplicas. O organizador lista as organizações de que é membro.

**Why this priority**: sem o vínculo, o organizador não consegue criar evento (RN07), e a S2 precisa dos eventos `organization.*` para replicar o vínculo.

**Independent Test**: subir o ambiente do zero, ver uma mensagem `organization.member-added.v1` por vínculo de seed na fila e, como o organizador de seed, listar as próprias organizações e criar um evento em uma delas.

**Acceptance Scenarios**:

1. **Given** o ambiente recém-criado, **When** o seed roda, **Then** as organizações e os vínculos de seed existem e cada vínculo é publicado como `organization.member-added.v1`.
2. **Given** o seed já aplicado, **When** o Núcleo reinicia, **Then** o seed não duplica organizações, vínculos nem eventos.
3. **Given** um organizador, **When** lista as próprias organizações, **Then** recebe só aquelas de que é membro.
4. **Given** um usuário sem vínculo, **When** lista as próprias organizações, **Then** recebe uma lista vazia.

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
2. **Given** uma requisição sem `X-Correlation-Id`, **When** passa pela entrada, **Then** um identificador é gerado e aparece nos logs do Núcleo e no evento publicado; se o cabeçalho vier com um UUID válido, é mantido; se vier com outro valor, é substituído por um UUID novo.
3. **Given** uma operação executada, **When** os logs são lidos, **Then** são linhas JSON com `correlationId` e registram erros, eventos registrados e publicados.
4. **Given** o repositório e os logs de uma execução completa, **When** a busca automatizada de segredos roda, **Then** não encontra credenciais, nem dados pessoais nos logs (T21).

---

### Edge Cases

- Publicar ao mesmo tempo, de dois pedidos concorrentes, o mesmo evento ou atividade: uma única transição e um único evento de domínio.
- Criação repetida (retry) com a mesma `Idempotency-Key` do mesmo usuário, inclusive concorrente: um único recurso criado e a mesma resposta nas duas chamadas. Mesma chave com pedido diferente (outro corpo, rota ou evento pai): 422 `idempotency-key-reuse`. Criação sem a chave não é deduplicada; chave malformada é 400, não é ignorada.
- Alterar a capacidade de uma atividade publicada para um valor menor do que as vagas já ocupadas: o Núcleo aceita (não conhece reservas) e publica o estado completo; o tratamento do conflito é de Inscrições (S2/S3, T27).
- Pedido de edição de atividade com inscrições abertas que mistura campos permitidos e travados: recusado por inteiro (409), sem aplicação parcial.
- Alterar o período de um evento de modo que atividades existentes fiquem fora dele: recusado com erro de validação.
- Evento ou atividade inexistente, ou rascunho que o chamador não é membro para ver (qualquer papel, inclusive `PARTICIPANT` e `ADMIN`): "não encontrado" (404), sem distinguir os casos, e antes de qualquer checagem de papel.
- Token válido de usuário sem nenhum dos três papéis: papel insuficiente, 403 em todas as rotas (inclusive nas consultas de publicados e em `GET /me/organizations`), exceto a verificação de saúde.
- Edições concorrentes do mesmo recurso: a última gravação prevalece, sem `If-Match`. Edição e publicação da mesma atividade se serializam, e uma alteração de atividade publicada nunca fica sem `activity.updated.v1`.
- Enumeração de recursos: a diferença entre 403 e 404 segue a FR-015; não há garantia de tempo de resposta constante (fora do escopo do protótipo).
- Broker indisponível na hora da operação: a operação de negócio é concluída e os eventos aguardam na outbox.
- Reinício do Núcleo no meio da publicação de um lote: nenhum evento é perdido, e a entrega repetida é tolerada pelos consumidores (idempotência).

## Requirements *(mandatory)*

### Functional Requirements

**Eventos (RF02)**

- **FR-001**: O sistema MUST permitir que um organizador membro de uma organização crie um evento com título, descrição pública, início e término, associado a essa organização e inicialmente não publicado. A criação MUST aceitar o cabeçalho opcional `Idempotency-Key`: repetir a mesma chave do mesmo usuário devolve a resposta original, sem criar outro evento. Chave malformada (vazia, com mais de 100 caracteres ou fora de ASCII imprimível sem espaço, 0x21–0x7E) MUST ser recusada com 400, sem criar nada. A resposta repetida tem o mesmo status (201), o mesmo corpo guardado e o mesmo `Location`. A autorização é avaliada antes da repetição: quem perdeu o papel ou o vínculo recebe 403/404, nunca a resposta guardada. As chaves não expiram na S1.
- **FR-002**: O sistema MUST permitir editar título, descrição e período de um evento.
- **FR-003**: O sistema MUST permitir publicar um evento não publicado; a publicação MUST ser idempotente e publicar `event.published.v1` uma única vez.
- **FR-004**: Cancelar evento NÃO faz parte desta spec (S7, com `event.cancelled.v1`); o estado cancelado existe no modelo e no contrato HTTP, mas nenhuma operação da S1 o produz. Criar atividade, editar ou publicar evento ou atividade cancelados MUST responder 409; membros leem o recurso cancelado e não membros recebem 404.
- **FR-005**: O sistema MUST recusar evento com término não posterior ao início, título ou descrição vazios.

**Atividades (RF03)**

- **FR-006**: O sistema MUST permitir cadastrar uma atividade vinculada a um evento, com título, início, término, preço (zero = gratuita), capacidade, abertura e encerramento da janela de inscrição (ambos obrigatórios) e indicador `waitlistEnabled`, inicialmente não publicada. A criação MUST aceitar o cabeçalho opcional `Idempotency-Key`, com o mesmo efeito do FR-001.
- **FR-007**: O sistema MUST recusar atividade com término não posterior ao início, capacidade menor que 1, preço negativo, janela de inscrição ausente ou que não respeite `registrationOpensAt` < `registrationClosesAt` ≤ início da atividade, ou período fora do evento, retornando erros por campo.
- **FR-008**: O sistema MUST permitir editar livremente uma atividade não publicada, ou publicada antes de `registrationOpensAt`; a partir de `registrationOpensAt`, MUST aceitar só mudanças de capacidade e de `registrationClosesAt` e recusar as demais com 409. Campo travado alterado = valor diferente do persistido; instantes são comparados como o mesmo instante, qualquer que seja o fuso enviado, e o preço como valor numérico. Toda alteração de atividade publicada MUST publicar `activity.updated.v1`.
- **FR-009**: O sistema MUST permitir publicar uma atividade apenas se o evento estiver publicado; a operação MUST ser idempotente e publicar `activity.published.v1` com o estado completo.
- **FR-010**: Cancelar uma atividade NÃO faz parte desta spec (S7, com `activity.cancelled.v1`).

**Consulta (RF02, RF03, T01)**

- **FR-011**: O sistema MUST listar e detalhar eventos e atividades publicados para qualquer usuário autenticado com ao menos um dos três papéis, sem dados de participantes.
- **FR-012**: O sistema MUST ocultar de não membros rascunhos e, a partir da S7, itens cancelados, respondendo "não encontrado".
- **FR-013**: O sistema MUST permitir que membros da organização consultem todos os eventos e atividades dela, em qualquer estado.

**Autenticação, papéis e organização (RF01, RN07, RQ07)**

- **FR-014**: O sistema MUST recusar com 401 qualquer operação protegida sem token válido (T11).
- **FR-015**: O sistema MUST distinguir `PARTICIPANT`, `ORGANIZER` e `ADMIN`. Em escrita sobre um recurso existente, MUST aplicar a visibilidade (FR-012) antes do papel: rascunho que o chamador não é membro para ver → 404, qualquer que seja o papel. Sobre recurso publicado, MUST recusar com 403 o papel insuficiente e o organizador de organização alheia. Na criação de atividade, o recurso alterado é o evento pai: a mesma ordem vale (evento pai rascunho que o chamador não pode ver → 404; pai publicado e papel insuficiente ou organização alheia → 403). Na criação de evento, que não tem recurso pai, papel insuficiente ou organização existente da qual o chamador não é membro → 403, e organização inexistente → 404 (T12).
- **FR-016**: O Núcleo MUST validar o token e aplicar a autorização de domínio por conta própria, sem confiar em cabeçalhos de identidade enviados pelo cliente (ADR-004). O token só é aceito se assinado por uma chave do JWKS do realm `eventhub`, com `iss` igual à URL pública do realm e `exp`/`nbf` válidos (tolerância de relógio padrão da biblioteca); token de outro realm → 401. A audiência (`aud`) não é verificada na S1.
- **FR-017**: Um `ADMIN` MUST NOT editar eventos de organizações das quais não é membro.

Papel e vínculo exigidos por operação (a recusa segue a FR-015):

| Operação | Papel exigido | Vínculo | Recusa |
|---|---|---|---|
| `GET /actuator/health` | nenhum | — | — |
| `GET /me/organizations`, `GET /events`, `GET /activities` | qualquer um dos três | — | 401 / 403 |
| `GET /events/{id}`, `GET /activities/{id}`, `GET /events/{id}/activities` | qualquer um dos três | rascunho ou cancelado só para membro | 404 |
| `GET /organizations/{id}/events` | qualquer um dos três | membro | 403; organização inexistente 404 |
| `POST /organizations/{id}/events` | `ORGANIZER` | membro | 403; organização inexistente 404 |
| `PUT` e `publish` de evento ou atividade, `POST /events/{id}/activities` | `ORGANIZER` | membro | rascunho invisível (o recurso ou o evento pai) 404; publicado 403 |

**Organizações e vínculos (RF01)**

- **FR-018**: Organizações e vínculos MUST vir apenas dos dados de seed do Núcleo; a S1 MUST NOT expor operação de administração de organizações ou vínculos.
- **FR-019**: O sistema MUST permitir que um usuário autenticado com ao menos um dos três papéis liste as organizações de que é membro.
- **FR-020**: O ambiente MUST trazer organizações, vínculos e usuários de seed fictícios para cada papel; o seed MUST registrar cada vínculo como `organization.member-added.v1` na outbox e MUST ser idempotente (reaplicar não duplica dados nem eventos).

**Eventos de domínio, contratos e confiabilidade (ADR-006, ADR-008)**

- **FR-021**: Cada mudança que gera evento MUST registrá-lo na outbox na mesma transação da mudança.
- **FR-022**: O publicador MUST marcar uma linha como publicada somente após a confirmação do broker, manter pendente em caso de nack ou mensagem não roteável e retomar os pendentes após reinício (T15, T29). Os eventos saem na exchange `core.events` (topic, durável), com chave de roteamento igual ao `type`.
- **FR-023**: Todo evento MUST seguir o envelope do ADR-008 e o payload do PRD §9, e os eventos `activity.*` e `organization.*` MUST carregar o estado completo do agregado com `aggregateVersion` crescente. O payload é exatamente o schema do PRD §9; um campo novo só entra se algum consumidor precisar dele.
- **FR-024**: O repositório MUST conter o JSON Schema de cada evento produzido pelo Núcleo (`contracts/events/`), validado nos testes do produtor.
- **FR-025**: O contrato HTTP do Núcleo MUST ser descrito em OpenAPI e MUST ser reconciliado com o contrato que a S12 publicou (`contracts/http/core.openapi.yaml`); qualquer divergência é resolvida no mesmo PR, com PRD, ADR e matriz de rastreabilidade atualizados. Os códigos de status de cada operação são os do OpenAPI, que é normativo. A versão (`info.version`) segue semver: acréscimo compatível sobe o minor; mudança incompatível sobe o major e exige atualizar a S12 no mesmo PR.
- **FR-026**: O Núcleo MUST expor uma verificação de saúde: `GET /actuator/health`, sem autenticação, só com `status` (`UP`/`DOWN`) e sem detalhes. Os demais endpoints do actuator ficam desligados; o Nginx não encaminha `/actuator`, e a saúde do Gateway fica só na rede interna.

**Observabilidade, segurança e operação (RQ06, RQ07, RQ08)**

- **FR-027**: A entrada MUST gerar `X-Correlation-Id` (UUID) quando ausente ou quando o valor recebido não for um UUID válido, sem recusar a requisição, e mantê-lo quando for um UUID válido; o Núcleo MUST propagá-lo para os logs e para a outbox (ADR-011).
- **FR-028**: Os logs MUST ser estruturados (JSON) com `correlationId` e MUST NOT conter segredos nem dados pessoais (nome, CPF/CNPJ, endereço, e-mail). Logs e corpos de problema HTTP MUST NOT conter dados pessoais, corpo de requisição, valor de `Idempotency-Key`, token ou o cabeçalho `Authorization`. Respostas de erro MUST NOT expor pilha, SQL ou nomes de tabela; erro inesperado responde 500 com um problema genérico. Respostas 401, 403 e 422 `idempotency-key-reuse` são registradas em WARN com `correlationId`, `sub` (quando houver), rota e status.
- **FR-029**: Segredos MUST vir de variáveis de ambiente e MUST NOT estar no repositório nem nos logs (T21). Valores fictícios de desenvolvimento com prefixo `dev-` são permitidos somente em `.env.example` (necessários para subir do zero, FR-030); qualquer outro valor de senha, token ou chave no repositório, e o arquivo `.env` real, contam como ocorrência.
- **FR-030**: O ambiente MUST subir do zero seguindo o README, com `.env.example` sem segredos reais (T14).
- **FR-031**: Entradas malformadas MUST ser recusadas sem efeito: JSON malformado ou campo desconhecido → 400 `validation`; `Content-Type` diferente de `application/json` → 415; identificador de rota que não é UUID → 400 `validation`.
- **FR-032**: Instantes MUST entrar em ISO-8601 com fuso (RFC 3339) e sair em UTC (sufixo `Z`), com a precisão armazenada (microssegundos).

### Key Entities *(include if feature involves data)*

- **Organização**: entidade responsável por eventos; tem identificador e nome.
- **Vínculo organização↔usuário (membro)**: relaciona um usuário `ORGANIZER` a uma organização; define quem administra os eventos dela. Na S1, vem só do seed.
- **Evento**: pertence a uma organização; tem título, descrição pública, início, término e estado (não publicado, publicado; cancelado só a partir da S7).
- **Atividade**: pertence a um evento; tem título, horário, preço (zero = gratuita), capacidade, janela de inscrição, `waitlistEnabled` e estado (não publicada, publicada; cancelada só a partir da S7).
- **Mensagem de saída (outbox)**: registro atômico de um evento de domínio a publicar, com o envelope, o estado da entrega e a versão do agregado.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Executando manualmente com `curl` os passos 3, 4 e 6 do quickstart, a partir de um token já obtido, um organizador cria e publica um evento e uma atividade em menos de 2 minutos, usando só a API documentada.
- **SC-002**: 100% das tentativas sem token, com token inválido, com papel insuficiente ou de organização alheia são recusadas, tanto pela entrada quanto diretamente pelo Núcleo (T11, T12).
- **SC-003**: 100% dos eventos de domínio produzidos pelo Núcleo em uma execução completa validam contra o schema versionado e não contêm dados pessoais.
- **SC-004**: Após reinício do publicador, 100% dos eventos pendentes são publicados, e nenhuma linha é marcada como publicada sem confirmação do broker (T15, T29).
- **SC-005**: Rascunhos aparecem em 0% das consultas de não membros.
- **SC-006**: Uma pessoa externa sobe o ambiente a partir de um clone limpo, seguindo apenas o README, em até 15 minutos (T14).
- **SC-007**: Para 100% das operações de escrita de uma execução completa, é possível achar o mesmo `correlationId` nos logs da entrada, do Núcleo e no evento publicado.
- **SC-008**: A busca automatizada por segredos e dados pessoais em repositório e logs retorna 0 ocorrências, não contando os valores fictícios `dev-` do `.env.example` (FR-029) (T21). O escopo da busca são os arquivos versionados, o histórico completo do Git (`gitleaks` em modo git) e os logs do Compose; as imagens ficam fora, porque são construídas só a partir do repositório e recebem segredos em tempo de execução.

## Assumptions

- Esta é a primeira spec com código: cria o serviço Núcleo, o Gateway e a infraestrutura de contratos e logs; nenhuma outra pasta de serviço é criada (constituição, PRD §12.1).
- O PRD §12.1 e a matriz de rastreabilidade passam RF02 (cancelar) para a S7 no mesmo PR; a S7 cancela evento e atividade juntos, porque ambos dependem da cascata sobre inscrições (§8.8).
- O número da pasta da spec (`002`) acompanha o da branch porque `001` já é a S12 (branch remota `feature/001-organizer-web-ui`); o plano de specs do PRD identifica as fatias por S1 a S14, não pelo número da pasta.
- A S12 publicou um contrato HTTP do Núcleo "a alinhar com a S1"; a S1 o adota como ponto de partida (organizações do usuário, eventos, atividades, publicação, erros no formato de problema HTTP). As operações que a S12 não usa (editar evento e atividade, consulta pública) são acrescentadas ao contrato nesta spec. A ordem de integração entre as duas branches é livre; quem entrar depois reconcilia.
- A consulta pública (`GET /api/activities`) retorna os dados do Núcleo; a disponibilidade de vagas (T01, segunda metade) é entregue pela S2 e a composição das duas respostas é do cliente (RF04).
- Publicar um evento não publica suas atividades; cada atividade é publicada à parte, e só em evento publicado.
- O instante que trava a edição é `registrationOpensAt` da atividade, comparado com o relógio do Núcleo. Mudanças de capacidade e de encerramento depois disso valem para novas inscrições; o efeito sobre inscrições existentes é tratado em S2 e S3 (T27).
- A gestão de organizações e vínculos pelo `ADMIN` (PRD §5.1) fica fora da S1, porque nenhum teste T01–T35 nem spec do PRD a exige; `organization.member-removed.v1` não é produzido na S1. O `ADMIN` não age como organizador de organização da qual não é membro.
- O `registrationId` dos logs (constituição VI) só existe a partir da S2, quando houver inscrição; na S1 os logs propagam apenas `correlationId`.
- Dados pessoais e credenciais ficam só no Keycloak; o Núcleo guarda apenas o `sub` do usuário.
- O realm do Keycloak, a infraestrutura local (PostgreSQL, RabbitMQ, Nginx) e os usuários de seed por papel já existem no repositório; a spec acrescenta as organizações e vínculos de seed do Núcleo (vínculos apenas para usuários de seed com papel `ORGANIZER`) e `organizer2@eventhub.local`; Gateway e Núcleo são resource servers e não precisam de cliente no realm.
- Sem paginação nem busca textual nas consultas: o volume do protótipo é de dezenas de eventos e atividades, com 2 organizações.
- Token revogado, usuário desativado ou papel removido no Keycloak continuam aceitos até o token expirar. Tempo de vida e renovação são os padrões do realm de desenvolvimento (5 minutos para o token de acesso); a renovação é responsabilidade do cliente (S12).
- Dados pessoais são, em lista fechada, nome, CPF/CNPJ, endereço e e-mail. O `sub` é um identificador pseudônimo, permitido em eventos, logs e banco (constituição III); a combinação `sub` + organização não recebe tratamento adicional na S1.
- Não há política de retenção nem de remoção de vínculos e chaves de idempotência na S1, porque os dados são fictícios.
- O seed (`V2__seed_dev_data.sql`) e o realm de desenvolvimento valem só para o ambiente local, o único ambiente do protótipo (constituição: sem nuvem).
- O cliente de teste com *direct access grants* nunca entra no realm versionado; é criado pela Admin API só pelos testes e pelo `scripts/s1-smoke.sh`, no ambiente local.
- O broker usa o usuário único `eventhub` da infraestrutura; usuários e permissões por serviço no RabbitMQ ficam fora do escopo. Quem tem acesso ao broker está dentro da fronteira de confiança: mensagem forjada ou adulterada na fila não é tratada.
- Ficam fora da S1: limitação de taxa, detecção de abuso e limites próprios de tamanho de corpo e de cabeçalhos (valem os padrões do servidor).
- Ameaças consideradas, cada uma com o requisito que a trata: cabeçalho de identidade forjado (FR-016), acesso entre organizações (FR-015), descoberta de rascunho (FR-012), criação duplicada (FR-001), segredo vazado (FR-029, SC-008) e injeção de log pelo `X-Correlation-Id` (FR-027).
- Cancelamento de evento e de atividade (S7), cadastro com validação de CPF/CNPJ (S11), inscrições (S2 em diante), notificações (S6) e interfaces (S12 a S14) estão fora desta spec.
