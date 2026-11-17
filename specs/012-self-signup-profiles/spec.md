# Feature Specification: Cadastro com escolha de perfil (S11)

**Feature Branch**: `feature/012-self-signup-profiles`

**Created**: 2026-11-17

**Status**: Draft

**Input**: User description: "S11 do PRD (RF01, T25): auto-cadastro na tela de cadastro do realm (já habilitada), com escolha do perfil entre participante e organizador de eventos. A escolha 'organizador' concede o papel ORGANIZER na hora, sem aprovação; quem se cadastra como organizador informa o nome de uma organização e a cria no cadastro, tornando-se membro dela. O cadastro exige nome, CPF/CNPJ e endereço, com CPF/CNPJ validado (formato e dígitos verificadores); cadastro incompleto ou com documento inválido é recusado (T25). O frontend não participa: o cadastro continua na tela do provedor de identidade."

**Rastreabilidade** (PRD §12.1, constituição): RF01 (usuários e perfis: cadastro com nome, CPF/CNPJ e endereço, e papéis diferenciados) · RN07 (organizador só administra eventos das organizações a que pertence) · RF07 (os dados do cadastro alimentam a cobrança) · teste T25 (cadastro incompleto ou com documento inválido) e um novo teste para o cadastro de organizador (numerado no planejamento). Depende da S1 (Núcleo, papéis e vínculo de organização) e da S4 (Pagamentos lê o perfil por `sub`).

## Clarifications

### Session 2026-11-17

- Q: Quando o nome da organização está no perfil, quem pode alterá-lo depois do cadastro e o que acontece com a organização já criada se a pessoa mudar esse dado? → A: o dado só vale na criação; depois de criada, a organização é do Núcleo e mudar o dado de perfil não a renomeia nem cria outra (a pessoa pode continuar editando o dado, sem efeito).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Cadastrar-se como participante e já poder se inscrever (Priority: P1)

Uma pessoa sem conta abre a tela de cadastro, informa nome, e-mail, senha, CPF ou CNPJ e endereço, escolhe o perfil "participante" e conclui. Em seguida entra no sistema, consulta a programação e se inscreve, inclusive em atividade paga, sem nenhum passo manual de ninguém.

**Why this priority**: sem auto-cadastro completo, só os usuários de seed usam o sistema; e sem CPF/CNPJ e endereço a cobrança da inscrição paga falha na hora de pagar (RF07).

**Independent Test**: cadastrar uma pessoa nova com dados válidos, entrar, inscrever-se numa atividade gratuita e numa paga e ver a cobrança gerada, sem tocar no banco nem em usuários de seed.

**Acceptance Scenarios**:

1. **Given** uma pessoa sem conta, **When** conclui o cadastro com dados válidos e o perfil "participante", **Then** a conta existe só com o papel de participante e ela entra no sistema.
2. **Given** a conta recém-criada, **When** a pessoa se inscreve em atividade paga, **Then** a cobrança é criada sem falha de cadastro incompleto.
3. **Given** a conta recém-criada, **When** a pessoa tenta abrir a área do organizador, **Then** o acesso é negado.
4. **Given** uma pessoa que não escolhe nenhum perfil, **When** conclui o cadastro, **Then** a conta é de participante (o perfil padrão).

---

### User Story 2 - Cadastrar-se como organizador e já criar evento (Priority: P1)

Uma pessoa sem conta escolhe o perfil "organizador de eventos", informa o nome da sua organização junto com os demais dados e conclui. Ao entrar, já é organizadora de uma organização com esse nome e consegue criar e publicar um evento, sem aprovação de ninguém.

**Why this priority**: hoje organizadores e organizações só existem no seed; sem isso ninguém além dos usuários de demonstração organiza eventos, e um organizador sem organização não consegue criar nada (RN07).

**Independent Test**: cadastrar uma pessoa nova como organizadora com o nome "Minha Organização", entrar na área do organizador e criar e publicar um evento; outro organizador não vê os rascunhos dela.

