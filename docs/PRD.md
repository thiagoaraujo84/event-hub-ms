# PRD — EventHub
## Especificação de Requisitos do Sistema

**Versão:** 1.0
**Status:** Vigente — especificação normativa do protótipo
**Disciplina:** Arquitetura de Software — Trabalho 2, Wave 4
**Produto:** EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais
**Documentos relacionados:** [ADR](ADR.md) · [Diagrama C4 N2](Arquitetura-Diagrama-C4-N2.mmd)

As palavras **DEVE**, **NÃO DEVE**, **DEVERIA** e **PODE** seguem a RFC 2119. Requisitos têm identificadores estáveis (RF, RI, RN, RQ) e são referenciados pela matriz de rastreabilidade (§15). Decisões arquiteturais estão nos ADRs; este documento as referencia e não as repete.

**Convenções de status**
- **Prioridade:** P1 = necessário para o fluxo crítico e para a validação do enunciado; P2 = completa o escopo, e é o primeiro candidato a corte se o prazo exigir.
- **Status:** `Planejado` (a implementar), `Implementado` ou `Modelado` (descrito mas não implementado). Todos os requisitos estão hoje como `Planejado`. Se um requisito for rebaixado para `Modelado`, o relatório DEVE declarar isso e o motivo; endpoints simulados NÃO DEVEM ser apresentados como implementação completa.

---

## 1. Visão do produto

O EventHub permite que organizações criem e gerenciem eventos acadêmicos e profissionais, publiquem atividades e abram inscrições. Participantes descobrem eventos, inscrevem-se, pagam quando necessário, recebem comunicações, fazem check-in e obtêm certificados quando elegíveis. Organizadores acompanham ocupação, presença e indicadores operacionais.

A plataforma suporta múltiplas organizações. Um evento contém várias atividades, cada uma com horário, preço, capacidade e regras de inscrição próprios.

## 2. Problema e oportunidade

A gestão de eventos exige coordenar programação, capacidade, inscrições, pagamentos, comunicações, presença, certificados e relatórios. O sistema DEVE evitar superlotação sob acessos concorrentes e impedir que falhas em funções secundárias, como notificações, comprometam as inscrições.

O trabalho acadêmico tem também um objetivo arquitetural: projetar e implementar uma solução baseada em microsserviços, justificar os limites dos serviços e validar as decisões com testes reproduzíveis.

## 3. Objetivos

1. Permitir que organizações publiquem eventos e atividades.
2. Permitir que participantes consultem a programação e solicitem e cancelem inscrições.
3. Garantir que a capacidade das atividades nunca seja excedida.
4. Confirmar inscrições pagas somente após aprovação do pagamento.
5. Desacoplar notificações e relatórios das operações essenciais de inscrição.
6. Registrar presença e emitir certificados apenas para participantes elegíveis.
7. Oferecer indicadores operacionais aos organizadores.
8. Demonstrar integração entre serviços em pelo menos duas tecnologias.
9. Tornar o protótipo executável localmente, com configuração e testes documentados.

## 4. Escopo e não objetivos

**Dentro do escopo:** os seis serviços de negócio (ADR-001), a interface web mínima (ADR-010), a infraestrutura local em Docker Compose e a integração com o Asaas Sandbox.

**Fora do escopo:**
- Pagamentos em produção; o protótipo usa somente o Sandbox do Asaas, sem dinheiro real.
- **Estorno e reembolso:** cancelar uma inscrição paga NÃO gera estorno. A inscrição é cancelada e a vaga liberada; a devolução do valor é tratada fora do sistema.
- Kubernetes e nuvem paga; alta disponibilidade de produção.
- Bancos de tecnologias diferentes por serviço.
- Implementação de todos os padrões arquiteturais estudados.
- Canal real de entrega de notificações (ver RF08).
- **Gestão de organizações e vínculos:** não há operação para criar organizações nem vincular ou desvincular organizadores. Organizações e vínculos vêm dos dados de seed do Núcleo, que publicam `organization.member-added.v1` pela outbox (spec S1); `organization.member-removed.v1` permanece no catálogo e é tratado pelos consumidores (T28 o injeta), mas não tem produtor no protótipo.

## 5. Personas, papéis e autorização

### 5.1 Papéis

Os papéis são realm roles do Keycloak (ADR-004).

| Papel | Permissões |
|---|---|
| `PARTICIPANT` | Consulta eventos publicados e atividades; solicita, consulta e cancela as **próprias** inscrições; acompanha o pagamento; consulta os **próprios** certificados. |
| `ORGANIZER` | Cria, edita, publica e cancela eventos e atividades **das organizações a que pertence**; registra check-in nos eventos dessas organizações; consulta indicadores desses eventos. |
| `ADMIN` | Papel reservado à gestão de organizações e vínculos organizador↔organização; no protótipo essa gestão não tem operação, e organizações e vínculos vêm dos dados de seed do Núcleo (§4). **NÃO DEVE** editar eventos de outras organizações nem agir como participante em nome de terceiros. |

### 5.2 Autenticação e autorização

- Autenticação por OIDC, Authorization Code com PKCE, contra o Keycloak. As APIs usam JWT no cabeçalho `Authorization: Bearer`.
- O Gateway valida o JWT; cada serviço DEVE validá-lo novamente e aplicar a autorização de negócio. Cabeçalhos de identidade enviados pelo cliente NÃO DEVEM ser confiados.
- O identificador do usuário é o claim `sub`. Papéis gerais vêm do token; o vínculo organizador↔organização é dado do **Núcleo** (`organization_member`) e é replicado por evento para os serviços que precisam autorizar organizadores (Inscrições e Relatórios; §9).
- A rota do webhook do Asaas é a única rota pública que **não** exige JWT; ela é autenticada pelo token de webhook (§16).
- O realm do Keycloak é versionado como JSON, com usuários de seed para cada papel, sem credenciais reais, e configurado para usar o **e-mail como login** (username). Os usuários de seed têm `id` (o `sub`) fixo, para que o seed do Núcleo vincule o organizador a uma organização: `participant@eventhub.local` = `00000000-0000-4000-8000-000000000001`, `organizer@eventhub.local` = `00000000-0000-4000-8000-000000000002`, `admin@eventhub.local` = `00000000-0000-4000-8000-000000000003`. Um segundo organizador, `organizer2@eventhub.local` = `00000000-0000-4000-8000-000000000004`, é membro da organização "Outra Organização" (`10000000-0000-4000-8000-000000000002`), para provar o isolamento entre organizações (T12). Um segundo participante, `participant2@eventhub.local` = `00000000-0000-4000-8000-000000000005`, permite ao T34 lotar uma atividade e provar o isolamento entre participantes (S13). O seed do Núcleo cria a organização "Organização Demo" (`10000000-0000-4000-8000-000000000001`) com o organizador de seed como membro. Como o login é o e-mail, o realm desliga os listeners de eventos (`"eventsListeners": []`): o `jboss-logging` padrão registraria o `username` de cada login falho no log do contêiner (T26).
- Notificações usa um cliente confidencial com service account (client credentials) e a role `view-users`, para resolver o e-mail por `sub`. O segredo vem de variável de ambiente.
- O perfil do usuário no Keycloak (User Profile) tem como atributos obrigatórios no cadastro: nome, CPF/CNPJ e endereço. Pagamentos usa um cliente confidencial próprio, também com service account e role `view-users`, para ler esses dados por `sub` no momento de criar a cobrança. O segredo vem de variável de ambiente. Cada serviço usa credenciais distintas, e a role NÃO DEVE conceder escrita.
- Pagamentos NÃO DEVE persistir nome, CPF/CNPJ nem endereço: guarda somente o vínculo `participantId` → identificador do cliente no Asaas.

## 6. Requisitos funcionais

### RF01 — Usuários e perfis · P1 · Planejado
Permitir cadastro, autenticação e manutenção de perfis de participantes e organizadores, com permissões diferenciadas.

**Critérios de aceite**
- Um usuário autentica-se pelo fluxo OIDC configurado.
- O sistema diferencia `PARTICIPANT`, `ORGANIZER` e `ADMIN`.
- Operações protegidas rejeitam requisições sem autenticação válida (401) ou com papel insuficiente (403).
- Um participante não acessa dados privados de outro participante.
- Um organizador só administra eventos das organizações a que pertence.
- O cadastro do usuário exige **nome, CPF/CNPJ e endereço** (necessários para a cobrança, RF07). O CPF/CNPJ é validado (formato e dígitos verificadores, por uma SPI do Keycloak, ADR-004) e o cadastro incompleto ou com documento inválido é recusado.
- Esses dados são mantidos como atributos do perfil do usuário no Keycloak (§5.2) e NÃO DEVEM aparecer em eventos, logs ou respostas de APIs a terceiros.

**Nota:** identidade e papéis ficam no Keycloak; dados de domínio ficam no serviço responsável.

### RF02 — Eventos · P1 · Planejado
Permitir criar, editar, publicar e cancelar eventos, associados à organização responsável, com período e informações públicas.

