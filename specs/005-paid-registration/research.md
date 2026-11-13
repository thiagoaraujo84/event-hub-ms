# Research: Inscrição paga: cobrança e confirmação (S4)

A stack, a Saga e os mecanismos estão fixados nos ADR-003, 005, 006, 007, 008 e 012, e a S2 e a S3 os implementaram em `registrations/`. Esta pesquisa decide o que esses documentos deixam em aberto para a S4. Não há `NEEDS CLARIFICATION` restante. As duas decisões que dependiam da equipe foram tomadas em 2026-11-11: a dependência nova `spring-boot-starter-oauth2-client` foi aprovada (R10) e a infraestrutura comum é extraída para `common/` na S4 (R1).

Fonte externa conferida (Context7, documentação do Asaas, 2026-11-04): o evento de webhook traz `id` (identificador do evento, para deduplicação), `event` e `payment` (com `id`, `externalReference`, `invoiceUrl`); o token vem no cabeçalho `asaas-access-token`; `GET /v3/customers` e `GET /v3/payments` filtram por `externalReference` e respondem `{ data: [...] }`; `POST /v3/payments` devolve `id` e `invoiceUrl`; a chave de API vai no cabeçalho `access_token`.

## R1. Código de infraestrutura de Pagamentos: extração para `common/` na S4 (decisão da equipe, 2026-11-11)

- **Situação:** `OutboxWriter`, `OutboxPublisher`, `RabbitConfig`, `SecurityConfig` e `CurrentUser` de Inscrições têm o comentário `ponytail: cópia do Núcleo; extrair para um módulo common/ quando Pagamentos (S4) precisar do mesmo código`. A S4 é esse momento.
- **Decisão:** extrair para o módulo Maven `common/`, dentro da S4 e antes de Pagamentos: `OutboxWriter`, `OutboxPublisher` (exchange por propriedade), `CorrelationIdFilter`, `ProblemException`, `ProblemDetailHandler`, a parte JWT do `SecurityConfig` (`JwtSecurity`), `ConsumerRetry`, `ConsumerTopology` e `ProcessedEvents` (fila e ligações por propriedade). Ficam por serviço: `CurrentUser` (formatos diferentes), as regras de autorização e os testes de integração da outbox, inclusive `OutboxWriterTest`, que precisam do banco do serviço. O bean da exchange de eventos também foi para `common/` (`OutboxConfig`, a partir de `eventhub.outbox.exchange`), em vez de um `RabbitConfig` por serviço: é o mesmo valor que o publicador já lê (decidido na implementação). Rede de segurança: a lista de testes verdes de Núcleo e Inscrições antes e depois da extração; commits `refactor:` separados. Os comentários `ponytail: cópia do Núcleo...` saem. Emenda ao ADR-012.
- **Alternativa rejeitada pela equipe em 2026-11-11 (era a recomendação original):** Pagamentos receberia cópias e a extração iria para uma branch `chore/` depois do merge. Motivo da recomendação: a constituição separa `feature/*` (comportamento) de `chore/*` (manutenção sem mudança de comportamento). Extrair agora mexe em Núcleo e Inscrições e nos testes deles no mesmo PR que cria um serviço e a Saga, e uma regressão na outbox ficaria misturada com o fluxo pago. Com três cópias reais, a extração também fica mais fácil de desenhar (as diferenças entre os três são o nome da exchange e as regras de autorização).

## R2. Criar inscrição paga em `RegistrationService.create`

- **Mantido:** replay da chave, 404, janela (422), `INSERT` com `ON CONFLICT` e o índice parcial (409 `already-registered`), caminho rápido de reserva e decisão de fila sob o bloqueio (S3, R1 e R4).
- **Removido:** a recusa 422 `paid-activity-not-supported` (FR-001).
- **Mudança:** depois de reservar (no caminho rápido ou sob o bloqueio), se `price > 0`:
  1. `expiresAt = min(clock.instant() + REGISTRATION_TTL, registrationClosesAt)` (FR-002). Com a janela aberta, sempre futuro.
  2. `UPDATE registration SET status = 'PENDING_PAYMENT', expires_at = :e, version = 1 WHERE id = :id` (a linha foi inserida `CONFIRMED`, versão 2, como na S2; o mesmo truque do `markWaitlisted`).
  3. Outbox: `registration.created.v1` (versão 1, `status` `PENDING_PAYMENT`) e `payment.requested.v1` (versão 1, `amount` = preço da réplica, `expiresAt`). Sem `registration.confirmed.v1` (FR-003).
  - Sem vaga, a paga segue a gratuita (fila ou 409), sem `payment.requested.v1` (FR-005).