**Acceptance Scenarios**:

1. **Given** uma pessoa sem conta, **When** conclui o cadastro como organizador com nome de organização válido, **Then** a conta tem os papéis de participante e de organizador e, ao entrar, ela é membro de uma organização com esse nome.
2. **Given** a organizadora recém-cadastrada, **When** cria um evento pela área do organizador, **Then** o evento pertence à organização dela e só ela (e outros membros) vê os rascunhos.
3. **Given** a organizadora recém-cadastrada, **When** entra várias vezes, em abas ou dispositivos diferentes, **Then** existe uma única organização e um único vínculo para ela.
4. **Given** duas organizadoras recém-cadastradas, **When** uma tenta administrar eventos da outra, **Then** o acesso é recusado (RN07, como no teste T12).
5. **Given** uma pessoa que se cadastra como participante, **When** informa ou não um nome de organização, **Then** nenhuma organização é criada.

---

### User Story 3 - Cadastro recusado com mensagem por campo (Priority: P2)

Quando os dados estão incompletos ou inválidos, o cadastro não é concluído, nenhuma conta é criada, e a tela mostra qual campo está errado e por quê, mantendo o que a pessoa já digitou.

**Why this priority**: é o que impede contas que falhariam na cobrança e documentos inventados (T25); é P2 porque o caminho feliz das histórias 1 e 2 já entrega valor.

**Independent Test**: tentar cadastrar com CPF de dígitos verificadores errados, com endereço faltando e como organizador sem nome de organização; em cada caso nenhuma conta é criada e a mensagem aponta o campo.

**Acceptance Scenarios**:

1. **Given** um CPF ou CNPJ com formato errado ou dígitos verificadores inválidos, **When** a pessoa tenta concluir, **Then** o cadastro é recusado com mensagem no campo do documento.
2. **Given** nome, CPF/CNPJ ou endereço em branco, **When** tenta concluir, **Then** é recusado com mensagem em cada campo faltante.
3. **Given** o perfil "organizador" sem nome de organização (ou só com espaços), **When** tenta concluir, **Then** é recusado com mensagem no campo da organização.
4. **Given** um e-mail que já tem conta, **When** tenta concluir, **Then** é recusado sem revelar mais do que a tela de cadastro já revela.
5. **Given** qualquer recusa, **When** a tela é exibida de novo, **Then** os campos preenchidos (exceto a senha) continuam preenchidos.

---

### Edge Cases

- Tentativa de escolher o perfil "administrador" (adulterando o formulário): é ignorada; só "participante" e "organizador" são aceitos, e nenhum outro papel é concedido pelo cadastro.
- Valor desconhecido no campo de perfil: tratado como participante, sem erro e sem privilégio extra.
- Nome de organização com mais de 120 caracteres ou só com espaços: recusado no cadastro; o Núcleo também não cria organização com nome vazio.
- Dois cadastros de organizador com o mesmo nome de organização: são organizações distintas (o nome não é único); cada organizador vê só a sua.
- CPF/CNPJ já usado por outra conta: não é recusado nesta spec (a unicidade do documento não é requisito do PRD).
- Organizador que já tem vínculo (do seed ou de um cadastro anterior): nunca ganha segunda organização por mudar o dado de cadastro.
- Nome da organização alterado no perfil depois do cadastro: sem efeito; a organização criada mantém o nome e o vínculo, e nenhuma organização nova aparece.
- Falha do Núcleo ou do broker no primeiro acesso: a conta já existe; o organizador entra e, na próxima consulta de organizações, a organização é criada uma única vez (sem duplicar).
- Cadastro feito, mas e-mail sem verificação: o realm não envia e-mail neste protótipo (sem verificação de e-mail).
- Dados pessoais (nome, CPF/CNPJ, endereço, e-mail) não aparecem em eventos, respostas a terceiros nem logs, inclusive nos logs de cadastro e de login com erro.

## Requirements *(mandatory)*