**Critérios de aceite**
- Um organizador autorizado cria e edita eventos de sua organização.
- Um evento contém organização responsável, período e informações públicas.
- Eventos não publicados não aparecem na consulta pública.
- Um organizador não altera eventos de outra organização.
- Publicar ou cancelar um evento publica os eventos correspondentes (§9).
- O evento nasce `DRAFT` e passa a `PUBLISHED` por ação explícita (§8.9). As operações HTTP estão em `contracts/http/core.openapi.yaml` (§9.1).

### RF03 — Programação · P1 · Planejado
Permitir cadastrar atividades vinculadas a eventos, com horários, responsáveis, locais e regras de inscrição.

**Critérios de aceite**
- Uma atividade pertence a um evento.
- Cada atividade tem horário, preço (zero = gratuita), capacidade, janela de inscrição e indicador `waitlistEnabled` próprios.
- Dados inválidos ou incompatíveis com as regras de domínio são rejeitados (por exemplo, término antes do início, capacidade menor que 1, preço negativo). A janela de inscrição é obrigatória, com `registrationOpensAt` < `registrationClosesAt` ≤ `startsAt`.
- Uma atividade publicada é editável livremente até `registrationOpensAt`; a partir daí, só `capacity` e `registrationClosesAt` podem mudar, e alterar os demais campos é recusado como conflito de estado (409).
- Publicar, alterar ou cancelar uma atividade publica `activity.*` (§9). Reduzir a capacidade abaixo das vagas já ocupadas é aceito pelo Núcleo (que não conhece as reservas), mas Inscrições mantém `capacity` igual às vagas ocupadas, registra WARN e publica `activity.capacity-conflict.v1` (ADR-007); a interface do organizador exibe o conflito.
- A atividade nasce `DRAFT` e só pode ser publicada se o evento estiver `PUBLISHED` (§8.9).

### RF04 — Consulta e busca · P1 · Planejado
Permitir consultar eventos publicados, programação, vagas e detalhes das atividades.

**Critérios de aceite**
- Participantes consultam eventos publicados e suas atividades (Núcleo, `GET /api/activities`).
- A disponibilidade vem de Inscrições (`GET /api/activities/{id}/availability`, com `capacity`, `reserved` e a janela de inscrição) e o cliente compõe as duas respostas. Juntas trazem horário, preço e disponibilidade necessários para decidir a inscrição, sem HTTP entre serviços.
- A disponibilidade é lida da réplica de Inscrições e pode atrasar em relação ao Núcleo logo após uma alteração; a reserva é sempre decidida de forma atômica em Inscrições.
- A consulta NÃO expõe dados privados de participantes.

### RF05 — Inscrições · P1 · Planejado
Permitir solicitar inscrição, consultar a situação e cancelar conforme as regras.

**Critérios de aceite**
- A solicitação (`POST /api/registrations`) exige o cabeçalho `Idempotency-Key` e retorna o identificador e o estado da inscrição.
- Repetir a solicitação com a mesma chave não cria inscrição duplicada e retorna a mesma inscrição.
- Um participante só pode ter **uma inscrição ativa** por atividade. "Ativa" é `WAITLISTED`, `PENDING_PAYMENT` ou `CONFIRMED`; apenas `PENDING_PAYMENT` e `CONFIRMED` **ocupam vaga**. A unicidade é garantida por índice único parcial no banco (ADR-007).
- O participante consulta apenas as próprias inscrições.
- Cancelamento é permitido até o início da atividade; cancelamentos válidos atualizam o estado e a disponibilidade (RN04).
- O estado da inscrição segue exclusivamente as transições de §8.1.

### RF06 — Capacidade e lista de espera · P1 (capacidade) / P2 (lista de espera) · Planejado
Respeitar o limite de vagas sob concorrência e permitir lista de espera quando habilitada na atividade.

**Critérios de aceite**
- O total de vagas reservadas e confirmadas nunca ultrapassa a capacidade (ADR-007).
- Testes concorrentes com carga próxima e muito acima da capacidade não produzem overbooking.
- Toda reserva pendente tem prazo de expiração `expiresAt = min(agora + REGISTRATION_TTL, limite da atividade)`, em que `REGISTRATION_TTL` é configurável (padrão 15 minutos) e o limite da atividade é `registrationClosesAt` (obrigatório e no máximo igual a `startsAt`, RF03). Na criação, a janela aberta garante um prazo futuro. Na promoção paga, a regra é a mesma, e a partir de `registrationClosesAt` uma atividade paga não promove (o prazo já teria passado): a fila fica como está e a vaga fica livre, a única exceção ao invariante da fila antes de `startsAt` (ADR-007, S4).
- Sem vaga e com lista de espera habilitada, a inscrição entra em `WAITLISTED`; sem lista de espera, a solicitação é rejeitada com 409. A lista de espera e o estado `WAITLISTED` entram com a S3 (§12.1); na S2, atividade lotada respondia 409 mesmo com `waitlistEnabled`.
- Cancelamento, recusa ou expiração libera a vaga e promove o primeiro da fila (FIFO): atividade gratuita → `CONFIRMED`; paga → `PENDING_PAYMENT` com novo prazo e nova solicitação de pagamento.
- Aumento de capacidade promove da lista de espera, em FIFO, até preencher as vagas novas (ADR-007).

### RF07 — Pagamentos · P1 · Planejado
Para atividades pagas, iniciar uma cobrança pelo serviço Pagamentos, integrado ao Asaas Sandbox, e registrar aprovação, recusa, expiração ou falha.

**Critérios de aceite**
- Atividade gratuita não exige pagamento e a inscrição vai direto a `CONFIRMED`.
- Inscrição paga permanece `PENDING_PAYMENT` até o resultado de pagamento validado.
- Pagamentos cria a cobrança no Asaas Sandbox com `externalReference = registrationId` e `billingType = UNDEFINED` (o pagador escolhe a forma na fatura), e persiste o identificador externo e o `invoiceUrl`; criar a cobrança **não** significa que foi paga. Como o Asaas não documenta chave de idempotência para cobranças, após timeout Pagamentos consulta por `externalReference` antes de recriar.
- Somente pagamento aprovado, confirmado por webhook autenticado e processado idempotentemente, leva à confirmação.
- Pagamento recusado, expirado ou com falha definitiva libera a reserva sem confirmar.
- O webhook do Asaas é mapeado assim: `PAYMENT_CONFIRMED` e `PAYMENT_RECEIVED` → aprovado; `PAYMENT_OVERDUE` → expirado; `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` → recusado (só cartão); `PAYMENT_DELETED` sem efeito se o pagamento já está `CANCELLED`; demais eventos são ignorados. A deduplicação usa o `id` do evento. O endpoint responde 200 para eventos ignorados, duplicados ou já processados (o Asaas interrompe a fila do webhook após 15 falhas consecutivas) e 401 apenas para token inválido.
- A cobrança é emitida para um `customer` do Asaas criado a partir dos dados de cadastro do participante (nome e CPF/CNPJ obrigatórios no Asaas; endereço informado quando disponível). O cliente é criado uma única vez por participante e reutilizado, com `externalReference` = `participantId`; antes de criar, Pagamentos consulta se já existe (a API do Asaas aceita clientes duplicados).
- Se os dados de cadastro estiverem ausentes ou o Asaas os recusar como inválidos, a falha é definitiva (sem retry): o pagamento vai a `FAILED` com `reason = PROFILE_INCOMPLETE` e a vaga é liberada.
- O vencimento da cobrança (`dueDate`) corresponde à data de `expiresAt` no fuso `America/Sao_Paulo` e nunca ultrapassa o limite da atividade (RN08).
- Ao expirar ou cancelar a inscrição, Pagamentos vai a `CANCELLED`: aborta a criação da cobrança se ela ainda não ocorreu, ou a remove no Asaas (§8.2).
- Timeouts, webhooks repetidos e indisponibilidade do provedor são tratados sem estados contraditórios (§16).
- Na recusa, no vencimento e na falha (`REJECTED`, `EXPIRED`, `FAILED`), a consulta do pagamento traz `reason` (`REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE`) e não traz link; o link também some na aprovação tardia de cobrança removida (S5).
- O participante obtém o link de pagamento (`invoiceUrl`) por `GET /api/registrations/{id}/payment`, servido por Pagamentos (o Gateway roteia esse caminho para ele, e Pagamentos autoriza pelo `participantId`). Fica disponível quando Pagamentos concluir a criação da cobrança; antes disso a resposta indica pagamento em preparação.
- Credenciais vêm de variáveis de ambiente e nunca são versionadas.

### RF08 — Notificações · P2 · Planejado
Comunicar inscrição, confirmação, cancelamento, pagamento e alterações relevantes.