- **`REGISTRATION_TTL`:** `eventhub.registration.ttl: ${REGISTRATION_TTL:15m}` (`Duration`), lido por `RegistrationService` e `WaitlistPromotion`.
- **Resposta:** `Registration` ganha `expiresAt` (nulo fora de `PENDING_PAYMENT`, omitido no JSON); as três consultas leem a coluna e só a expõem em `PENDING_PAYMENT` (FR-004).
- **Alternativa:** inserir já `PENDING_PAYMENT` (exigiria decidir o estado antes da reserva e reordenar a precedência da S2; mesmo motivo da S3, R4).

## R3. Promoção paga em `WaitlistPromotion` (FR-010 a FR-013)

- **Decisão:** a consulta de vagas, já sob o bloqueio, passa a ler também `price` e `registration_closes_at`:
  - `price = 0`: ramo atual, sem mudança (S3).
  - `price > 0` e `agora >= registration_closes_at`: **não promove** (clarify de 2026-11-04, FR-013). A vaga fica livre e a fila fica como está; uma linha INFO registra a promoção suspensa.
  - `price > 0` e antes do fechamento: os primeiros `n` da fila viram `PENDING_PAYMENT` com `expires_at = min(agora + TTL, registration_closes_at)` (o mesmo para todos do lote), `version = version + 1`, `reserved + k`; para cada um, `registration.promoted.v1` (`v+1`, `status` `PENDING_PAYMENT`) e `payment.requested.v1` (`v+1`, preço atual).
- **Preço atual:** o da réplica no instante da promoção, como a FR-010 pede. Fila criada quando a atividade era gratuita e promovida depois de virar paga vai a `PENDING_PAYMENT` (fecha o risco R8 da S3).
- **Uma classe, dois ramos:** a função continua a mesma para cancelamento e aumento de capacidade (FR-012); nenhuma chamada nova.
- **Invariante I3 da S3:** passa a ser "fila não vazia implica sem vaga livre, **exceto** atividade paga com `agora >= registration_closes_at`" (e a exceção já existente de `agora >= starts_at`). O teste de concorrência de fila confere a versão nova.

## R4. Cancelar `PENDING_PAYMENT` (FR-009)

- **Decisão:** em `RegistrationService.cancel`, a condição de liberar vaga e promover passa de `status == CONFIRMED` para `status` em {`PENDING_PAYMENT`, `CONFIRMED`} (os estados que ocupam vaga, PRD §8.1). O resto da S3 (ordem de bloqueios, idempotência por estado, prazo `startsAt`, evento antes da promoção) não muda.
- `PAYMENT_REJECTED` e `EXPIRED` não são produzidos na S4; `not-cancellable` continua fora do contrato (é da S5, que os produz).
- Pagamentos é avisado só pelo `registration.cancelled.v1` já existente (R8).

## R5. Inscrições consome `payment.approved.v1` pela fila que já existe

- **Decisão:** a fila `registrations.core` ganha uma ligação a mais, com a exchange `payments.events` e a chave `payment.approved.v1`. A exchange `payments.events` é criada pelo provisionamento do broker (R17); Inscrições só liga a fila a ela, sem declará-la. `CoreEventsListener.handle` ganha o caso `payment.approved.v1`, que delega a uma classe nova `PaymentResults` no pacote `registration`. Deduplicação por `messageId`, transação, MDC de `correlationId`, retry e DLQ são os da S2, sem código novo.
- **Por quê:** uma segunda fila exigiria generalizar `ConsumerRetry` e `ConsumerTopology`, hoje presos a uma fila só (constantes `QUEUE`, `DLQ`, `retryQueue`), para ganhar só isolamento entre fontes. O nome `registrations.core` fica impreciso; o comentário da topologia passa a dizer que é a fila de entrada de Inscrições. Renomear a fila é mudança de topologia em ambiente com dados; fica para a extração do R1, se valer.
- **`PaymentResults.approve(registrationId, paymentId)`** (FR-006 a FR-008):
  1. `SELECT ... FROM registration WHERE id = :id FOR UPDATE`. Ausente: exceção, que leva ao retry e à DLQ (FR-007: não acontece em operação normal).
  2. `status = PENDING_PAYMENT` e `clock.instant() < expires_at`: `status = 'CONFIRMED'`, `version + 1`, e `registration.confirmed.v1` na outbox com a nova versão; INFO.
  3. Qualquer outro caso: nada muda, WARN `late_payment_ignored` com `registrationId` e `paymentId`.
