---

description: "Tarefas da S12 — Interface web A: login, logout e área do organizador"
---

# Tasks: Interface web A — login, logout e área do organizador (S12)

**Input**: Documentos de design em `specs/001-organizer-web-ui/`

**Prerequisites**: plan.md, spec.md, research.md (R1–R11), data-model.md, contracts/ui-routes.md, `contracts/http/core.openapi.yaml`, quickstart.md

**Tests**: obrigatórios. A constituição (princípio V) exige test-first, e o T33 é o critério de aceite. Os testes de cada história são escritos antes da implementação e vistos falhando.

**Organization**: tarefas agrupadas por história de usuário (US1–US5 do spec.md, todas P1).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: pode rodar em paralelo (arquivos diferentes, sem dependência pendente)
- **[Story]**: história de usuário (US1–US5)
- Caminhos relativos à raiz do repositório; o código da UI fica em `frontend/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: criar o projeto `frontend/` e o ambiente (research R1, R2, R7, R8, R10)

- [X] T001 Criar o projeto Next.js 16 com TypeScript e App Router em `frontend/` (`package.json`, `tsconfig.json`, `src/app/`) com npm e `package-lock.json`; fixar `"engines": { "node": ">=24 <25" }` e criar `frontend/.nvmrc` com `24` (R1).
- [X] T002 Configurar `frontend/next.config.ts` com `output: 'export'`, `trailingSlash: false` e `images: { unoptimized: true }`, sem `rewrites` nem Route Handlers (R2, ADR-010).
- [X] T003 [P] Instalar e configurar HeroUI v3 (`@heroui/react`, `@heroui/styles` 3.2.x) com Tailwind CSS v4 em `frontend/src/app/globals.css` (`@import "tailwindcss"; @import "@heroui/styles";`), conforme https://heroui.com/react/llms.txt; não usar APIs da v2 (R8).
- [X] T004 [P] Instalar as dependências de execução `oidc-client-ts`, `react-oidc-context` e `@internationalized/date`, e as de desenvolvimento `msw@2`, `vitest`, `@testing-library/react`, `@testing-library/user-event`, `jsdom`, `ajv`, `ajv-formats`, `yaml`, `openapi-typescript` e `@playwright/test`, em `frontend/package.json`.
- [X] T005 [P] Configurar ESLint (config do Next) e Prettier em `frontend/eslint.config.mjs` e `frontend/.prettierrc`, e os scripts `lint`, `test`, `test:e2e:mocked`, `test:e2e:integrated`, `build`, `gen:types`, `check:types` e `check:no-mock` em `frontend/package.json`.
- [X] T006 [P] Configurar o Vitest (ambiente jsdom, setup com o servidor MSW de Node) em `frontend/vitest.config.ts` e `frontend/tests/setup.ts`.
- [X] T007 [P] Configurar o Playwright em `frontend/tests/e2e/playwright.config.ts` com dois projetos: `mocked` (`baseURL` `http://localhost:3000`, `webServer` = `npm run dev`) e `integrated` (`baseURL` `http://localhost:8080`, sem `webServer`). Credenciais lidas de `SEED_USER_PASSWORD` no ambiente, nunca no código.
- [X] T008 Criar `frontend/.env.development` com `NEXT_PUBLIC_API_MOCKING=enabled` e `NEXT_PUBLIC_OIDC_AUTHORITY=http://localhost:8080/auth/realms/eventhub`; garantir que nenhum `.env.production` defina `NEXT_PUBLIC_API_MOCKING`; adicionar `frontend/.gitignore` (`node_modules`, `.next`, `out`, `test-results`, `public/mockServiceWorker.js`).
- [X] T009 Editar `infra/keycloak/eventhub-realm.json`: adicionar `"id"` fixo aos usuários de seed (`participant@eventhub.local` = `00000000-0000-4000-8000-000000000001`, `organizer@eventhub.local` = `00000000-0000-4000-8000-000000000002`, `admin@eventhub.local` = `00000000-0000-4000-8000-000000000003`) e, no cliente `eventhub-web`, `http://localhost:3000/*` em `redirectUris`, `http://localhost:3000` em `webOrigins` e `"post.logout.redirect.uris": "+"` em `attributes` (R7, R10).
- [X] T010 Criar `frontend/Dockerfile` multi-stage (`node:24-alpine`: `npm ci && npm run build`; `nginx:1.28-alpine`: copia `out/` para `/usr/share/nginx/html`) e `frontend/nginx.conf` (escuta na porta 3000, `try_files $uri $uri.html $uri/ /index.html`, `Cache-Control: no-cache` em `index.html`), mais `frontend/.dockerignore`.
- [X] T011 Adicionar o serviço `frontend` (build `./frontend`, sem portas publicadas, `healthcheck` HTTP em `:3000`) ao `docker-compose.yml`, e fazer o `nginx` depender dele (`service_healthy`).