**Incremento S6 em desenvolvimento (2026-11-10):** a fatia
`specs/006-registration-notifications/` implementa o registro simulado de confirmação a partir
de `registration.confirmed.v1`, incluindo a confirmação após promoção gratuita. Não assina
`created` ou `promoted` para gerar outro aviso de confirmação. Os demais avisos do catálogo
permanecem pendentes de detalhamento/implementação; RF08 não está integralmente entregue.
Os testes com PostgreSQL, RabbitMQ e Keycloak reais, o smoke com produtor Java e os cenários
de indisponibilidade, duplicata e recuperação de DLQ foram executados nesta fatia. A lista
de casos adicionais pendentes está em `specs/006-registration-notifications/tasks.md`.

**Critérios de aceite**
- Eventos de negócio relevantes (§9) geram solicitações de notificação.
- Indisponibilidade de Notificações não impede confirmar uma inscrição válida (RN05).
- Cada tentativa e falha de entrega é registrada com estado persistido.
- Mensagem repetida não gera efeito duplicado.
- Após a recuperação do consumidor, as mensagens pendentes são processadas.
- O e-mail do destinatário é o **login** do usuário no Keycloak. Notificações resolve o destinatário pelo `participantId` (igual ao `sub` do JWT) consultando a Admin REST API do Keycloak (`GET /admin/realms/{realm}/users/{id}`), com uma service account própria de acesso somente leitura (role `view-users`). Os eventos NÃO carregam o e-mail.
- Falha nessa consulta é tratada como falha de entrega (retry e DLQ) e NÃO afeta a inscrição.

**Segundo incremento S6 (2026-11-12, spec 007):** `registration.created.v1` gera
aviso somente em `WAITLISTED`. Criações `CONFIRMED` e `PENDING_PAYMENT` são
reconhecidas sem entrega. `registration.cancelled.v1` gera aviso ao participante
para os dois motivos do contrato. A confirmação continua em `confirmed`, inclusive
após promoção gratuita. Os avisos registram acontecimentos independentes por
`messageId`, com seus instantes e versões, e podem chegar fora de ordem. Não há
supressão de aviso histórico por estado posterior. Pagamentos, expiração e avisos
gerais continuam pendentes. Evidências em `specs/007-waitlist-cancellation-notifications/`.

**Canal de entrega:** o canal real é fora de escopo; o serviço DEVE registrar a entrega (canal simulado), mantendo estado e tentativas persistidos.

**Limitação:** os eventos trazem apenas identificadores e Notificações não replica atividades, então a mensagem não cita o nome da atividade (ADR-009).

### RF09 — Check-in · P2 · Planejado
Registrar presença de participantes inscritos e evitar registros duplicados. Pertence ao serviço **Inscrições** (ADR-009).

**Critérios de aceite**
- O check-in é associado à inscrição (e, portanto, a participante e atividade) e grava `checkedInAt`.
- Apenas inscrição `CONFIRMED` pode ter presença registrada; outros estados são recusados.
- O check-in é realizado por `ORGANIZER` da organização do evento, autorizado pela réplica de vínculo (§9).
- Um segundo registro do mesmo check-in não duplica a presença e retorna o resultado original.
- O sistema registra resultado e horário, e publica `registration.checked-in.v1`.

### RF10 — Certificados · P2 · Planejado
Emitir certificados, após a atividade, para participantes elegíveis.

**Critérios de aceite**
- Elegível = existe check-in válido na atividade **e** a atividade já terminou.
- Certificado não é emitido antes do término da atividade.
- Participante sem check-in não recebe certificado.
- A unicidade é por `(participantId, activityId)`; reprocessar não gera certificado duplicado.
- A decisão é rastreável: o registro de elegibilidade guarda o evento de presença e a regra aplicada.
- Como não há evento de término de atividade, um job agendado (intervalo configurável) avalia as atividades encerradas e emite os certificados de forma idempotente (ADR-009).
- O participante consulta apenas os próprios certificados.

### RF11 — Relatórios · P2 · Implementação parcial
Disponibilizar aos organizadores indicadores de inscrições, pagamentos, ocupação e comparecimento.

