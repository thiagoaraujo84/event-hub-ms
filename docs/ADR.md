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
| Núcleo | eventos, atividades, organizações, `organization_member` |
| Inscrições | inscrições, `activity_capacity` e `organization_member` (réplicas, ADR-009), lista de espera, check-ins, `outbox`, `processed_events` |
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
- **RabbitMQ (Publish/Subscribe)** para toda comunicação entre serviços: eventos de domínio e o par comando/resultado da Saga de pagamento (`PaymentRequested`, `PaymentApproved`, `PaymentRejected`).
- Exchange do tipo **topic** por domínio (`core.events`, `registrations.events`, `payments.events`); cada consumidor tem fila própria.
- Consumidores DEVEM ser idempotentes (deduplicação por `eventId`, ADR-008), com retry por backoff e **dead-letter queue por consumidor** para mensagens que excedem as tentativas.
- Circuit Breaker NÃO é adotado: não há chamada HTTP síncrona entre serviços no caminho crítico. A chamada de Pagamentos ao Asaas usa timeout e retry limitado, descritos no PRD §17.

### Alternativas consideradas
1. Apenas HTTP síncrono.
2. Mensageria para toda comunicação, inclusive de cliente.
3. HTTP para clientes e RabbitMQ entre serviços.

Escolhida a terceira.

### Consequências
**Positivas:** desacoplamento temporal; tolerância a indisponibilidade de consumidores; escala independente.
**Negativas:** consistência eventual; monitoramento de filas e DLQ; idempotência obrigatória; o participante obtém o link de pagamento por consulta (a resposta inicial da inscrição não o contém).

### Validação
- Um evento `registration.confirmed.v1` é consumido por Notificações e Relatórios de forma independente.
- Com Notificações parada, a inscrição continua confirmada; ao restaurar, as mensagens pendentes são processadas.
- Mensagem repetida não gera efeito duplicado; mensagem venenosa chega à DLQ.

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
- **Validação do JWT nos serviços.** Java: `spring-security-oauth2-resource-server` com `jwk-set-uri` interno (`http://keycloak:8080/auth/realms/eventhub/protocol/openid-connect/certs`) e validação do `iss` contra a URL pública do realm, pois a descoberta por `issuer-uri` falharia dentro do contêiner (`localhost:8080` seria o próprio serviço). Python: PyJWT com `PyJWKClient` e cache de chaves. Os papéis são lidos de `realm_access.roles`. O `aud` NÃO é validado, porque o Keycloak não o inclui por padrão para clientes customizados; risco aceito: um token válido do realm é aceito por qualquer serviço, e a autorização por papel e por dono do recurso limita o dano.
- Fluxo do Frontend: **Authorization Code com PKCE**. O realm é versionado como JSON exportado, com usuários de seed (sem credenciais reais).
- Papéis (realm roles): `PARTICIPANT`, `ORGANIZER`, `ADMIN`. `ADMIN` gerencia organizações e consulta dados, sem poder editar eventos de outras organizações.
- O e-mail do usuário é o login no Keycloak. Notificações resolve o destinatário pelo `sub` (identificador do usuário) via Admin REST API, com um cliente confidencial de service account e a role `view-users`; os eventos não carregam e-mail (ADR-008).
- Nome, CPF/CNPJ e endereço do usuário são atributos obrigatórios do perfil no Keycloak. Pagamentos os lê por `sub` com uma service account própria (role `view-users`) para criar o cliente no Asaas e NÃO os persiste. Cada serviço usa credenciais distintas e somente leitura.
- O vínculo organizador↔organização NÃO fica no Keycloak: reside no Núcleo (`organization_member`), chaveado pelo `sub` do JWT. O Núcleo é a fonte de verdade da propriedade de eventos.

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
- Roteamento de `/auth/`, `/api/` e `/` verificado.

---

## ADR-005 — Consistência da inscrição paga: Saga orquestrada por Inscrições

**Status:** Aceita

### Contexto
Uma inscrição paga só é confirmada após pagamento aprovado; pagamento recusado ou expirado libera a reserva; falha de notificação não desfaz inscrição. Não há transação distribuída entre os bancos (ADR-002).