**Checkpoint**: `docker compose down -v && docker compose up -d --wait --build` sobe tudo, e `http://localhost:8080/` serve a página padrão do Next.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: cliente de API, erros, dublê do Núcleo e utilitários usados por todas as histórias

**⚠️ CRITICAL**: nenhuma história começa antes desta fase.

### Testes da fundação (escrever primeiro, ver falhar)

- [X] T012 [P] Teste do `apiFetch` em `frontend/tests/unit/api-fetch.test.ts`: (a) injeta `Authorization: Bearer <token>` e nunca envia cabeçalhos de identidade; (b1) com 401, chama `renew` uma vez e, se der certo, repete a requisição com o token **novo** e devolve a resposta, sem lançar erro (cenário 1.5); (b2) se `renew` falhar ou a nova tentativa também der 401, lança `UnauthorizedError`, sem um terceiro envio; (c) 403 vira `ForbiddenError`; (d) `application/problem+json` vira `ProblemError` com `type`, `status`, `detail` e `fieldErrors` (mapa a partir de `errors[{field,message}]`); (e) falha de rede vira `NetworkError`.
- [X] T013 [P] Testes de `frontend/tests/unit/price.test.ts` e `frontend/tests/unit/datetime.test.ts`: `"25,5"` → `"25.50"`, `"0"` → `"0.00"`, `"-1"` → inválido, `"1.234,56"` → `"1234.56"`, formato do contrato `^\d{1,7}\.\d{2}$`; conversão de `ZonedDateTime` do fuso do navegador para RFC 3339 com offset e de volta, sem mudar o instante. Também `frontend/tests/unit/form-draft.test.ts`: `useFormDraft(key)` grava os valores em `sessionStorage` (chave `draft:<rota+query>`) a cada mudança; restaura na montagem; `clear()` apaga; leitura com JSON inválido ou `sessionStorage` indisponível (exceção) devolve vazio sem quebrar.

### Implementação da fundação

- [X] T014 Implementar `frontend/src/api/errors.ts` (`ProblemError`, `UnauthorizedError`, `ForbiddenError`, `NotFoundError`, `NetworkError`) e `frontend/src/api/api-fetch.ts`. Base `/api`; recebe uma função `getAccessToken` e uma `renew`; não guarda token próprio (data-model "Erro"). Faz T012 passar.
- [X] T015 [P] Implementar `frontend/src/lib/price.ts`, `frontend/src/lib/datetime.ts` (com `@internationalized/date`) e `frontend/src/lib/form-draft.ts` (`useFormDraft`; guarda só os campos do formulário, nunca token nem perfil, FR-023), fazendo T013 passar.
- [X] T016 Gerar os tipos a partir do contrato:
  - Script `gen:types` = `openapi-typescript ../contracts/http/core.openapi.yaml -o src/api/core.schema.d.ts`. O arquivo gerado é versionado, porque o build Docker (contexto `./frontend`) não enxerga `contracts/`, e nunca é editado à mão.
  - Script `check:types`: gera num arquivo temporário e falha se ele diferir de `src/api/core.schema.d.ts`. Assim o cliente nunca diverge do contrato sem o teste acusar.
  - Em `frontend/src/api/types.ts`, só reexportar aliases de `components['schemas']`: `Organization`, `Event`, `EventInput`, `Activity`, `ActivityInput`, `Status` (= `'DRAFT' | 'PUBLISHED' | 'CANCELLED'`) e `Problem`.
  - Em `frontend/src/api/core.ts`, escrever as 8 funções: `listMyOrganizations`, `listOrganizationEvents`, `createEvent`, `getEvent`, `publishEvent`, `listEventActivities`, `createActivity` e `publishActivity`. Tipar caminho e método por `keyof paths` do arquivo gerado, para que um caminho fora do contrato não compile.