- **Concorrência com o cancelamento (FR-008):** a aprovação bloqueia só a linha da inscrição (não muda vagas, então não precisa da atividade); o cancelamento bloqueia a atividade e depois a inscrição. A aprovação segura um único bloqueio, então não há ciclo. Quem bloqueia a inscrição primeiro vence, e o outro relê o estado novo: cancelamento depois da confirmação cancela uma `CONFIRMED`; aprovação depois do cancelamento cai no WARN.
- **Correlação:** o envelope de `payment.approved.v1` carrega o `correlationId` guardado no pagamento (o do pedido original); o listener já o põe no MDC, e o `OutboxWriter` o grava em `registration.confirmed.v1` (FR-031).

## R6. Topologia de Pagamentos

- Exchange própria `payments.events` (topic, durável) para a outbox de Pagamentos.
- Fila `payments.registrations`, ligada a `registrations.events` com `payment.requested.v1` e `registration.cancelled.v1`; filas de retry com TTL (`5s,30s,2m`, configurável) e DLQ `payments.registrations.dlq`, como em Inscrições. Pagamentos só liga a fila a `registrations.events`, criada pelo provisionamento (R17), sem declará-la.
- **Um consumidor** (`concurrentConsumers = 1`, o padrão do Spring AMQP). Mantém serial a criação de clientes do mesmo participante (R7). `ponytail:` no listener, com o teto e a saída (bloqueio consultivo por participante se a concorrência subir).
- Ordem de chegada entre `payment.requested.v1` e `registration.cancelled.v1` da mesma inscrição não é garantida (o retry reordena); por isso o cancelamento de inscrição desconhecida deixa um `CANCELLED` (R8).

## R7. Criação da cobrança: bloqueio da linha durante as chamadas ao provedor

- **Fluxo, numa transação por mensagem** (a mesma estrutura do `CoreEventsListener`):
  1. Deduplicação por `messageId` (`processed_events`).
  2. `INSERT INTO payment (... status 'PENDING_CREATION', version 1) ON CONFLICT (registration_id) DO NOTHING` e `SELECT ... WHERE registration_id = :r FOR UPDATE`.
  3. Estado diferente de `PENDING_CREATION` (já `CANCELLED`, ou já criado por entrega anterior): nada a fazer (FR-014, FR-025).
  3a. `now >= expires_at` (relógio injetado): nada a fazer, WARN `charge_skipped_expired`, a transação comita (com o `processed_events`) e o pagamento fica `PENDING_CREATION` até a S5 (clarificação 2026-11-05). Garante que o `dueDate` nunca é passado e que não há cobrança pagável depois do prazo.
  4. Ler o cadastro no Keycloak (R10), garantir o cliente (R11) e achar-ou-criar a cobrança: `GET /payments?externalReference=<registrationId>`; existindo uma não removida, reutilizar; senão `POST /payments` (FR-017).
  5. `UPDATE payment SET status = 'CHARGE_CREATED', asaas_payment_id, invoice_url, version = 2`; INFO.
  - Qualquer falha (Keycloak, Asaas, timeout, banco) desfaz a transação, inclusive o `processed_events`; a mensagem vai ao retry e, esgotado, à DLQ (FR-019). A repetição é segura porque o passo 4 consulta por `externalReference` antes de criar cliente e cobrança (US2, cenários 3 e 4; T17 parcial).
- **Por que segurar o bloqueio da linha durante as chamadas HTTP:** é o que torna a corrida com o cancelamento trivial (FR-026). O consumo de `registration.cancelled.v1` e o webhook bloqueiam a mesma linha e esperam a criação terminar; quando rodam, veem `CHARGE_CREATED` com o identificador externo e removem a cobrança (ou aprovam). Sem o bloqueio, seria preciso um estado "remoção pendente" e uma segunda via de compensação para a cobrança criada depois do cancelamento.
- **Custo e teto:** uma conexão de banco e o bloqueio de uma linha ficam presos durante a chamada ao provedor (timeouts explícitos: conexão 5 s, leitura 10 s, R11). Com um consumidor, é no máximo uma conexão; só o cancelamento e o webhook **da mesma inscrição** esperam. `ponytail:` no código: se o provedor lento travar o webhook, trocar por estado de remoção pendente.
- **Alternativa:** duas transações (registrar `PENDING_CREATION`, chamar o provedor fora da transação, gravar o resultado), com a deduplicação por `messageId` comitada antes da chamada. Rejeitada: a reentrega depois de uma falha seria descartada como repetida e a cobrança nunca seria criada; corrigir isso traz o estado de remoção pendente de volta.

## R8. Cancelamento em Pagamentos (FR-025, FR-026)

