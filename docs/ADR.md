# Architecture Decision Records (ADR) — EventHub

**Versão:** 1.0
**Status do documento:** Vigente — decisões aceitas pela equipe
**Sistema:** EventHub — plataforma de gestão de eventos acadêmicos e profissionais
**Documentos relacionados:** [PRD](PRD.md) · [Diagrama C4 N2](Arquitetura-Diagrama-C4-N2.mmd)

Este documento é normativo. As palavras DEVE, NÃO DEVE, DEVERIA e PODE são usadas conforme a RFC 2119. Quando a implementação divergir de um ADR, o ADR DEVE ser atualizado (nova versão ou ADR substituto) antes da divergência ser considerada válida.

## Índice

| ADR | Título | Status |
|---|---|---|
| ADR-001 | Arquitetura baseada em microsserviços | Aceita |
| ADR-002 | Banco de dados por serviço | Aceita |
| ADR-003 | Comunicação HTTP e RabbitMQ | Aceita |
| ADR-004 | Identidade com Keycloak e entrada via Nginx + Spring Cloud Gateway | Aceita |
| ADR-005 | Consistência da inscrição paga: Saga orquestrada por Inscrições | Aceita |
| ADR-006 | Transactional Outbox | Aceita |
| ADR-007 | Reserva atômica de vagas | Aceita |
| ADR-008 | Contrato e versionamento de eventos | Aceita |
| ADR-009 | Check-in em Inscrições e réplica local de dados de atividade | Aceita |
| ADR-010 | Interface web com Next.js | Aceita |
| ADR-011 | Observabilidade: logs estruturados e correlationId | Aceita |
| ADR-012 | Stack tecnológico e versões | Aceita |

---

## ADR-001 — Arquitetura baseada em microsserviços

**Status:** Aceita

### Contexto
O EventHub gerencia eventos, atividades, inscrições, pagamentos, notificações, check-in, certificados e relatórios. A arquitetura precisa permitir escala seletiva (RQ02: consulta e inscrição com até 20× de carga, Certificados quase ocioso), evolução independente (RQ01) e isolamento de falhas (RQ03).

### Decisão
Organizar o sistema em seis microsserviços por capacidade de negócio:

| Serviço | Responsabilidade | Tecnologia |
|---|---|---|
| **Núcleo** | Eventos, atividades, programação, organizações e vínculo organizador↔organização | Java / Spring Boot |
| **Inscrições** | Inscrições, reservas, capacidade, cancelamento, lista de espera e **check-in** (ADR-009) | Java / Spring Boot |
| **Pagamentos** | Tentativas de pagamento, integração com Asaas Sandbox e webhooks | Java / Spring Boot |
| **Notificações** | Comunicações decorrentes de eventos de negócio | Python / FastAPI |
| **Certificados** | Elegibilidade e emissão de certificados | Python / FastAPI |
| **Relatórios** | Projeções de leitura e indicadores | Python / FastAPI |

Componentes de infraestrutura que NÃO são serviços de negócio: **Keycloak** (identidade), **Nginx** (entrada pública), **Spring Cloud Gateway** (validação JWT e roteamento, sem dados de negócio), **RabbitMQ** e **PostgreSQL**. O **Frontend Web** (Next.js, UI mínima, ADR-010) é cliente das APIs e não possui dados de negócio.

### Alternativas consideradas
1. Monólito modular.
2. Um serviço por requisito funcional.
3. Microsserviços por capacidade de negócio.

Escolhida a terceira por equilibrar autonomia, coesão e complexidade. A decisão de implementar os seis serviços completos é de escopo (ver PRD §11); ela aumenta o risco de prazo, mas não altera a decomposição.

### Consequências
**Positivas:** implantação e escala seletivas; responsabilidades claras; isolamento parcial de falhas; duas tecnologias (Java e Python) integradas por contratos explícitos (RQ05).
**Negativas:** complexidade operacional, falhas de rede, consistência eventual, necessidade de contratos versionados (ADR-008).

### Validação
- Fluxo ponta a ponta atravessando pelo menos três serviços e duas tecnologias.
- Falha de Notificações não desfaz inscrição confirmada.
- Notificações e Certificados constroem e sobem de forma independente (RQ01).

---

## ADR-002 — Banco de dados por serviço

**Status:** Aceita

### Contexto
Tabelas compartilhadas criariam dependência de esquema e permitiriam que um serviço alterasse dados de outro.

### Decisão
Adotar **Database per Service**: cada serviço é dono dos seus dados. Em desenvolvimento local, UM contêiner PostgreSQL PODE hospedar bancos separados, com usuário e permissões distintos por serviço. Um serviço NÃO DEVE ler ou escrever no banco de outro.

| Serviço | Dados próprios |
|---|---|
| Núcleo | eventos, atividades, organizações, `organization_member` (com tombstones e versão), `outbox` |
| Inscrições | inscrições (com `version` e `correlation_id`), `activity_capacity` e `organization_member` (réplicas versionadas, ADR-009), lista de espera, check-ins, `outbox`, `processed_events` |
| Pagamentos | tentativas de pagamento, vínculo com identificadores Asaas (cobrança e `customer` por `participantId`), `outbox`, `processed_events` |
| Notificações | estado e tentativas de entrega, `processed_events` |
| Certificados | réplica de presenças e horários, elegibilidade, certificados emitidos, `processed_events` |
| Relatórios | projeções de leitura, `processed_events` |

Dados de outro serviço chegam apenas por API ou por evento (réplicas e projeções), nunca por consulta direta ao banco.

### Alternativas consideradas
1. Banco e tabelas compartilhados.
2. Instância física separada por serviço.
3. Instância local compartilhada com bancos e permissões separados.

Escolhida a terceira.

### Consequências
**Positivas:** propriedade clara dos dados; evolução independente.
**Negativas:** sem transações entre serviços (ver ADR-005); consultas agregadas exigem projeções; réplicas locais têm consistência eventual.

### Validação
- Cada serviço usa sua própria string de conexão e credenciais.
- Nenhum serviço consegue conectar ao banco de outro com suas credenciais.
- O ambiente é recriado do zero localmente.

---

## ADR-003 — Comunicação HTTP e RabbitMQ

**Status:** Aceita

### Contexto
Consultas e comandos interativos precisam de resposta imediata. Notificações, relatórios, pagamentos e certificados podem ocorrer depois da operação principal, e falhas neles não devem bloquear inscrições.

