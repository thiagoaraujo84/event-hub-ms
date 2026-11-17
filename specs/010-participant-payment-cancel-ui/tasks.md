---

description: "Tarefas da S14 — Interface web C: pagamento e cancelamento pelo participante"
---

# Tasks: Interface web C — pagamento e cancelamento pelo participante (S14)

**Input**: Documentos de design em `specs/010-participant-payment-cancel-ui/`

**Prerequisites**: plan.md, spec.md (com Clarifications), research.md (R1–R9), data-model.md, contracts/ui-routes.md, quickstart.md; contratos `contracts/http/registrations.openapi.yaml` e `contracts/http/payments.openapi.yaml`, sem mudança

**Tests**: obrigatórios. A constituição (princípio V) exige test-first, e o T35 é o critério de aceite. Os testes de cada história são escritos antes da implementação e vistos falhando. O aceite só vale no projeto Playwright `integrated` (stack real, com o stub do Asaas).

**Organization**: tarefas agrupadas por história de usuário, na ordem de prioridade: US1 (P1), US2 (P1), US3 (P1) e US4 (P2).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: história de usuário (US1–US4)
- Caminhos relativos à raiz do repositório; o código da UI fica em `frontend/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: tipos do contrato de Pagamentos (research R1)

- [X] T001 Em `frontend/package.json`, acrescentar ao script `gen:types` a geração de `src/api/payments.schema.d.ts` a partir de `../contracts/http/payments.openapi.yaml` (`&& openapi-typescript ../contracts/http/payments.openapi.yaml -o src/api/payments.schema.d.ts`). Depois rodar `npm run gen:types` e versionar `frontend/src/api/payments.schema.d.ts`.
- [X] T002 Em `frontend/scripts/check-types.mjs`, acrescentar o par `["../contracts/http/payments.openapi.yaml", "src/api/payments.schema.d.ts"]` e atualizar o comentário do topo (S14 research R1).

**Checkpoint**: `npm run check:types` verde com os três schemas.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: cliente HTTP para Pagamentos e para o cancelamento, consulta periódica, validação de contrato com três contratos, dublê e suporte E2E. Usados por todas as histórias.

**⚠️ CRITICAL**: nenhuma história começa antes desta fase

### Testes primeiro

- [X] T003 [P] Estender `frontend/tests/contract/validator.ts` para três contratos:
  - `ContractName = "core" | "registrations" | "payments"`, com `payments` carregado de `payments.openapi.yaml`;
  - `contractFor(concrete)` devolve `"payments"` para `/^\/registrations\/[^/]+\/payment$/` e `/^\/webhooks\/asaas$/`, testados **antes** da regra de `registrations` (mesma precedência do Gateway, research R14 da S4);
  - acrescentar casos a um teste novo `frontend/tests/contract/validator.test.ts`, que falha antes da mudança: `contractFor("/registrations/abc/payment") === "payments"`, `contractFor("/registrations/abc/cancel") === "registrations"`, `contractFor("/registrations") === "registrations"`.
- [X] T004 [P] Criar `frontend/tests/contract/payments-contract.test.ts`, que falha antes de T009 e T010. Pelo dublê, validar contra `payments.openapi.yaml` as respostas de `GET /registrations/{id}/payment`:
  - 404 antes da cobrança;
  - 200 `PENDING_CREATION` sem `invoiceUrl`;
  - 200 `CHARGE_CREATED` com `invoiceUrl`;
  - 200 `APPROVED` com `invoiceUrl`;
  - 200 `CANCELLED` sem `invoiceUrl` depois do cancelamento;
  - 404 com `participant2Token()` para inscrição de `participant`;
  - 403 com `organizerToken()`;
  - 400 com id não UUID.

  Conferir também que cada entrada de `PAYMENTS_ROUTES` existe no contrato (`hasOperation`).
- [X] T005 [P] Estender `frontend/tests/contract/registrations-contract.test.ts` (falha antes de T010):
  - `POST /registrations` em atividade paga → 201 `PENDING_PAYMENT` com `expiresAt`;
  - `POST /registrations/{id}/cancel` → 200 `CANCELLED` a partir de `CONFIRMED`, de `PENDING_PAYMENT` e de `WAITLISTED`;
  - repetição → 200 `CANCELLED`;
  - 404 para inscrição de outro participante;
  - 422 `cancellation-closed` com a atividade já iniciada;
  - 403 com `organizerToken()`;
  - 400 com id não UUID;
  - cancelar `CONFIRMED` com fila promove o primeiro: gratuita → `CONFIRMED`, paga → `PENDING_PAYMENT` com `expiresAt`;
  - `REGISTRATIONS_ROUTES.cancelRegistration` existe no contrato.
- [X] T006 [P] Criar `frontend/tests/unit/use-polling.test.tsx` (timers falsos do Vitest, falha antes de T011):
  - com `active=true`, chama `refresh` a cada 3000 ms;
  - com `active=false`, não chama;
  - para ao desmontar;
  - não chama com `document.visibilityState === "hidden"` e chama uma vez ao voltar a `visible`;
  - não sobrepõe ciclos (um `refresh` lento não dispara outro);
  - expõe `failures`, que conta falhas seguidas e zera no sucesso.

### Implementação

- [X] T007 Em `frontend/src/api/api-fetch.ts`, `type Paths = CorePaths & RegistrationsPaths & PaymentsPaths` (importado de `./payments.schema`), e atualizar o comentário. Em `frontend/src/api/types.ts`, acrescentar os aliases `Payment` (`components["schemas"]["Payment"]` de `payments.schema`) e `PaymentStatus` (`Payment["status"]`).
- [X] T008 Em `frontend/src/api/registrations.ts`, acrescentar a `REGISTRATIONS_ROUTES` `cancelRegistration: route("post", "/registrations/{registrationId}/cancel")` e ao cliente `cancelRegistration(registrationId)`, que devolve `Registration`, sem corpo e sem `Idempotency-Key` (research R5: a operação é idempotente no backend).
- [X] T009 Criar `frontend/src/api/payments.ts` no padrão de `registrations.ts`:
  - `PAYMENTS_ROUTES = { getRegistrationPayment: route("get", "/registrations/{registrationId}/payment") }`;
  - `createPaymentsApi(api)` com `getRegistrationPayment(registrationId)`, que devolve `Payment`.

  Em `frontend/src/api/use-api.ts`, `SessionApi` ganha `payments: PaymentsApi`, sobre o mesmo `withLogin`; ajustar `frontend/tests/unit/use-api.test.tsx`, se ele conferir as chaves.
- [X] T010 Estender o dublê (research R8).

  Em `frontend/mocks/db.ts`:
  - `StoredRegistration` ganha `expiresAt?: string`;
  - acrescentar `payments: { registrationId, status: PaymentStatus, invoiceUrl?: string, readyAt: number }[]`;
  - o `seed()` de `resetDb()` continua sem dados de domínio;
  - `seedDemo()` passa a incluir uma atividade paga com vagas e uma paga lotada com fila.

  Em `frontend/mocks/handlers.ts`:
  - **`POST /api/registrations` em atividade paga com vaga:** cria `PENDING_PAYMENT` com `expiresAt = min(agora + 15 min, registrationClosesAt)` e registra o pagamento com `readyAt = agora + 2000 ms`.
  - **`POST /api/registrations/:registrationId/cancel`**, na ordem do contrato:
    1. 401;
    2. 403 sem `PARTICIPANT`;
    3. 400 se não for UUID;
    4. 404 se for inexistente ou de outro `sub`;
    5. 200 se já estiver `CANCELLED`;
    6. 422 `cancellation-closed` se `agora ≥ activity.startsAt`;
    7. senão, `CANCELLED`. Se a inscrição era `CONFIRMED` ou `PENDING_PAYMENT`, libera a vaga e promove o `WAITLISTED` mais antigo: atividade gratuita vira `CONFIRMED`; atividade paga antes de `registrationClosesAt` vira `PENDING_PAYMENT` com `expiresAt` e pagamento novo. Pagamento existente da inscrição cancelada vai a `CANCELLED`, sem `invoiceUrl`.
  - **`GET /api/registrations/:registrationId/payment`:**
    - 401; 403 sem `PARTICIPANT`; 400 se não for UUID;
    - 404 se não houver pagamento, se for de outro `sub` ou se `agora < readyAt - 1000`;
    - `PENDING_CREATION` se `agora < readyAt`;
    - senão, `CHARGE_CREATED` com `invoiceUrl = "https://sandbox.asaas.com/i/mock-{registrationId}"`.
  - **Controle exportado `approvePayment(registrationId)`:** muda o pagamento para `APPROVED` e a inscrição para `CONFIRMED`. Usado só pelos testes e por um botão do `next dev`, se houver; nunca entra no build.

  Faz T004 e T005 passarem.
- [X] T011 Criar `frontend/src/lib/use-polling.ts`: `usePolling(refresh: () => Promise<void>, active: boolean, intervalMs = 3000): { failures: number }` (research R4).
  - Usa `setTimeout` encadeado, e o próximo ciclo só começa depois que o anterior termina.
  - Respeita `document.visibilityState` e, no evento `visibilitychange` para `visible`, roda um ciclo imediato.
  - Limpa tudo ao desmontar ou quando `active` vira falso.
  - Conta as falhas seguidas.

  Faz T006 passar.
- [X] T012 Em `frontend/tests/e2e/support.ts`, documentar que `watchContract` agora valida `/registrations/*/payment` contra Pagamentos (via T003) e acrescentar `myRegistration(page, activityId)`, que usa `apiAs` em `GET /api/registrations` e devolve a inscrição ativa da pessoa na atividade (para guardar o `id` nos testes).

**Checkpoint**: `npm test`, `npm run lint` e `npm run check:types` verdes. A suíte da S13 continua verde (`npm test`).

---

## Phase 3: User Story 1 — Inscrever-se em atividade paga e chegar à fatura (Priority: P1) 🎯 MVP

**Goal**: o participante se inscreve em atividade paga, vê "Aguardando pagamento" com o prazo, "Gerando cobrança…" e depois o link "Pagar fatura", que abre a página do provedor (no Compose, a página do stub).

**Independent Test**: como `participant@`, inscrever-se numa atividade paga com vaga, ver "Aguardando pagamento" com "Pagar até …" e, em até 30 s, o link, que abre a página de fatura do stub com o valor; a vaga da atividade aparece ocupada.

### Testes da US1 (escrever antes, ver falhar) ⚠️

- [X] T013 [P] [US1] Em `asaas-stub/src/test/java/eventhub/asaasstub/AsaasStubTest.java`, casos novos (research R6, contracts/ui-routes §4) que falham antes de T019:
  - `GET /i/{id}` de cobrança pendente → 200, `text/html; charset=utf-8`, com "Fatura {id}", o valor no formato "R$ 25,00", o `dueDate` e um formulário `method="post" action="/i/{id}/pay"` com botão "Pagar";
  - `GET /i/{id}` de cobrança desconhecida e de cobrança removida por `DELETE /v3/payments/{id}` → 404 com "Fatura inexistente";
  - `GET /i/{id}` não exige `access_token`;
  - um stub iniciado com URL pública `http://exemplo.test:9999` devolve `invoiceUrl = "http://exemplo.test:9999/i/{id}"` no `POST /v3/payments`, e sem ela continua `rootUrl() + "/i/" + id`;
  - o HTML escapa `<`, `>`, `&` e `"` (cobrança com `externalReference` hostil não injeta marcação; só `id`, valor, vencimento e estado aparecem).
- [X] T014 [P] [US1] Atualizar `frontend/tests/unit/participation.test.ts` (falha antes de T020): o caso "paid: atividade paga não tem ação na S13" sai e entram os seguintes:
  - atividade paga com vaga → `{ kind: "register", action: "register", paid: true }`;
  - paga lotada com fila → `waitlist` com `paid: true`;
  - paga lotada sem fila → `full`;
  - paga fora da janela → `notOpen`/`closed`;
  - gratuita → `paid: false`;
  - sem `PARTICIPANT` → sem `action`.
- [X] T015 [P] [US1] Criar `frontend/tests/unit/payment.test.ts` para `paymentView` (falha antes de T021), com um caso por linha da tabela PaymentView do data-model:
  - `creating`: `PENDING_PAYMENT` com 404, com `PENDING_CREATION` e com `FAILED`/`CANCELLED` sem link;
  - `payable`: `CHARGE_CREATED` com `invoiceUrl`;
  - `overdue`: `agora > expiresAt`, com precedência sobre `payable`, `creating` e `unavailable`;
  - `unavailable`: erro de rede ou 5xx;
  - `forbidden`: 403 de Pagamentos (`ForbiddenError`), em qualquer estado da inscrição, com precedência sobre todas as outras visões, inclusive `overdue` (FR-016);
  - `receipt`: `CONFIRMED` paga com `APPROVED` e `invoiceUrl`;
  - `none`: `CONFIRMED` paga sem link ou com erro, `CONFIRMED` gratuita, `WAITLISTED` e estados terminais.
- [X] T016 [P] [US1] Criar `frontend/tests/unit/payment-info.test.tsx` (falha antes de T022):
  - `creating` mostra "Gerando cobrança…" e "Pagar até {data e hora local}";
  - `payable` mostra o link "Pagar fatura" com `href` igual ao `invoiceUrl`, `target="_blank"` e `rel` contendo `noopener` e `noreferrer`;
  - `overdue` mostra "Prazo encerrado; aguardando o sistema" e nenhum link;
  - `unavailable` mostra "Link de pagamento indisponível no momento" e o botão "Tentar de novo", que chama `onRetry`;
  - `receipt` mostra o link "Ver fatura";
  - `forbidden` mostra "Acesso negado" (texto da S12), sem link e sem "Tentar de novo".
- [X] T017 [P] [US1] Atualizar `frontend/tests/unit/register-dialog.test.tsx` (falha antes de T023):
  - com atividade paga, o diálogo mostra o preço ("R$ 25,00") e o texto "A vaga fica reservada até o prazo de pagamento e só é confirmada após o pagamento aprovado.";
  - com gratuita, não mostra esse texto;
  - a resposta `PENDING_PAYMENT` chega ao `onRegistered`.
- [X] T018 [P] [US1] Atualizar `frontend/tests/unit/event-activities.test.tsx` (falha antes de T024):
  - o caso "Inscrição paga em breve pela interface" sai;
  - atividade paga com vaga mostra "Inscrever-se";
  - depois de confirmar, o card mostra "Aguardando pagamento", "Gerando cobrança…" e, avançando os timers falsos além de 3 s, o link "Pagar fatura" (MSW com `readyAt`);
  - a disponibilidade exibida diminui em uma.

  Criar também casos em `frontend/tests/unit/my-registrations.test.tsx`: inscrição `PENDING_PAYMENT` mostra o prazo e o link; `CONFIRMED` paga com `APPROVED` mostra "Ver fatura"; `CONFIRMED` gratuita não chama `GET /payment` (contar as chamadas no MSW).

### Implementação da US1

- [X] T019 [US1] Em `asaas-stub/src/main/java/eventhub/asaasstub/AsaasStub.java` (research R6):
  - **URL pública:** acrescentar o parâmetro `publicUrl` (sobrecarga de `start(port, apiKey, webhookUrl, webhookToken, publicUrl)`; o `start` atual delega com `null`). O `invoiceUrl` usa `(publicUrl != null ? publicUrl : rootUrl()) + "/i/" + id`.
  - **Roteamento em `handle`:** antes da checagem de `/v3/`, tratar `GET /i/{id}` e `POST /i/{id}/pay`, sem `access_token` e sem entrar em `requests` nem em `faults`.
  - **`GET /i/{id}`** devolve HTML escapado (método `html(String)` local), `Content-Type: text/html; charset=utf-8`, com estilo inline e sem script:
    - cobrança pendente: "Fatura {id}", o valor em `pt-BR` ("R$ 25,00"), o vencimento e o formulário "Pagar";
    - `chargeStatus` `CONFIRMED`: "Fatura paga";
    - cobrança desconhecida ou `deleted`: 404 "Fatura inexistente".
  - O formulário "Pagar" já aponta para `POST /i/{id}/pay`, mas essa rota **só é implementada no T029**, depois dos testes do T025 (test-first). Até lá, o `POST` cai no 404 genérico.

  Em `asaas-stub/src/main/java/eventhub/asaasstub/Main.java`, ler a variável opcional `STUB_PUBLIC_URL` e atualizar o Javadoc. Em `docker-compose.yml`, no serviço `asaas-stub`, acrescentar `STUB_PUBLIC_URL: http://localhost:${ASAAS_STUB_PORT:-8090}` (research R6), para que o link abra no navegador mesmo com a porta publicada trocada. Faz T013 passar (`./mvnw -pl asaas-stub verify`).
- [X] T020 [US1] Em `frontend/src/lib/participation.ts` (research R2):
  - remover `{ kind: "paid" }` do tipo e o ramo `if (!isFree(activity.price)) return { kind: "paid" }`;
  - acrescentar `paid: boolean` às variantes `register` e `waitlist` (`paid = !isFree(activity.price)`).

  Faz T014 passar.
- [X] T021 [P] [US1] Criar `frontend/src/lib/payment.ts` com o tipo `PaymentResult = { status: "ok"; data: Payment } | { status: "notFound" } | { status: "forbidden" } | { status: "error"; error: unknown } | { status: "skipped" }` e `paymentView(registration, paid: boolean, result, now): PaymentView`. Os valores são `none`, `creating(expiresAt)`, `payable(url, expiresAt)`, `overdue`, `unavailable(expiresAt)`, `forbidden` e `receipt(url)`, nas regras e na precedência do data-model. Um 401 não chega aqui: o `useApi` renova a sessão ou leva ao login, como na S12. Exportar também `needsPayment(registration, paid)`, verdadeiro para `PENDING_PAYMENT` e para `CONFIRMED` paga. Faz T015 passar.
- [X] T022 [P] [US1] Criar `frontend/src/components/PaymentInfo.tsx`. Recebe `view: PaymentView` e `onRetry`, e renderiza os textos estáveis de contracts/ui-routes §3:
  - o link é o `Link` do HeroUI v3, com `href`, `target="_blank"` e `rel="noopener noreferrer"`;
  - as datas são formatadas pelo helper de data existente em `frontend/src/lib/`, no fuso do navegador.

  Faz T016 passar.
- [X] T023 [US1] Em `frontend/src/components/RegisterDialog.tsx`, com `paid`, mostrar o preço formatado (helper de `frontend/src/lib/price.ts`) e o aviso de reserva (FR-002). A chave por intenção e as recusas da S13 continuam como estão (FR-003). Faz T017 passar.
- [X] T024 [US1] Em `frontend/src/components/ActivityCard.tsx`:
  - remover o `case "paid"`;
  - passar `paid` ao `RegisterDialog`;
  - na variante `registered`, mostrar `RegistrationStatusChip` e `PaymentInfo`.

  Em `frontend/src/components/EventActivities.tsx`:
  - para cada inscrição ativa em que `needsPayment` é verdadeiro, buscar `payments.getRegistrationPayment(id)` em paralelo, convertendo 404 (`NotFoundError`) em `notFound`, 403 (`ForbiddenError`) em `forbidden` e outros erros em `error`, sem derrubar a tela;
  - "Tentar de novo" refaz só essa consulta;
  - **ligar o `usePolling` (T011)** com `active` = alguma inscrição `PENDING_PAYMENT` exibida. O ciclo chama `registrations.listMyRegistrations()` e `getRegistrationPayment` para cada `PENDING_PAYMENT`, para que o link apareça sem recarregar (US1, cenário 4; FR-005).

  Em `frontend/src/components/MyRegistrations.tsx`, o mesmo para a lista, a partir do preço da atividade composta (atividade desconhecida conta como gratuita: não consulta). Faz T018 passar.

**Checkpoint**: US1 completa pelo dublê (`npm test`) e manualmente no Compose (quickstart §2, passo 1).

---

## Phase 4: User Story 2 — Ver a confirmação só depois do resultado do pagamento (Priority: P1)

**Goal**: a tela muda sozinha de "Aguardando pagamento" para "Confirmada" (ou "Expirada" / "Pagamento recusado") só quando Inscrições o disser, em até 30 s; pagar pela página do stub conclui a jornada no navegador. Aceite do T35, parte do pagamento.

**Independent Test**: com a tela aberta e uma inscrição paga pendente, abrir o link, ver que o estado não muda, pagar na página do stub e ver "Confirmada" e "Ver fatura" sem recarregar.

### Testes da US2 (escrever antes, ver falhar) ⚠️

- [X] T025 [P] [US2] Em `asaas-stub/src/test/java/eventhub/asaasstub/AsaasStubTest.java`, casos que falham antes de T029:
  - `POST /i/{id}/pay` de cobrança pendente → 303 com `Location: /i/{id}`, o webhook recebe um `PAYMENT_CONFIRMED` com o token e `payment.id`, e o `GET /i/{id}` seguinte mostra "Fatura paga";
  - um segundo `POST /i/{id}/pay` → 303 sem novo webhook (o contador do servidor de webhook do teste continua 1);
  - `POST /i/{id}/pay` de cobrança removida → 404 sem webhook.
- [X] T026 [P] [US2] Em `frontend/tests/unit/event-activities.test.tsx` e `frontend/tests/unit/my-registrations.test.tsx`, casos com timers falsos que falham antes de T030:
  - com `PENDING_PAYMENT` na tela, o `approvePayment` do dublê seguido de 3 s faz a tela mostrar "Confirmada" e "Ver fatura" sem novo `render`;
  - sem `PENDING_PAYMENT` nem `WAITLISTED`, nenhum `GET /registrations` é feito depois do carregamento (contar no MSW);
  - uma inscrição que o dublê muda para `EXPIRED` ou `PAYMENT_REJECTED` aparece com o rótulo, sem link nem "Cancelar inscrição", e a disponibilidade da atividade é recarregada;
  - três falhas seguidas do `GET /registrations` mantêm o estado exibido e mostram "Não foi possível atualizar; tentando de novo";
  - abrir o link (clique em "Pagar fatura") não muda o estado exibido.
- [X] T027 [US2] Criar `frontend/tests/e2e/t35.spec.ts`, roteiro do quickstart §4, só no projeto `integrated` (`test.skip` no `mocked`, como o T34).
  - **Preparação**, como `organizer@`, por `apiAs`: evento publicado com P (paga, `"25.00"`, 5 vagas) e Q (paga, `"30.00"`, 1 vaga), `registrationOpensAt` no passado e `startsAt` daqui a 3 dias, e `waitAvailability` das duas.
  - **Atividade P**, como `participant@`:
    1. "Inscrever-se"; o diálogo mostra "R$ 25,00" e o aviso; "Confirmar inscrição".
    2. "Aguardando pagamento" e "Pagar até".
    3. Link "Pagar fatura" visível (até 30 s).
    4. `context.waitForEvent("page")` ao clicar no link; na aba nova, "Fatura" e "R$ 25,00".
    5. Na aba da interface, ainda "Aguardando pagamento".
    6. "Pagar" na aba do stub, que passa a "Fatura paga".
    7. Na aba da interface, **sem `reload`**, "Confirmada" (até 30 s) e o link "Ver fatura".
  - **Contrato:** `watchContract` ligado nas abas da interface, com zero violações ao final.
  - Cancelamento da Q: T034.
- [X] T028 [P] [US2] Em `frontend/tests/e2e/t34.spec.ts`, ajustar o passo da atividade D (research R2): conferir `R$ 25,00` e o botão "Inscrever-se" visível, **sem clicar**, no lugar de `toHaveCount(0)`. Atualizar o comentário FR-012.

### Implementação da US2

- [X] T029 [US2] Implementar `POST /i/{id}/pay` em `asaas-stub/src/main/java/eventhub/asaasstub/AsaasStub.java`, no mesmo desvio de `handle` de T019, sem `access_token` e fora de `requests` e `faults`:
  - cobrança desconhecida ou removida: 404 "Fatura inexistente", sem webhook;
  - cobrança já `CONFIRMED`: 303 com `Location: /i/{id}`, sem webhook;
  - senão, `pay(id)` e, depois da entrega do webhook, 303 com `Location: /i/{id}`.

  Faz T025 passar.
- [X] T030 [US2] Estender a consulta periódica de T024 em `frontend/src/components/EventActivities.tsx` e em `frontend/src/components/MyRegistrations.tsx`:
  - `active` passa a ser alguma inscrição exibida em `PENDING_PAYMENT` **ou `WAITLISTED`**;
  - o ciclo continua chamando `getRegistrationPayment` só para as `PENDING_PAYMENT`;
  - em `EventActivities`, recarregar a disponibilidade das atividades cujo estado mudou desde o ciclo anterior;
  - erro do ciclo mantém o último dado, e com `failures >= 3` aparece "Não foi possível atualizar; tentando de novo".

  A UI não altera estado por conta própria (FR-008, FR-022). Faz T026 passar.
- [X] T031 [US2] Com o stub reconstruído (`docker compose up -d --build --wait`; o `STUB_PUBLIC_URL` entrou no Compose no T019), rodar três vezes seguidas o T35 até a parte do pagamento (T027) e o T34 ajustado (T028).

**Checkpoint**: T027 (parte de pagamento do T35) verde no `integrated`; T34 ajustado verde.

---

## Phase 5: User Story 3 — Cancelar a própria inscrição (Priority: P1)

**Goal**: cancelar `CONFIRMED`, `PENDING_PAYMENT` e `WAITLISTED` antes do início, em "Minhas inscrições" e na página do evento, com o efeito descrito, recusas próprias e disponibilidade atualizada. Aceite do T35, parte do cancelamento.

**Independent Test**: cancelar uma gratuita confirmada, uma paga pendente e uma na fila; ver "Cancelada" e a vaga de volta; reabrir o link antigo da paga e ver "Fatura inexistente".

### Testes da US3 (escrever antes, ver falhar) ⚠️

- [X] T032 [P] [US3] Criar `frontend/tests/unit/cancellation.test.ts` (falha antes de T036):
  - `canCancel`: verdadeiro em `CONFIRMED`, `PENDING_PAYMENT` e `WAITLISTED` com `now < activity.startsAt` e com a atividade desconhecida; falso em `CANCELLED`, `EXPIRED` e `PAYMENT_REJECTED`, e com `now >= startsAt`;
  - `cancelEffect`: devolve os quatro textos de contracts/ui-routes §3, conforme o estado e `paid`.

  Estender `frontend/tests/unit/registration-errors.test.ts` com `cancellationErrorMessage`:
  - 422 `cancellation-closed` → "A atividade já começou; não é mais possível cancelar.";
  - 404 → "Inscrição não encontrada.";
  - rede e 5xx → "Não foi possível cancelar. Tente de novo.".
- [X] T033 [P] [US3] Criar `frontend/tests/unit/cancel-dialog.test.tsx` (falha antes de T037):
  - o botão "Cancelar inscrição" abre um diálogo cujo nome acessível inclui o título da atividade;
  - o diálogo mostra o texto do efeito e os botões "Confirmar cancelamento" e "Voltar";
  - durante o pedido, "Confirmar cancelamento" fica desabilitado, e um duplo clique gera um único `POST` (contar no MSW);
  - com 200, chama `onCancelled` com a inscrição `CANCELLED` e fecha;
  - com 422 `cancellation-closed` ou 404, mostra a mensagem e chama `onRefusal`;
  - com rede/5xx, mostra a mensagem e mantém o diálogo aberto;
  - com 403, mostra "Acesso negado" (texto da S12) e não dá o cancelamento como feito (FR-016);
  - com 401, o `useApi` tenta renovar a sessão e repete o pedido. Se a renovação falhar, inicia o login voltando à mesma rota, e o diálogo não mostra "Cancelada" (mock de `signinSilent` e `signinRedirect`, como em `frontend/tests/unit/use-api.test.tsx`);
  - "Voltar" fecha sem chamada.

  Em `frontend/tests/unit/my-registrations.test.tsx` e `frontend/tests/unit/event-activities.test.tsx`:
  - "Cancelar inscrição" aparece só quando `canCancel`;
  - depois do cancelamento, "Cancelada" aparece, o link de pagamento some e a disponibilidade é recarregada (a atividade volta a "Inscrever-se" quando há vaga, FR-015);
  - repetir o cancelamento de uma inscrição já cancelada no dublê mostra "Cancelada", sem erro.
- [X] T034 [US3] Completar `frontend/tests/e2e/t35.spec.ts` com a atividade Q:
  1. Inscrever-se, ver "Aguardando pagamento" e esperar o link (até 30 s); guardar o `href`.
  2. Em "Minhas inscrições", no `article` da Q: "Cancelar inscrição" mostra "Sua vaga será liberada e a fatura deixará de valer."; "Confirmar cancelamento" leva a "Cancelada".
  3. Na página do evento, Q mostra "1 de 1 vagas livres" e P continua "Confirmada".
  4. Abrir o `href` guardado numa aba nova e esperar "Fatura inexistente" (até 30 s, recarregando a aba do stub).

  Rodar o T35 completo 3 vezes seguidas a partir de `docker compose down -v && docker compose up -d --build --wait` (SC-001).

### Implementação da US3

- [X] T035 [P] [US3] Em `frontend/src/lib/registration-errors.ts`, acrescentar `cancellationErrorMessage(error)` e `isCancellationRefusal(error)` (422 `cancellation-closed` e 404), com o mapeamento de research R5. Um 403 (`ForbiddenError`) devolve "Acesso negado". Faz parte de T032 passar.
- [X] T036 [P] [US3] Criar `frontend/src/lib/cancellation.ts` com:
  - `canCancel(registration, activity: Activity | undefined, now)`: `status ∈ {CONFIRMED, PENDING_PAYMENT, WAITLISTED}` e (`activity` indefinida ou `now < Date.parse(activity.startsAt)`);
  - `cancelEffect(status, paid)`, com os textos estáveis.

  Faz T032 passar.
- [X] T037 [US3] Criar `frontend/src/components/CancelDialog.tsx`, com props `registration`, `activityTitle`, `paid`, `onCancelled(registration)` e `onRefusal()`:
  - usa o `AlertDialog` do HeroUI v3 (API v3; consultar https://heroui.com/react/llms-components.txt);
  - mostra o texto de `cancelEffect`;
  - bloqueia o botão durante o pedido e chama `registrations.cancelRegistration(id)`;
  - mostra as mensagens de `cancellationErrorMessage`.

  Faz T033 passar (parte do diálogo).
- [X] T038 [US3] Ligar o `CancelDialog`.
  - Em `frontend/src/components/MyRegistrations.tsx`: em cada `article` (nome acessível = título da atividade ou "Atividade não disponível"), quando `canCancel` (a atividade composta pode ser indefinida, FR-016). Em `onCancelled`, substituir a inscrição local. Em `onRefusal`, recarregar a lista.
  - Em `frontend/src/components/ActivityCard.tsx`/`EventActivities.tsx`: o mesmo na variante `registered`. Em `onCancelled`, recarregar a disponibilidade da atividade e as inscrições da pessoa, para que a atividade volte a oferecer "Inscrever-se" com nova intenção e nova chave (FR-015).

  Faz T033 e T034 passarem.

**Checkpoint**: T35 completo verde 3 vezes seguidas no `integrated` (SC-001).

---

## Phase 6: User Story 4 — Ver a liberação da vaga e a promoção da fila (Priority: P2)

**Goal**: o participante na fila vê, sem recarregar, a promoção a "Confirmada" (gratuita) ou a "Aguardando pagamento" com prazo e link (paga) quando alguém cancela.

**Independent Test**: lotar uma atividade paga de capacidade 1 com `participant2@`, pôr `participant@` na fila, cancelar como `participant2@` e ver a promoção na tela aberta de `participant@`.

### Testes da US4 (escrever antes, ver falhar) ⚠️

- [X] T039 [P] [US4] Em `frontend/tests/unit/my-registrations.test.tsx`, um caso com timers falsos: `WAITLISTED` em atividade paga; o dublê promove (cancelamento de `participant2` feito direto no `db`); em até 3 s a tela mostra "Aguardando pagamento" e "Gerando cobrança…", e depois "Pagar fatura". Ajustar o T030 se faltar algo.
- [X] T040 [US4] Criar `frontend/tests/e2e/cancel-waitlist.spec.ts`, só `integrated` (research R7).
  - **Preparação** por `apiAs` como `organizer@`: evento com W (gratuita, 1 vaga, com fila) e X (paga, `"20.00"`, 1 vaga, com fila); `waitAvailability` das duas.
  - **Sair da fila (US3, `WAITLISTED`)**, na atividade W:
    1. `participant2@` inscreve-se pela UI → "Confirmada".
    2. `participant@` entra na fila → "Na lista de espera".
    3. `participant@` vai a "Cancelar inscrição", vê "Você sairá da lista de espera.", confirma e vê "Cancelada".
    4. A vaga continua ocupada ("Lotada — lista de espera aberta").
  - **Promoção (US4)**, na atividade X:
    1. `participant2@` inscreve-se e fica com "Aguardando pagamento".
    2. `participant@` entra na fila e deixa "Minhas inscrições" aberta numa segunda página/contexto.
    3. `participant2@` cancela pela UI no outro contexto.
    4. Na página de `participant@`, sem `reload`, aparecem "Aguardando pagamento" (até 30 s) e "Pagar fatura" (até 30 s).
  - **Isolamento (FR-018):** antes da promoção, a página "Minhas inscrições" de cada participante só mostra as próprias inscrições. A de `participant@` não tem a inscrição `PENDING_PAYMENT` de `participant2@` em X nem o link dela; a de `participant2@` não tem a inscrição `WAITLISTED` de `participant@`. Além disso, `apiAs` como `participant@` em `GET /api/registrations/{id de participant2 em X}/payment` → 404, e em `POST /api/registrations/{mesmo id}/cancel` → 404, sem efeito.
  - **Fila pela página do evento:** o cancelamento da fila em W é feito pela página do evento (`/event?id=`), e não por "Minhas inscrições". Assim, junto com o T35, as duas telas da US3 ficam cobertas no stack real.
  - **Contrato:** `watchContract` nos dois contextos.

### Implementação da US4

- [X] T041 [US4] Ajustes necessários para T039 e T040, em `frontend/src/components/MyRegistrations.tsx` e `EventActivities.tsx`. O ciclo de T030 já cobre `WAITLISTED`; o ajuste esperado é a consulta de pagamento disparar no mesmo ciclo em que a inscrição passa a `PENDING_PAYMENT`, sem esperar o próximo. Faz T039 e T040 passarem. **Resultado:** nenhuma mudança necessária; o ciclo do T030 já consulta o pagamento de toda `PENDING_PAYMENT`, inclusive a recém-promovida, no mesmo ciclo.

**Checkpoint**: `cancel-waitlist.spec.ts` verde no `integrated`.

---

## Phase 7: Polish & Cross-Cutting Concerns

- [X] T042 [P] Em `docs/PRD.md`:
  - §9.1: a UI consome também `payments.openapi.yaml`;
  - §15, matriz: RI01 com T35 e S14 (já listada); RF05, RF06 e RF07, RN02 e RN04 com T35 e S14 onde a coluna "Spec" e os testes se aplicam;
  - §16.3: no Compose, o `invoiceUrl` do stub abre uma página de fatura local com "Pagar", que dispara o webhook; com o Sandbox, a página é a do Asaas.

  Nomes de serviços, estados e eventos idênticos aos do ADR e do C4; ADR e C4 não mudam (research R9).
- [X] T043 [P] Em `README.md` (seção de testes de ponta a ponta), acrescentar o aceite do T35 e o `cancel-waitlist`, a página de fatura do stub em `http://localhost:${ASAAS_STUB_PORT:-8090}/i/{id}` e `STUB_PUBLIC_URL`. Em `CLAUDE.md`, em "Estado do repositório", acrescentar a S14 (pagamento e cancelamento pelo participante) e, no comando do frontend, a menção ao T35.
- [X] T044 [P] Verificar a tela em 360 px: estender `frontend/tests/e2e/layout.spec.ts` para `/registrations` com uma inscrição `PENDING_PAYMENT` (link e prazo) e uma `CONFIRMED` com "Cancelar inscrição", sem rolagem horizontal.
- [X] T045 Rodar o quickstart inteiro:
  - §1: `./mvnw -pl asaas-stub verify`, `npm run check:types`, `npm run lint`, `npm test`, `npm run build && npm run check:no-mock`;
  - §2: roteiro manual do stub;
  - §4: suíte `integrated` inteira 3 vezes seguidas a partir de `down -v`;
  - §5: API por `curl`;
  - §6: `scripts/check-secrets.sh`.

  Registrar as evidências (contagem de execuções verdes) no corpo do PR.
- [X] T046 Se a S5 (PR #35) já tiver entrado em `develop`: rebase, `npm run gen:types`, conferir `npm run check:types` e repetir T045 §4 (research R1, risco do plan). **Resultado:** não se aplicava na entrega original (o PR #35 estava aberto). Reaberto na T047: o PR #35 e o PR #36 já estão em `develop` e foram mesclados nesta branch.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Fase 1)**: sem dependências.
- **Foundational (Fase 2)**: depende da Fase 1 e bloqueia todas as histórias.
- **US1 (Fase 3)**: depende da Fase 2. É o MVP.
- **US2 (Fase 4)**: depende da US1 (o link e o `PaymentInfo` precisam existir para haver o que pagar e o que atualizar).
- **US3 (Fase 5)**: depende da Fase 2. A parte unitária (T032, T033, T035–T037) pode correr em paralelo com US1/US2, mas o T034 completa o `t35.spec.ts` criado no T027 e precisa da US1 (link guardado).
- **US4 (Fase 6)**: depende de US2 (polling) e de US3 (cancelamento pela UI no E2E).
- **Polish (Fase 7)**: depois das histórias desejadas.

### Within Each User Story

- Testes escritos e vistos falhar antes da implementação (princípio V).
- `lib/` (funções puras) → componentes → ligação nas telas → E2E.

### Parallel Opportunities

- Fase 2: T003, T004, T005 e T006 em paralelo; depois T007 → T008/T009 → T010; T011 em paralelo com T008–T010.
- US1: T013–T018 em paralelo; T019 (Java) em paralelo com T020–T022.
- US2: T025, T026 e T028 em paralelo.
- US3: T032 e T033 em paralelo; T035 e T036 em paralelo.
- Polish: T042, T043 e T044 em paralelo.

---

## Parallel Example: User Story 1

```text
# Testes da US1 juntos (arquivos diferentes):
T013 AsaasStubTest (página de fatura)      T014 participation.test.ts
T015 payment.test.ts                       T016 payment-info.test.tsx
T017 register-dialog.test.tsx              T018 event-activities / my-registrations

# Implementação em paralelo:
T019 AsaasStub.java + Main.java            T021 lib/payment.ts            T022 PaymentInfo.tsx
```

## Parallel Example: User Story 3

```text
T032 cancellation.test.ts + registration-errors.test.ts    T033 cancel-dialog.test.tsx
T035 registration-errors.ts                                T036 lib/cancellation.ts
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Fases 1 e 2.
2. Fase 3 (US1): inscrição paga com prazo e link, e a página de fatura do stub.
3. **Parar e validar**: inscrever-se pela UI e abrir a fatura no Compose (quickstart §2).

### Incremental Delivery

1. US1 → inscrição paga visível e pagável.
2. US2 → confirmação automática; metade do T35 verde.
3. US3 → cancelamento; T35 completo (aceite da S14).
4. US4 → promoção visível; `cancel-waitlist` verde.
5. Polish → documentação (PRD, README e CLAUDE.md), 360 px, quickstart completo e alinhamento com a S5.

---

## Notes

- [P] = arquivos diferentes, sem dependência pendente.
- Nenhum serviço de backend, contrato público, migração ou realm muda nesta spec. Se surgir necessidade, tratar como mudança de contrato, com PRD, ADR e matriz no mesmo PR.
- HeroUI v3 apenas (sem APIs da v2).
- Commits convencionais por tarefa ou grupo lógico (`test:`, `feat:`, `docs:`).

## Phase 8: Convergence

- [X] T047 Repetir a validação sobre a árvore mesclada com a `develop` (S5 e S10 já nela), pois o T046 foi registrado como "não se aplica" quando o PR #35 estava aberto: `./mvnw -pl asaas-stub verify` (o `AsaasStub` e o `AsaasStubTest` foram mesclados automaticamente), `npm run check:types`, `npm run lint`, `npm test`, `npm run build && npm run check:no-mock`, e a suíte `integrated` inteira 3 vezes seguidas a partir de `docker compose down -v && docker compose up -d --build --wait`. Registrar as contagens em `quickstart.md` §7 per plan: risk "Merge com a S5" and T046 (partial) **Resultado:** asaas-stub 15 testes; frontend verde (297 testes); `integrated` 19/19 em 3 execuções seguidas a partir de `down -v`; `check-secrets.sh` ok depois de desligar os listeners de eventos do realm (evidência em `quickstart.md` §7).
- [X] T048 [P] Escrever teste de componente e de unidade para `PAYMENT_REJECTED` e `EXPIRED` em "Minhas inscrições" e na página do evento: rótulo próprio, sem link da fatura, sem "Cancelar inscrição" (`canCancel` falso) e sem consulta periódica (`registration-sync`). Hoje nenhum teste do frontend cita esses estados per FR-010 (partial) **Resultado:** nada a escrever; o converge errou ao dizer que nenhum teste cita esses estados (a busca falhou). Já cobrem o FR-010: `cancellation.test.ts` e `payment.test.ts` (lib), `my-registrations.test.tsx` (rótulo e sem link; sem cancelar em `EXPIRED`) e `event-activities.test.tsx` (vaga devolvida, sem link). Lacuna restante, pequena: `PAYMENT_REJECTED` em componente só é checado sem link, e o botão de cancelar é checado só para `EXPIRED`.
- [X] T049 [P] Atualizar o texto desatualizado sobre a S5 ("PR em revisão", "continua aberto") em `spec.md` (Edge Cases), `plan.md` (riscos), `research.md` R1 e no resultado do T046 em `tasks.md`: a S5 e a S10 já estão em `develop` e o `gen:types` gera os quatro contratos per plan: risk "Merge com a S5" (partial)