- **Na transação do consumo de `registration.cancelled.v1`**, com a linha bloqueada (`INSERT ... ON CONFLICT DO NOTHING` + `FOR UPDATE`, como no R7):
  - **Desconhecido:** inserir `CANCELLED` (versão 1, `participant_id` do evento, sem valor nem prazo). O `payment.requested.v1` que chegar depois cai no passo 3 do R7.
  - **`PENDING_CREATION`:** `CANCELLED`, sem chamar o provedor. Uma criação em andamento não existe nesse instante: ela segura a linha (R7).
  - **`CHARGE_CREATED`:** `DELETE /payments/{asaas_payment_id}` (404 do provedor = já removida, tratado como sucesso) e depois `CANCELLED`. Se o `DELETE` falhar, a transação desfaz e a mensagem volta pelo retry; se o commit falhar depois do `DELETE`, a reentrega remove de novo (404) e conclui.
  - **`APPROVED` ou `CANCELLED`:** nada (sem estorno; FR-026).
  - INFO por cancelamento; nenhum evento publicado (PRD §8.2).
- O `reason` do evento não muda nada na S4 (`ACTIVITY_CANCELLED` é da S7 e terá o mesmo tratamento).

## R9. Webhook (FR-021 a FR-024)

- **Rota:** `POST /api/webhooks/asaas` em Pagamentos, `permitAll` no `SecurityConfig` de Pagamentos e no Gateway (só esse método e caminho); todas as outras rotas continuam exigindo JWT.
- **Ordem:**
  1. Cabeçalho `asaas-access-token` comparado a `ASAAS_WEBHOOK_TOKEN` com `MessageDigest.isEqual` sobre os bytes UTF-8 (tempo constante). Ausente ou diferente: 401 problem `unauthorized`, WARN sem o valor recebido, nada lido nem gravado.
  2. Ler o corpo como `JsonNode` (campos desconhecidos ignorados, o contrário da política das rotas públicas). JSON inválido, `id` ou `event` ausente, ou `payment.id` ausente em `PAYMENT_CONFIRMED`/`PAYMENT_RECEIVED`: 400 problem `validation`, WARN `webhook_malformed` sem o corpo, nada gravado (US4, cenário 7; clarificação 2026-11-06). O 400 conta como falha no Asaas e pode pausar a fila depois de 15; é o pretendido: um corpo ilegível indica leitor quebrado ou formato novo, e a fila pausada guarda os eventos por até 14 dias, enquanto um 200 perderia a aprovação.
  3. Transação: `INSERT INTO webhook_event (event_id, event_type) ON CONFLICT DO NOTHING`. Repetido: 200 sem efeito.
  4. Tipo fora de {`PAYMENT_CONFIRMED`, `PAYMENT_RECEIVED`}: grava `result = 'IGNORED'`, 200.
  5. `SELECT ... FROM payment WHERE asaas_payment_id = :p FOR UPDATE`. Desconhecido: `UNKNOWN_CHARGE`, WARN, 200. Fora de `CHARGE_CREATED`: `NO_EFFECT`, 200.
  5a. `CHARGE_CREATED`: `GET /payments/{asaas_payment_id}` no Asaas (R11), com a linha bloqueada (mesmo teto do R7). 404, `status` fora de {`CONFIRMED`, `RECEIVED`} ou `value` diferente de `amount` (comparação `BigDecimal` com escala 2): `result = 'NOT_CONFIRMED'`, WARN `webhook_not_confirmed`, 200. O 404 fica aqui e não no 502 porque não muda com o reenvio: 15 respostas de erro pausariam a fila e segurariam as aprovações de todos; com a chave da API errada, toda consulta dá 404 e o WARN repetido denuncia. Inacessível, 5xx ou tempo esgotado: exceção, a transação desfaz (inclusive o `webhook_event`) e a resposta é 502 (problem genérico), para o Asaas reenviar (clarificação 2026-11-05, FR-023).
  6. Confirmado pelo provedor: `APPROVED`, `version + 1`, `payment.approved.v1` na outbox com o `correlationId` do pagamento posto no MDC antes de gravar (FR-031); `APPROVED`, INFO, 200.
  - Falha de banco em qualquer passo: a transação desfaz e a resposta é 500 (problem genérico), para o Asaas reenviar (FR-022).
- **Por que consultar o provedor:** o token do webhook é o único segredo entre o Asaas e o serviço; com a consulta, um token vazado não confirma inscrição sem pagamento, e o valor aprovado é o que o Asaas registra, não o do corpo. Custo: uma chamada por aprovação, só para pagamento `CHARGE_CREATED` (repetidos, ignorados e desconhecidos não chamam o Asaas).
- **Aprovações simultâneas** (`PAYMENT_CONFIRMED` e `PAYMENT_RECEIVED` com `id`s diferentes): as duas passam do passo 3; a segunda espera o bloqueio do passo 5 e vê `APPROVED` (FR-024).
- **Correlação no log do webhook:** o `CorrelationIdFilter` cria um `correlationId` para a requisição; ao achar o pagamento, o serviço troca o MDC pelo `correlationId` dele, então as linhas do processamento trazem o do pedido original (US7, cenário 2).