- [X] T017 Implementar o dublê do Núcleo em `frontend/mocks/handlers.ts` e `frontend/mocks/db.ts`. São 8 handlers MSW com estado em memória e seed fixo: "Organização Demo" (`10000000-0000-4000-8000-000000000001`) com o membro `00000000-0000-4000-8000-000000000002`. Regras do contrato:
  - Sem `Authorization`: 401.
  - Papel sem `ORGANIZER` (lido do JWT sem verificar a assinatura) ou `sub` não membro: 403 nos POST e nas listas da organização.
  - Validação com 400 `.../problems/validation` e `errors[]`: `title` 1–200; `description` 1–5000; `endsAt > startsAt`; `capacity >= 1`; `price` `^\d{1,7}\.\d{2}$`; `registrationClosesAt > registrationOpensAt`.
  - Publicar é idempotente (200).
  - Publicar atividade de evento não `PUBLISHED`: 409 `.../problems/event-not-published`.
  - `CANCELLED`: 409 `.../problems/event-cancelled` ou `.../problems/activity-cancelled`.
  - `GET` de evento `DRAFT` por quem não é membro: 404.
- [X] T018 [P] Criar `frontend/mocks/node.ts` (`setupServer`) e `frontend/mocks/browser.ts` (`setupWorker`), e o `MockProvider` em `frontend/src/app/mock-provider.tsx`. Ele faz `import('../../mocks/browser')` só quando `process.env.NEXT_PUBLIC_API_MOCKING === 'enabled'` e segura a renderização até `worker.start()`. Gerar `public/mockServiceWorker.js` apenas por um script `predev` (`msw init public --save=false`).
- [X] T019 [P] Criar os componentes compartilhados em `frontend/src/components/`, todos com HeroUI v3:
  - `StatusChip.tsx`: rótulos "Rascunho", "Publicado" e "Cancelado" (contracts/ui-routes.md §3).
  - `ErrorState.tsx`: mensagem + botão "Tentar de novo".
  - `LoadingState.tsx`: `Spinner`.

**Checkpoint**: `npm test` passa em T012 e T013, e os handlers respondem no Vitest.

---

## Phase 3: User Story 1 - Entrar e sair da aplicação (Priority: P1) 🎯 MVP

**Goal**: login e logout reais pelo Keycloak (PKCE, cliente público) atrás do Nginx, com volta à página de destino e renovação de sessão (FR-001 a FR-005, FR-023).

**Independent Test**: com só o Keycloak e o Nginx no ar, entrar com `organizer@eventhub.local`, ver-se identificado, sair e confirmar que `/organizer` pede login de novo (quickstart A1, A4 e B).

### Tests for User Story 1 ⚠️

- [X] T020 [P] [US1] Escrever `frontend/tests/e2e/auth.spec.ts`, rodando nos dois projetos:
  - Na página inicial, "Entrar" → tela do Keycloak → credenciais do organizador → volta autenticado, com o e-mail visível.
  - "Sair" → volta a `/` deslogado.
  - Abrir `/organizer` sem sessão leva ao Keycloak e, após o login, volta a `/organizer`.
  - Credenciais inválidas mantêm a pessoa no Keycloak.
  - Renovação (cenário 1.5): autenticado em `/organizer`, adiantar o relógio com `page.clock` além do `exp` do access token e recarregar a lista. A requisição a `/api/` sai com um token diferente do anterior, e a tela de login **não** aparece.
- [X] T021 [P] [US1] Teste de componente em `frontend/tests/unit/header.test.tsx`: sem sessão mostra "Entrar"; com sessão mostra o nome ou e-mail e "Sair", e nenhum outro dado pessoal (FR-023).

### Implementation for User Story 1

- [X] T022 [US1] Implementar `frontend/src/auth/oidc-config.ts`:
  - `authority = process.env.NEXT_PUBLIC_OIDC_AUTHORITY ?? \`${window.location.origin}/auth/realms/eventhub\``
  - `client_id: 'eventhub-web'`, `redirect_uri = origin + '/'`, `post_logout_redirect_uri = origin + '/'`
  - `response_type: 'code'`, `scope: 'openid profile email'`, `automaticSilentRenew: true`, `userStore` em `sessionStorage`
  - `onSigninCallback`: limpa `code`/`state` da URL e navega para `user.state.returnTo` (R3)