Planejamento iniciado em 2026-11-14 na spec `009-organizer-reports` (S10, issue #17).
O primeiro incremento proposto cobre inscrições, ocupação e pagamentos aprovados,
com tela do organizador. O contrato `contracts/http/reports.openapi.yaml` informa
o início da coleta, a atualização das projeções e a cobertura de cada métrica.
Com a S5 integrada, `EXPIRED` (`registration.expired.v1`) e `PAYMENT_REJECTED` são contagens reais;
esta é derivada de `payment.rejected.v1` sobre a inscrição ainda `PENDING_PAYMENT`, porque a S5 não
publica evento de inscrição para esse estado, e não ocupa vaga. As contagens de pagamentos recusados,
expirados e falhos dependem da interpretação de `reason`, e o comparecimento depende da S8.
O backend Python possui projeções, consumo RabbitMQ e API protegida por JWT,
com validação em PostgreSQL, RabbitMQ e Keycloak reais. Compose e rota do Gateway
estão configurados. A tela possui testes locais, paginação e cobertura parcial.
O fluxo com produtores Java, Gateway e interface foi validado em stack isolada,
incluindo retomada do backlog. Cenários complementares e CI permanecem na spec.

**Critérios de aceite**
- Organizador autorizado consulta indicadores apenas dos eventos de suas organizações.
- Os indicadores incluem total de inscrições por estado, pagamentos aprovados/recusados/expirados, ocupação por atividade e comparecimento.
- Falha temporária em Relatórios não bloqueia inscrições.
- Os dados são alimentados por eventos e têm consistência eventual; a API e a UI DEVEM informar o instante da última atualização.

### RI01 — Interface web mínima · P1 (jornada principal) / P2 (check-in e indicadores) · Planejado
Prover uma interface web (Next.js, ADR-010) para os fluxos principais.

**Critérios de aceite**
- Login e logout pelo Keycloak.
- Participante: listar eventos e atividades, inscrever-se, ver o estado e o pagamento da inscrição, cancelar.
- Organizador: criar e publicar evento e atividade, registrar check-in, ver indicadores.
- A UI exibe `PENDING_PAYMENT` enquanto o pagamento não for confirmado e atualiza o estado por consulta.
- Todo fluxo da UI DEVE ser exercitável diretamente pela API. As operações do Núcleo usadas pela UI estão no contrato HTTP `contracts/http/core.openapi.yaml` (§9.1).
- **Prioridade:** a jornada principal (login, criação e publicação de evento e atividade, consulta, inscrição, estado, pagamento e cancelamento) é P1 e é entregue em fatias, junto com o backend de cada fluxo (S12 a S14, §12.1). As telas de check-in e de indicadores acompanham as specs S8 e S10 e a prioridade de RF09 e RF11 (P2).

## 7. Regras de negócio críticas

- **RN01 — Reserva de vaga:** uma inscrição não pode fazer a ocupação superar a capacidade, inclusive sob solicitações simultâneas (ADR-007).
- **RN02 — Pagamento e confirmação:** em atividade paga, a inscrição só é confirmada após pagamento aprovado. Reservas pendentes expiram após prazo configurável e liberam a vaga.
- **RN03 — Pagamento recusado ou expirado:** a reserva correspondente é liberada, sem confirmação indevida.
- **RN04 — Cancelamento:** cancelamentos válidos atualizam a disponibilidade; com lista de espera, a vaga é oferecida ao próximo por FIFO.
- **RN05 — Notificações desacopladas:** falhas de notificação não desfazem inscrição confirmada.
- **RN06 — Certificados:** emitidos apenas após o término da atividade e para participantes com check-in.
- **RN07 — Segurança:** participantes acessam os próprios dados; organizadores administram apenas eventos de suas organizações.
- **RN08 — Prazo da cobrança:** o vencimento da cobrança coincide com o prazo de expiração da reserva (`expiresAt`), e esse prazo NÃO DEVE ultrapassar o limite definido pela atividade (`registrationClosesAt`). Nenhuma cobrança permanece pagável além do prazo em que a vaga é mantida.

## 8. Fluxos e máquinas de estado

### 8.1 Estados da inscrição

Estados: `WAITLISTED`, `PENDING_PAYMENT`, `CONFIRMED`, `PAYMENT_REJECTED`, `EXPIRED`, `CANCELLED`. A presença é o atributo `checkedInAt` de uma inscrição `CONFIRMED`, não um estado.

| De | Para | Condição | Efeito na vaga |
|---|---|---|---|
| (nova) | `CONFIRMED` | atividade gratuita e há vaga | reserva +1 |
| (nova) | `PENDING_PAYMENT` | atividade paga e há vaga | reserva +1; define `expiresAt` (RN08); emite `payment.requested.v1` |
| (nova) | `WAITLISTED` | sem vaga e `waitlistEnabled` | nenhum |
| (nova) | rejeitada (409) | sem vaga e sem lista de espera | nenhum |
| `WAITLISTED` | `CONFIRMED` / `PENDING_PAYMENT` | vaga liberada (FIFO), conforme gratuita/paga | reserva +1 |
| `WAITLISTED` | `CANCELLED` | cancelamento pelo participante | nenhum |
| `PENDING_PAYMENT` | `CONFIRMED` | `payment.approved.v1` antes de `expiresAt` | mantém a vaga |
| `PENDING_PAYMENT` | `PAYMENT_REJECTED` | `payment.rejected.v1` | libera vaga |
| `PENDING_PAYMENT` | `EXPIRED` | `expiresAt` vencido sem resultado | libera vaga; emite `registration.expired.v1` |
| `PENDING_PAYMENT` | `CANCELLED` | cancelamento pelo participante | libera vaga |
| `CONFIRMED` | `CANCELLED` | cancelamento até o início da atividade | libera vaga |
| `WAITLISTED`, `PENDING_PAYMENT` ou `CONFIRMED` | `CANCELLED` | atividade cancelada (`activity.cancelled.v1`), motivo `ACTIVITY_CANCELLED` (§8.8) | libera vaga, sem promoção |

`PAYMENT_REJECTED`, `EXPIRED` e `CANCELLED` são terminais. Qualquer outra transição DEVE ser recusada: o cancelamento pelo participante de uma inscrição `EXPIRED` ou `PAYMENT_REJECTED` responde 409 `registration-not-cancellable` (S5). `PAYMENT_REJECTED` não tem evento de inscrição; consumidores acompanham pelo `payment.rejected.v1`. Toda liberação de vaga ocorre na mesma transação da mudança de estado (ADR-007) e dispara a promoção do primeiro da fila, exceto no cancelamento da atividade e em atividade paga a partir de `registrationClosesAt` (a vaga fica livre; RF06, S4). Vagas ocupadas são as inscrições `PENDING_PAYMENT` e `CONFIRMED`.

### 8.2 Estados do pagamento

Estados no serviço Pagamentos: `PENDING_CREATION`, `CHARGE_CREATED`, `APPROVED`, `REJECTED`, `EXPIRED`, `FAILED`, `CANCELLED`.

| De | Para | Condição |
|---|---|---|
| (novo) | `PENDING_CREATION` | consumo de `payment.requested.v1` |
| `PENDING_CREATION` | `CHARGE_CREATED` | cobrança criada no Asaas; identificador externo persistido |
| `PENDING_CREATION` | `FAILED` | tentativas esgotadas por indisponibilidade do provedor ou do Keycloak (falha de conexão, tempo esgotado, 5xx ou 429), ou cadastro incompleto (sem nome ou CPF/CNPJ, usuário inexistente ou dados recusados pelo Asaas), este sem novas tentativas |
| `CHARGE_CREATED` | `APPROVED` | webhook de aprovação autenticado e deduplicado |
| `CHARGE_CREATED` | `REJECTED` | webhook de recusa, depois de o Asaas, consultado, não informar a cobrança como paga; a cobrança é removida no Asaas na mesma operação |
| `CHARGE_CREATED` | `EXPIRED` | webhook de expiração da cobrança, nas mesmas condições da recusa |
| `PENDING_CREATION` | `CANCELLED` | `registration.expired.v1` ou `registration.cancelled.v1`; a criação é abortada, sem chamar o Asaas |
| `CHARGE_CREATED` | `CANCELLED` | `registration.expired.v1` ou `registration.cancelled.v1`; cobrança removida no Asaas (`DELETE /v3/payments/{id}`) |
| (novo) | `CANCELLED` | `registration.expired.v1` ou `registration.cancelled.v1` para um `registrationId` desconhecido (mensagem fora de ordem); o `payment.requested.v1` atrasado é ignorado |
| `CANCELLED`, `REJECTED` ou `EXPIRED` | `APPROVED` | webhook de aprovação recebido depois do cancelamento, da recusa ou do vencimento (corrida), conferido no Asaas como na aprovação normal; publica `payment.approved.v1`, que Inscrições ignora e registra (§8.4, item 9) |
| `CHARGE_CREATED` | `CHARGE_CREATED` | `registration.expired.v1` ou `registration.cancelled.v1` com a remoção recusada pelo Asaas e a cobrança já paga: nada muda (log `charge_already_paid`); o webhook de aprovação leva depois a `APPROVED` |

`APPROVED` publica `payment.approved.v1`; `REJECTED`, `EXPIRED` e `FAILED` publicam `payment.rejected.v1` com `reason` (`REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE`). Falha ao ler o perfil no Keycloak (indisponibilidade) segue o regime de `PROVIDER_UNAVAILABLE`: retry limitado e, ao esgotar, `FAILED`. Webhook repetido ou de estado já terminal não altera o estado, exceto a aprovação tardia acima. Erros de configuração (credencial errada, outros 4xx) não levam a `FAILED`: seguem retry e DLQ, e a expiração libera a vaga. A consulta do pagamento traz `reason` em `REJECTED`, `EXPIRED` e `FAILED`, e só mostra o link da fatura em `CHARGE_CREATED` e `APPROVED` com a cobrança não removida no Asaas (a aprovação tardia não traz link). `CANCELLED` não publica evento, pois a inscrição já está terminal. O resultado `APPROVED` é definitivo e não é sobrescrito por webhook posterior.

### 8.3 Consulta e inscrição gratuita
1. O participante autentica-se e consulta eventos e atividades publicados.
2. Seleciona uma atividade gratuita; `POST /api/registrations` com `Idempotency-Key`.
3. Inscrições reserva a vaga atomicamente e cria a inscrição `CONFIRMED` na mesma transação, gravando `registration.created.v1` e `registration.confirmed.v1` na outbox.
4. A outbox publica; Notificações e Relatórios processam de forma independente.

### 8.4 Inscrição paga
1. O participante seleciona uma atividade paga; `POST /api/registrations` com `Idempotency-Key`.
2. Inscrições reserva a vaga, grava `PENDING_PAYMENT` com `expiresAt` e `payment.requested.v1` (e `registration.created.v1`) na outbox, na mesma transação.
3. Pagamentos consome `payment.requested.v1`, lê os dados de cadastro do participante no Keycloak, garante o `customer` no Asaas (§16.2), cria a cobrança no Asaas Sandbox com `externalReference = registrationId`, `billingType = UNDEFINED` e `dueDate` igual à data de `expiresAt` em `America/Sao_Paulo` (RN08), e persiste o identificador externo e o `invoiceUrl` (`CHARGE_CREATED`). Isso **não** confirma a inscrição.
4. O participante consulta `GET /api/registrations/{id}/payment` e paga.
5. O Asaas envia webhook a Pagamentos, que valida o token, deduplica pelo `id` do evento e, para aprovação, consulta a cobrança no Asaas (estado confirmado ou recebido e valor igual ao do pagamento) antes de persistir o resultado (mapeamento no RF07); o conteúdo do webhook nunca basta para aprovar. Pela outbox, publica `payment.approved.v1` ou `payment.rejected.v1`.
6. Inscrições consome o resultado idempotentemente: aprovado dentro do prazo → `CONFIRMED` e `registration.confirmed.v1`; recusado/falho → `PAYMENT_REJECTED`; sem resultado até `expiresAt` → `EXPIRED` por job de expiração, que publica `registration.expired.v1`; Pagamentos então vai a `CANCELLED` (aborta a criação ou remove a cobrança, §8.2). Recusa e expiração liberam a vaga e promovem o primeiro da fila.
7. Timeout ou indisponibilidade: a inscrição permanece `PENDING_PAYMENT` e recuperável; se Pagamentos esgotar as tentativas, publica `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`); se nada acontecer, o prazo expira. Nunca se presume aprovação.
8. Notificações e Relatórios consomem os eventos fora da transação crítica.
A S4 implementou os itens 1 a 6 no caminho aprovado (cobrança, consulta, webhook conferido no provedor, confirmação) e o cancelamento da cobrança (§8.5, item 4). A S5 (`specs/011-payment-failures-expiration/`) implementou a recusa e o vencimento pelo webhook (com consulta e remoção da cobrança), o job de expiração, o esgotamento das tentativas (`FAILED`, `PROVIDER_UNAVAILABLE`), o cadastro incompleto (`PROFILE_INCOMPLETE`) e o item 9.

9. **Pagamento tardio (risco residual).** O `dueDate` do Asaas tem precisão de dia, enquanto `expiresAt` tem precisão de minutos; por isso a cobrança pode continuar pagável depois que a reserva expira, até Pagamentos cancelá-la ao consumir `registration.expired.v1` ou `registration.cancelled.v1`. Resta uma janela de corrida entre o pagamento e o cancelamento. Se `payment.approved.v1` chegar para uma inscrição já `EXPIRED`, `PAYMENT_REJECTED` ou `CANCELLED`, Inscrições NÃO a confirma (a vaga pode ter sido liberada), registra um log estruturado de nível WARN (`late_payment_ignored`, com `registrationId` e `paymentId`), e o pagamento permanece `APPROVED` em Pagamentos para tratamento manual (estorno é fora de escopo, §4). Do lado de Pagamentos, a aprovação conferida no Asaas de um pagamento `CANCELLED`, `REJECTED` ou `EXPIRED` vira `APPROVED` com log WARN `late_payment_recorded` (§8.2). Se o Asaas recusar remover a cobrança porque ela já foi paga, o pagamento fica `CHARGE_CREATED` (`charge_already_paid`) e o webhook de aprovação segue o mesmo caminho.