## R10. Leitura do cadastro no Keycloak — dependência aprovada em 2026-11-11

- **Decisão (aprovada em 2026-11-11):** `spring-boot-starter-oauth2-client` (versão do BOM do Spring Boot 4.1, sem versão no POM) para obter e renovar o token de client credentials do cliente `payments-service`, ligado ao `RestClient` pelo `OAuth2ClientHttpRequestInterceptor` do Spring Security. A leitura é `GET {KEYCLOAK_URL}/admin/realms/eventhub/users/{participantId}`; o código lê `firstName`, `lastName` e os atributos `cpfCnpj`, `postalCode`, `address`, `addressNumber`, `province`, e monta o pedido de cliente ao Asaas em memória.
- **Por quê:** é o mesmo ecossistema já usado (Spring Security), cuida de cache e expiração do token e evita escrever o fluxo OAuth à mão. Exige emendar o ADR-012 (biblioteca nova) e aprovação prévia (regra do projeto: perguntar antes de instalar).
- **Alternativas:** (a) pedir o token à mão a cada criação de cobrança, com `RestClient` (sem dependência nova; um pedido de token a mais por cobrança, aceitável no protótipo, `ponytail:` com o teto); é a saída se a dependência não for aprovada. (b) `keycloak-admin-client` (acopla a versão do cliente à do servidor 26.5 e traz RESTEasy; pesado para um `GET`).
- **Privacidade (FR-015):** o perfil vive só no escopo do método; nenhum `toString` do registro com os dados (record com `toString` sobrescrito), nenhum log do corpo, nenhuma coluna. A service account já tem só `view-users` (realm versionado).
- **Erros:** Keycloak fora, 401 do token ou usuário inexistente sobem como exceção e seguem o retry/DLQ (FR-019). `PROFILE_INCOMPLETE` é da S5.

## R11. Cliente do Asaas

- **`RestClient`** (já no `spring-boot-starter-webmvc`), base `ASAAS_BASE_URL`, cabeçalho `access_token: ${ASAAS_API_KEY}`, `User-Agent` fixo, timeouts de conexão 5 s e leitura 10 s (`JdkClientHttpRequestFactory`). Sem log de corpo.
- **Operações:** `GET /customers?externalReference=`, `POST /customers` (`name`, `cpfCnpj`, endereço, `externalReference = participantId`, `notificationDisabled = true`, para o Asaas não enviar e-mails: notificação é da S6), `GET /payments?externalReference=`, `GET /payments/{id}` (conferência do webhook, R9), `POST /payments` (`customer`, `billingType = UNDEFINED`, `value`, `dueDate`, `externalReference = registrationId`, `description` sem dado pessoal), `DELETE /payments/{id}`.
- **Cliente único por participante (FR-016):** vínculo em `asaas_customer`; sem vínculo, a consulta por `externalReference`; sem resultado, cria; grava o vínculo. O consumidor único (R6) evita a corrida entre duas cobranças do mesmo participante.
- **`dueDate`:** `expiresAt.atZone(ZoneId.of("America/Sao_Paulo")).toLocalDate()` (FR-017, PRD §16.2).
- **Valor:** `BigDecimal` com escala 2, do `amount` textual do evento.
- **Nunca Produção (FR-032):** a aplicação recusa subir se `ASAAS_BASE_URL` apontar para `api.asaas.com` (o host de produção): uma checagem na inicialização, com teste.

## R12. Stub do Asaas: módulo `asaas-stub/`, usado nos testes e no Compose

- **Decisão:** módulo Maven pequeno, Java puro, com `com.sun.net.httpserver.HttpServer` (JDK) e o Jackson já gerenciado pelo BOM. Guarda em memória clientes e cobranças, implementa as seis operações do R11 (com filtro por `externalReference`, e cobranças removidas fora das listas), valida o cabeçalho `access_token` e expõe, para os testes e o smoke:
  - `GET /__stub/state`: contagens e listas (clientes por `externalReference`, cobranças, removidas, pedidos recebidos);
  - `POST /__stub/payments/{id}/pay`: marca a cobrança `CONFIRMED` (o `GET /payments/{id}` passa a refleti-lo) e dispara ao webhook configurado (`STUB_WEBHOOK_URL`, `STUB_WEBHOOK_TOKEN`) o evento `PAYMENT_CONFIRMED` com `id` novo;
  - controles de falha para os testes (próxima chamada responde 500 ou demora além do timeout).