### Decisão
- **HTTP/REST** para consultas e comandos de cliente (via Nginx → Gateway → serviço). Serviços NÃO DEVEM chamar-se por HTTP no caminho crítico da inscrição.
- **RabbitMQ (Publish/Subscribe)** para toda comunicação entre serviços: eventos de domínio e o par comando/resultado da Saga de pagamento (`payment.requested.v1`, `payment.approved.v1`, `payment.rejected.v1`). `payment.requested.v1` é um **comando** (endereçado só a Pagamentos), publicado na exchange do produtor (`registrations.events`) para manter uma topologia por produtor; apenas a fila de Pagamentos tem binding para ele.
- Exchange do tipo **topic** por domínio (`core.events`, `registrations.events`, `payments.events`); cada consumidor tem fila própria e durável (`<serviço>.<domínio>`).
- Consumidores DEVEM ser idempotentes (deduplicação por `messageId`, ADR-008).
- **Retry com backoff e DLQ por consumidor.** O RabbitMQ não tem backoff nativo, então a topologia usa filas de retry com TTL e dead-letter exchange. Ao falhar, o consumidor republica a mensagem em `<fila>.retry.<n>` (TTL de 5 s, 30 s e 2 min, configuráveis) e confirma a original; cada fila de retry devolve a mensagem à fila principal por dead-letter quando o TTL expira. A tentativa é contada por um cabeçalho próprio, `x-attempt`, que o consumidor incrementa ao republicar (o RabbitMQ não preserva o `x-death` numa mensagem republicada pelo cliente: na S2 o contador ficou preso na segunda tentativa); esgotadas as três, a mensagem é publicada em `<fila>.dlq`, onde fica retida para análise e reprocessamento manual. O consumidor republica no retry e na DLQ pela exchange direta própria `<fila>.retry`, nunca pela exchange padrão, e as filas de retry devolvem a mensagem à fila principal por dead-letter na mesma exchange (a fila principal fica ligada a ela pelo próprio nome), porque o broker exige `write` na exchange de dead-letter ao declarar a fila (S4). Os consumidores declaram a própria topologia ao subir (fila, filas de retry, DLQ e `<fila>.retry`) e só ligam a fila às exchanges alheias: as três exchanges de eventos são criadas pelo provisionamento do broker (abaixo), antes de qualquer serviço. Em Inscrições: `registrations.core` (fila de entrada, que também recebe `payment.approved.v1` e, desde a S5, `payment.rejected.v1` de `payments.events`), `registrations.core.retry.1` a `.3`, `registrations.core.dlq` e a exchange `registrations.core.retry`; em Pagamentos: `payments.registrations` (`payment.requested.v1`, `registration.cancelled.v1` e, desde a S5, `registration.expired.v1` de `registrations.events`) com a mesma estrutura; na criação da cobrança, o esgotamento das tentativas por indisponibilidade do Asaas ou do Keycloak não vai à DLQ: o pagamento vai a `FAILED` com `payment.rejected.v1` (`PROVIDER_UNAVAILABLE`, S5); em Notificações: `notifications.registrations` (`registration.confirmed.v1`, `registration.created.v1` e `registration.cancelled.v1`), também com a mesma estrutura. Java (Spring AMQP) e Python (`aio-pika`) DEVEM implementar a mesma.
- **Um usuário do broker por serviço, com privilégio mínimo (S4, FR-034).** Núcleo, Inscrições, Pagamentos e Notificações conectam com usuários próprios (`core`, `registrations`, `payments`, `notifications`), sem tag de administração: cada um configura e escreve só nos recursos com o próprio prefixo e lê só as próprias filas e as exchanges que consome (ligar uma fila exige `write` na fila e `read` na exchange, então ligar não permite publicar). Nenhum usuário recebe `amq.default`, que deixaria entregar um `payment.approved.v1` forjado direto na fila de Inscrições. A credencial de administração fica só para o provisionamento e as filas de inspeção. O provisionamento é `infra/rabbitmq/provision.sh` (rabbitmqadmin da imagem do RabbitMQ, idempotente), executado pelo serviço de uma execução `rabbitmq-init` no Compose e pelos testes de integração; os serviços sobem depois dele. Sem arquivo de definições versionado, para não pôr hash de senha no repositório. Risco aceito: o vazamento da credencial de Pagamentos ou da de administração ainda permite forjar resultado de pagamento; sem TLS no broker, as credenciais trafegam em claro na rede interna do Compose.
- A ordem de **consumo** NÃO é garantida: retry, reentrega e DLQ a reordenam. Por isso os eventos que alimentam réplicas e projeções carregam `aggregateId` e `aggregateVersion` (ADR-008).
- Circuit Breaker NÃO é adotado: não há chamada HTTP síncrona entre serviços no caminho crítico. A chamada de Pagamentos ao Asaas usa timeout e retry limitado, descritos no PRD §16.

### Alternativas consideradas
1. Apenas HTTP síncrono.
2. Mensageria para toda comunicação, inclusive de cliente.
3. HTTP para clientes e RabbitMQ entre serviços.

Escolhida a terceira.

### Consequências
**Positivas:** desacoplamento temporal; tolerância a indisponibilidade de consumidores; escala independente.
**Negativas:** consistência eventual; monitoramento de filas e DLQ; idempotência obrigatória; ordem de consumo não garantida, o que exige versionamento nos eventos de réplica; o participante obtém o link de pagamento por consulta (a resposta inicial da inscrição não o contém).

### Validação
- Um evento `registration.confirmed.v1` é consumido por Notificações e Relatórios de forma independente.
- Com Notificações parada, a inscrição continua confirmada; ao restaurar, as mensagens pendentes são processadas.
- Mensagem repetida não gera efeito duplicado; mensagem venenosa percorre as filas de retry com os atrasos configurados e chega à DLQ.
- Mensagens reordenadas pelo retry não deixam a réplica em estado antigo (ADR-008).
- Com o usuário de cada serviço, publicar na exchange de outro serviço ou na exchange padrão fecha o canal com `ACCESS_REFUSED`, e o fluxo pago completo funciona sem nenhum serviço usar a credencial de administração (S4, SC-009).

---

## ADR-004 — Identidade com Keycloak e entrada via Nginx + Spring Cloud Gateway

**Status:** Aceita

### Contexto
O sistema precisa autenticar usuários e proteger APIs sem duplicar login em cada serviço.

### Decisão
Usar **Keycloak** com OpenID Connect e tokens JWT.

- **Nginx** é a entrada pública: `/auth/` → Keycloak, `/api/` → Gateway, `/` → Frontend. Faz terminação TLS quando aplicável.
- **Spring Cloud Gateway** valida o JWT (assinatura, expiração, emissor) por JWKS e roteia para os serviços. Os dois componentes são mantidos porque cumprem papéis distintos: o Nginx é a borda de rede e o Gateway concentra a política de API.
- Os serviços DEVEM validar novamente o JWT e aplicar autorização de negócio. Não confiar em cabeçalhos de identidade enviados pelo cliente.
- **Validação do JWT nos serviços.** Java: `spring-security-oauth2-resource-server` com `jwk-set-uri` interno (`http://keycloak:8080/auth/realms/eventhub/protocol/openid-connect/certs`) e validação do `iss` contra a URL pública do realm, pois a descoberta por `issuer-uri` falharia dentro do contêiner (`localhost:8080` seria o próprio serviço). Python: PyJWT com `PyJWKClient` e cache de chaves. Os papéis são lidos de `realm_access.roles`. O `aud` NÃO é validado, porque o Keycloak não o inclui por padrão para clientes customizados; risco aceito: um token válido do realm é aceito por qualquer serviço, e a autorização por papel e por dono do recurso limita o dano. Um *audience mapper* no realm eliminaria esse risco com baixo custo e pode ser adotado depois.
- **Keycloak atrás do Nginx.** `KC_HTTP_RELATIVE_PATH=/auth` (o caminho `/auth` não é o padrão do Keycloak atual), `KC_HOSTNAME` com a URL pública completa (`http://localhost:<porta>/auth`), `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true` e `KC_PROXY_HEADERS=xforwarded`. Assim o `iss` dos tokens sempre usa a URL pública, e as chamadas internas (JWKS, Admin API) usam `keycloak:8080`.
- **Roteamento por caminho no Gateway.** `GET /api/registrations/{id}/payment` é roteado para **Pagamentos**, em rota declarada antes de `/api/registrations/**` (Inscrições); Pagamentos autoriza pelo `participantId` recebido em `payment.requested.v1`. `GET /api/activities/{id}/availability` é de Inscrições; as demais rotas de atividades são do Núcleo. O frontend compõe as respostas, sem HTTP entre serviços.
- Fluxo do Frontend: **Authorization Code com PKCE**. O realm é versionado como JSON exportado, com usuários de seed (sem credenciais reais).
- Papéis (realm roles): `PARTICIPANT`, `ORGANIZER`, `ADMIN`. `ADMIN` é reservado à gestão de organizações, que no protótipo não tem operação (organizações e vínculos vêm do seed do Núcleo, PRD §4); não pode editar eventos de outras organizações.
- O e-mail do usuário é o login no Keycloak. Notificações resolve o destinatário pelo `sub` (identificador do usuário) via Admin REST API, com um cliente confidencial de service account e a role `view-users`; os eventos não carregam e-mail (ADR-008).
- Nome, CPF/CNPJ e endereço do usuário são atributos obrigatórios do perfil no Keycloak. Pagamentos os lê por `sub` com uma service account própria (role `view-users`) para criar o cliente no Asaas e NÃO os persiste. Cada serviço usa credenciais distintas e somente leitura.
- O CPF/CNPJ é validado, **incluindo os dígitos verificadores**, por uma **SPI de validador do User Profile** do Keycloak, em módulo Maven próprio (`keycloak-spi/`) copiado para `/opt/keycloak/providers/` da imagem. O atributo `cpfCnpj` do realm passa a usar esse validador em vez de apenas o padrão de formato. A SPI DEVE ser compilada para a versão de Java do contêiner do Keycloak (a verificar na implementação) e é entregue em spec própria; até lá o realm valida só o formato.
- O vínculo organizador↔organização NÃO fica no Keycloak: reside no Núcleo (`organization_member`), chaveado pelo `sub` do JWT. O Núcleo é a fonte de verdade da propriedade de eventos.
- **Realm de desenvolvimento.** Os usuários de seed têm `id` fixo (PRD §5.2), para que o seed do Núcleo vincule o organizador a uma organização. `organizer2@eventhub.local` (`…0004`) é o organizador da "Outra Organização" nos testes de acesso entre organizações. O cliente `eventhub-web` aceita também `http://localhost:3000/*` como redirect e `http://localhost:3000` como web origin, **somente para desenvolvimento** com `next dev` fora do Compose; o realm é local e não há realm de produção.