### 8.5 Cancelamento e promoção
1. O participante cancela (`POST /api/registrations/{id}/cancel`) até o início da atividade.
2. Inscrições muda para `CANCELLED`, libera a vaga e grava `registration.cancelled.v1`.
3. Se havia fila, o primeiro é promovido na mesma transação (§8.1) e `registration.promoted.v1` é publicado; promovido a `CONFIRMED`, ele é seguido de `registration.confirmed.v1`, com `aggregateVersion` maior (ADR-008).
4. Pagamentos, ao consumir `registration.cancelled.v1` (ou `registration.expired.v1`), vai a `CANCELLED`: aborta a criação da cobrança ou a remove no Asaas (§8.2).

### 8.6 Check-in e certificado
1. O organizador autorizado registra o check-in (`POST /api/registrations/{id}/check-in`); a duplicidade é impedida.
2. Inscrições publica `registration.checked-in.v1`.
3. Certificados replica a presença e os horários; após o término da atividade avalia a elegibilidade e emite o certificado uma única vez por `(participantId, activityId)`.

### 8.7 Falha de notificação
1. Inscrições confirma a inscrição e grava o evento na outbox.
2. Notificações está indisponível: a mensagem aguarda na fila; a inscrição permanece confirmada.
3. Após a recuperação, a mensagem é processada, com deduplicação por `messageId`.

### 8.8 Cancelamento de atividade
1. O organizador cancela a atividade; o Núcleo publica `activity.cancelled.v1` pela outbox.
2. Inscrições fecha a atividade para novas inscrições e muda todas as inscrições `WAITLISTED`, `PENDING_PAYMENT` e `CONFIRMED` dela para `CANCELLED` (motivo `ACTIVITY_CANCELLED`), sem promover a fila, publicando um `registration.cancelled.v1` por inscrição.
3. Pagamentos remove as cobranças pendentes (§8.2) e Notificações avisa os participantes.
4. Não há reembolso (§4): inscrições pagas e confirmadas são canceladas sem devolução automática do valor, que é tratada fora do sistema.

### 8.9 Publicação de evento e atividade

Estados de evento e de atividade no Núcleo: `DRAFT`, `PUBLISHED`, `CANCELLED`.

| De | Para | Condição | Efeito |
|---|---|---|---|
| (novo) | `DRAFT` | criação por organizador membro da organização | nenhum evento publicado |
| `DRAFT` | `PUBLISHED` | ação de publicar; para atividade, o evento DEVE estar `PUBLISHED` | `event.published.v1` ou `activity.published.v1` pela outbox |
| `DRAFT` ou `PUBLISHED` | `CANCELLED` | cancelamento (RF02, RF03) | `event.cancelled.v1` ou `activity.cancelled.v1` |

Publicar algo já `PUBLISHED` é idempotente: responde 200 com o recurso e não publica outro evento. Publicar algo `CANCELLED`, ou uma atividade de evento não publicado, é recusado com 409. `CANCELLED` é terminal. Rascunhos só são visíveis a membros da organização.

## 9. Eventos e contratos

O envelope e as regras de versionamento estão no ADR-008. Todos os eventos incluem `messageId`, `type`, `occurredAt`, `correlationId`, `aggregateId` e `aggregateVersion`; identificadores de domínio, como `registrationId`, ficam no payload. O payload DEVE ser mínimo e sem dados pessoais além de identificadores. A ordem de consumo não é garantida: réplicas e projeções aplicam um evento só se `aggregateVersion` for maior que a versão local (ADR-008), e por isso os eventos `activity.*` e `organization.*` carregam o estado completo do agregado. Os serviços que usam outbox (ADR-006) são Núcleo, Inscrições e Pagamentos. O contrato executável de cada evento é o JSON Schema correspondente em `contracts/events/` (ADR-008), validado nos testes dos produtores e dos consumidores.

| Evento (`type`) | Produtor | Consumidores | Payload mínimo |
|---|---|---|---|
| `event.published.v1`, `event.cancelled.v1` | Núcleo | Notificações, Relatórios | `eventId`, `organizationId` |
| `activity.published.v1`, `activity.updated.v1` | Núcleo | Inscrições, Certificados, Relatórios | `activityId`, `eventId`, `organizationId`, `capacity`, `price`, `startsAt`, `endsAt`, `registrationOpensAt`, `registrationClosesAt`, `waitlistEnabled` |
| `activity.cancelled.v1` | Núcleo | Inscrições, Notificações, Certificados, Relatórios | `activityId`, `eventId` |
| `activity.capacity-conflict.v1` | Inscrições | Relatórios, Notificações | `activityId`, `requestedCapacity`, `appliedCapacity`, `reserved` |
| `organization.member-added.v1`, `organization.member-removed.v1` | Núcleo | Inscrições, Relatórios | `organizationId`, `userId` |
| `registration.created.v1` | Inscrições | Relatórios, Notificações | `registrationId`, `activityId`, `participantId`, `status` |
| `registration.confirmed.v1` | Inscrições | Notificações, Relatórios | `registrationId`, `activityId`, `participantId` |
| `registration.promoted.v1` | Inscrições | Notificações, Relatórios | `registrationId`, `activityId`, `participantId`, `status` (`CONFIRMED` ou `PENDING_PAYMENT`; para `CONFIRMED`, seguido de `registration.confirmed.v1`) |
| `registration.cancelled.v1` | Inscrições | Pagamentos, Notificações, Relatórios | `registrationId`, `activityId`, `participantId`, `reason` (`PARTICIPANT_REQUEST` ou `ACTIVITY_CANCELLED`) |
| `registration.expired.v1` | Inscrições | Pagamentos, Notificações, Relatórios | `registrationId`, `activityId`, `participantId` |
| `registration.checked-in.v1` | Inscrições | Certificados, Relatórios | `registrationId`, `activityId`, `participantId`, `checkedInAt` |
| `payment.requested.v1` | Inscrições | Pagamentos | `registrationId`, `participantId`, `amount`, `expiresAt`; `aggregateId` = `registrationId` e a versão do `registration.created.v1` ou `registration.promoted.v1` que o acompanha (não é mudança de estado, ADR-008) |
| `payment.approved.v1` | Pagamentos | Inscrições, Notificações, Relatórios | `registrationId`, `paymentId`, `amount` |
| `payment.rejected.v1` | Pagamentos | Inscrições, Notificações, Relatórios | `registrationId`, `paymentId`, `reason` |

Inscrições e Certificados mantêm réplicas locais construídas por estes eventos (ADR-009); Relatórios mantém projeções. Nenhum desses serviços consulta o banco de outro.

### 9.1 Contratos HTTP

As operações HTTP expostas pelo Gateway são descritas em OpenAPI 3.1 em `contracts/http/` (ADR-008), com erros no formato RFC 9457 (Problem Details, `application/problem+json`) e, em erros de validação, a lista `errors[{field, message}]`. Os nomes de campos seguem o catálogo acima. O primeiro contrato é `contracts/http/core.openapi.yaml` (Núcleo: organizações do usuário, eventos e atividades do organizador), validado nos testes do consumidor (UI, S12) e do produtor (Núcleo, S1). A UI consome também `contracts/http/registrations.openapi.yaml` (Inscrições: disponibilidade, inscrição e consulta das próprias inscrições), validado nos testes do consumidor (UI, S13 e S14; na S14 também o cancelamento) e do produtor (Inscrições, S2 a S4), e `contracts/http/payments.openapi.yaml` (Pagamentos: estado da cobrança e link da fatura da própria inscrição), validado nos testes do consumidor (UI, S14) e do produtor (Pagamentos, S4).

## 10. Requisitos de qualidade

### RQ01 — Evolução independente · P2
Notificações e Certificados DEVERIAM poder ser construídos e implantados sem implantar todo o sistema.
**Verificação:** demonstrar interfaces e configurações próprias; construir e subir cada um isoladamente.

### RQ02 — Escalabilidade seletiva · P2
Consulta e inscrição podem receber até 20× a carga normal na abertura de inscrições, enquanto Certificados permanece quase ocioso.
**Verificação:** a capacidade de 20× não precisa ser comprovada, mas a arquitetura DEVE explicar como consulta/inscrição e consumidores escalam separadamente (consumidores com fila própria; réplica local evita chamada ao Núcleo; ADR-009). Os limites dos testes executados DEVEM ser registrados.

### RQ03 — Disponibilidade e resiliência · P1
Indisponibilidade temporária de Notificações ou Relatórios não impede inscrições.
**Verificação:** parar pelo menos uma dependência e observar o resultado antes e depois da recuperação.

### RQ04 — Consistência · P1
Sem overbooking; reserva, pagamento e confirmação são controlados e recuperáveis.
**Verificação:** teste concorrente e testes de pagamento aprovado, recusado e expirado; reinício do publicador da outbox.