- **Nos testes de Pagamentos:** dependência de teste; cada IT sobe o stub no mesmo processo, numa porta livre, e confere o estado direto (T26: um cliente por participante; uma cobrança por inscrição). Não é mock: Pagamentos fala HTTP de verdade com ele.
- **No Compose:** serviço `asaas-stub` (imagem com o mesmo módulo), e o `.env.example` passa a apontar `ASAAS_BASE_URL` para ele, com `ASAAS_API_KEY` e `ASAAS_WEBHOOK_TOKEN` fictícios de desenvolvimento. A demonstração troca as três variáveis pelas do Sandbox (PRD §16.3).
- **Alternativas:** WireMock (dependência nova; cenários com estado para "achar a cobrança criada antes" ficam frágeis); `MockRestServiceServer` (mock no cliente, sem HTTP real nem estado, e não serve ao Compose).

## R13. Versões e eventos

| Agregado | Caminho | Eventos (`aggregateVersion`) |
|---|---|---|
| Inscrição | paga com vaga | `registration.created` (1, `PENDING_PAYMENT`), `payment.requested` (1) |
| Inscrição | aprovada no prazo | `registration.confirmed` (v+1) |
| Inscrição | promovida, paga | `registration.promoted` (v+1, `PENDING_PAYMENT`), `payment.requested` (v+1) |
| Inscrição | cancelada | `registration.cancelled` (v+1), inclusive de `PENDING_PAYMENT` |
| Pagamento | `PENDING_CREATION` → `CHARGE_CREATED` → `APPROVED` | versões 1, 2, 3; só `APPROVED` publica `payment.approved` (3) |
| Pagamento | → `CANCELLED` | versão +1, sem evento |

- `payment.requested.v1` tem o `aggregateId` da inscrição e a versão do evento de estado que o acompanha: não é uma mudança de estado, e ninguém o projeta por versão (o único consumidor deduplica por `registrationId`). Fica escrito no schema e no ADR-008.
- Schemas novos: `payment.requested.v1.json`, `payment.approved.v1.json`; `amount` é texto com duas casas, como `price` em `activity.*.v1`.

## R14. Segurança, Gateway e observabilidade

- **Gateway:** rota `payments` (`Path=/api/registrations/*/payment,/api/webhooks/asaas`) declarada **antes** de `registrations`; `GatewaySecurityConfig` com `requestMatchers(POST, "/api/webhooks/asaas").permitAll()` antes de `/api/**`. O Nginx não muda (já manda `/api/` ao Gateway).
- **Pagamentos:** JWT validado no serviço (cópia do `SecurityConfig`), `GET /api/registrations/*/payment` só `PARTICIPANT`; autorização por `participant_id = sub` (404 para alheio ou desconhecido).
- **Segredos:** `ASAAS_API_KEY`, `ASAAS_WEBHOOK_TOKEN`, `PAYMENTS_CLIENT_SECRET` só por ambiente; `check-secrets.sh` ganha os nomes novos na busca nos logs.
- **Logs:** JSON (`logstash`), `service: payments`, `correlationId` e `registrationId` no MDC em todo consumo e no webhook. INFO por criação, aprovação, confirmação e cancelamento; WARN para token inválido, webhook malformado, cobrança desconhecida e `late_payment_ignored`. Erros do Asaas e do Keycloak: só status HTTP e código de erro do provedor, nunca corpo nem `getMessage()` (podem ecoar CPF, nome ou endereço), nem em log nem em cabeçalho de retry/DLQ; mesmo padrão do `ConsumerRetry` de Inscrições, que registra só a classe da exceção.

## R15. O que os testes têm de provar

PostgreSQL, RabbitMQ e Keycloak reais em contêiner, tokens reais, stub do Asaas por HTTP, test-first.