### Alternativas consideradas
1. Autenticação em cada serviço.
2. Autenticação própria como microsserviço.
3. Provedor de identidade dedicado com validação de token na API.
4. Vínculo de organização como claim no token.

Escolhida a terceira; a quarta foi descartada por misturar dado de domínio com identidade e deixar o token defasado.

### Consequências
**Positivas:** login centralizado; menos código duplicado; autorização de domínio isolada.
**Negativas:** Keycloak é dependência operacional do login; realm e clientes exigem configuração reproduzível; duas camadas de entrada para operar.

### Validação
- Obter token pelo fluxo configurado.
- Requisições sem token, com token inválido ou com papel insuficiente são recusadas (401/403).
- Organizador de uma organização não altera evento de outra.
- Roteamento de `/auth/`, `/api/` e `/` verificado, incluindo a rota de pagamento por inscrição.
- Cadastro com CPF/CNPJ de dígitos verificadores inválidos é recusado pelo Keycloak (T25).

---

## ADR-005 — Consistência da inscrição paga: Saga orquestrada por Inscrições

**Status:** Aceita

### Contexto
Uma inscrição paga só é confirmada após pagamento aprovado; pagamento recusado ou expirado libera a reserva; falha de notificação não desfaz inscrição. Não há transação distribuída entre os bancos (ADR-002).

### Decisão
Implementar a **Saga orquestrada por Inscrições**, comunicando-se com Pagamentos exclusivamente por RabbitMQ:

1. Inscrições reserva a vaga atomicamente (ADR-007) e grava `PENDING_PAYMENT` com `expiresAt`, publicando `payment.requested.v1` pela outbox (ADR-006), com chave idempotente baseada em `registrationId`.
2. Pagamentos consome o evento, garante o `customer` e cria a cobrança no Asaas Sandbox com `externalReference = registrationId` e `billingType = UNDEFINED` (o pagador escolhe a forma de pagamento na fatura), persiste o identificador externo e o `invoiceUrl`, e aguarda o webhook. O Asaas não documenta chave de idempotência para cobranças; por isso, após timeout, Pagamentos consulta por `externalReference` antes de recriar. A criação da cobrança NÃO confirma nada.
3. O webhook autenticado e deduplicado (pelo `id` do evento do Asaas) faz Pagamentos publicar `payment.approved.v1` quando recebe `PAYMENT_CONFIRMED` ou `PAYMENT_RECEIVED`, e `payment.rejected.v1` quando recebe `PAYMENT_OVERDUE` (expirou) ou `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` (recusa, só para cartão). Nos dois casos, antes de aplicar, Pagamentos consulta a cobrança no Asaas (paga, nada muda) e a remove na mesma operação que registra o resultado; se a consulta ou a remoção falhar, responde 502 sem persistir nada, e o Asaas reenvia. Aprovação conferida no Asaas para um pagamento já `CANCELLED`, `REJECTED` ou `EXPIRED` é registrada como tardia (`APPROVED`). Os demais eventos são ignorados. O endpoint responde **200** para eventos ignorados, duplicados ou já processados, porque o Asaas interrompe a fila do webhook após 15 falhas consecutivas; só token inválido recebe 401.
4. Inscrições consome o resultado idempotentemente: aprovado → `CONFIRMED` e `registration.confirmed.v1`; `payment.rejected.v1` (qualquer motivo) → `PAYMENT_REJECTED`, liberando a vaga; o job de expiração leva a `EXPIRED`.
5. `expiresAt = min(agora + TTL, limite da atividade)`, e o vencimento da cobrança no Asaas é a data de `expiresAt` no fuso `America/Sao_Paulo` (PRD, RN08; em UTC, uma inscrição feita à noite viraria a data do dia seguinte). Um job de expiração em Inscrições libera reservas vencidas sem resultado e publica `registration.expired.v1`. Como o `dueDate` do Asaas tem precisão de dia, resta uma janela de corrida: resultado tardio para inscrição já expirada ou cancelada DEVE ser ignorado e registrado (WARN), sem confirmar.
6. Ao consumir `registration.expired.v1` ou `registration.cancelled.v1`, Pagamentos vai a `CANCELLED`: se o pagamento ainda está em `PENDING_CREATION`, **aborta a criação** (sem chamar o Asaas, o que evita uma cobrança pagável órfã); se está em `CHARGE_CREATED`, remove a cobrança (`DELETE /v3/payments/{id}`, que não estorna). Para um `registrationId` desconhecido (mensagem fora de ordem), registra um pagamento `CANCELLED`, para que o `payment.requested.v1` atrasado seja ignorado. `PAYMENT_DELETED` recebido para um pagamento já `CANCELLED` não tem efeito. Se o Asaas recusar a remoção porque a cobrança já foi paga, o pagamento fica `CHARGE_CREATED` (`charge_already_paid`) e o webhook de aprovação o leva a `APPROVED`, sem confirmar a inscrição.
7. Notificações, Relatórios e Certificados processam os eventos de forma independente.

Todos os estados são persistidos; todas as operações são idempotentes. A máquina de estados completa está no PRD §8.2.

### Alternativas consideradas
1. Transação distribuída (2PC) entre bancos.
2. Confirmar a inscrição antes do pagamento.
3. Coreografia pura, sem orquestrador.
4. Saga orquestrada com chamada HTTP de Inscrições a Pagamentos.
5. Saga orquestrada por eventos (escolhida).

A quarta foi descartada para manter a inscrição independente da disponibilidade de Pagamentos e evitar Circuit Breaker. A terceira foi descartada pela dificuldade de rastrear e testar compensações.