### RQ05 — Interoperabilidade · P1
Serviços em tecnologias diferentes comunicam-se por contratos explícitos.
**Verificação:** fluxo integrado entre serviços Java e Python, com eventos conforme ADR-008 e APIs documentadas em OpenAPI.

### RQ06 — Observabilidade · P1
Rastrear uma inscrição entre os componentes e diagnosticar falhas.
**Verificação mínima:** logs estruturados (JSON) com `correlationId` e `registrationId`, estado da inscrição, erros e eventos publicados e consumidos; o `correlationId` é propagado do pedido HTTP para os eventos. O cabeçalho é `X-Correlation-Id`, gerado no Gateway quando ausente (ADR-011). O `correlationId` é persistido na inscrição, no pagamento e na outbox, para sobreviver ao webhook e ao job de expiração, que não têm requisição do cliente.

### RQ07 — Segurança · P1
Operações protegidas exigem autenticação e autorização; segredos não ficam no repositório nem nos logs.
**Verificação:** testar sem token, com token inválido e com papel insuficiente; credenciais por variáveis de ambiente; busca de segredos no Git e nos logs.

### RQ08 — Operabilidade · P1
O protótipo é reproduzível localmente.
**Verificação:** subir do zero seguindo o README com Docker Compose, com dados de exemplo e um `.env.example` sem segredos reais.

## 11. Arquitetura

A arquitetura está decidida nos ADRs; esta seção só fixa o inventário. O diagrama está em [Arquitetura-Diagrama-C4-N2.mmd](Arquitetura-Diagrama-C4-N2.mmd).

| Componente | Tipo | Tecnologia | ADR |
|---|---|---|---|
| Nginx | Entrada pública (`/`, `/auth/`, `/api/`) | Nginx | 004 |
| Frontend Web | Cliente | Next.js | 010 |
| Keycloak | Identidade | Keycloak (OIDC/JWT) | 004 |
| API Gateway | Validação JWT e roteamento | Spring Cloud Gateway | 004 |
| Núcleo | Serviço de negócio | Java / Spring Boot | 001, 006, 009 |
| Inscrições | Serviço de negócio (inclui check-in) | Java / Spring Boot | 001, 005, 006, 007, 009 |
| Pagamentos | Serviço de negócio | Java / Spring Boot | 001, 005, 006 |
| Notificações | Serviço de negócio | Python / FastAPI | 001, 003 |
| Certificados | Serviço de negócio | Python / FastAPI | 001, 009 |
| Relatórios | Serviço de negócio | Python / FastAPI | 001, 003 |
| RabbitMQ | Mensageria | RabbitMQ | 003, 008 |
| PostgreSQL | Persistência (bancos separados por serviço) | PostgreSQL | 002 |
| Asaas Sandbox | Provedor externo de pagamento | API REST + webhook | — |

Padrões adotados: API Gateway, Database per Service, Publish/Subscribe, Saga orquestrada por Inscrições e Transactional Outbox. **Circuit Breaker não é adotado**, pois não há chamada HTTP síncrona entre serviços no caminho crítico (ADR-003). A chamada de Pagamentos ao Asaas usa timeout e retry limitado (§16).

Cada serviço DEVE expor uma API documentada em OpenAPI e uma verificação de saúde.

## 12. Escopo, prioridades e cortes

Todos os requisitos estão no escopo, com as prioridades indicadas em §6 e §10. Em caso de pressão de prazo, o corte DEVE seguir esta ordem, e cada corte DEVE ser declarado no relatório:

1. **P1 — nunca cortar:** RF01–RF05, RF06 (capacidade), RF07, RI01 (jornada principal); RQ03–RQ08; fluxo de inscrição paga ponta a ponta; teste de concorrência; falha de Notificações; autenticação; Docker Compose.
2. **P2 — cortar do último para o primeiro:** RF11 (Relatórios) → RF10 (Certificados) → RF09 (Check-in) → RF06 (lista de espera) → RF08 (Notificações, exceto a demonstração de RQ03) → RQ01–RQ02.

O alerta do escopo se mantém: implementar seis serviços completos com UI, Asaas, outbox e lista de espera é o maior risco de prazo do projeto (§14).

### 12.1 Plano de specs

A implementação é organizada por **spec**, isto é, por fatia vertical que entrega um comportamento observável de ponta a ponta, e não por serviço. Uma spec pode atravessar vários serviços, e a pasta de um serviço só nasce com o primeiro código que uma spec exigir dele (constituição). Cada spec DEVE listar os RF, RN, RQ, ADRs e testes que cobre. O RF e a RN não são unidades de spec: um RF grande (RF05, RF06, RF07) se divide em mais de uma, e uma RN é um critério de aceite das fatias em que se aplica.

| Spec | Entrega | RF / RN | Testes | Prioridade | Depende de |
|---|---|---|---|---|---|
| **S1** | Núcleo: eventos e atividades publicáveis (inclui Gateway, JWT, outbox e as convenções de logs e contratos) | RF02 (criar, editar, publicar), RF03 (criar, editar, publicar), RF01 (papéis), RN07 | T01, T11, T12, T14, T15, T21, T29 | P1 | — |
| **S2** | Inscrição gratuita com reserva atômica | RF03 (redução de capacidade abaixo das vagas ocupadas), RF04, RF05, RF06 (capacidade), RN01 | T02, T08, T16, T28, T27 (só a redução) | P1 | S1 |
| **S3** | Cancelamento e lista de espera | RF05 (cancelar), RF06 (fila), RN04 | T18, T27 (só o aumento e a promoção da fila) | P1 (cancelamento) / P2 (fila) | S2 |
| **S4** | Inscrição paga: cobrança e confirmação | RF07 (cobrança, aprovação e cancelamento da cobrança), RF06 (promoção paga), RN02 | T03, T04, T05, T26 | P1 | S2, S3 |
| **S5** | Recusa, expiração, provedor fora e pagamento tardio | RF07, RN02, RN03, RN08 | T06, T07, T17, T22, T23, T31, T32 | P1 | S4 |
| **S6** | Notificações (primeiro serviço Python) | RF08, RN05 | T09, T10, T13, T24 | P2 (a demonstração do RQ03 é P1) | S2 |
| **S7** | Cancelamento de evento e de atividade | RF02 (cancelar), RF03 (cancelar), §8.8 | T30 | P2 | S3, S5 |
| **S8** | Check-in | RF09 | T19 | P2 | S2 |
| **S9** | Certificados | RF10, RN06 | T20 | P2 | S8 |
| **S10** | Relatórios | RF11 | (T09, isolamento) | P2 | S2 |
| **S11** | Cadastro com validação de CPF/CNPJ (SPI do Keycloak) | RF01 | T25 | P2 | S1 |
| **S12** | Interface web A: login, logout e área do organizador (criar e publicar evento e atividade) | RI01 | T33 | P1 | S1 |
| **S13** | Interface web B: jornada do participante (consulta, disponibilidade, inscrição gratuita e estado) | RI01 | T34 | P1 | S2 |
| **S14** | Interface web C: pagamento e cancelamento pelo participante | RI01 | T35 | P1 | S3, S4 |
| **S15** | Proteção do cadastro aberto contra abuso: limite de cadastros e de tentativas de login por origem e outras defesas contra criação em massa de contas e organizações (proposta; achado na spec 012, ainda sem spec) | RQ07, RF01 | (a definir na spec) | P2 | S11 |

- **Ordem sugerida:** S1; depois S2 e S12 **em paralelo** (a UI A depende só da S1); S13; S6; S4; S5; S3; S14; e em seguida S7 a S11 (a S15, proposta, depois da S11). A primeira fatia da UI (S12) valida cedo o fluxo OIDC com PKCE atrás do Nginx (ADR-010), e o Python (S6) entra cedo para provar a interoperabilidade Java e Python (RQ05).
- **UI por fatias:** a UI é entregue junto com o backend de cada fluxo (S12 a S14), não no fim. As telas de check-in e de indicadores fazem parte das specs S8 e S10.
- **Ordem de corte (§12):** Relatórios (S10, com a tela de indicadores) → Certificados (S9) → Check-in (S8, com a tela) → lista de espera (parte da S3) → Notificações (S6, exceto a demonstração do RQ03). As specs S12 a S14 são P1 e não entram no corte. Cortar uma spec é remover uma linha desta tabela e declarar o corte no relatório.
- **Testes transversais** (T11, T12, T21, T26, T32) valem como critério de aceite em toda spec que os toca, além da primeira em que aparecem.
- **Fora de spec:** o RQ01 (implantação independente) e o RQ02 (escalabilidade seletiva) são evidências para o relatório, não funcionalidades.
- **Regra de cobertura:** todo teste (§13) e todo RF, RN e RQ de funcionalidade tem ao menos uma spec (coluna "Spec" do §15). Ao criar, dividir ou remover uma spec, a matriz DEVE ser atualizada no mesmo PR.