| Teste | Prova |
|---|---|
| Paga com vaga (Inscrições) | 201 `PENDING_PAYMENT` com `expiresAt`, `reserved + 1`, `created` e `payment.requested` válidos no schema, nenhum `confirmed` |
| `expiresAt` com TTL e com janela curta (relógio fixo) | `agora + TTL` e `registrationClosesAt` (FR-002) |
| Paga lotada, com e sem fila; replay; `already-registered` | FR-005, T16 |
| Aprovação no prazo, repetida, tardia, de `CANCELLED`, desconhecida | `CONFIRMED` uma vez; WARN `late_payment_ignored`; retry/DLQ |
| Aprovação e cancelamento simultâneos (muitas rodadas) | um vence, estado e eventos coerentes, sem deadlock (FR-008) |
| Cancelar `PENDING_PAYMENT` com fila | vaga liberada, promoção paga, `cancelled` antes |
| Promoção paga: por cancelamento, por aumento de capacidade, preço mudado, janela fechada | FR-010 a FR-013 |
| Concorrência de fila com atividade paga | ocupação = `PENDING_PAYMENT` + `CONFIRMED`, invariante com a exceção da FR-013 (SC-007) |
| T03 (Pagamentos) | `CHARGE_CREATED`, identificador e link persistidos, inscrição intocada; cobrança com `externalReference`, `UNDEFINED`, `dueDate` em São Paulo (inclusive inscrição às 22h de Brasília) |
| T26 | dois pedidos do mesmo participante: um cliente; cliente criado por tentativa anterior sem vínculo é reutilizado; busca de nome, CPF, endereço e e-mail no banco, nos logs capturados e nas mensagens não acha nada |
| Repetição e criação interrompida | mesma mensagem duas vezes; stub falha depois de criar (timeout): uma cobrança só |
| Pedido depois do prazo | `payment.requested.v1` com `expiresAt` vencido (relógio controlado): stub sem chamada, pagamento `PENDING_CREATION`, mensagem fora da fila e da DLQ |
| Keycloak e Asaas fora | retry e DLQ, pagamento continua `PENDING_CREATION`, nada pela metade |
| Cancelamento em Pagamentos | `PENDING_CREATION` (stub sem pedido de criação, nem depois), `CHARGE_CREATED` (removida no stub), desconhecido seguido de `payment.requested` (sem cobrança), `APPROVED` (nada removido), repetido |
| Cancelamento durante a criação | o stub demora; o cancelamento espera e remove a cobrança recém-criada (FR-026) |
| T04, T05 (webhook) | aprovação publica `payment.approved` só com a cobrança `CONFIRMED`/`RECEIVED` e valor igual no stub; webhook com token certo e cobrança não paga (ou valor diferente) é 200 sem efeito; stub fora na consulta é 502 sem `webhook_event` gravado, e o reenvio aprova; cobrança 404 no stub é 200 `NOT_CONFIRMED`; sem token e token errado 401 sem efeito; repetido, ignorado e desconhecido 200 sem efeito; malformado (JSON inválido, sem `id`, sem `event`, tipo tratado sem `payment.id`) 400 sem `webhook_event` gravado; token curto ou vazio é 401, nunca 400; dois simultâneos, um evento |
| Consulta do pagamento | dono 200 (preparação sem link, depois com link), alheio e desconhecido 404, não UUID 400, sem token 401, `ORGANIZER` 403, cabeçalho forjado sem efeito; respostas validadas no OpenAPI |
| T15, T29 (Pagamentos) | outbox de `payment.approved` sobrevive a reinício e nack (cópia dos testes de Inscrições) |
| Ponta a ponta (smoke) | `X-Correlation-Id` no pedido aparece em `payment.requested`, nos logs de Pagamentos e do webhook, em `payment.approved` e em `registration.confirmed` |
| Gateway | rotas novas e precedência; webhook sem JWT chega a Pagamentos; consulta sem JWT é 401 no Gateway |
| Produção bloqueada | Pagamentos não sobe com `ASAAS_BASE_URL` de produção |

## R16. Riscos

- **Bloqueio durante a chamada ao provedor (R7):** provedor lento faz o webhook e o cancelamento da mesma inscrição esperarem até o timeout de leitura. Aceito no protótipo; saída registrada.
- **Consumidor único em Pagamentos (R6):** limita a vazão de criação de cobranças a uma por vez. Aceito (RQ02 é P2).
- **Reserva paga sem expiração até a S5:** uma inscrição `PENDING_PAYMENT` sem pagamento ocupa a vaga indefinidamente; aceito pelo spec.
- **Mensagem na DLQ de Pagamentos:** cobrança nunca criada (inscrição presa em `PENDING_PAYMENT` até a S5) ou cobrança não removida depois de um cancelamento que esgotou as tentativas (cobrança pagável órfã, que vai cair no `late_payment_ignored`). ERROR no log; reprocessamento manual da DLQ. A S5 fecha o primeiro caso com `FAILED`.
- **Fila de Inscrições com dois papéis (R5):** nome impreciso, sem efeito funcional.
- **Stub diferente do Asaas real:** o Sandbox só é exercitado na demonstração (risco aceito no spec).
- **Credencial do broker por serviço (R17):** muda o Núcleo e Inscrições, já entregues; a rede de segurança são os testes deles, que passam a rodar com o usuário restrito.

## R17. Usuários do broker por serviço (FR-034, clarificação 2026-11-05)

- **Decisão:** um usuário RabbitMQ por serviço (`core`, `registrations`, `payments`) no vhost `/`, mais o administrador atual (`RABBITMQ_USER`), que fica só para provisionar e para as filas de inspeção. Permissões (regex de recurso do RabbitMQ, `configure` / `write` / `read`):

  | Usuário | configure | write | read |
  |---|---|---|---|
  | `core` | `^core\.events$` | `^core\.events$` | nada (`^$`) |
  | `registrations` | `^registrations\..*` | `^registrations\..*` | `^registrations\..*\|^core\.events$\|^payments\.events$` |
  | `payments` | `^payments\..*` | `^payments\..*` | `^payments\..*\|^registrations\.events$` |

  Ligar uma fila a uma exchange exige `write` na fila e `read` na exchange, então cada consumidor liga as próprias filas às exchanges alheias sem poder publicar nelas.