### Consequências
**Positivas:** recuperação explícita após falhas; sem transação distribuída; inscrição não depende da disponibilidade de Pagamentos.
**Negativas:** mais estados; consistência eventual enquanto o pagamento está pendente; o link de pagamento só aparece após Pagamentos processar o evento.

### Validação
- Pagamentos aprovado, recusado, expirado e com timeout/indisponibilidade do provedor, com resultado esperado em cada caso.
- Webhook repetido e webhook com segredo inválido sem efeito indevido; evento ignorado responde 200.
- Evento `payment.approved.v1` após a expiração não confirma a inscrição; a cobrança é cancelada ao expirar.
- `registration.expired.v1` recebido com o pagamento em `PENDING_CREATION` não cria cobrança; recebido antes de `payment.requested.v1`, deixa um pagamento `CANCELLED`.
- Após timeout, a cobrança não é duplicada (consulta por `externalReference`).
- `expiresAt` nunca excede o limite da atividade e o `dueDate` da cobrança é a data de `expiresAt`.
- Com RabbitMQ ou Pagamentos indisponível, a inscrição permanece `PENDING_PAYMENT` e é recuperável.
- **Validado na S4 (caminho aprovado e cancelamento):** T03 (cobrança criada não confirma), T04 (aprovação confirmada no provedor e só então a confirmação) e T05 (webhook sem token ou com token errado recusado; repetição e tipos ignorados com 200), com o stub do Asaas por HTTP real.
- **Validado na S5 (desfechos negativos):** T06 (recusa e vencimento com consulta e remoção da cobrança), T07 (job de expiração), T17 (retry, `FAILED` sem DLQ e nenhuma cobrança duplicada), T22 (prazo), T23 (aprovação tardia registrada e não confirmada), T31 (expiração antes da cobrança) e T32 (correlação), com o stub do Asaas por HTTP real e relógio controlado.

---

## ADR-006 — Transactional Outbox

**Status:** Aceita

### Contexto
Gravar o estado de negócio e publicar a mensagem em operações separadas pode perder eventos. ADR-005 depende de `payment.requested`, `payment.approved` e `registration.confirmed`; Inscrições depende de `activity.published` para aceitar inscrições e de `organization.member-added` para autorizar o check-in. Perder qualquer um desses quebra funcionalidade, não só relatório.

### Decisão
Implementar **Transactional Outbox** em **Núcleo, Inscrições e Pagamentos**:
- A mudança de estado e a linha de `outbox` são gravadas na mesma transação local. A linha tem `message_id`, `aggregate_id`, `aggregate_version`, `type`, `payload`, `correlation_id`, `created_at` e `published_at`.
- **Implementação própria, sem biblioteca.** Um publicador `@Scheduled` lê lotes da tabela `outbox` com `SELECT ... FOR UPDATE SKIP LOCKED`, publica no RabbitMQ e marca as linhas como publicadas na transação do lote. Intervalo e tamanho do lote são configuráveis. A entrega é **pelo menos uma vez** (uma falha entre a publicação e o commit republica o lote); os consumidores deduplicam (ADR-008).
- A ordem de publicação segue a ordem de gravação por agregado enquanto houver **um único publicador por serviço**, que é o caso do protótipo. Com várias réplicas, particionar por agregado seria necessário e fica como evolução. Uma linha devolvida como não roteável (nenhuma fila ligada à chave) fica pendente, com ERROR, mas **não trava as seguintes**: é problema de configuração, e travar o lote impediria que eventos com consumidor chegassem (por exemplo, `activity.published.v1` atrás de um `event.published.v1` sem fila). A linha ganha `next_attempt_at` (agora mais o backoff, 60 s por padrão, `eventhub.outbox.unroutable-backoff`) e só volta ao lote depois dele; sem isso, 100 linhas sem fila ocupariam todo lote e esconderiam as novas. Nack, timeout e exceção continuam interrompendo o lote, preservando a ordem.

- **Garantia de entrega ao broker.** O publicador DEVE usar *publisher confirms*, mensagens persistentes (`delivery_mode=2`), exchanges e filas duráveis, e `mandatory=true`. Uma linha só é marcada como publicada **depois do confirm** do broker. Nack, timeout ou mensagem não roteável (devolvida pelo broker) mantêm a linha pendente e geram log de nível ERROR.

- **`correlationId` fora de uma requisição (S5).** O job de expiração e o consumo de eventos não têm requisição HTTP; o `correlationId` vem da linha de origem. O job coloca em `registration.correlation_id` no MDC antes de logar e de gravar `registration.expired.v1`. Na inscrição promovida da fila de espera, a promoção grava nessa coluna o `correlationId` da causa (o mesmo que vai no `payment.requested.v1`), de modo que as duas pontas, Inscrições e Pagamentos, registram o mesmo valor (T32).

### Alternativas consideradas
1. Publicar diretamente após o commit, sem outbox.
2. Publicar antes do commit.
3. Change Data Capture (ex.: Debezium).
4. Outbox com polling, implementação própria (escolhida).
5. Spring Modulith (event publication registry com externalização AMQP).

CDC foi descartado por exigir infraestrutura adicional. O Spring Modulith foi descartado porque liga o domínio a `ApplicationEvent`, não garante ordem por agregado e esconde o mecanismo que o projeto precisa demonstrar e defender.

### Consequências
**Positivas:** nenhum evento crítico perdido por falha entre commit e publicação.
**Negativas:** latência de polling; entrega duplicada possível; tabela e publicador para operar.

### Validação
- Parar o publicador, criar inscrição, reiniciar e confirmar que o evento sai.
- Parar o RabbitMQ, confirmar que a inscrição foi gravada, restaurar e confirmar a publicação.
- Mensagem não roteável ou nack do broker mantém a linha pendente, sem marcá-la como publicada (T29).

---

## ADR-007 — Reserva atômica de vagas

**Status:** Aceita

### Contexto
`SELECT` seguido de `INSERT` não protege contra requisições concorrentes (RN01, RQ04).

### Decisão
Inscrições mantém uma linha `activity_capacity(activity_id, capacity, reserved)`. A reserva é uma única instrução atômica na transação que cria a inscrição:

```sql
UPDATE activity_capacity
   SET reserved = reserved + 1
 WHERE activity_id = :id AND reserved < capacity;
```

- Se afetar 1 linha, há vaga e a inscrição é criada na mesma transação.
- Se afetar 0, não há vaga: a inscrição vai para a lista de espera, se habilitada, ou é rejeitada.
- Cancelamento, expiração e recusa decrementam `reserved` na mesma transação que muda o estado da inscrição. Promoção da lista de espera segue FIFO.
- Uma `CHECK (reserved >= 0 AND reserved <= capacity)` no banco serve como rede de segurança.
- **Vagas ocupadas** são as inscrições `PENDING_PAYMENT` e `CONFIRMED`: `reserved` é a soma das duas. `WAITLISTED` não ocupa vaga.
- **Alteração de capacidade** (vinda de `activity.updated.v1`). O Núcleo edita a capacidade mas não conhece `reserved`; por isso Inscrições é a autoridade. Se a nova capacidade for menor que `reserved`, Inscrições grava `capacity = reserved`, registra WARN e publica `activity.capacity-conflict.v1`; o Núcleo aceita a edição como solicitada. Sem esse tratamento, a `CHECK` faria o consumidor falhar, a mensagem iria para a DLQ e a réplica ficaria divergente. Se a capacidade aumentar, Inscrições promove da lista de espera, em FIFO, até preencher as vagas novas.
- **Lista de espera: um ponto de serialização por atividade** (S3). O `UPDATE` condicional sozinho não protege a fila: quem entra nela com a atividade lotada não toca nenhuma linha, e um cancelamento concorrente poderia liberar a vaga sem ver a nova inscrição na fila. Por isso toda mudança de fila ou de vagas acontece com a linha de `activity_capacity` bloqueada (`SELECT ... FOR NO KEY UPDATE`) até o commit:
  - a criação tenta primeiro o `UPDATE` condicional (caminho rápido, inalterado); se não reservou, bloqueia a linha, tenta a reserva de novo e só então entra na fila (ou responde 409 sem lista de espera);
  - o cancelamento e o consumo de `activity.updated.v1` liberam vaga ou aumentam a capacidade e promovem da fila sob o mesmo bloqueio, na mesma transação.
  - `FOR NO KEY UPDATE`, e não `FOR UPDATE`, porque o `INSERT` em `registration` toma `KEY SHARE` na linha da atividade (chave estrangeira); `FOR UPDATE` conflitaria com ele e criaria deadlock. A ordem é sempre a mesma: linha da atividade primeiro, depois as linhas de `registration`.