- [X] T023 [US1] Envolver a aplicação com `AuthProvider` (react-oidc-context), `HeroUIProvider` (se exigido pela v3) e `MockProvider` em `frontend/src/app/layout.tsx` e `frontend/src/app/providers.tsx` (`'use client'`).
- [X] T024 [US1] Implementar `frontend/src/auth/require-auth.tsx`: sem sessão, chama `signinRedirect({ state: { returnTo: location.pathname + location.search } })`; se o Keycloak estiver fora do ar, mostra `ErrorState` "Não foi possível entrar" com "Tentar de novo" (edge case).
- [X] T025 [US1] Implementar `frontend/src/components/Header.tsx` (botões "Entrar" e "Sair", com `signoutRedirect({ id_token_hint })`; exibe `profile.name ?? profile.email`) e a página inicial `frontend/src/app/page.tsx`. Faz T021 passar.
- [X] T026 [US1] Ligar o `apiFetch` à sessão em `frontend/src/api/use-api.ts`: `getAccessToken` = `user.access_token`; `renew` = `signinSilent()`; após `UnauthorizedError`, chamar `signinRedirect` com o `returnTo` atual (FR-005). Os formulários não precisam de aviso especial, porque o rascunho já está salvo pelo `useFormDraft` (T015). Teste em `frontend/tests/unit/use-api.test.tsx`: `renew` usa `signinSilent` e atualiza o token usado nas chamadas seguintes; falha da renovação chama `signinRedirect` com `returnTo` = rota + query atuais.

**Checkpoint**: T020 passa no projeto `mocked` e contra a imagem do Compose (quickstart B). A história 1 é demonstrável sozinha.

---

## Phase 4: User Story 2 - Área do organizador restrita ao papel (Priority: P1)

**Goal**: somente `ORGANIZER` vê e acessa a área; os demais veem "Acesso negado"; 401 e 403 do backend são tratados em qualquer tela (FR-006, FR-007, RN07).

**Independent Test**: participante e admin de seed não veem o atalho e recebem "Acesso negado" em `/organizer`; o organizador acessa (quickstart A5).

### Tests for User Story 2 ⚠️

- [X] T027 [P] [US2] Teste em `frontend/tests/unit/roles.test.ts`: `getRoles(accessToken)` lê `realm_access.roles` do payload do JWT (base64url); token sem o claim → `[]`; `['ORGANIZER','PARTICIPANT']` → tem acesso (edge case de múltiplos papéis).
- [X] T028 [P] [US2] Teste em `frontend/tests/unit/require-role.test.tsx`: sem `ORGANIZER` renderiza "Acesso negado" e **nenhuma** requisição é feita ao MSW; com `ORGANIZER` renderiza os filhos; um `ForbiddenError` vindo de uma chamada mostra "Acesso negado".
- [X] T029 [P] [US2] Escrever `frontend/tests/e2e/access.spec.ts`, rodando nos dois projetos: `participant@eventhub.local` e `admin@eventhub.local` não veem "Área do organizador" e, ao abrir `/organizer`, veem o título "Acesso negado"; `organizer@eventhub.local` vê o atalho.

### Implementation for User Story 2

- [X] T030 [US2] Implementar `frontend/src/auth/roles.ts` (`getRoles`, `hasRole`) sem verificar a assinatura (R4). Faz T027 passar.
- [X] T031 [US2] Implementar `frontend/src/auth/require-role.tsx` (usa `RequireAuth` + `hasRole('ORGANIZER')`) e a página `frontend/src/app/forbidden/page.tsx` com o título "Acesso negado". Faz T028 passar.
- [X] T032 [US2] Mostrar o atalho "Área do organizador" no `Header.tsx` só com `ORGANIZER`; criar `frontend/src/app/organizer/layout.tsx` envolvendo todas as rotas `/organizer/*` em `RequireRole`.
- [X] T033 [US2] Tratar `ForbiddenError` e `UnauthorizedError` de forma central em `frontend/src/components/ApiErrorBoundary.tsx` (403 → "Acesso negado"; 401 → re-login), usado pelas páginas do organizador (FR-007, edge case "removido da organização durante a sessão").

**Checkpoint**: T027–T029 passam; as histórias 1 e 2 funcionam sem o Núcleo.

---

## Phase 5: User Story 3 - Criar e publicar um evento (Priority: P1)

**Goal**: o organizador vê suas organizações e eventos, cria um evento `DRAFT` e o publica (FR-008 a FR-011, FR-015, FR-016).

**Independent Test**: contra o dublê, criar um evento válido, vê-lo como "Rascunho", publicar → "Publicado"; dados inválidos mostram erros por campo, e nada é criado (quickstart A2).

### Tests for User Story 3 ⚠️