### Decisão
Implementar a **Saga orquestrada por Inscrições**, comunicando-se com Pagamentos exclusivamente por RabbitMQ:

1. Inscrições reserva a vaga atomicamente (ADR-007) e grava `PENDING_PAYMENT` com `expiresAt`, publicando `payment.requested.v1` pela outbox (ADR-006), com chave idempotente baseada em `registrationId`.
2. Pagamentos consome o evento, cria a cobrança no Asaas Sandbox, persiste o identificador externo e permanece aguardando o webhook. A criação da cobrança NÃO confirma nada.
3. O webhook autenticado e deduplicado de aprovação faz Pagamentos publicar `payment.approved.v1`; recusa ou expiração publica `payment.rejected.v1`.
4. Inscrições consome o resultado idempotentemente: aprovado → `CONFIRMED` e `registration.confirmed.v1`; rejeitado ou expirado → libera a vaga e muda o estado (`PAYMENT_REJECTED` ou `EXPIRED`).
5. `expiresAt = min(agora + TTL, limite da atividade)`, e o vencimento da cobrança no Asaas é a data de `expiresAt` (PRD, RN08). Um job de expiração em Inscrições libera reservas vencidas sem resultado e publica `registration.expired.v1`; Pagamentos então cancela a cobrança. Como o `dueDate` do Asaas tem precisão de dia, resta uma janela de corrida: resultado tardio para inscrição já expirada ou cancelada DEVE ser ignorado e registrado (WARN), sem confirmar.
6. Notificações, Relatórios e Certificados processam os eventos de forma independente.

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
- Webhook repetido e webhook com segredo inválido sem efeito indevido.
- Evento `payment.approved.v1` após a expiração não confirma a inscrição; a cobrança é cancelada ao expirar.
- `expiresAt` nunca excede o limite da atividade e o `dueDate` da cobrança é a data de `expiresAt`.
- Com RabbitMQ ou Pagamentos indisponível, a inscrição permanece `PENDING_PAYMENT` e é recuperável.

---

## ADR-006 — Transactional Outbox

**Status:** Aceita

### Contexto
Gravar o estado de negócio e publicar a mensagem em operações separadas pode perder eventos (ADR-005 depende de `payment.requested`, `payment.approved` e `registration.confirmed`).

### Decisão
Implementar **Transactional Outbox** em **Inscrições e Pagamentos**:
- A mudança de estado e a linha de `outbox` são gravadas na mesma transação local.
- **Implementação própria, sem biblioteca.** Um publicador `@Scheduled` lê lotes da tabela `outbox` com `SELECT ... FOR UPDATE SKIP LOCKED`, publica no RabbitMQ e marca as linhas como publicadas na transação do lote. Intervalo e tamanho do lote são configuráveis. A entrega é **pelo menos uma vez** (uma falha entre a publicação e o commit republica o lote); os consumidores deduplicam (ADR-008).
- A ordem de publicação segue a ordem de gravação por agregado enquanto houver **um único publicador por serviço**, que é o caso do protótipo. Com várias réplicas, particionar por agregado seria necessário e fica como evolução.

Núcleo publica eventos `activity.*` com a mesma técnica DEVERIA, mas isso é opcional no protótipo; se omitido, registrar a limitação no PRD.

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
- Reduzir a capacidade abaixo de `reserved` DEVE ser rejeitado.

### Alternativas consideradas
1. `SELECT ... FOR UPDATE` na atividade.
2. Contar inscrições ativas com lock consultivo.
3. `UPDATE` condicional em contador (escolhida).

### Consequências
**Positivas:** uma operação atômica simples, fácil de testar sob concorrência.
**Negativas:** contador precisa permanecer consistente com as inscrições; linha quente por atividade sob alta concorrência.

### Validação
- Teste com N requisições simultâneas, com N próximo e muito acima da capacidade: `reserved` nunca excede `capacity` e o número de inscrições ativas é igual a `reserved`.

---

## ADR-008 — Contrato e versionamento de eventos

**Status:** Aceita