- **Ordem da fila.** `registration.waitlist_seq`, de uma sequência, atribuída sob o bloqueio quando a inscrição vira `WAITLISTED` e nula em qualquer outro estado (`CHECK`); um índice único parcial `(activity_id, waitlist_seq) WHERE status = 'WAITLISTED'` garante ordem sem empate. A promoção pega os primeiros por `waitlist_seq`.
- **Capacidade efetiva na liberação.** Liberar uma vaga recalcula `capacity = GREATEST(requested_capacity, reserved - 1)`: depois de uma redução abaixo da ocupação, cancelar primeiro reduz o excesso e só promove se sobrar vaga.
- **Invariante da fila.** Depois de cada commit, fila não vazia implica `reserved = capacity` (ou atividade já iniciada, quando não há promoção). Não há constraint possível para isso; o teste de concorrência da fila o confere.
- **Promoção paga e a exceção da janela fechada (S4).** A promoção segue o preço atual da atividade: gratuita vai a `CONFIRMED`; paga vai a `PENDING_PAYMENT`, com prazo novo (`min(agora + REGISTRATION_TTL, registrationClosesAt)`) e `payment.requested.v1`, na mesma transação. A partir de `registrationClosesAt`, uma atividade paga **não promove** (nem por cancelamento nem por aumento de capacidade), porque o prazo resultante já teria passado (RN08): a fila fica como está e a vaga fica livre. É a única exceção ao invariante da fila antes de `startsAt`, sem dano porque a janela fechada impede inscrições novas. Atividade gratuita continua promovendo nesse período.
- **Unicidade no banco.** Um índice único parcial `(participant_id, activity_id) WHERE status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED')` garante uma inscrição ativa por atividade (RF05); um índice único `(participant_id, idempotency_key)` garante a idempotência do `POST`.

### Alternativas consideradas
1. `SELECT ... FOR UPDATE` na atividade.
2. Contar inscrições ativas com lock consultivo.
3. `UPDATE` condicional em contador (escolhida).

### Consequências
**Positivas:** uma operação atômica simples, fácil de testar sob concorrência.
**Negativas:** contador precisa permanecer consistente com as inscrições; linha quente por atividade sob alta concorrência, agora também para cancelamentos e para quem entra na fila.

### Validação
- Teste com N requisições simultâneas, com N próximo e muito acima da capacidade: `reserved` nunca excede `capacity` e o número de inscrições `PENDING_PAYMENT` mais `CONFIRMED` é igual a `reserved`.
- Capacidade reduzida abaixo de `reserved`: `capacity` passa a `reserved`, há WARN e `activity.capacity-conflict.v1`. Capacidade aumentada promove a fila (T27).
- Duas solicitações do mesmo participante para a mesma atividade não criam duas inscrições ativas.
- Criações e cancelamentos em paralelo, com a fila habilitada: ao fim de cada rodada, `CONFIRMED` não supera a capacidade, `reserved` é o número de `CONFIRMED`, fila não vazia implica `reserved = capacity`, cada vaga liberada promove exatamente uma inscrição em ordem de `waitlist_seq`, e nenhuma tarefa trava (sem deadlock).
- Com atividade paga, criações, cancelamentos de `PENDING_PAYMENT` e aprovações em paralelo: `reserved` = `PENDING_PAYMENT` + `CONFIRMED` ≤ capacidade e fila não vazia implica sem vaga livre; com a janela fechada, a atividade paga não promove e a vaga fica livre (S4).

---

## ADR-008 — Contrato e versionamento de eventos

**Status:** Aceita

### Contexto
Serviços em Java e Python se comunicam por eventos (RQ05); o contrato precisa ser explícito, versionado e rastreável (RQ06).

### Decisão
Todo evento usa um **envelope JSON**:

```json
{
  "messageId": "uuid",
  "type": "registration.confirmed.v1",
  "occurredAt": "2026-01-01T12:00:00Z",
  "correlationId": "uuid",
  "aggregateId": "uuid",
  "aggregateVersion": 3,
  "payload": { }
}
```

- `messageId` identifica a **mensagem** e é também a propriedade `message_id` do AMQP. NÃO se confunde com o `eventId` do payload de `event.*`, que identifica o evento acadêmico.
- `type` carrega a versão (`.v1`). Mudança compatível mantém a versão (apenas campos opcionais novos); mudança incompatível cria `.v2` e o produtor publica as duas durante a migração.
- `aggregateId` e `aggregateVersion` identificam o agregado e sua versão monotônica. O produtor incrementa a versão **na mesma transação** da mudança de estado e da linha de `outbox`. Identificadores de domínio (como `registrationId`) ficam no payload, quando aplicáveis.
- O payload é mínimo e NÃO DEVE conter dados pessoais além de identificadores.
- **`payment.requested.v1` não é mudança de estado (S4).** É um comando de Inscrições a Pagamentos com `aggregateId` = `registrationId` e a mesma `aggregateVersion` do `registration.created.v1` ou `registration.promoted.v1` que o acompanha na mesma transação. Consumidores que projetam a inscrição por versão NÃO DEVEM usá-lo como estado; Pagamentos o deduplica por `registrationId` (um pagamento por inscrição). `payment.approved.v1` tem `aggregateId` = `paymentId`: Inscrições acha a inscrição pelo `registrationId` do payload, e o evento não alimenta réplica por versão.
- Consumidores DEVEM ignorar campos desconhecidos e deduplicar por `messageId` na tabela `processed_events`.
- **Regra de ordem para réplicas e projeções.** Como a ordem de consumo não é garantida (ADR-003), o consumidor aplica um evento **somente se** `aggregateVersion` for maior que a versão local do agregado, e descarta os demais sem erro. Remoções são mantidas como *tombstones* com a versão, para que um evento antigo reprocessado não ressuscite o dado. Isso exige que os eventos de réplica carreguem o **estado completo** do agregado, e não deltas.

| Agregado | `aggregateId` | Produtor |
|---|---|---|
| Atividade | `activityId` | Núcleo |
| Vínculo organizador↔organização | `organizationId:userId` (por vínculo; por organização, um evento descartaria outro) | Núcleo |
| Inscrição | `registrationId` | Inscrições |
| Pagamento | `paymentId` | Pagamentos |

Relatórios guarda o **último estado por inscrição** e calcula os indicadores por agregação em consulta, sem contadores incrementais, que seriam corrompidos por eventos fora de ordem.