- **Retry deixa de usar a exchange padrão.** Hoje o `ConsumerRetry` publica nas filas de retry e na DLQ pela exchange padrão (`""`). Escrever nela é a permissão `write` em `amq.default`, que deixa entregar em **qualquer** fila pelo nome, inclusive na `registrations.core` (com um `payment.approved.v1` forjado). Por isso cada consumidor ganha uma exchange direta própria, `<fila>.retry` (ex. `registrations.core.retry`), com as filas de retry e a DLQ ligadas por nome; nenhum usuário recebe `amq.default`. O TTL das filas de retry devolve a mensagem à fila principal por dead-letter também pela `<fila>.retry` (a fila principal fica ligada a ela pelo próprio nome): o broker exige `write` na exchange de dead-letter ao declarar a fila, então `deadLetterExchange("")` seria recusado com o usuário restrito (descoberto na implementação). Mudar os argumentos das filas de retry exige recriá-las: num Compose já existente, `docker compose down -v`.
- **Exchanges alheias não são mais declaradas pelo consumidor.** Hoje `ConsumerTopology` de Inscrições declara `core.events` para não depender da ordem de subida; com o usuário restrito, isso exige `configure` na exchange alheia. As três exchanges de eventos passam a ser criadas pelo provisionamento (abaixo), antes de qualquer serviço; cada serviço só declara a própria (idempotente) e liga as filas às alheias.
- **Provisionamento:** serviço de uma execução `rabbitmq-init` no Compose (imagem do próprio RabbitMQ, `rabbitmqadmin` ou `curl` na API de gerenciamento com a credencial de administração), que cria os usuários com as senhas do ambiente, as permissões e as três exchanges; os serviços dependem dele com `service_completed_successfully`. Sem arquivo de definições versionado, para não pôr hash de senha no repositório.
- **Ambiente:** `CORE_RABBITMQ_PASSWORD`, `REGISTRATIONS_RABBITMQ_PASSWORD`, `PAYMENTS_RABBITMQ_PASSWORD` no `.env.example` (valores de desenvolvimento, como os demais) e no `check-secrets.sh`; cada serviço recebe só a própria em `RABBITMQ_USER`/`RABBITMQ_PASSWORD`.
- **Testes:** o mesmo script de provisionamento roda no contêiner RabbitMQ do Testcontainers (`execInContainer`), e os ITs de cada serviço conectam com o usuário restrito, para que permissão faltando quebre o teste. Um IT por serviço prova a recusa: publicar na exchange de outro serviço e na exchange padrão fecha o canal com `ACCESS_REFUSED` (SC-009).
- **Alternativa:** arquivo de definições (`load_definitions`) com usuários e permissões. Rejeitada: exige `password_hash` no repositório. Outra: manter a exchange padrão no retry e confiar só nas regex de exchange. Rejeitada: `amq.default` anula o isolamento.

## R18. Modelo de ameaças do fluxo pago

| Ameaça | Controle | Requisito ou risco |
|---|---|---|
| Webhook forjado aprova pagamento | token em tempo constante; aprovação só depois de consultar a cobrança no provedor | FR-021, FR-023 |
| Token do webhook vazado | a consulta ao provedor impede aprovar sem pagamento; o efeito máximo são consultas e linhas de `webhook_event` | FR-023; Edge Case "Token do webhook vazado" |
| Força bruta do token | token de pelo menos 32 caracteres; WARN por tentativa | FR-032; risco aceito (sem limite de taxa) |
| `payment.approved.v1` forjado no broker | usuário por serviço, sem `amq.default`; só Pagamentos publica em `payments.events` | FR-034; risco aceito (vazamento da credencial de Pagamentos ou de administração) |
| Enumeração de pagamentos alheios | 404 sem distinguir alheio de desconhecido; recusas na ordem 401, 403, 400, 404 | FR-020 |
| Dados pessoais vazando | só nome, CPF/CNPJ e endereço, e só ao Asaas; nada em banco, logs, eventos, retry ou DLQ | FR-015, FR-031, SC-005 |
| Cobrança pagável órfã | bloqueio da linha (R7) e remoção ao consumir o cancelamento | FR-026, SC-006; risco aceito (remoção esgotada na DLQ) |
| Chamada à produção do provedor | Pagamentos não sobe com o host de produção | FR-032 |