### Contexto
Serviços em Java e Python se comunicam por eventos (RQ05); o contrato precisa ser explícito, versionado e rastreável (RQ06).

### Decisão
Todo evento usa um **envelope JSON**:

```json
{
  "eventId": "uuid",
  "type": "registration.confirmed.v1",
  "occurredAt": "2026-01-01T12:00:00Z",
  "correlationId": "uuid",
  "registrationId": "uuid",
  "payload": { }
}
```

- `type` carrega a versão (`.v1`). Mudança compatível mantém a versão (apenas campos opcionais novos); mudança incompatível cria `.v2` e o produtor publica as duas durante a migração.
- O payload é mínimo e NÃO DEVE conter dados pessoais além de identificadores.
- Consumidores DEVEM ignorar campos desconhecidos e deduplicar por `eventId` na tabela `processed_events`.
- O catálogo de eventos e seus payloads é mantido no PRD §9.
- O contrato executável de cada tipo de evento é um **JSON Schema** em `contracts/events/<type>.json` (por exemplo, `registration.confirmed.v1.json`). Produtores e consumidores, em Java e em Python, DEVEM validar seus payloads contra o mesmo arquivo nos testes. Não há geração de código a partir dos schemas.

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

---

## ADR-009 — Check-in em Inscrições e réplica local de dados de atividade

**Status:** Aceita

### Contexto
O check-in exige saber se o participante tem inscrição `CONFIRMED`. Inscrições precisa de capacidade, preço e janela da atividade (donos: Núcleo) no caminho crítico, sob 20× de carga (RQ02).

### Decisão
1. **Check-in pertence a Inscrições.** A presença é um atributo da inscrição confirmada (`checkedInAt`), sem novo estado. O check-in é idempotente e publica `registration.checked-in.v1` para Certificados e Relatórios.
2. **Réplica local.** O Núcleo publica `activity.published.v1`, `activity.updated.v1` e `activity.cancelled.v1`. Inscrições mantém `activity_capacity` (capacidade, preço, janela de inscrição) a partir deles e NÃO consulta o Núcleo por HTTP ao inscrever.
3. **Vínculo de organização.** O Núcleo publica `organization.member-added.v1` e `organization.member-removed.v1`. Inscrições (para autorizar o check-in) e Relatórios (para filtrar indicadores) mantêm réplica de `organization_member`; nenhum dos dois consulta o Núcleo por HTTP.
4. **Certificados** mantém réplica de presenças (de `checked-in`) e de horários de término (de `activity.*`). Elegível = check-in válido na atividade e atividade já encerrada; unicidade por `(participantId, activityId)`.

### Alternativas consideradas
1. Check-in no Núcleo (exigiria consultar Inscrições, quebrando ADR-002).
2. Check-in em serviço separado (sétimo serviço, sem ganho no escopo).
3. Check-in em Inscrições (escolhida).
4. Consulta HTTP síncrona ao Núcleo a cada inscrição (acoplaria a disponibilidade e criaria gargalo).

### Consequências
**Positivas:** sem chamada síncrona entre serviços; check-in sem projeção extra.
**Negativas:** Inscrições concentra mais responsabilidades; atividade recém-publicada só aceita inscrição depois que o evento é processado (consistência eventual).

### Validação
- Check-in duplicado não duplica presença; participante sem inscrição `CONFIRMED` é recusado.
- Atividade publicada passa a aceitar inscrição após o evento ser consumido.
- Certificado só é emitido após o término da atividade e uma única vez por `(participantId, activityId)`.

---

## ADR-010 — Interface web com Next.js

**Status:** Aceita

### Contexto
O escopo inclui uma UI mínima para participantes e organizadores. O enunciado não exige interface, então ela não pode comprometer o prazo dos serviços nem criar regras de negócio fora deles.

### Decisão
Implementar o **Frontend Web com Next.js (React)**, servido pelo Nginx em `/`.