O backend da S10 em `specs/009-organizer-reports/` implementa uma projeção de
pagamento separada por paymentId e versão própria, relacionada à inscrição por
registrationId. Informa também o início da coleta e a cobertura dos
indicadores no contrato HTTP, com valores null para integrações ainda pendentes.
Essas definições estão implementadas na API Python e validadas em banco real.
Integração pública e tela permanecem nas tarefas da spec.
- O catálogo de eventos e seus payloads é mantido no PRD §9.
- O contrato executável de cada tipo de evento é um **JSON Schema** em `contracts/events/<type>.json` (por exemplo, `registration.confirmed.v1.json`). Produtores e consumidores, em Java e em Python, DEVEM validar seus payloads contra o mesmo arquivo nos testes. Não há geração de código a partir dos schemas.
- **Contratos HTTP.** As APIs expostas pelo Gateway são descritas em OpenAPI 3.1 em `contracts/http/<serviço>.openapi.yaml` (primeiro: `core.openapi.yaml`, do Núcleo), com erros RFC 9457 (Problem Details) e `errors[{field, message}]` em validação. O produtor valida suas respostas e o consumidor valida o que recebe contra o mesmo arquivo nos testes. O frontend gera seus tipos TypeScript a partir do contrato (`openapi-typescript`) e confere no CI que estão atualizados.

### Alternativas consideradas
1. Envelope JSON próprio, com um JSON Schema por tipo validado nos testes (escolhida).
2. CloudEvents 1.0.
3. Avro ou Protobuf com schema registry.

A terceira foi descartada por exigir infraestrutura adicional; a segunda, por acrescentar campos e dependência sem benefício no escopo. A geração de classes e modelos a partir dos schemas foi descartada por adicionar duas ferramentas de geração ao build.

### Consequências
**Positivas:** contrato simples e legível nas duas linguagens; rastreabilidade por `correlationId`.
**Negativas:** o schema é validado nos testes, não em runtime; a compatibilidade entre versões depende de disciplina e de revisão.

### Validação
- Consumidores Java e Python processam os mesmos eventos de exemplo.
- Evento com campo desconhecido é aceito; evento duplicado é ignorado.
- `organization.member-removed.v1` consumido antes de `member-added.v1`, e `activity.updated.v1` antigo reprocessado depois de um mais novo, deixam a réplica no estado correto (T28).

---

## ADR-009 — Check-in em Inscrições e réplica local de dados de atividade

**Status:** Aceita

### Contexto
O check-in exige saber se o participante tem inscrição `CONFIRMED`. Inscrições precisa de capacidade, preço e janela da atividade (donos: Núcleo) no caminho crítico, sob 20× de carga (RQ02).

### Decisão
1. **Check-in pertence a Inscrições.** A presença é um atributo da inscrição confirmada (`checkedInAt`), sem novo estado. O check-in é idempotente e publica `registration.checked-in.v1` para Certificados e Relatórios.
2. **Réplica local.** O Núcleo publica `activity.published.v1`, `activity.updated.v1` e `activity.cancelled.v1`, com o estado completo da atividade. Inscrições mantém `activity_capacity` com o estado completo do evento (capacidade pedida, capacidade efetiva, preço, janela de inscrição, horários, organização e `version`) mais a ocupação, que é do serviço, a partir deles e NÃO consulta o Núcleo por HTTP ao inscrever. Capacidade alterada segue o ADR-007.
3. **Vínculo de organização.** O Núcleo publica `organization.member-added.v1` e `organization.member-removed.v1` (no protótipo, só o primeiro, a partir do seed, PRD §4; os consumidores tratam os dois, e o T28 injeta o segundo). Inscrições (para autorizar o check-in) e Relatórios (para filtrar indicadores) mantêm réplica de `organization_member`; nenhum dos dois consulta o Núcleo por HTTP.
4. **Aplicação nas réplicas.** Todas as réplicas e projeções seguem a regra de versão do ADR-008 (aplicar só se `aggregateVersion` for maior; manter tombstones).
5. **Cancelamento de atividade.** Ao consumir `activity.cancelled.v1`, Inscrições fecha a atividade para novas inscrições e muda todas as inscrições `WAITLISTED`, `PENDING_PAYMENT` e `CONFIRMED` dela para `CANCELLED` (motivo `ACTIVITY_CANCELLED`), publicando um `registration.cancelled.v1` por inscrição; Pagamentos remove as cobranças pendentes e Notificações avisa os participantes. Não há promoção da fila. **Não há reembolso** (PRD §4): inscrições pagas e confirmadas são canceladas sem devolução automática do valor.
6. **Certificados** mantém réplica de presenças (de `checked-in`) e de horários de término (de `activity.*`). Elegível = check-in válido na atividade e atividade já encerrada; unicidade por `(participantId, activityId)`. Não há evento de término de atividade, então um **job agendado** (intervalo configurável) avalia as atividades com `endsAt` já vencido e emite os certificados de forma idempotente.
7. **Notificações** não mantém réplica de atividades, e os payloads trazem só identificadores; portanto a mensagem não consegue citar o nome da atividade. A limitação é aceita enquanto o canal for simulado.

### Alternativas consideradas
1. Check-in no Núcleo (exigiria consultar Inscrições, quebrando ADR-002).
2. Check-in em serviço separado (sétimo serviço, sem ganho no escopo).
3. Check-in em Inscrições (escolhida).
4. Consulta HTTP síncrona ao Núcleo a cada inscrição (acoplaria a disponibilidade e criaria gargalo).

### Consequências
**Positivas:** sem chamada síncrona entre serviços; check-in sem projeção extra.
**Negativas:** Inscrições concentra mais responsabilidades; atividade recém-publicada só aceita inscrição depois que o evento é processado (consistência eventual); cancelar uma atividade cancela inscrições pagas sem reembolso automático; o job de Certificados atrasa a emissão até a sua próxima execução.

### Validação
- Check-in duplicado não duplica presença; participante sem inscrição `CONFIRMED` é recusado.
- Atividade publicada passa a aceitar inscrição após o evento ser consumido.
- Certificado só é emitido após o término da atividade e uma única vez por `(participantId, activityId)`, mesmo com o job executando mais de uma vez.
- Cancelar uma atividade cancela todas as inscrições ativas dela, remove as cobranças pendentes e não promove a fila (T30).

---

## ADR-010 — Interface web com Next.js

**Status:** Aceita

### Contexto
O escopo inclui uma UI mínima para participantes e organizadores. O enunciado não exige interface, então ela não pode comprometer o prazo dos serviços nem criar regras de negócio fora deles.

### Decisão
Implementar o **Frontend Web com Next.js (React)**, servido pelo Nginx em `/`.

- O frontend é apenas cliente: NÃO DEVE conter regra de negócio nem persistência de dados de domínio. Toda chamada passa por `/api/` (Nginx → Spring Cloud Gateway), nunca diretamente a um serviço.
- Autenticação por **Authorization Code com PKCE** contra o Keycloak, como cliente público (ADR-004). O frontend NÃO DEVE conter segredos, chaves do Asaas nem credenciais.
- O aplicativo roda **somente no cliente**: os tokens ficam no navegador, e o Next.js serve apenas o shell da aplicação. NÃO DEVE haver NextAuth, BFF nem Route Handlers que guardem segredo, pois isso tornaria o cliente confidencial e invalidaria a decisão do ADR-004.
- A interface exibe o estado da inscrição obtido por consulta à API, pois o resultado do pagamento é assíncrono (ADR-005). Não presume confirmação.
- **Exportação estática** (`output: 'export'`): o build gera só HTML, CSS e JS, servidos por um Nginx no contêiner `frontend`. Sem servidor Node em produção, NextAuth, BFF e Route Handlers ficam impossíveis por construção. Identificadores vão na query string (`/organizer/event?id=…`).
- **Dublê do Núcleo só em desenvolvimento.** A UI pode rodar com um dublê MSW que segue `contracts/http/core.openapi.yaml`, ligado apenas em `next dev` (`NEXT_PUBLIC_API_MOCKING=enabled`). No build, o módulo do dublê é trocado por um stub e `npm run check:no-mock` falha se o MSW aparecer no bundle. Testes contra o dublê são evidência de desenvolvimento; o aceite (T33–T35) roda contra o stack real.
- O escopo funcional da UI é definido no PRD (requisitos de interface). A UI NÃO DEVE ser pré-requisito para validar os fluxos de negócio: todo fluxo DEVE ser exercitável diretamente pela API. A UI é entregue em fatias, junto com o backend de cada fluxo (specs S12 a S14, PRD §12.1), e não no fim do projeto.