- [X] T034 [P] [US3] Teste em `frontend/tests/unit/organizer-home.test.tsx` (MSW): lista "Organização Demo" e seus eventos com `StatusChip`; com `GET /api/me/organizations` = `[]`, mostra "Você ainda não pertence a nenhuma organização. Peça a um administrador para vinculá-lo." sem o botão "Novo evento"; erro 5xx mostra `ErrorState` com "Tentar de novo".
- [X] T035 [P] [US3] Teste em `frontend/tests/unit/event-form.test.tsx`:
  - Validação local (FR-015): `title` obrigatório, 1–200; `description` obrigatória, até 5000; `startsAt` e `endsAt` obrigatórios; `endsAt > startsAt`. Nesses casos não há requisição.
  - Um 400 do servidor com `errors:[{field:'endsAt',message:'…'}]` aparece junto ao campo "Término" (FR-016).
  - O botão "Salvar" fica desabilitado durante o envio (edge case de duplo clique).
  - Um 201 navega para `/organizer/event?id=<eventId>`.
  - Rascunho (caso de borda "sessão expirada no meio do formulário"): preencher título e descrição, desmontar o componente (simulando a ida ao login) e montar de novo na mesma rota. Os valores voltam. Após um 201, o rascunho é apagado.
- [X] T036 [P] [US3] Teste em `frontend/tests/unit/publish-button.test.tsx`: "Publicar" abre o `AlertDialog`; "Confirmar publicação" chama `publishEvent`; o status passa a "Publicado"; um 409 mostra `detail` junto ao botão e mantém "Rascunho"; um 200 de algo já publicado mostra "Publicado" sem erro.

### Implementation for User Story 3

- [X] T037 [US3] Implementar `frontend/src/app/organizer/page.tsx`: carrega `listMyOrganizations`; usa um `Select` se houver mais de uma organização (escolha guardada na query `?organizationId=`); `Table` de eventos (título, período no fuso do navegador, `StatusChip`, link para `/organizer/event?id=`); botão "Novo evento" → `/organizer/events/new?organizationId=`; estados de carregamento, vazio e erro. Faz T034 passar.
- [X] T038 [US3] Implementar `frontend/src/components/EventForm.tsx` com o `Form` do HeroUI v3: `TextField` "Título" (`isRequired`, `maxLength` 200), `TextField` multilinha "Descrição pública" (`isRequired`, `maxLength` 5000), `DatePicker` "Início" e "Término" (`granularity="minute"`, `validate` para `endsAt > startsAt`). `validationErrors` = `ProblemError.fieldErrors`; envio com `isPending`; valores ligados ao `useFormDraft` (restaura na montagem, `clear()` após 201). Faz T035 passar.
- [X] T039 [US3] Implementar `frontend/src/app/organizer/events/new/page.tsx`: lê `organizationId` da query, envia `createEvent` com datas em RFC 3339 (`lib/datetime.ts`) e navega para o detalhe no 201.
- [X] T040 [US3] Implementar `frontend/src/components/PublishButton.tsx`, genérico (recebe `onPublish` e o status): `AlertDialog` com "Confirmar publicação"; exibe o `detail` do 409; atualiza o status com o recurso devolvido. Faz T036 passar.
- [X] T041 [US3] Implementar `frontend/src/app/organizer/event/page.tsx` (parte do evento): lê `?id=`, carrega `getEvent`, mostra título, descrição, período e `StatusChip`, e usa `PublishButton` com `publishEvent`; 404 mostra "Evento não encontrado".

**Checkpoint**: T034–T036 passam; quickstart A2 funciona com o dublê.

---

## Phase 6: User Story 4 - Criar e publicar uma atividade (Priority: P1)

**Goal**: dentro de um evento, o organizador cria uma atividade `DRAFT` (gratuita ou paga) e a publica (FR-012 a FR-016).

**Independent Test**: contra o dublê, criar uma atividade gratuita e uma paga, publicá-las; capacidade 0 e preço negativo mostram erros nos campos (quickstart A3).

### Tests for User Story 4 ⚠️

- [X] T042 [P] [US4] Teste em `frontend/tests/unit/activity-form.test.tsx`:
  - Validação local: `title` obrigatório, 1–200; `startsAt` e `endsAt` obrigatórios, com `endsAt > startsAt`; `price` obrigatório e `>= 0.00`, aceitando vírgula, enviado como `"0.00"`; `capacity` obrigatório e `>= 1`; `registrationOpensAt` e `registrationClosesAt` obrigatórios, com `registrationClosesAt > registrationOpensAt`; `waitlistEnabled` padrão `false`.
  - Erros 400 do servidor por campo.
  - Botão desabilitado durante o envio.
  - Um 201 volta ao detalhe do evento.
  - Rascunho: desmontar e montar de novo restaura todos os campos, inclusive preço com vírgula e `waitlistEnabled`; após um 201, o rascunho é apagado.
