---

description: "Tarefas da S13 — Interface web B: jornada do participante"
---

# Tasks: Interface web B — jornada do participante (S13)

**Input**: Documentos de design em `specs/008-participant-web-ui/`

**Prerequisites**: plan.md, spec.md, research.md (R1–R12), data-model.md, contracts/ui-routes.md, quickstart.md; contratos `contracts/http/core.openapi.yaml` e `contracts/http/registrations.openapi.yaml` (sem mudança)

**Tests**: obrigatórios. A constituição (princípio V) exige test-first, e o T34 é o critério de aceite. Os testes de cada história são escritos antes da implementação e vistos falhando. O aceite só vale no projeto Playwright `integrated` (stack real).

**Organization**: tarefas agrupadas por história de usuário, na ordem de prioridade: US1 (P1), US2 (P1), US4 (P1) e US3 (P2).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: história de usuário (US1–US4)
- Caminhos relativos à raiz do repositório; o código da UI fica em `frontend/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: seed do realm e tipos do contrato de Inscrições (research R1, R10)

- [X] T001 Adicionar ao array `users` de `infra/keycloak/eventhub-realm.json` o usuário `participant2@eventhub.local`, com `"id": "00000000-0000-4000-8000-000000000005"`, `username` e `email` iguais, `emailVerified: true`, `enabled: true`, `firstName` "Pedro", `lastName` "Participante", `realmRoles: ["PARTICIPANT"]`, `credentials` `[{ "type": "password", "value": "${SEED_USER_PASSWORD}", "temporary": false }]` e `attributes` fictícios no formato dos demais usuários (`cpfCnpj` com CPF de teste válido e diferente dos já usados, `postalCode`, `address`, `addressNumber`, `province`, `cityName`, `state`). Preservar a codificação UTF-8 do arquivo (R10).
- [X] T002 Em `frontend/package.json`, mudar `gen:types` para gerar os dois arquivos: `openapi-typescript ../contracts/http/core.openapi.yaml -o src/api/core.schema.d.ts && openapi-typescript ../contracts/http/registrations.openapi.yaml -o src/api/registrations.schema.d.ts`; rodar `npm run gen:types` e versionar `frontend/src/api/registrations.schema.d.ts` (R1).
- [X] T003 Em `frontend/scripts/check-types.mjs`, conferir os dois pares contrato → schema (`core` e `registrations`) num laço, com a mesma mensagem de erro indicando qual arquivo está desatualizado (R1).

**Checkpoint**: `npm run check:types` verde com os dois schemas; `docker compose down -v && docker compose up -d --build --wait` e login como `participant2@eventhub.local` funciona no Keycloak.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: cliente HTTP para os dois contratos, dublê, validação de contrato e suporte E2E, usados por todas as histórias

**⚠️ CRITICAL**: nenhuma história começa antes desta fase

### Testes primeiro

- [X] T004 [P] Estender `frontend/tests/unit/api-fetch.test.ts` com casos que falham antes de T008: (a) `query: { eventId }` vira `?eventId=…` codificado; (b) `headers: { "Idempotency-Key": k }` é enviado e repetido igual na segunda tentativa após 401 com renovação; (c) nenhum outro cabeçalho além de `Accept`, `Authorization`, `Content-Type` e `Idempotency-Key` sai na requisição.
- [X] T005 [P] Generalizar `frontend/tests/contract/validator.ts` para dois contratos: carregar `core.openapi.yaml` e `registrations.openapi.yaml` com `$id` distintos no Ajv (`core`, `registrations`); exportar `contractFor(path)` que segue o roteamento do Gateway (`/registrations` e `/registrations/**`, e `/activities/{id}/availability`, vão para `registrations`; o resto para `core`); `matchPath(concrete)` devolve `{ contract, template }`; `validateResponse(method, template, status, body, contract)` e `hasOperation(method, template, contract)` recebem o contrato. Ajustar os usos existentes em `frontend/tests/contract/core-contract.test.ts` e `frontend/tests/e2e/t33.spec.ts` sem mudar o que eles verificam.
- [X] T006 [P] Criar `frontend/tests/contract/registrations-contract.test.ts` (falha antes de T011): pelo dublê, com `participantToken()`, validar contra `registrations.openapi.yaml` as respostas de `GET /activities/{id}/availability` (200 e 404), `POST /registrations` (201 `CONFIRMED`, 201 `WAITLISTED`, 201 repetição com a mesma chave devolvendo o mesmo `id`, 400 sem `Idempotency-Key`, 403 com `organizerToken()`, 404, 409 `activity-full`, 409 `already-registered`, 422 `registration-not-open`, 422 `registration-closed`) e `GET /registrations` (200 só com as do `sub`); e conferir que cada entrada de `REGISTRATIONS_ROUTES` existe no contrato (`hasOperation`). Acrescentar a `frontend/tests/contract/core-contract.test.ts` os casos de `GET /events` e `GET /activities` (com e sem `eventId`), só itens `PUBLISHED`, e que `listPublishedEvents` e `listPublishedActivities` de `CORE_ROUTES` existem no contrato.
- [X] T007 [P] Adicionar a `frontend/tests/helpers.ts` `SEED.participant2 = "00000000-0000-4000-8000-000000000005"` e `participant2Token()`.

### Implementação

- [X] T008 Generalizar `frontend/src/api/api-fetch.ts` (R2): `type Paths = CorePaths & RegistrationsPaths` (importados de `core.schema` e `registrations.schema`); `Route` e `ApiFetch` sobre `keyof Paths`; `RequestOptions` ganha `query?: Record<string, string | undefined>` (omitindo `undefined`) e `headers?: { "Idempotency-Key"?: string }`; `buildUrl` anexa a query com `URLSearchParams`; a repetição após 401 reenvia os mesmos cabeçalhos. Faz T004 passar.
- [X] T009 [P] Em `frontend/src/api/types.ts`, acrescentar os aliases de `registrations.schema`: `Availability`, `Registration`, `RegistrationStatus` (`Registration["status"]`) e `RegistrationRequest`. Em `frontend/src/api/core.ts`, acrescentar a `CORE_ROUTES` `listPublishedEvents: route("get", "/events")` e `listPublishedActivities: route("get", "/activities")`, e ao cliente `listPublishedEvents()` e `listPublishedActivities(eventId?: string)` (com `query: { eventId }`).
- [X] T010 Criar `frontend/src/api/registrations.ts` no padrão de `core.ts`: `REGISTRATIONS_ROUTES = { getActivityAvailability: route("get", "/activities/{activityId}/availability"), createRegistration: route("post", "/registrations"), listMyRegistrations: route("get", "/registrations") }` e `createRegistrationsApi(api)` com `getActivityAvailability(activityId)`, `createRegistration(activityId, idempotencyKey)` (corpo `{ activityId }`, cabeçalho `Idempotency-Key`) e `listMyRegistrations()`. Em `frontend/src/api/use-api.ts`, `useApi()` passa a devolver `{ core, registrations }` sobre o mesmo `withLogin`; atualizar todos os chamadores atuais (`useApi().x` → `useApi().core.x`) em `frontend/src/components/` e `frontend/src/app/organizer/`, e os testes afetados em `frontend/tests/unit/`.
- [X] T011 Estender o dublê (R12): em `frontend/mocks/db.ts`, acrescentar `registrations: { id, activityId, participantId, status, createdAt, idempotencyKey }[]` e `SEED_IDS.participant`/`participant2`. O `seed()` usado por `resetDb()` continua **sem** eventos, atividades e inscrições (testes da S12 como `frontend/tests/unit/event-form.test.tsx` esperam `db.events` vazio). Criar à parte `seedDemo()`, que acrescenta um evento `PUBLISHED` com atividades `PUBLISHED` (uma gratuita com vagas, uma gratuita lotada sem fila, uma gratuita lotada com fila, uma paga, com janelas abertas, e as inscrições de `participant2` que as lotam), chamado só em `frontend/mocks/browser.ts` (o `next dev`), nunca em `frontend/mocks/node.ts` nem em `tests/setup.ts`. Os testes da S13 criam os próprios dados em `db`. Em `frontend/mocks/handlers.ts`, acrescentar `GET /api/events` e `GET /api/activities` (só `PUBLISHED` de evento `PUBLISHED`, ordenados por `startsAt`, filtro `eventId`) e os handlers de Inscrições: `GET /api/activities/:activityId/availability` (404 se não `PUBLISHED`; `reserved` = `CONFIRMED` + `PENDING_PAYMENT`), `POST /api/registrations` (ordem de decisões do contrato: 401, 403 sem `PARTICIPANT`, 400 sem chave, repetição pela chave, 404, 422 janela, 409 `already-registered` para estados ativos, gratuita com vaga → `CONFIRMED`, sem vaga → `WAITLISTED` se `waitlistEnabled` senão 409 `activity-full`, paga → `PENDING_PAYMENT` com `expiresAt`) e `GET /api/registrations` (só do `sub`, `createdAt` decrescente). Faz T006 passar.
- [X] T012 [P] Criar `frontend/src/components/RegistrationStatusChip.tsx` com os rótulos e cores do data-model (`CONFIRMED` "Confirmada" success, `WAITLISTED` "Na lista de espera" accent, `PENDING_PAYMENT` "Aguardando pagamento" warning, `PAYMENT_REJECTED` "Pagamento recusado" danger, `EXPIRED` "Expirada" default, `CANCELLED` "Cancelada" default), tipado por `Record<RegistrationStatus, …>` para não compilar se faltar estado (FR-015), com teste em `frontend/tests/unit/registration-status-chip.test.tsx` cobrindo os seis rótulos.
- [X] T013 Em `frontend/tests/e2e/support.ts`: acrescentar `USERS.participant2`; extrair do `t33.spec.ts` um `watchContract(page, errors)` que valida toda resposta `/api/*` com o `validator` multi-contrato (T005) e usá-lo no T33; criar `apiAs(page, method, path, body?, headers?)` que roda `fetch('/api/…')` dentro da página com o `access_token` lido da chave `oidc.user:*` do `sessionStorage` (R11) e devolve `{ status, json }`; e `waitAvailability(page, activityId, timeoutMs = 30_000)` que repete `GET /api/activities/{id}/availability` até 200.

**Checkpoint**: `npm test`, `npm run lint`, `npm run check:types` verdes; a S12 continua verde (`npm run test:e2e:integrated` com o T33).

---

## Phase 3: User Story 1 — Consultar eventos, atividades e disponibilidade (Priority: P1) 🎯 MVP

**Goal**: a pessoa autenticada vê a programação e, por evento, as atividades com horário, preço, vagas livres e janela; lotada e fora da janela aparecem como indisponíveis; passadas ficam em "Encerradas".

**Independent Test**: publicar (pela API) um evento com atividades gratuita, lotada e paga; como `participant@`, a página inicial lista o evento e `/event?id=` mostra as três com a situação correta (spec US1).

### Testes primeiro

- [X] T014 [P] [US1] Criar `frontend/tests/unit/participation.test.ts` (falha antes de T017) cobrindo cada ramo de `participationView(activity, availability, myRegistration, isParticipant, now)` na ordem do research R4 / data-model: `ended` (`endsAt < now`), `registered(status)` (inscrição ativa `WAITLISTED`/`PENDING_PAYMENT`/`CONFIRMED`; uma inscrição `CANCELLED` não conta), `paid` (preço ≠ `0.00`), `pending` (disponibilidade 404), `unavailable` (outro erro), `notOpen(opensAt)` (`now < registrationOpensAt`), `closed` (`now ≥ registrationClosesAt`), `register` (`capacity − reserved > 0`), `waitlist` (sem vaga e `waitlistEnabled`), `full` (sem vaga, sem fila); com `isParticipant = false` a situação é a mesma, mas `action` é `undefined`; vagas livres = `max(0, capacity − reserved)` usando a `capacity` da disponibilidade.
- [X] T015 [P] [US1] Criar `frontend/tests/unit/programme.test.tsx` (falha antes de T018) com MSW: a programação lista eventos publicados ordenados por início, cada um com link para `/event?id=…`; evento com `endsAt` no passado fica só dentro de "Encerradas" (recolhida); lista vazia mostra mensagem própria; erro do Núcleo mostra `ErrorState` com "Tentar de novo".
- [X] T016 [P] [US1] Criar `frontend/tests/unit/event-activities.test.tsx` (falha antes de T019/T020) com MSW: cada atividade é um `article` com nome acessível igual ao título e mostra horário, "Gratuita" ou preço em reais, "{n} de {capacidade} vagas livres" e a janela; lotada sem fila mostra "Lotada" sem botão; fora da janela mostra "Inscrições abrem em …" ou "Inscrições encerradas"; paga mostra o preço e "Inscrição paga em breve pela interface" sem botão; disponibilidade 404 mostra "Disponibilidade em atualização" e "Recarregar", que busca de novo; erro 500 só na disponibilidade de uma atividade não esconde as demais ("Tentar de novo" naquela atividade); atividade com `endsAt` no passado fica em "Encerradas".

### Implementação

- [X] T017 [P] [US1] Criar `frontend/src/lib/participation.ts` com `participationView` e o tipo `ParticipationView` (união discriminada por `kind`: `ended`, `registered`, `paid`, `pending`, `unavailable`, `notOpen`, `closed`, `register`, `waitlist`, `full`; com `freeSeats`, `capacity`, `opensAt`, `status` e `action?: "register" | "waitlist"` quando aplicável), e `isActive(status)` para `WAITLISTED`, `PENDING_PAYMENT` e `CONFIRMED`; sem regra além da orientação (FR-023). Faz T014 passar.
- [X] T018 [US1] Criar `frontend/src/components/Programme.tsx`: `useLoad(() => core.listPublishedEvents())`; título "Programação"; eventos com `endsAt ≥ agora` em lista (título, período, link para `/event?id=`); os demais num `Accordion` HeroUI v3 recolhido com o título "Encerradas" (R7). Em `frontend/src/app/page.tsx`: sem sessão, as boas-vindas atuais; com sessão, `<Programme />` (FR-006). Faz T015 passar.
- [X] T019 [US1] Criar `frontend/src/components/ActivityCard.tsx`: recebe `activity`, o estado da disponibilidade (`ready | pending | error`), a inscrição ativa da pessoa e `isParticipant`; renderiza um `article` com `aria-label` = título, horário (`lib/datetime`), preço (`formatPrice`/"Gratuita"), a situação de `participationView` com os textos de `contracts/ui-routes.md` §3, o `RegistrationStatusChip` quando `registered`, e os botões "Recarregar"/"Tentar de novo" que chamam `onReloadAvailability`. Deixar o espaço da ação para a US2.
- [X] T020 [US1] Criar `frontend/src/components/EventActivities.tsx` e `frontend/src/app/event/page.tsx` (rota `/event?id=`, envolvida em `RequireAuth`): carrega `core.listPublishedEvents()` (para o cabeçalho do evento, filtrado pelo `id`; ausente → "Evento não encontrado"), `core.listPublishedActivities(id)` e, para quem tem `PARTICIPANT`, `registrations.listMyRegistrations()`; depois busca `registrations.getActivityAvailability` de cada atividade em paralelo, com estado por atividade (404 → `pending`, outro erro → `error`) e recarga individual (R5); separa as atividades encerradas num `Accordion` "Encerradas". Faz T016 passar.

**Checkpoint**: US1 funcional no `next dev` com dublê e no stack real; `npm test` verde.

---

## Phase 4: User Story 2 — Inscrever-se em atividade gratuita e ver a confirmação (Priority: P1)

**Goal**: o participante se inscreve em atividade gratuita com vaga, vê "Confirmada" e as vagas diminuem; recusas aparecem com mensagem própria; sem `PARTICIPANT` não há ação; pagas sem ação.

**Independent Test**: como `participant@`, inscrever-se na gratuita → "Confirmada" e vagas −1; repetir por outra aba → mensagem de inscrição existente (spec US2).

### Testes primeiro

- [X] T021 [P] [US2] Criar `frontend/tests/unit/registration-errors.test.ts` (falha antes de T024): `registrationErrorMessage(error)` devolve, pelo sufixo do `type` após `/problems/`, "Esta atividade lotou." (409 `activity-full`), "Você já tem inscrição nesta atividade." (409 `already-registered`), "As inscrições ainda não abriram." (422 `registration-not-open`), "As inscrições foram encerradas." (422 `registration-closed`), "Esta atividade não está mais disponível." (404) e "Não foi possível concluir. Tente de novo." (rede, 5xx, `idempotency-key-reuse` e demais); e `isDefinitive(error)` é verdadeiro para 404, 409 e 422 e falso para rede e 5xx (R3, R9).
- [X] T022 [P] [US2] Criar `frontend/tests/unit/register-dialog.test.tsx` (falha antes de T025) com MSW: "Inscrever-se" abre o diálogo cujo nome acessível inclui o título; "Confirmar inscrição" envia `POST /api/registrations` com `Idempotency-Key`; o botão fica desabilitado durante o pedido; após falha de rede, a nova tentativa envia a **mesma** chave; após sucesso, uma nova intenção usa outra chave; SC-003: com o dublê respondendo erro de rede nas primeiras tentativas (handler sobrescrito com `server.use`), 20 cliques em "Confirmar inscrição" e retentativas resultam em exatamente 1 item em `db.registrations` para o par (participante, atividade), e todas as requisições levaram a mesma `Idempotency-Key`; 409 `activity-full` mostra a mensagem e chama `onRefresh`; 403 mostra acesso negado; 201 chama `onRegistered(registration)`.
- [X] T023 [P] [US2] Estender `frontend/tests/unit/event-activities.test.tsx`: com `participantToken()`, gratuita com vaga mostra "Inscrever-se"; após inscrever, a atividade mostra "Confirmada" e as vagas livres caem em 1 (disponibilidade recarregada); inscrição ativa já existente mostra o estado no lugar do botão (FR-013); com `organizerToken()` não há botão; paga nunca tem botão (FR-012).

### Implementação

- [X] T024 [P] [US2] Criar `frontend/src/lib/registration-errors.ts` com `registrationErrorMessage` e `isDefinitive` (R9). Faz T021 passar.
- [X] T025 [US2] Criar `frontend/src/components/RegisterDialog.tsx` com `AlertDialog` do HeroUI v3 (padrão do `PublishButton.tsx`): prop `mode: "register" | "waitlist"` (rótulos "Inscrever-se" / "Entrar na lista de espera"; confirmação "Confirmar inscrição" / "Cancelar"); a chave `crypto.randomUUID()` é criada ao abrir e guardada em estado até sucesso ou `isDefinitive` (R3); `inFlight` desabilita os botões; erros 401/403 seguem o padrão da S12 (`ForbiddenError` → aviso "Acesso negado"); as demais recusas mostram `registrationErrorMessage` e chamam `onRefresh`. Faz T022 passar.
- [X] T026 [US2] Ligar a ação em `frontend/src/components/ActivityCard.tsx` e `frontend/src/components/EventActivities.tsx`: quando `participationView.action === "register"`, renderizar `RegisterDialog mode="register"`; em `onRegistered`, guardar a inscrição devolvida como inscrição ativa da atividade e recarregar a disponibilidade dela; em `onRefresh`, recarregar a disponibilidade da atividade e `listMyRegistrations` (FR-010, FR-011). Faz T023 passar.
- [X] T027 [US2] Acrescentar a `frontend/tests/unit/require-role.test.tsx` um caso de `RequireAuth` em `/event?id=…` sem sessão: `signinRedirect` é chamado com `state.returnTo` igual a `/event?id=…`, preservando a query (cenário US1.6); corrigir `frontend/src/auth/oidc-config.ts` (`currentLocation`) só se o teste falhar.

### Aceite (T34, parte 1)

- [ ] T028 [US2] Criar `frontend/tests/e2e/t34.spec.ts` (só `integrated`: `test.skip(info.project.name !== "integrated")`), usando `watchContract` em todas as páginas e falhando no fim se houver erro de contrato. Preparação pela API como `organizer@` (`apiAs`, R11): criar e publicar um evento futuro na "Organização Demo" (`10000000-0000-4000-8000-000000000001`) e as atividades A "Gratuita" (`price "0.00"`, `capacity 5`, `waitlistEnabled false`), B "Lotada" (`"0.00"`, `1`, `false`), C "Com fila" (`"0.00"`, `1`, `true`) e D "Paga" (`"25.00"`, `5`, `false`), todas com `registrationOpensAt` no passado e `registrationClosesAt` antes de `startsAt`, títulos com `Date.now()`; publicar as quatro; `waitAvailability` nas quatro. Como `participant2@` pela UI: inscrever-se em B → "Confirmada". Como `participant@` pela UI: a programação lista o evento; em `/event`, A mostra "5 de 5 vagas livres", "Inscrever-se" → "Confirmar inscrição" → "Confirmada" e "4 de 5 vagas livres"; B mostra "Lotada" sem botão; D mostra "R$ 25,00" sem botão. Como `organizer@`: `/event` sem nenhum botão "Inscrever-se". Ver falhar antes de T020–T026 e passar depois.

**Checkpoint**: T34 parte 1 verde no stack real.

---

## Phase 5: User Story 4 — Acompanhar minhas inscrições (Priority: P1)

**Goal**: "Minhas inscrições" lista as inscrições da pessoa com atividade, evento, início e estado em português; só `PARTICIPANT` vê o atalho e a página.

**Independent Test**: após a US2, abrir "Minhas inscrições" e ver A "Confirmada"; como outro participante, não vê-la (spec US4).

### Testes primeiro

- [X] T029 [P] [US4] Criar `frontend/tests/unit/my-registrations.test.tsx` (falha antes de T031) com MSW: título "Minhas inscrições"; linhas em ordem de `createdAt` decrescente com título da atividade, evento, início e `RegistrationStatusChip`; inscrição cuja atividade não está em `GET /activities` mostra "Atividade não disponível" e o estado (FR-016); lista vazia mostra "Você ainda não tem inscrições" e o link "Ver programação"; erro mostra "Tentar de novo".
- [X] T030 [P] [US4] Estender `frontend/tests/unit/header.test.tsx`: link "Minhas inscrições" visível com `PARTICIPANT` (inclusive junto de `ORGANIZER`) e ausente para `ORGANIZER` só e `ADMIN`; e `frontend/tests/unit/require-role.test.tsx`: `/registrations` sem `PARTICIPANT` mostra "Acesso negado" e não chama a API.

### Implementação

- [X] T031 [US4] Criar `frontend/src/components/MyRegistrations.tsx` e `frontend/src/app/registrations/page.tsx` (envolvida em `RequireRole role="PARTICIPANT"`): carrega em paralelo `registrations.listMyRegistrations()`, `core.listPublishedActivities()` e `core.listPublishedEvents()` e junta por `activityId`/`eventId` (R8); mantém a ordem do contrato. Faz T029 passar.
- [X] T032 [US4] Em `frontend/src/components/Header.tsx`, acrescentar o link "Minhas inscrições" (`/registrations`) quando `hasRole(token, "PARTICIPANT")` (FR-014). Faz T030 passar.
- [ ] T033 [US4] Estender `frontend/tests/e2e/t34.spec.ts`: como `participant@`, "Minhas inscrições" mostra A "Confirmada" e não mostra B; como `participant2@`, mostra B "Confirmada" e não mostra A (SC-006); como `organizer@`, o cabeçalho não tem "Minhas inscrições".

**Checkpoint**: T34 com US1, US2 e US4 verde no stack real; isso já cumpre o aceite do PRD para T34.

---

## Phase 6: User Story 3 — Entrar na lista de espera de atividade gratuita lotada (Priority: P2)

**Goal**: gratuita lotada com fila oferece "Entrar na lista de espera", e a inscrição aparece como "Na lista de espera"; promovido aparece "Confirmada" ao recarregar.

**Independent Test**: lotar C com `participant2@`, entrar na fila como `participant@` → "Na lista de espera"; cancelar a de `participant2@` pela API e recarregar → "Confirmada" (spec US3).

### Testes primeiro

- [X] T034 [P] [US3] Estender `frontend/tests/unit/event-activities.test.tsx`: gratuita lotada com `waitlistEnabled` mostra "Lotada — lista de espera aberta" e o botão "Entrar na lista de espera" (não "Inscrever-se"); após confirmar, mostra "Na lista de espera"; inscrição `WAITLISTED` existente aparece "Confirmada" depois que o próprio teste muda o `status` dela para `CONFIRMED` diretamente em `db.registrations` (simulando a promoção, que é regra do backend; o dublê não ganha cancelamento nem promoção) e recarrega a tela (remonta o componente ou aciona o recarregamento).

### Implementação

- [X] T035 [US3] Em `frontend/src/components/ActivityCard.tsx`, quando `participationView.action === "waitlist"`, renderizar `RegisterDialog mode="waitlist"` com o mesmo fluxo de `onRegistered`/`onRefresh` da US2. Faz T034 passar.
- [ ] T036 [US3] Estender `frontend/tests/e2e/t34.spec.ts`: `participant2@` inscreve-se em C pela UI; `participant@` vê C "Lotada — lista de espera aberta", entra na fila → "Na lista de espera", e "Minhas inscrições" lista C "Na lista de espera"; em seguida, `participant2@` cancela a inscrição de C pela API (`POST /api/registrations/{id}/cancel` via `apiAs`) e `participant@`, ao recarregar `/event`, vê C "Confirmada".

**Checkpoint**: T34 completo verde no stack real.

---

## Phase 7: Polish & Cross-Cutting Concerns

- [X] T037 [P] Atualizar `docs/PRD.md`: §5.2, com `participant2@eventhub.local` = `00000000-0000-4000-8000-000000000005` na lista de usuários de seed; §9.1, dizendo que a UI consome também `contracts/http/registrations.openapi.yaml`, validado no teste do consumidor (S13); §15, acrescentando T34 e S13 às linhas RF04, RF05 e RF06 (constituição, Fluxo de Desenvolvimento).
- [X] T038 [P] Atualizar `README.md`: incluir `participant2@eventhub.local` na lista de usuários de seed e mencionar o T34 junto do T33 no parágrafo dos testes de ponta a ponta, com o lembrete de `docker compose down -v` para reimportar o realm.
- [X] T039 [P] Atualizar `CLAUDE.md` ("Estado do repositório"): a S13 também está implementada no `frontend/` (jornada do participante); `npm run gen:types` gera os tipos dos dois contratos.
- [X] T040 Rodar em `frontend/`: `npm run check:types`, `npm run lint`, `npm test`, `npm run build && npm run check:no-mock`; corrigir na causa raiz o que falhar.
- [ ] T041 Rodar o aceite do quickstart §3: `docker compose down -v && docker compose up -d --build --wait` e `npm run test:e2e:integrated` (T33, T34 e os demais E2E da S12) três vezes seguidas, todas verdes (SC-001); registrar o resultado no PR.
- [ ] T042 Rodar `scripts/check-secrets.sh` e conferir que nenhum segredo nem dado pessoal foi adicionado (o realm usa `${SEED_USER_PASSWORD}`, SC-006 da S12); checar manualmente a tela em 360 px de largura.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Fase 1)**: sem dependências. T002 antes de T003.
- **Foundational (Fase 2)**: depende da Fase 1 (tipos gerados). Bloqueia todas as histórias. Dentro dela: T004–T007 em paralelo; T008 → T009 → T010 → T011; T012 e T013 em paralelo após T005/T010.
- **US1 (Fase 3)**: depende da Fase 2.
- **US2 (Fase 4)**: depende da US1 (usa `ActivityCard` e `EventActivities`).
- **US4 (Fase 5)**: depende só da Fase 2 para T029–T032; o E2E T033 depende do T028 (US2).
- **US3 (Fase 6)**: depende da US2 (`RegisterDialog`).
- **Polish (Fase 7)**: T037–T039 podem ser feitos a qualquer momento; T040–T042 no fim.

### Within Each User Story

- Testes escritos e vistos falhando antes da implementação (constituição V).
- `lib/` (funções puras) antes dos componentes; componentes antes das páginas; E2E por último na história.

### Parallel Opportunities

- Fase 2: T004, T005, T006 e T007 juntos; T012 em paralelo com T011.
- US1: T014, T015 e T016 juntos; T017 em paralelo com os testes de componente.
- US2: T021, T022 e T023 juntos; T024 em paralelo.
- US4 (T029–T032) pode andar em paralelo com a US2 depois da Fase 2.
- Polish: T037, T038 e T039 juntos.

---

## Parallel Example: User Story 1

```text
Task: "T014 participation.test.ts"
Task: "T015 programme.test.tsx"
Task: "T016 event-activities.test.tsx"
# depois
Task: "T017 lib/participation.ts"   # em paralelo com o início de T018/T019
```

## Parallel Example: User Story 2 + User Story 4

```text
Dev A: T021 → T024 → T022 → T025 → T023 → T026 → T028   (US2)
Dev B: T029 → T030 → T031 → T032                          (US4, sem E2E)
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Fase 1 e Fase 2.
2. US1: programação e disponibilidade (consulta já é valor: RF04 pela UI).
3. Validar no stack real e parar se necessário.

### Incremental Delivery

1. US1 → consulta.
2. US2 → inscrição gratuita (T34 parte 1: "Confirmada" e "Lotada").
3. US4 → "Minhas inscrições" e isolamento (completa o T34 do PRD).
4. US3 → lista de espera (P2; pode ser cortada pela ordem do PRD §12 sem afetar o T34).
5. Polish → documentação e três execuções seguidas do aceite.

---

## Notes

- [P] = arquivos diferentes, sem dependência pendente.
- O dublê MSW só vale como evidência de desenvolvimento; o aceite é `npm run test:e2e:integrated`.
- Nenhum contrato HTTP muda; se a implementação encontrar falta de operação, parar e tratar como mudança de contrato (PRD, ADR e matriz no mesmo PR).
- Commits convencionais (`test:`, `feat:`, `docs:`), um por tarefa ou grupo lógico.
