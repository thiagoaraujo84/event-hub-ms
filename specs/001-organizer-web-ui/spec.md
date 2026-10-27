# Feature Specification: Interface web A — login, logout e área do organizador (S12)

**Feature Branch**: `feature/001-organizer-web-ui`

**Created**: 2026-10-27

**Status**: Draft

**Input**: User description: "S12 — Interface web A: login, logout e área do organizador (criar e publicar evento e atividade). Cobre RI01 (jornada principal, parte do organizador), teste T33, prioridade P1, depende de S1 (issue #8), ADR-004, ADR-010. Entregar de forma independente da S1, com o contrato HTTP do Núcleo publicado como artefato da spec, um dublê do Núcleo derivado desse contrato durante o desenvolvimento e o T33 contra o stack real como critério de aceite final."

**Rastreabilidade** (PRD §12.1, constituição): RI01 (jornada principal: login, logout, criar e publicar evento e atividade) · RF01 (papéis, lado da interface) · RF02 e RF03 (pela interface; as regras são da S1) · RN07 (lado da interface) · ADR-004, ADR-010, ADR-012 · Testes: **T33** (aceite); toca T11 e T12 (o backend recusa sem autenticação e com papel ou organização errados), que valem como critério de aceite transversal · Prioridade: P1 · Depende de: S1 (#8) para o aceite final, não para o desenvolvimento.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Entrar e sair da aplicação (Priority: P1)

Uma pessoa com conta no EventHub abre a aplicação no endereço público, escolhe entrar, autentica-se na tela do provedor de identidade com e-mail e senha e volta à aplicação identificada (nome ou e-mail visível e papéis reconhecidos). Ao sair, a sessão termina na aplicação e no provedor de identidade, e entrar de novo exige credenciais.

**Why this priority**: sem autenticação nenhuma outra tela protegida funciona, e a S12 é a primeira validação do fluxo de login no navegador atrás da entrada pública (ADR-010). Não depende da S1: só precisa do provedor de identidade e da entrada pública, que já existem.

**Independent Test**: com o ambiente local no ar (sem o Núcleo), entrar com o usuário de seed `organizer@eventhub.local`, ver-se identificado, sair e confirmar que uma rota protegida pede login de novo.

**Acceptance Scenarios**:

1. **Given** uma pessoa não autenticada na página inicial, **When** escolhe entrar e informa credenciais válidas, **Then** volta à aplicação autenticada, com sua identificação visível.
2. **Given** uma pessoa autenticada, **When** escolhe sair, **Then** a sessão termina na aplicação e no provedor de identidade, e o acesso a uma área protegida exige novo login.
3. **Given** uma pessoa não autenticada, **When** abre diretamente o endereço de uma área protegida, **Then** é levada ao login e, após autenticar, volta ao endereço que tentou abrir.
4. **Given** credenciais inválidas, **When** a pessoa tenta entrar, **Then** permanece na tela do provedor de identidade com a mensagem de erro dele e não recebe acesso.
5. **Given** uma sessão cuja validade terminou, **When** a pessoa usa a aplicação, **Then** a sessão é renovada sem intervenção ou, se não for possível, a pessoa é levada ao login sem perder a indicação de onde estava.

---

### User Story 2 - Área do organizador restrita ao papel (Priority: P1)

Somente quem tem o papel `ORGANIZER` vê e acessa a área do organizador. Um participante ou um administrador autenticado não vê o atalho para a área e, se abrir o endereço diretamente, recebe uma página de acesso negado. A barreira real é o backend: a interface apenas evita oferecer o que será recusado.

**Why this priority**: faz parte do T33 ("usuário sem o papel não acessa a área do organizador") e da RN07.

**Independent Test**: entrar com `participant@eventhub.local` e com `admin@eventhub.local` e confirmar que nenhum dos dois acessa a área; entrar com `organizer@eventhub.local` e confirmar que acessa.

**Acceptance Scenarios**:

1. **Given** uma pessoa autenticada com o papel `ORGANIZER`, **When** abre a aplicação, **Then** vê o atalho para a área do organizador e consegue abri-la.
2. **Given** uma pessoa autenticada sem o papel `ORGANIZER`, **When** abre a aplicação, **Then** não vê o atalho para a área do organizador.
3. **Given** uma pessoa autenticada sem o papel `ORGANIZER`, **When** abre diretamente o endereço da área do organizador, **Then** vê uma página de acesso negado, e nenhuma operação do organizador é enviada ao backend.
4. **Given** qualquer tela da área do organizador, **When** o backend responde que a pessoa não está autenticada ou não tem permissão (inclusive para uma organização à qual não pertence), **Then** a interface mostra a mensagem correspondente (pedir login de novo ou acesso negado) e não exibe a operação como concluída.

---

### User Story 3 - Criar e publicar um evento (Priority: P1)

O organizador vê as organizações a que pertence, escolhe uma, cria um evento com período e informações públicas e o publica. Antes de publicado, o evento é visível só na área do organizador; depois, fica disponível na consulta pública (que é exibida em outra spec, S13).

**Why this priority**: é metade do critério do T33 e pré-requisito para cadastrar atividades.

**Independent Test**: contra o dublê do Núcleo, criar um evento com dados válidos, vê-lo como não publicado, publicá-lo e vê-lo como publicado; repetir com dados inválidos e ver os erros por campo. O aceite final repete o roteiro contra o Núcleo real.

**Acceptance Scenarios**:

1. **Given** um organizador membro de pelo menos uma organização, **When** abre a área do organizador, **Then** vê suas organizações e os eventos delas, com o estado de publicação de cada um.
2. **Given** o formulário de novo evento, **When** o organizador escolhe uma de suas organizações, informa título, descrição pública, início e término válidos e salva, **Then** o evento aparece na lista como não publicado.
3. **Given** um evento não publicado, **When** o organizador o publica e confirma, **Then** o evento passa a constar como publicado.
4. **Given** o formulário de novo evento, **When** o organizador envia dados inválidos (por exemplo, término antes do início ou campo obrigatório vazio), **Then** vê as mensagens de validação junto aos campos correspondentes, e nada é criado.
5. **Given** um organizador que não pertence a nenhuma organização, **When** abre a área do organizador, **Then** vê uma mensagem explicando que precisa ser vinculado a uma organização por um administrador, sem a opção de criar evento.

---

### User Story 4 - Criar e publicar uma atividade (Priority: P1)

Dentro de um evento de sua organização, o organizador cria uma atividade com horário, preço (zero significa gratuita), capacidade, janela de inscrição e a opção de lista de espera, e a publica.

**Why this priority**: completa o critério do T33 e é a origem das atividades que as specs seguintes (S2, S13) usam.

**Independent Test**: contra o dublê do Núcleo, criar uma atividade gratuita e uma paga em um evento, publicá-las e ver os estados; enviar valores inválidos e ver os erros por campo. O aceite final repete o roteiro contra o Núcleo real.

**Acceptance Scenarios**:

1. **Given** um evento da organização do organizador, **When** ele abre o evento, **Then** vê as atividades com horário, preço, capacidade, janela de inscrição, lista de espera e estado de publicação.
2. **Given** o formulário de nova atividade, **When** o organizador informa título, início e término, preço 0, capacidade 30, abertura e encerramento das inscrições e salva, **Then** a atividade aparece como gratuita e não publicada.
3. **Given** o formulário de nova atividade, **When** informa um preço maior que zero, **Then** a atividade é exibida como paga, com o valor em reais.
4. **Given** uma atividade não publicada, **When** o organizador a publica e confirma, **Then** ela passa a constar como publicada.
5. **Given** o formulário de nova atividade, **When** o organizador envia término antes do início, capacidade menor que 1, preço negativo ou janela de inscrição incoerente, **Then** vê as mensagens de validação junto aos campos, e nada é criado.
6. **Given** uma atividade cuja publicação o backend recusa por regra de domínio (por exemplo, evento ainda não publicado), **When** o organizador tenta publicá-la, **Then** vê o motivo devolvido pelo backend, e a atividade continua não publicada.

---

### User Story 5 - Contrato do Núcleo e dublê para desenvolvimento independente (Priority: P1)

A equipe da S1 e a equipe da S12 trabalham sobre um único contrato das operações HTTP do Núcleo que a interface usa (listar as organizações do organizador; listar, criar e publicar eventos; listar, criar e publicar atividades; formato dos erros de validação e de autorização). Enquanto o Núcleo não existe, a interface roda contra um dublê que segue esse contrato. Na integração, o dublê é desligado sem mudança na interface.

**Why this priority**: é o que permite entregar a S12 em paralelo com a S1 (PRD §12.1) e integrar depois sem retrabalho.

**Independent Test**: validar que cada resposta do dublê obedece ao contrato; na integração, validar que as respostas do Núcleo real obedecem ao mesmo contrato e rodar o T33 contra o stack real.

**Acceptance Scenarios**:

1. **Given** o contrato publicado no repositório, **When** a equipe da S1 o revisa, **Then** ele cobre todas as operações e erros que a interface usa, sem nenhuma operação que só a interface precise e que não seja exercitável por chamada direta à API.
2. **Given** a interface em modo de desenvolvimento com o dublê ligado, **When** os roteiros das histórias 3 e 4 são executados, **Then** funcionam sem o Núcleo no ar.
3. **Given** o stack completo (entrada pública, Gateway, Núcleo e provedor de identidade) e o dublê desligado, **When** o T33 roda no navegador, **Then** passa sem nenhuma alteração na interface.
4. **Given** uma divergência entre o contrato e o Núcleo real, **When** a validação de contrato roda, **Then** a divergência é apontada, e o contrato e o código são acertados no mesmo PR, com PRD, ADR e matriz de rastreabilidade (PRD §15).

---

### Edge Cases

- O provedor de identidade está fora do ar: a aplicação mostra que não foi possível entrar e permite tentar de novo, sem tela em branco.
- O Núcleo está fora do ar ou demora a responder: as telas do organizador mostram estado de erro com opção de tentar de novo, e nenhuma operação é dada como concluída.
- Duplo clique ou reenvio do formulário de criação: a interface bloqueia o botão enquanto a operação está em andamento, para não criar dois eventos ou duas atividades.
- Publicar algo já publicado (por exemplo, em outra aba): a interface mostra o estado atual devolvido pelo backend em vez de um erro genérico.
- O organizador é removido da organização durante a sessão: a próxima operação é recusada pelo backend, e a interface mostra acesso negado.
- Datas e horários: a interface mostra e coleta no fuso horário do navegador e envia ao backend com fuso explícito, para que o horário salvo seja o que o organizador viu.
- Preço com centavos e separador decimal brasileiro (vírgula): aceito e exibido em reais; nunca convertido com perda.
- Sessão expirada no meio do preenchimento de um formulário: ao renovar a sessão ou entrar de novo, os dados digitados não se perdem, ou a pessoa é avisada antes de perdê-los.
- Pessoa com mais de um papel (por exemplo, `ORGANIZER` e `PARTICIPANT`): tem acesso à área do organizador.

## Requirements *(mandatory)*

### Functional Requirements

**Autenticação**

- **FR-001**: A aplicação MUST autenticar pessoas pelo provedor de identidade do projeto, no fluxo de código de autorização com prova de posse (PKCE), como cliente público e sem nenhum segredo no navegador (ADR-004, ADR-010).
- **FR-002**: A aplicação MUST permitir sair, encerrando a sessão também no provedor de identidade.
- **FR-003**: A aplicação MUST funcionar inteiramente atrás da entrada pública única do projeto: a interface, o login e as chamadas à API passam pelo mesmo endereço público, e a interface nunca chama um serviço diretamente.
- **FR-004**: Toda chamada da interface à API MUST levar o token de acesso da pessoa autenticada, e a interface MUST NOT enviar cabeçalhos de identidade próprios.
- **FR-005**: A aplicação MUST renovar a sessão antes de expirar quando possível e, se não for, levar a pessoa ao login preservando a página de destino.

**Autorização na interface**

- **FR-006**: A interface MUST mostrar a área do organizador apenas a quem tem o papel `ORGANIZER` no token, e MUST mostrar acesso negado a quem abrir o endereço sem esse papel.
- **FR-007**: A interface MUST tratar as respostas "não autenticado" e "sem permissão" do backend em qualquer tela, com mensagem própria para cada uma, sem assumir que a checagem da interface basta.

**Eventos**

- **FR-008**: O organizador MUST poder ver as organizações a que pertence e escolher a organização responsável ao criar um evento.
- **FR-009**: O organizador MUST poder listar os eventos de suas organizações, com o estado de publicação de cada um.
- **FR-010**: O organizador MUST poder criar um evento com organização responsável, título, descrição pública, início e término; o evento nasce não publicado.
- **FR-011**: O organizador MUST poder publicar um evento não publicado, com confirmação antes da ação.

**Atividades**

- **FR-012**: O organizador MUST poder listar as atividades de um evento de sua organização, com horário, preço, capacidade, janela de inscrição, indicador de lista de espera e estado de publicação.
- **FR-013**: O organizador MUST poder criar uma atividade com título, início, término, preço (zero para gratuita), capacidade, abertura e encerramento das inscrições e indicador de lista de espera; a atividade nasce não publicada.
- **FR-014**: O organizador MUST poder publicar uma atividade não publicada, com confirmação antes da ação.

**Validação e erros**

- **FR-015**: A interface MUST conferir antes de enviar os erros óbvios de formulário (campos obrigatórios, término antes do início, capacidade menor que 1, preço negativo, encerramento das inscrições antes da abertura), apenas para orientar a pessoa; a decisão final é sempre do backend.
- **FR-016**: A interface MUST exibir junto a cada campo os erros de validação devolvidos pelo backend e, para recusas por regra de domínio, a mensagem devolvida, sem dar a operação como concluída.
- **FR-017**: A interface MUST NOT conter regra de negócio nem guardar dados de domínio além do necessário para exibir a tela atual (ADR-010).

**Contrato e independência da S1**

- **FR-018**: A spec MUST entregar o contrato das operações HTTP do Núcleo que a interface usa (listar as organizações do organizador; listar, criar e publicar eventos; listar, criar e publicar atividades), com os formatos de requisição, de resposta e de erro (validação por campo, não autenticado, sem permissão, recurso inexistente, conflito de estado), versionado no repositório ao lado dos contratos de eventos.
- **FR-019**: Toda operação usada pela interface MUST ser exercitável por chamada direta à API, sem a interface (RI01).
- **FR-020**: Enquanto o Núcleo não existir, a interface MUST poder rodar contra um dublê que segue o contrato, ligado apenas em desenvolvimento e em testes de componente; o dublê MUST NOT estar ativo na imagem usada no ambiente integrado.
- **FR-021**: O aceite do T33 MUST ser obtido por teste de ponta a ponta no navegador contra o stack real (entrada pública, Gateway, Núcleo e provedor de identidade), sem dublê; testes contra o dublê são evidência de desenvolvimento, não de aceite (constituição, princípio V).

**Ambiente**

- **FR-022**: O ambiente local MUST subir a interface junto com os demais contêineres, servida pela entrada pública na raiz, seguindo o README e sem segredos no repositório.
- **FR-023**: A interface MUST NOT registrar nem exibir dados pessoais além da identificação da própria pessoa autenticada.

### Key Entities *(include if feature involves data)*

- **Sessão**: a pessoa autenticada, identificada pelo `sub`, com nome ou e-mail para exibição e os papéis do token. Vive só no navegador.
- **Organização**: organização à qual o organizador pertence; a interface só precisa do identificador e do nome. É dado do Núcleo.
- **Evento**: pertence a uma organização; tem título, descrição pública, início, término e estado de publicação (não publicado ou publicado). É dado do Núcleo.
- **Atividade**: pertence a um evento; tem título, início, término, preço (zero = gratuita), capacidade, abertura e encerramento das inscrições, indicador de lista de espera e estado de publicação. É dado do Núcleo.
- **Contrato HTTP do Núcleo**: descrição versionada das operações, dados e erros acima, compartilhada por S1 e S12.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: O T33 passa no navegador contra o stack real: login e logout, criação e publicação de um evento e de uma atividade pelo organizador de seed, e acesso negado ao participante e ao administrador de seed. Passa em 3 execuções seguidas a partir de um ambiente recém-criado.
- **SC-002**: Um organizador cria e publica um evento e uma atividade em menos de 3 minutos, partindo da página inicial já autenticado.
- **SC-003**: 100% das operações usadas pela interface estão no contrato e são executáveis por chamada direta à API (lista de operações do contrato conferida contra as chamadas da interface).
- **SC-004**: 100% das respostas do dublê e do Núcleo real usadas nos testes são válidas segundo o contrato.
- **SC-005**: Para cada regra de validação de evento e atividade listada no FR-015, enviar o dado inválido mostra a mensagem junto ao campo certo, sem criar nada.
- **SC-006**: Nenhum segredo, chave ou credencial aparece no código entregue ao navegador nem no repositório (verificação no PR).
- **SC-007**: Ligar a integração com o Núcleo real exige zero mudanças no código das telas: só a configuração do dublê muda.

## Assumptions

- **Estados de publicação**: eventos e atividades nascem não publicados e passam a publicados por uma ação explícita. O PRD não define essa máquina de estados; ela é proposta no contrato desta spec e confirmada com a S1. Cancelar, editar e excluir evento ou atividade ficam fora desta spec (RI01 pede criar e publicar; RF02 e RF03 cobrem o restante no backend).
- **Publicação da atividade**: presume-se que o Núcleo pode recusar a publicação de uma atividade de evento não publicado. A interface só exibe a recusa; quem decide é a S1.
- **Organizações**: a gestão de organizações e vínculos (papel `ADMIN`) não tem tela nesta spec. O organizador de seed pertence a uma organização criada pelo seed do Núcleo (S1); no dublê, o mesmo seed é reproduzido.
- **Preço**: em reais, com duas casas decimais; o contrato define a representação exata (por exemplo, centavos inteiros) para evitar erro de arredondamento.
- **Datas**: o contrato usa instantes com fuso explícito; a interface usa o fuso do navegador.
- **Conflito de capacidade** (`activity.capacity-conflict.v1`, RF03) depende de alterar a capacidade e de Inscrições; fica para a spec que tratar a edição de atividade.
- **Consulta pública** de eventos e atividades e a jornada do participante são da S13.
- **Usuários de seed** do realm (`organizer@`, `participant@` e `admin@eventhub.local`) são usados nos testes de ponta a ponta, sem credenciais reais.
- **Restrições já decididas** que a spec não rediscute: interface somente cliente, sem servidor guardando token ou segredo (ADR-010); cliente público com PKCE (ADR-004); stack e componentes de interface definidos no ADR-012 e no CLAUDE.md.
- **Mudança de documentação**: publicar o contrato HTTP do Núcleo e os estados de publicação exige atualizar no mesmo PR o PRD (RF02, RF03 e §9 ou seção de API), a matriz de rastreabilidade (§15) e, se mudar algo de arquitetura, o ADR e o diagrama.