### Alternativas consideradas
1. Sem UI, apenas API documentada (OpenAPI) e coleção de requisições.
2. SPA React sem framework.
3. Next.js (escolhida).

### Consequências
**Positivas:** interface demonstrável para a banca; Next.js oferece roteamento e build prontos; a primeira fatia (S12) valida cedo o fluxo OIDC com PKCE atrás do Nginx.
**Negativas:** mais um contêiner para construir e operar; escopo adicional não exigido pelo enunciado; o fluxo OIDC no navegador precisa de URLs de redirecionamento corretas atrás do Nginx.

### Validação
- Login pelo Keycloak e consulta de atividades pela UI através de `/api/`.
- Inscrição paga exibe `PENDING_PAYMENT` e só passa a `CONFIRMED` após o resultado do pagamento.
- Os mesmos fluxos funcionam por chamada direta à API, sem a UI.
- Login, jornada do participante, pagamento e cancelamento são cobertos por testes de ponta a ponta no navegador (T33, T34, T35).

---

## ADR-011 — Observabilidade: logs estruturados e correlationId

**Status:** Aceita

### Contexto
O RQ06 exige rastrear uma inscrição pelos componentes e diagnosticar falhas. Os serviços usam duas linguagens, então o formato dos logs e a propagação do identificador de correlação precisam ser os mesmos nas duas.

### Decisão
- Todos os logs DEVEM ser JSON, uma linha por registro, com os campos `timestamp`, `level`, `service`, `correlationId`, `registrationId` (quando houver) e `message`.
- **Java:** logging estruturado nativo do Spring Boot (`logging.structured.format.console=logstash`), que exige Spring Boot 3.4 ou superior. **Python:** `structlog`. Nenhuma biblioteca de log adicional.
- **Propagação do `correlationId`:** o cabeçalho `X-Correlation-Id` é gerado no Gateway (UUID) quando ausente ou inválido, inclusive nas requisições do webhook do Asaas. Cada serviço o lê, o coloca no contexto de log (MDC em Java, `contextvars` em Python) e o repassa. Produtores o copiam para o campo `correlationId` do envelope do evento (ADR-008); consumidores o restauram no contexto de log ao processar a mensagem.
- **O `correlationId` é persistido**, para sobreviver aos pontos em que não há requisição do cliente: na inscrição (`registrations.correlation_id`), no pagamento (copiado de `payment.requested.v1`) e em cada linha da `outbox`. O webhook do Asaas chega sem o cabeçalho e recebe um identificador novo no Gateway; Pagamentos localiza o pagamento pelo `id` da cobrança e **restaura o `correlationId` persistido** antes de qualquer outro log ou evento. O job de expiração usa o `correlationId` da inscrição; na inscrição promovida da fila, ele é o da causa da promoção, o mesmo do `payment.requested.v1` que ela gera (S5). Sem isso, o rastreio de uma inscrição paga quebraria no meio da Saga.
- O Gateway é a variante WebMVC (ADR-012), então o MDC basta; não é preciso propagação de contexto reativa.
- Logs NÃO DEVEM conter dados pessoais (nome, CPF/CNPJ, endereço, e-mail) nem segredos.
- Rastreamento distribuído (traces e spans) não é adotado.

### Alternativas consideradas
1. Logging nativo do Spring + `structlog` (escolhida).
2. Logstash Logback Encoder + `python-json-logger`: mesmo resultado com duas dependências a mais.
3. OpenTelemetry com `traceId`: exige coletor e backend de traces, e o RQ06 só pede logs com identificador de correlação.

### Consequências
**Positivas:** formato único e legível nas duas linguagens, sem dependência nova; um único identificador liga requisição, evento e log do consumidor.
**Negativas:** sem visão de latência por etapa; a correlação depende de cada serviço propagar o cabeçalho e o campo do evento.

### Validação
- Uma inscrição paga, do pedido HTTP ao evento consumido por Notificações (Python), gera logs com o mesmo `correlationId` em todos os serviços envolvidos (T13).
- Requisição sem `X-Correlation-Id` recebe um novo no Gateway.
- O webhook e o job de expiração de uma inscrição paga logam o mesmo `correlationId` do pedido original (T32).
- Busca automatizada não encontra dados pessoais nos logs (T26).

---

## ADR-012 — Stack tecnológico e versões

**Status:** Aceita

### Contexto
A primeira spec exige fixar linguagens, versões e bibliotecas para que os serviços Java e Python sigam as mesmas convenções. As versões abaixo foram verificadas na documentação oficial em outubro de 2026.

### Decisão

**Serviços Java (Núcleo, Inscrições, Pagamentos) e Gateway**

| Item | Escolha |
|---|---|
| Linguagem | Java 25 (LTS); imagem `eclipse-temurin:25` |
| Framework | Spring Boot 4.1.x |
| Release train | Spring Cloud 2025.1.x ("Oakwood"; suporta Boot 4.1.x a partir da 2025.1.2) |
| Modelo web | Spring MVC com virtual threads (JDBC é bloqueante) |
| Gateway | Spring Cloud Gateway Server WebMVC (`spring-cloud-starter-gateway-server-webmvc`) |
| Build | Maven com Maven Wrapper; POM pai único com os BOMs do Spring Boot e do Spring Cloud |
| Acesso a dados | Spring `JdbcClient` com SQL explícito |
| Migrações | Flyway, SQL puro, roll-forward (sem undo) |
| RabbitMQ | Spring AMQP |
| Testes | JUnit 5 e Testcontainers (PostgreSQL e RabbitMQ) |

**Serviços Python (Notificações, Certificados, Relatórios)**

| Item | Escolha |
|---|---|
| Linguagem | Python 3.13; imagem `python:3.13-slim` |
| Gerenciador | uv, com lockfile |
| Web e validação | FastAPI e Pydantic v2 |
| Acesso a dados | SQLAlchemy 2 e Alembic |
| RabbitMQ | `aio-pika`, com loop de consumo, ack/nack, retry e DLQ escritos pelo projeto |
| Testes | pytest e Testcontainers |

**S6, primeiro incremento (2026-11-10):** o consumidor de confirmação usa HTTP assíncrono
com `httpx`, driver `psycopg[binary]` 3 e SQLAlchemy assíncrono, servidor Uvicorn, e uv.lock
para versões exatas. Em desenvolvimento, `jsonschema[format]` valida o schema compartilhado,
PyYAML lê OpenAPI e Ruff verifica/formata Python. O extra `testcontainers[rabbitmq]` instala
pika somente para inicializar os testes; produção continua usando aio-pika.
A saúde interna fica em `/health`, sem rota no Gateway. O canal simulado é o registro
transacional em `notification_delivery`, com `processed_events` e tentativas; não persiste
e-mail. Só `registration.confirmed.v1` é consumido nesta fatia. Retry e DLQ seguem ADR-003,
com ACK da original após confirmação da republicação e sem promessa de transação distribuída.
O histórico de tentativas é persistido antes da leitura do perfil; quedas podem deixar
tentativas STARTED. O smoke Java–Python e a recuperação T09/T10/T24 deste incremento foram
executados com serviços reais. Casos adicionais e demais avisos estão registrados na spec.