## 13. Estratégia de testes e evidências

Os testes automatizados de pagamento usam um **stub do Asaas** que dispara o webhook localmente. O Asaas Sandbox real é usado na demonstração e em testes de integração opcionais.

| ID | Cenário | Resultado esperado | Evidência |
|---|---|---|---|
| T01 | Consulta de atividade publicada | Detalhes e disponibilidade retornados | Teste de API/log |
| T02 | Inscrição gratuita | Inscrição `CONFIRMED` e vaga reservada | Resposta e registro persistido |
| T03 | Cobrança criada | Inscrição permanece `PENDING_PAYMENT`; identificador externo persistido | Estado persistido |
| T04 | Webhook de aprovação | Inscrição `CONFIRMED` | Webhook validado, estado e evento |
| T05 | Webhook inválido ou repetido | Sem confirmação indevida nem efeito duplicado; evento ignorado ou repetido responde 200 | Teste de autenticação e idempotência |
| T06 | Pagamento recusado | Reserva liberada; `PAYMENT_REJECTED` | Teste e log |
| T07 | Pagamento expirado | Reserva liberada; `EXPIRED` | Teste controlado com TTL curto |
| T08 | Concorrência no limite de vagas | `reserved` nunca supera `capacity`; inscrições `PENDING_PAYMENT` + `CONFIRMED` = `reserved` | Relatório do teste concorrente |
| T09 | Notificações indisponíveis | Inscrição continua confirmada; processada após recuperação | Log/estado antes e depois |
| T10 | Mensagem duplicada | Nenhum efeito de negócio duplicado | Teste idempotente |
| T11 | Token ausente/inválido | Operação protegida recusada | Resposta HTTP |
| T12 | Papel insuficiente / organização alheia | Ação recusada | Resposta HTTP |
| T13 | Serviços Java e Python | Fluxo integrado funciona | Execução e logs correlacionados |
| T14 | Inicialização limpa | Stack sobe seguindo o README | Passos reproduzíveis |
| T15 | Reinício do publicador da outbox | Eventos pendentes são publicados | Log e fila |
| T16 | `Idempotency-Key` repetida | Mesma inscrição, sem duplicata | Resposta e registro |
| T17 | Provedor de pagamento indisponível/timeout | `PENDING_PAYMENT` recuperável; após esgotar tentativas, vaga liberada; após timeout a cobrança não é duplicada (consulta por `externalReference`) | Teste com stub |
| T18 | Cancelamento com fila de espera | Vaga liberada e primeiro da fila promovido (FIFO) | Teste |
| T19 | Check-in duplicado ou sem inscrição `CONFIRMED` | Presença não duplicada; check-in recusado | Teste |
| T20 | Certificado | Emitido só após término, só com check-in, uma vez | Teste |
| T21 | Segredos | Nenhuma credencial no Git nem nos logs | Busca automatizada |
| T22 | Prazo da reserva e da cobrança | `expiresAt` nunca excede o limite da atividade; `dueDate` = data de `expiresAt`; inscrição com prazo já vencido é rejeitada (422) | Teste com atividade próxima do encerramento |
| T23 | Pagamento aprovado após expiração ou cancelamento | Inscrição não é confirmada; log `late_payment_ignored`; cobrança cancelada ao expirar | Teste com stub e log |
| T24 | Falha na resolução do e-mail (Keycloak indisponível) | Entrega repetida e enviada à DLQ se esgotar; inscrição inalterada | Teste e log |
| T25 | Participante com dados de cadastro incompletos ou CPF/CNPJ inválido | Cadastro recusado; se o dado faltar na cobrança, `payment.rejected` com `PROFILE_INCOMPLETE` e vaga liberada | Teste com stub |
| T26 | Cliente Asaas e dados pessoais | Cliente criado uma vez por participante e reutilizado; nenhum nome, CPF/CNPJ, endereço ou e-mail em eventos, logs ou banco de Pagamentos | Teste e busca automatizada |
| T27 | Capacidade alterada | Reduzir abaixo de `reserved` (S2): a capacidade efetiva passa a `reserved`, a pedida continua guardada, com WARN e `activity.capacity-conflict.v1`; aumentar promove a fila em FIFO (S3) | Teste e log |
| T28 | Eventos fora de ordem nas réplicas | `member-removed` antes de `member-added`, e `activity.updated` antigo reprocessado depois de um novo: estado final correto | Teste com mensagens reordenadas |
| T29 | Outbox sem confirmação do broker | Nack ou mensagem não roteável mantém a linha pendente; só é marcada publicada após o confirm | Teste e log |
| T30 | Cancelamento de atividade | Inscrições ativas viram `CANCELLED` (`ACTIVITY_CANCELLED`), cobranças removidas, fila sem promoção | Teste |
| T31 | Expiração antes da criação da cobrança | `registration.expired` com o pagamento em `PENDING_CREATION` não cria cobrança; recebido antes de `payment.requested`, deixa o pagamento `CANCELLED` | Teste com stub |
| T32 | `correlationId` no webhook e no job de expiração | Logs de webhook, evento e expiração trazem o mesmo `correlationId` do pedido original | Logs correlacionados |
| T33 | UI: login, logout e área do organizador | Login e logout pelo Keycloak (PKCE) atrás do Nginx; organizador cria e publica evento e atividade pela UI; usuário sem o papel não acessa a área do organizador | Teste de ponta a ponta no navegador |
| T34 | UI: jornada do participante | Participante consulta atividades e disponibilidade, inscreve-se em atividade gratuita e vê o estado `CONFIRMED`; atividade lotada exibe indisponibilidade | Teste de ponta a ponta no navegador |
| T35 | UI: pagamento e cancelamento | Inscrição paga exibe `PENDING_PAYMENT` e o link da fatura, só passa a `CONFIRMED` após o resultado do pagamento, e o participante cancela pela UI | Teste de ponta a ponta no navegador |

## 14. Riscos, restrições e questões em aberto

**Riscos**
- **Escopo excessivo:** seis serviços completos, UI, Asaas, outbox e lista de espera. Mitigação: prioridades e ordem de corte em §12.
- **Overbooking:** verificação só na aplicação falha sob concorrência. Mitigação: ADR-007.
- **Perda de evento:** gravar e publicar em operações separadas. Mitigação: ADR-006.
- **Webhooks do provedor:** repetidos, atrasados ou fora de ordem. Mitigação: autenticação, deduplicação e estados terminais definitivos (§8.2).
- **Disponibilidade do Sandbox:** testes dependeriam de serviço externo. Mitigação: stub nos testes automatizados.
- **Webhook em ambiente local:** o Asaas precisa de URL pública. Mitigação: túnel (ngrok ou cloudflared) apenas na demonstração; o endpoint a expor é `/api/webhooks/asaas`.
- **Duplicidade:** consumidores e comandos DEVEM ser idempotentes.
- **Consistência eventual:** Relatórios, Notificações, réplicas de atividade e vínculo de organização podem atrasar em relação à origem.
- **Segredos:** chave de API e token do webhook ficam em variáveis de ambiente, nunca versionados.
- **Cadastro aberto sem proteção contra abuso:** com o auto-cadastro e o papel de organizador concedido sem aprovação (S11), um script pode criar contas e organizações em massa. No protótipo o risco é aceito; a mitigação proposta é a S15 (limite de taxa, captcha ou equivalente no Keycloak).

- **Pagamento tardio:** mitigado por RN08 (vencimento = prazo da reserva) e pelo cancelamento da cobrança na expiração. Persiste uma janela residual de corrida e a diferença de precisão entre `dueDate` (dia) e `expiresAt` (minutos); o tratamento está em §8.4, item 9.
- **Dependência do Keycloak em Notificações:** a resolução do e-mail depende da Admin API; falhas seguem o regime de retry e DLQ, sem impacto nas inscrições.

- **Dados pessoais (nome, CPF/CNPJ, endereço):** são dados pessoais sensíveis em contexto de LGPD. Ficam apenas no Keycloak; Pagamentos os lê sob demanda e não os persiste; não circulam em eventos nem em logs (T26). O protótipo usa CPFs fictícios válidos nos usuários de seed. Nome, CPF/CNPJ e endereço (e só eles; nem e-mail nem telefone) são compartilhados com o Asaas, que atua como operador da cobrança: é tratamento previsto, limitado ao necessário para criar o cliente e a cobrança, com as notificações do Asaas desligadas (S4).
- **Credencial do broker:** cada serviço usa um usuário próprio, com privilégio mínimo (ADR-003, S4); o vazamento da credencial de Pagamentos ou da de administração ainda permitiria forjar um resultado de pagamento. Sem TLS no broker, as credenciais trafegam em claro na rede interna do Compose.
- **Dependência do Keycloak em Pagamentos:** indisponibilidade do Keycloak impede criar a cobrança; segue retry limitado e `FAILED`, sem impacto nas demais operações.
- **Ordem de consumo:** retry e reentrega reordenam as mensagens. Mitigação: `aggregateVersion` com tombstones nas réplicas (ADR-008).
- **SPI do Keycloak:** a validação dos dígitos verificadores de CPF/CNPJ exige um módulo Java extra, compilado para o JDK da imagem do Keycloak (ADR-004). Até lá o realm valida só o formato.