- [X] T043 [P] [US4] Teste em `frontend/tests/unit/activity-list.test.tsx`: a lista mostra horário, preço ("Gratuita" para `0.00`, "R$ 25,50" para `25.50`), capacidade, janela de inscrição, "Lista de espera: sim/não" e `StatusChip`; publicar uma atividade com o evento em "Rascunho" mostra o `detail` do 409 `event-not-published` e mantém "Rascunho" (cenário 4.6).

### Implementation for User Story 4

- [X] T044 [US4] Implementar `frontend/src/components/ActivityForm.tsx` (HeroUI v3 `Form`):
  - `TextField` "Título".
  - `DatePicker` "Início" e "Término".
  - `TextField` "Preço (R$)" com `inputMode="decimal"`, validado e normalizado por `lib/price.ts`.
  - `NumberField` "Capacidade" (`minValue` 1).
  - `DatePicker` "Abertura das inscrições" e "Encerramento das inscrições".
  - `Switch` "Lista de espera".
  - `validationErrors` vindos do servidor.

  Valores ligados ao `useFormDraft` (restaura na montagem, `clear()` após 201). Faz T042 passar.
- [X] T045 [US4] Implementar `frontend/src/app/organizer/activities/new/page.tsx`: lê `eventId` da query, envia `createActivity` e volta para `/organizer/event?id=<eventId>`.
- [X] T046 [US4] Completar `frontend/src/app/organizer/event/page.tsx` com a `Table` de atividades (`listEventActivities`; preço formatado em BRL; `PublishButton` com `publishActivity` em cada linha) e o botão "Nova atividade" → `/organizer/activities/new?eventId=`. Faz T043 passar.

**Checkpoint**: T042 e T043 passam; quickstart A2 e A3 funcionam de ponta a ponta com o dublê.

---

## Phase 7: User Story 5 - Contrato do Núcleo e dublê para desenvolvimento independente (Priority: P1)

**Goal**: o contrato é a fonte única entre S1 e S12; o dublê é fiel a ele e não vai para a imagem; o T33 roda contra o stack real sem mudar o código (FR-018 a FR-021, SC-003, SC-004, SC-007).

**Independent Test**: o teste de contrato valida o dublê; `check:no-mock` passa no build; o T33 `integrated` passa depois da S1 (quickstart C).

### Tests for User Story 5 ⚠️

- [X] T047 [P] [US5] Teste de contrato em `frontend/tests/contract/core-contract.test.ts`:
  - Primeiro, criar `frontend/tests/contract/validator.ts`. Ele carrega o contrato por um caminho resolvido a partir do próprio arquivo, `path.resolve(__dirname, '../../../contracts/http/core.openapi.yaml')` (de `frontend/tests/contract/` até a raiz do repositório), com o pacote `yaml`. Registra `components.schemas` no Ajv 2020 com `ajv-formats` e exporta `validateResponse(method, path, status, body)`.
  - Com esse validador, exercitar os 8 handlers do MSW (sucesso, 400, 401, 403, 404 e 409).
  - Valida cada corpo contra o schema da resposta declarada para aquele `operationId` e `status`; um status não declarado no contrato falha.
  - Valida também que cada função de `src/api/core.ts` usa um caminho e um método existentes no contrato (SC-003).
- [X] T048 [US5] (depende do T047, que cria o `validator.ts`) Escrever `frontend/tests/e2e/t33.spec.ts`, o roteiro completo do T33, nos dois projetos:
  1. O organizador entra, cria o evento "Semana de TI E2E <timestamp>", publica, cria uma atividade gratuita (capacidade 30), publica e vê "Publicado" nos dois.
  2. Sai.
  3. O participante e o admin entram e recebem "Acesso negado" em `/organizer`.

  No projeto `integrated`, registra `page.on('response')` para `/api/**` e valida cada corpo com o `validateResponse` de `frontend/tests/contract/validator.ts`, criado no T047 (SC-004).
- [X] T049 [P] [US5] Criar o script `frontend/scripts/check-no-mock.mjs` (`npm run check:no-mock`). Após `npm run build`, falha se `out/mockServiceWorker.js` existir ou se algum arquivo de `out/**/*.js` contiver a string `setupWorker` (FR-020).

### Implementation for User Story 5