### Functional Requirements

**Cadastro e dados (RF01)**

- **FR-001**: A tela de cadastro MUST coletar nome, sobrenome, e-mail, senha, CPF ou CNPJ e endereço (CEP, logradouro, número, bairro, cidade e UF), com o e-mail como login.
- **FR-002**: O CPF/CNPJ MUST ser validado quanto ao formato e aos dígitos verificadores antes de a conta ser criada; documento inválido recusa o cadastro (T25).
- **FR-003**: Nome, CPF/CNPJ e endereço MUST ser obrigatórios; cadastro incompleto é recusado e nenhuma conta nem vínculo é criado.
- **FR-004**: Cada recusa MUST indicar o campo e o motivo e preservar os demais campos digitados (menos a senha).
- **FR-005**: Os dados do cadastro MUST ser mantidos só como atributos do perfil do usuário no provedor de identidade e MUST NOT aparecer em eventos, logs nem respostas de API a terceiros (RF01, constituição VI).

**Escolha do perfil**

- **FR-006**: O cadastro MUST oferecer exatamente dois perfis, "participante" e "organizador de eventos", com "participante" como padrão.
- **FR-007**: Todo cadastro MUST resultar no papel de participante; o perfil "organizador" MUST acrescentar o papel de organizador, imediatamente e sem aprovação de administrador.
- **FR-008**: O cadastro MUST NOT conceder o papel de administrador nem qualquer papel fora dos dois acima, mesmo se o pedido for adulterado.
- **FR-009**: O perfil "organizador" MUST exigir o nome da organização, com 1 a 120 caracteres úteis (sem contar espaços nas pontas).
- **FR-010**: Para o perfil "participante", o nome de organização informado MUST ser ignorado e MUST NOT criar organização.

**Organização do organizador (RN07)**

- **FR-011**: Um organizador recém-cadastrado MUST passar a ser membro de uma organização nova com o nome informado, sem passo manual, até a sua primeira consulta das próprias organizações.
- **FR-012**: A criação da organização e do vínculo MUST ser atômica e idempotente por pessoa: entradas repetidas ou simultâneas não criam organização nem vínculo a mais.
- **FR-013**: Quem já é membro de alguma organização MUST NOT ganhar outra pelo cadastro nem por mudança do dado de cadastro. O nome da organização no perfil só vale na criação: depois de criada, a organização pertence ao Núcleo e alterar esse dado no perfil MUST NOT renomeá-la nem criar outra.
- **FR-014**: O vínculo criado MUST seguir as mesmas regras do vínculo de seed: o Núcleo é a fonte de verdade e Inscrições o replica por evento (`organization.member-added.v1`), sem ninguém ler banco alheio (constituição II).
- **FR-015**: O organizador recém-cadastrado MUST obedecer ao RN07 como qualquer outro: administra só eventos da própria organização.

**Qualidade e integração**

- **FR-016**: A mudança MUST ser exercitável por chamada direta às APIs, não só pela interface (RI01), e o comportamento novo MUST constar do contrato HTTP do Núcleo.
- **FR-017**: O comportamento atual de login, logout, papéis e usuários de seed MUST permanecer o mesmo (S12 a S14).
- **FR-018**: Mudar o comportamento MUST atualizar, no mesmo PR, PRD, ADR, diagrama C4 e a matriz de rastreabilidade (PRD §15).

### Key Entities *(include if feature involves data)*