**S6, segundo incremento (2026-11-12, spec 007):** a mesma fila recebe bindings
exatos de `registration.created.v1` e `registration.cancelled.v1`. O consumidor
valida payloads por tipo, reconhece created CONFIRMED/PENDING_PAYMENT sem efeito
e entrega created WAITLISTED e cancelled. O registro simulado é distinguido por
`event_type`, com deduplicação por mensagem. Avisos representam acontecimentos,
não uma projeção do estado atual, e são processados mesmo fora de ordem. A versão
e o instante original são preservados. A tabela existente comporta esses avisos
sem migração. Cancelamento por ACTIVITY_CANCELLED é aceito conforme contrato,
com demonstração do produtor correspondente dependente da S7.

**Frontend:** Next.js 16.x (ADR-010) com exportação estática; Node.js 24 LTS no build (`node:24-alpine`) e npm com lockfile; HeroUI v3 sobre Tailwind CSS v4; `oidc-client-ts` + `react-oidc-context` (PKCE); testes com Vitest, Testing Library, MSW e Playwright (spec S12).

**S10, primeiro incremento (2026-11-14, spec 009):** Relatórios usa
`jsonschema[format]` também na entrada do consumidor para validar os arquivos
compartilhados de `contracts/events/` em runtime. Validadores Draft 2020-12 são
carregados uma vez com verificação de formatos, evitando manter uma segunda
definição dos payloads. Essa dependência auxiliar preserva FastAPI/Pydantic na
API HTTP e a stack Python acima. PostgreSQL aplica deduplicação e upserts
condicionais por versão na mesma transação, com testes contra banco real.

**Bibliotecas de teste do Núcleo e do Gateway (S1, aprovadas):** `testcontainers-keycloak` 4.4.0 (Keycloak real nos testes de integração), `com.networknt:json-schema-validator` 2.0.1 (payloads de eventos contra `contracts/events/`; a 3.x usa Jackson 3 e conflita com o validador de OpenAPI), `swagger-request-validator-core` 3.0.0 (respostas HTTP contra `contracts/http/`, publicado hoje como `openapi-request-validator-core`) e o contêiner `zricethezav/gitleaks` em `scripts/check-secrets.sh`. Spring Boot 4.1.2 com Spring Cloud 2025.1.4 (a linha Spring Cloud ainda é construída sobre o Boot 4.0; o Gateway WebMVC foi verificado com os testes da S1).

Bibliotecas já decididas em outros ADRs: `spring-security-oauth2-resource-server` e PyJWT (ADR-004), logging nativo do Spring Boot e `structlog` (ADR-011), JSON Schema em `contracts/events/` (ADR-008).

**Emenda da S4 (2026-11-11, aprovada pela equipe):**
- `spring-boot-starter-oauth2-client` (versão do BOM do Spring Boot), só em Pagamentos: obtém e renova o token de client credentials do cliente `payments-service` para ler o cadastro no Keycloak (FR-015 da S4). Alternativas: pedir o token à mão a cada cobrança (sem cache nem renovação) ou `keycloak-admin-client` (acopla a versão do cliente à do servidor e traz RESTEasy para um `GET`).
- Módulo Maven `common/` com a infraestrutura igual em Núcleo, Inscrições e Pagamentos: outbox (`OutboxWriter`, `OutboxPublisher`), web (`CorrelationIdFilter`, `ProblemException`, `ProblemDetailHandler`, `JwtSecurity`) e consumo (`ConsumerRetry`, `ConsumerTopology`, `ProcessedEvents`). Ficam por serviço o bean da exchange, `CurrentUser` e as regras de autorização. A extração é feita dentro da `feature/005-paid-registration`, antes do primeiro código de Pagamentos, em commits `refactor:` separados e com a lista de testes verdes de Núcleo e Inscrições como linha de base, porque a terceira cópia (Pagamentos) seria criada nessa mesma spec.

### Alternativas consideradas
1. Java 21 LTS: já instalado na máquina de desenvolvimento, mas é uma LTS mais antiga.
2. Gradle com Kotlin DSL: builds mais rápidos, porém com DSL a aprender e convenções compartilhadas a manter nos quatro módulos.
3. Spring Data JPA: menos código para CRUD, mas a reserva (ADR-007) e a outbox (ADR-006) são SQL explícito, e o mapeamento objeto-relacional esconde o comportamento transacional que o projeto precisa demonstrar.
4. Spring Cloud Gateway Server WebFlux: variante mais madura, mas é um segundo modelo de programação (reativo) para um único componente.
5. FastStream em Python: oferece validação Pydantic e AsyncAPI, mas a opção de retry foi removida na versão 0.6.0 (a documentação a chama de erro de design), o backoff precisaria ser escrito à mão do mesmo jeito, e a biblioteca é 0.x com quebra de API entre versões.
6. `psycopg` 3 com migrações SQL puras em Python: consistente com `JdbcClient` e Flyway, mas exige um executor de migrações e mais mapeamento manual.
7. Python 3.14: mais recente, porém sem verificação de wheels estáveis para as dependências escolhidas.
8. Liquibase nos serviços Java, para ter rollback: em SQL puro o rollback de cada changeset é escrito à mão (só alguns tipos de change têm rollback automático), e exigiria reescrever `V1` e `V2`. O `DATABASECHANGELOG` não traz nada que o `flyway_schema_history` já não registre.
9. Flyway com scripts de undo escritos à mão: dá rollback, mas nada verifica nem registra que o undo rodou. Descartado em favor de roll-forward (a constituição proíbe editar migração aplicada; correção é nova migração).

### Consequências
**Positivas:** SQL explícito nos dois lados, o que combina com ADR-006 e ADR-007; um único modelo de programação (servlet com virtual threads) nos quatro módulos Java; poucas bibliotecas "mágicas" a defender.
**Negativas:**
- Spring Boot 4.x é uma geração recente, e parte do material de terceiros ainda cobre a 3.x.
- A máquina de desenvolvimento tem Java 21 e não tem Maven nem JDK 25; fora do Docker é preciso instalar o JDK 25, e o Maven Wrapper dispensa instalar o Maven.
- Retry com backoff e DLQ precisam ser escritos nas duas linguagens (Spring AMQP e `aio-pika`) segundo uma topologia RabbitMQ comum (ADR-003).
- Mapeamento manual de linhas para objetos em Java e em Python.

### Validação
- Cada serviço constrói a partir do zero dentro do Docker (`./mvnw` e `uv sync --frozen`).
- Reserva atômica e outbox executam como SQL explícito, cobertos por testes com PostgreSQL real (T08 e T15).
- Java e Python consomem os mesmos eventos de exemplo (T13).

---

## Referências técnicas

- Spring Boot: https://docs.spring.io/spring-boot/
- Spring Cloud: https://spring.io/projects/spring-cloud
- uv: https://docs.astral.sh/uv/
- Next.js: https://nextjs.org/docs
- Docker Compose: https://docs.docker.com/compose/
- Keycloak: https://www.keycloak.org/documentation
- Spring Cloud Gateway: https://docs.spring.io/spring-cloud-gateway/reference/
- RabbitMQ: https://www.rabbitmq.com/docs
- PostgreSQL: https://www.postgresql.org/docs/
- Asaas: https://docs.asaas.com