**Questões em aberto:** nenhuma no momento.

## 15. Matriz de rastreabilidade

| Requisito | Serviço(s) | ADR | Testes | Spec |
|---|---|---|---|---|
| RF01 | Keycloak, Gateway, todos | 004 | T11, T12, T25 | S1, S11 |
| RF02 | Núcleo | 001, 004, 008 | T12, T33 | S1, S7, S12 |
| RF03 | Núcleo, Inscrições (capacidade) | 001, 007, 008, 009 | T01, T27, T30, T33 | S1, S2, S7, S12 |
| RF04 | Núcleo, Inscrições (disponibilidade) | 001, 009 | T01, T34 | S1, S2, S13 |
| RF05 | Inscrições | 005, 007 | T02, T16, T34, T35 | S2, S3, S13, S14 |
| RF06 | Inscrições | 007, 009 | T08, T18, T27, T34, T35 | S2, S3, S4, S13, S14 |
| RF07 | Inscrições, Pagamentos, Keycloak | 004, 005, 006, 011 | T03–T07, T15, T17, T22, T23, T25, T26, T31, T35 | S4, S5, S14 |
| RF08 | Notificações, Keycloak | 003, 004, 008 | T09, T10, T24 | S6 (parcial: specs 006 e 007; pagamentos e demais avisos pendentes) |
| RF09 | Inscrições | 009 | T19 | S8 |
| RF10 | Certificados | 009 | T20 | S9 |
| RF11 | Relatórios | 003, 004, 008, 009 | T09 (isolamento), T10, T11, T12, T13, T28 | S10 (spec 009, parcial: inscrições por estado, ocupação, pagamentos aprovados e tela; falhas de pagamento e comparecimento pendentes) |
| RI01 | Frontend | 004, 008, 010 | T33, T34, T35 (e os fluxos via API, T13) | S12, S13, S14 |
| RN01 | Inscrições | 007 | T08 | S2 |
| RN02, RN03 | Inscrições, Pagamentos | 005, 011 | T04, T06, T07, T35 (RN02 pela interface) | S4, S5, S14 |
| RN04 | Inscrições | 007, 009 | T18, T35 | S3, S14 |
| RN05 | Inscrições, Notificações | 003, 005 | T09 | S6 |
| RN06 | Certificados | 009 | T20 | S9 |
| RN07 | Todos | 004 | T11, T12 | S1, S8, S10 |
| RN08 | Inscrições, Pagamentos | 005, 011 | T22, T23 | S5 |
| RQ01 | Notificações, Certificados | 001 | T14 | — (evidência) |
| RQ02 | Inscrições, Núcleo | 001, 009 | evidência de arquitetura | — (evidência) |
| RQ03 | Notificações, Relatórios | 003 | T09 | S6 |
| RQ04 | Núcleo, Inscrições, Pagamentos | 003, 005, 006, 007, 011 | T04–T08, T15, T28, T29, T31 | S2, S4, S5 |
| RQ05 | Todos | 003, 008 | T13 | S6 |
| RQ06 | Todos | 011 | T13, T32 | Todas (verificação em S5) |
| RQ07 | Todos | 003, 004 | T11, T12, T21, T26 | Todas (base em S1; credencial do broker por serviço em S4; proteção do cadastro em S15, proposta) |
| RQ08 | Infraestrutura | 002 | T14 | S1 |

## 16. Integração com Asaas Sandbox

### 16.1 Configuração

O serviço Pagamentos DEVE usar:

`ASAAS_BASE_URL=https://api-sandbox.asaas.com/v3`

- `ASAAS_API_KEY`: chave de API, por variável de ambiente ou arquivo `.env` ignorado pelo Git.
- `ASAAS_WEBHOOK_TOKEN`: segredo de autenticação do webhook, configurado separadamente.
- Credenciais NÃO DEVEM estar no código, no frontend, nos logs, em imagens Docker ou no repositório. O protótipo NÃO DEVE chamar o ambiente de Produção.
- Os parâmetros `REGISTRATION_TTL` (padrão 15 min), número de tentativas e backoff da criação de cobrança e do consumo de eventos são configuráveis por ambiente.

### 16.2 Responsabilidades

- **Inscrições:** dono da reserva, da capacidade e do estado final da inscrição.
- **Pagamentos:** dono da tentativa de pagamento e do vínculo com o identificador externo da cobrança e do cliente (`participantId` → `customer` do Asaas). Os dados do pagador vêm do Keycloak (§5.2).
- **Asaas Sandbox:** provedor que cria cobranças e gera eventos de pagamento.
- **Webhook:** o endpoint `POST /api/webhooks/asaas` valida o token de webhook (o Asaas envia o `authToken` configurado no cabeçalho `asaas-access-token`; o token deve ter de 32 a 255 caracteres, sem espaços, e não pode ser a chave de API), deduplica o evento pelo `id`, mapeia o tipo (RF07) e persiste o resultado antes de publicar `payment.approved.v1` ou `payment.rejected.v1` pela outbox. Responde 200 para eventos ignorados, duplicados ou já processados.
- **Nginx/Gateway:** a rota do webhook é exceção à validação de JWT e é a única autenticada por token de webhook.

**Vencimento da cobrança:** o `dueDate` do Asaas é uma data (`AAAA-MM-DD`), sem hora. Pagamentos DEVE enviar a data de `expiresAt` no fuso `America/Sao_Paulo` (em UTC, uma inscrição feita à noite viraria o dia seguinte), que nunca excede o limite da atividade (RN08). Como `expiresAt` tem precisão de minutos e o vencimento, de dia, a cobrança pode continuar pagável após a reserva expirar; por isso Pagamentos vai a `CANCELLED` ao consumir `registration.expired.v1` ou `registration.cancelled.v1` (aborta a criação ou remove a cobrança, §8.2), e o resultado tardio segue §8.4, item 9.

A confirmação NUNCA ocorre por criar a cobrança ou por receber resposta de criação bem-sucedida. Em timeout ou indisponibilidade, a tentativa é refeita com backoff limitado; como o Asaas não documenta chave de idempotência para cobranças, antes de recriar Pagamentos consulta por `externalReference = registrationId`. Ao esgotar as tentativas, o pagamento vai a `FAILED` (§8.2).

### 16.3 Modos de execução
- **Testes automatizados:** stub do Asaas, que simula criação de cobrança e dispara webhooks (aprovação, recusa, expiração, repetição, token inválido, timeout, indisponibilidade). No Compose local, o `invoiceUrl` do stub abre uma página de fatura (`{STUB_PUBLIC_URL}/i/{id}`, com valor, vencimento e o botão "Pagar"), que dispara o mesmo `PAYMENT_CONFIRMED` do webhook; o T35 paga por ela no navegador (S14). É infraestrutura de teste, não contrato.
- **Demonstração:** Asaas Sandbox real com túnel público apontando para `/api/webhooks/asaas`.

### 16.4 Testes mínimos específicos
1. Criar cobrança e persistir o identificador externo (T03).
2. Confirmar que a inscrição não é confirmada na criação da cobrança (T03).
3. Receber webhook de aprovação autenticado e confirmar a inscrição (T04).
4. Reenviar o webhook e comprovar idempotência (T05).
5. Rejeitar webhook com token inválido (T05).
6. Exercitar recusa, expiração, timeout e indisponibilidade do provedor (T06, T07, T17).
7. Verificar que credenciais não aparecem no Git nem nos logs (T21).
8. Confirmar que um evento ignorado ou duplicado recebe resposta 200 (T05) e que a cobrança não é duplicada após timeout (T17).

### 16.5 Referências técnicas
- Asaas — Sandbox: https://docs.asaas.com/docs/sandbox
- Asaas — Autenticação: https://docs.asaas.com/docs/autentica%C3%A7%C3%A3o-1
- Asaas — Visão geral da API: https://docs.asaas.com/docs/visao-geral

## 17. Entregáveis acadêmicos relacionados

- Relatório arquitetural com forças, atributos de qualidade, decomposição, diagramas, dados, contratos, padrões, ADRs e trade-offs.
- Repositório com código-fonte, instruções de execução, configuração, dados de teste e documentação das APIs.
- Evidências reproduzíveis de validação: testes, logs, capturas de tela ou resultados.
- Demonstração e defesa oral com participação dos integrantes.
- Breve declaração sobre o uso de IA generativa, se utilizada, e verificação das referências citadas.

## 18. Referência de origem

Este documento foi organizado a partir do enunciado **"TRABALHO 2 — WAVE 4: EventHub: Designing and Implementing a Microservices-Based System"**, da disciplina Arquitetura de Software. As decisões de arquitetura e de escopo são da equipe e estão registradas nos ADRs; elas complementam, e não substituem, as exigências do enunciado.