- [X] T050 [US5] Ajustar os handlers de `frontend/mocks/handlers.ts` até T047 passar e rodar `npm run check:types` (cliente gerado = contrato atual). A correção é sempre no dublê; o contrato só muda após revisão com a S1.
- [X] T051 [US5] Rodar `npm run build && npm run check:no-mock` e garantir que o `Dockerfile` (T010) não define `NEXT_PUBLIC_API_MOCKING` e não roda `msw init`.
- [X] T052 [US5] Rodar `npm run test:e2e:mocked`; T020, T029 e T048 passam no projeto `mocked` (evidência de desenvolvimento, **não** de aceite).
- [ ] T053 [US5] Abrir a revisão do contrato com quem pegou a S1 (issue #8). Comentar na issue os pontos de `contracts/http/core.openapi.yaml`:
  - rotas e roteamento no Gateway: `/api/me/**`, `/api/organizations/**`, `/api/events/**` e `/api/activities/{id}/publish` → Núcleo;
  - `price` como string decimal;
  - publicação idempotente;
  - 409 `event-not-published`;
  - Problem Details com `errors[]`;
  - seed "Organização Demo" `10000000-0000-4000-8000-000000000001` com o membro `00000000-0000-4000-8000-000000000002`.

  Registrar o resultado em `specs/001-organizer-web-ui/research.md` (R5 e R10).
- [ ] T054 [US5] **Integração (bloqueada pela S1):** com a S1 em `develop`, rodar quickstart C: `docker compose down -v && docker compose up -d --wait --build && npm run test:e2e:integrated`, 3 vezes seguidas (SC-001). Corrigir divergências no mesmo PR (contrato + código + docs). Se ainda não for possível ao abrir o PR, declarar o T33 como "pendente de integração" no PR e manter a issue #19 aberta.

**Checkpoint**: T047–T052 passam; T054 fica pendente só da S1.

---

## Phase 8: Polish & Cross-Cutting Concerns

**Purpose**: documentação normativa (constituição I, PRD §15), segurança e verificação final

- [X] T055 [P] Atualizar `docs/PRD.md`:
  - RF02 e RF03: estados `DRAFT`, `PUBLISHED` e `CANCELLED` de evento e atividade, publicação idempotente e 409 ao publicar atividade de evento não publicado, com referência a `contracts/http/core.openapi.yaml`.
  - §5.2: ids fixos dos usuários de seed.
  - RI01: referência ao contrato.
  - §15 (matriz): linha RI01 → contrato e S12.
  - Usar os mesmos nomes de estados e campos do contrato.
- [X] T056 [P] Atualizar `docs/ADR.md`:
  - ADR-008: contratos HTTP em `contracts/http/` como OpenAPI 3.1 com erros RFC 9457, validados nos testes do produtor (S1) e do consumidor (UI).
  - ADR-004: o cliente `eventhub-web` aceita também `http://localhost:3000/*` (redirect) e `http://localhost:3000` (web origin), **somente para desenvolvimento** com `next dev`; o realm é local e não há realm de produção. Os usuários de seed têm `id` fixo para o seed de organização do Núcleo (R7, R10).
  - ADR-010: exportação estática, sem servidor Node, MSW só em desenvolvimento.
  - ADR-012: Node.js 24 LTS.
- [X] T057 [P] Conferir `docs/Arquitetura-Diagrama-C4-N2.mmd` (contêiner `frontend` e seta Nginx → Frontend) e ajustar o rótulo se necessário, mantendo os nomes idênticos a PRD e ADR.
- [X] T058 [P] Atualizar o `README.md`: remover a nota de que `/` responde 502; adicionar "Frontend" à tabela de endereços; incluir os comandos de desenvolvimento (`cd frontend && npm ci && npm run dev`) e de testes (`npm test`, `npm run test:e2e:mocked`, `npm run test:e2e:integrated`), e o aviso de recriar o Keycloak com `down -v` por causa das mudanças no realm (RQ08).
- [X] T059 [P] Atualizar `CLAUDE.md`: o estado do repositório agora tem `frontend/` e `contracts/http/`, os comandos de teste do frontend e o fato de que o Compose inclui o `frontend`.
- [X] T060 Verificação de segurança (SC-006, FR-023): `grep` em `frontend/out/` e `frontend/src/` para garantir que não há segredo nem senha. A `SEED_USER_PASSWORD` só pode vir do ambiente nos testes. Confirmar que não há `console.log` de token ou de perfil.
- [X] T061 Verificação de responsividade e acessibilidade: telas utilizáveis em 360 px; navegação por teclado no formulário e no `AlertDialog`; rótulos acessíveis conforme contracts/ui-routes.md §3.
- [ ] T062 Rodar quickstart A e B do zero (`docker compose down -v`) e registrar a evidência (saída do `npm test`, do `npm run test:e2e:mocked` e do `check:no-mock`) na descrição do PR, declarando os requisitos atendidos (RI01, RF01, RF02, RF03, RN07; T33 pendente ou aprovado).

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: sem dependências. O T009 (realm) e o T010/T011 (contêiner) podem ir em paralelo com o T001–T008.
- **Foundational (Phase 2)**: depende do Setup e bloqueia todas as histórias.
- **US1 (Phase 3)**: depende da Fundação.
- **US2 (Phase 4)**: depende da US1 (usa `RequireAuth` e `Header`).
- **US3 (Phase 5)**: depende da US2 (rotas sob `RequireRole`).
- **US4 (Phase 6)**: depende da US3 (página do evento e `PublishButton`).
- **US5 (Phase 7)**: T047 e T049 podem começar logo após a Fundação (só dependem de `mocks/` e `api/`); T048 depende do T047 (validador) e de US1–US4; T052 depende de US1–US4; **T054 depende da S1 (#8)**.
- **Polish (Phase 8)**: T055–T059 podem ser feitos a qualquer momento após a revisão do contrato (T053); T060–T062 no fim.

### Within Each User Story

- Testes primeiro, vistos falhando (constituição V).
- Utilitários e componentes antes das páginas.
- Fechar cada história no seu checkpoint antes de passar à seguinte.

### Parallel Opportunities

- Setup: T003–T007 em paralelo; T009 e T010 em paralelo com eles.
- Fundação: T012 e T013 em paralelo; depois T015, T018 e T019 em paralelo com T014, T016 e T017.
- Em cada história, todos os testes `[P]` em paralelo.
- T047 (contrato) e T049 (`check:no-mock`) em paralelo com as histórias 1–4.
- Documentação T055–T059 em paralelo entre si.

---

## Parallel Example: User Story 3

```bash
# Testes primeiro, juntos:
Task: "Teste organizer-home em frontend/tests/unit/organizer-home.test.tsx"
Task: "Teste event-form em frontend/tests/unit/event-form.test.tsx"
Task: "Teste publish-button em frontend/tests/unit/publish-button.test.tsx"

# Depois, componentes independentes:
Task: "EventForm em frontend/src/components/EventForm.tsx"
Task: "PublishButton em frontend/src/components/PublishButton.tsx"
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Setup + Fundação.
2. US1: login e logout reais atrás do Nginx. Isso já valida cedo o fluxo OIDC com PKCE (objetivo explícito da S12 no PRD §12.1).
3. Validar com o quickstart B e demonstrar.

### Incremental Delivery

1. US1 → US2 (acesso por papel) → US3 (evento) → US4 (atividade), todas contra o dublê.
2. US5 em paralelo: contrato testado e `check:no-mock` desde cedo; revisão do contrato com a S1 (T053) **o quanto antes**, porque destrava a S1.
3. PR para `develop` com o T33 `mocked` verde e o `integrated` pendente, ou verde se a S1 já estiver integrada.
4. Integração (T054) assim que a S1 entrar em `develop`.

---

## Notes

- `[P]` = arquivos diferentes, sem dependência pendente.
- Os commits seguem os prefixos convencionais (`feat:`, `test:`, `docs:`, `chore:`).
- Mudança no contrato exige revisão com a S1 e atualização do PRD e do ADR no mesmo PR.
- O dublê é evidência de desenvolvimento; o aceite do T33 é sempre contra o stack real.

## Notas de implementação (desvios do plano)

- **Datas:** `DateField` (segmentos de data e hora, granularidade de minuto) no lugar de `DatePicker`. Atende ao FR-015 e é navegável por teclado, sem o popover de calendário.
- **Toast:** não foi necessário; erros e confirmações aparecem junto ao campo ou ao botão.
- **Dublê fora do build:** a condição em tempo de compilação não bastou (o Turbopack ainda gerava o chunk do import dinâmico). No build, `@mocks/browser` é trocado por um stub via `turbopack.resolveAlias` (`next.config.ts`). O `check:no-mock` pegou o vazamento e agora passa.
- **Fora do escopo da S12, mas necessário para subir o Compose no Windows:** `.gitattributes` com `*.sh text eol=lf`. Com `core.autocrlf=true`, o `01-databases.sh` saía com CRLF e o Postgres falhava.
- **Lockfile:** `package-lock.json` regenerado em `node:24-alpine`, para conter as dependências opcionais de Linux (`@emnapi/*`) usadas por `npm ci` na imagem. O `npm ci` também passa no Windows.