- **Cadastro (conta)**: pessoa no provedor de identidade; e-mail (login), nome, CPF/CNPJ, endereço e papéis. Dado do provedor de identidade, único lugar dos dados pessoais.
- **Perfil escolhido**: participante (padrão) ou organizador; define os papéis concedidos; não é dado de domínio.
- **Organização**: nome e identificador; dado do Núcleo; criada pelo cadastro de organizador.
- **Vínculo organizador↔organização**: dado do Núcleo, chaveado pela identidade da pessoa (`sub`); replicado em Inscrições por evento.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Uma pessoa nova conclui o cadastro de participante em menos de 3 minutos e, sem nenhum passo manual de terceiros, inscreve-se numa atividade paga e chega à cobrança gerada.
- **SC-002**: Uma pessoa nova conclui o cadastro de organizador em menos de 3 minutos e, sem passo manual, cria e publica um evento da sua organização.
- **SC-003**: Em 100% das tentativas com CPF/CNPJ inválido, dado obrigatório faltando ou organizador sem nome de organização, nenhuma conta nem organização é criada e a mensagem aponta o campo.
- **SC-004**: Em 100% dos testes de adulteração do perfil (administrador, valor desconhecido, nome de organização para participante, alteração do nome da organização no perfil depois do cadastro), nenhum privilégio além do pedido válido é concedido.
- **SC-005**: Com entradas repetidas e simultâneas do mesmo organizador novo, existe exatamente uma organização e um vínculo (verificado em testes).
- **SC-006**: Em 100% das execuções dos testes de cadastro, o `scripts/check-secrets.sh` não encontra nome, CPF/CNPJ, endereço nem e-mail em logs nem em eventos.
- **SC-007**: Os testes de ponta a ponta existentes (T33, T34, T35 e demais) continuam verdes sem alteração.

## Assumptions

- **Fatos decididos pelo usuário**: (1) o perfil "organizador" concede o papel na hora, **sem aprovação de administrador**, risco aceito: qualquer pessoa pode se tornar organizadora; (2) quem se cadastra como organizador cria a própria organização no cadastro.
- **Caminho da criação da organização (decisão a justificar no plano)**: o cadastro acontece no provedor de identidade, que não tem outbox para publicar eventos de forma atômica; por isso a hipótese de trabalho é o nome da organização viajar como dado do perfil do usuário e o Núcleo criar a organização e o vínculo, uma única vez, na primeira consulta das próprias organizações do organizador (único meio de ele descobrir o identificador da organização). O vínculo continua no Núcleo (ADR-004). A alternativa por evento do provedor de identidade fica registrada e descartada no plano se a atomicidade não puder ser garantida.
- **SPI do provedor de identidade**: a ADR-004 já prevê a validação de CPF/CNPJ por extensão do Keycloak, "em spec própria"; esta é essa spec, que a estende com a concessão do perfil e a validação do nome da organização. Detalhes de versão de Java e de importação do realm ficam para o plano.
- **Prioridade**: a S11 sobe de P2 para P1 no PRD §12.1 (decisão do usuário), porque o RF01 é P1 ("nunca cortar") e traz o critério de cadastro com CPF/CNPJ; o texto do RF01 não muda, e a ordem de corte do §12 também não, pois a S11 não consta dela.
- **Frontend**: nenhuma mudança; o cadastro continua na tela do provedor de identidade, aberta a partir do login. Tela de cadastro própria no frontend está fora de escopo.
- **Fora de escopo**: proteção contra criação em massa de contas e organizações (registrada como S15 no PRD §12.1, §14 e matriz); aprovação por administrador; convite, troca ou saída de organização; segunda organização; edição do perfil depois do cadastro (o que a pessoa editar não altera a organização já criada, FR-013); verificação de e-mail e recuperação de senha (realm sem SMTP); unicidade de CPF/CNPJ; transformar participante em organizador depois.
- **Nomes de organização**: não são únicos; o identificador é o que distingue organizações.
- **Dados pessoais**: seguem a constituição VI e o PRD §9; o realm já desliga os listeners de eventos do provedor (spec 010, T047), então logins e cadastros com erro não vão ao log.
- **Usuários de seed**: permanecem os mesmos, com os mesmos `sub`; nenhum deles muda de papel nem de organização.
- **Documentação**: o PRD hoje diz (§4) que não há operação para criar organizações; esta spec muda isso e atualiza PRD (§4, §5.2, RF01, T25, matriz), ADR (ADR-004 ou novo ADR) e C4 no mesmo PR.