- O frontend é apenas cliente: NÃO DEVE conter regra de negócio nem persistência de dados de domínio. Toda chamada passa por `/api/` (Nginx → Spring Cloud Gateway), nunca diretamente a um serviço.
- Autenticação por **Authorization Code com PKCE** contra o Keycloak, como cliente público (ADR-004). O frontend NÃO DEVE conter segredos, chaves do Asaas nem credenciais.
- A interface exibe o estado da inscrição obtido por consulta à API, pois o resultado do pagamento é assíncrono (ADR-005). Não presume confirmação.
- O escopo funcional da UI é definido no PRD (requisitos de interface). A UI NÃO DEVE ser pré-requisito para validar os fluxos de negócio: todo fluxo DEVE ser exercitável diretamente pela API.

### Alternativas consideradas
1. Sem UI, apenas API documentada (OpenAPI) e coleção de requisições.
2. SPA React sem framework.
3. Next.js (escolhida).

### Consequências
**Positivas:** interface demonstrável para a banca; Next.js oferece roteamento e build prontos.
**Negativas:** mais um contêiner para construir e operar; escopo adicional não exigido pelo enunciado; o fluxo OIDC no navegador precisa de URLs de redirecionamento corretas atrás do Nginx.

### Validação
- Login pelo Keycloak e consulta de atividades pela UI através de `/api/`.
- Inscrição paga exibe `PENDING_PAYMENT` e só passa a `CONFIRMED` após o resultado do pagamento.
- Os mesmos fluxos funcionam por chamada direta à API, sem a UI.

---

## ADR-011 — Observabilidade: logs estruturados e correlationId

**Status:** Aceita

### Contexto
O RQ06 exige rastrear uma inscrição pelos componentes e diagnosticar falhas. Os serviços usam duas linguagens, então o formato dos logs e a propagação do identificador de correlação precisam ser os mesmos nas duas.

### Decisão
- Todos os logs DEVEM ser JSON, uma linha por registro, com os campos `timestamp`, `level`, `service`, `correlationId`, `registrationId` (quando houver) e `message`.
- **Java:** logging estruturado nativo do Spring Boot (`logging.structured.format.console=logstash`), que exige Spring Boot 3.4 ou superior. **Python:** `structlog`. Nenhuma biblioteca de log adicional.
- **Propagação do `correlationId`:** o cabeçalho `X-Correlation-Id` é gerado no Gateway (UUID) quando ausente ou inválido, inclusive nas requisições do webhook do Asaas. Cada serviço o lê, o coloca no contexto de log (MDC em Java, `contextvars` em Python) e o repassa. Produtores o copiam para o campo `correlationId` do envelope do evento (ADR-008); consumidores o restauram no contexto de log ao processar a mensagem.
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
| Migrações | Flyway, SQL puro |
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

**Frontend:** Next.js 16.x (ADR-010). A versão do Node é fixada na spec do frontend.

Bibliotecas já decididas em outros ADRs: `spring-security-oauth2-resource-server` e PyJWT (ADR-004), logging nativo do Spring Boot e `structlog` (ADR-011), JSON Schema em `contracts/events/` (ADR-008).

### Alternativas consideradas
1. Java 21 LTS: já instalado na máquina de desenvolvimento, mas é uma LTS mais antiga.
2. Gradle com Kotlin DSL: builds mais rápidos, porém com DSL a aprender e convenções compartilhadas a manter nos quatro módulos.
3. Spring Data JPA: menos código para CRUD, mas a reserva (ADR-007) e a outbox (ADR-006) são SQL explícito, e o mapeamento objeto-relacional esconde o comportamento transacional que o projeto precisa demonstrar.
4. Spring Cloud Gateway Server WebFlux: variante mais madura, mas é um segundo modelo de programação (reativo) para um único componente.
5. FastStream em Python: oferece validação Pydantic e AsyncAPI, mas a opção de retry foi removida na versão 0.6.0 (a documentação a chama de erro de design), o backoff precisaria ser escrito à mão do mesmo jeito, e a biblioteca é 0.x com quebra de API entre versões.
6. `psycopg` 3 com migrações SQL puras em Python: consistente com `JdbcClient` e Flyway, mas exige um executor de migrações e mais mapeamento manual.
7. Python 3.14: mais recente, porém sem verificação de wheels estáveis para as dependências escolhidas.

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
