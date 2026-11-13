# Research: Interface web A — login, logout e área do organizador (S12)

Decisões da Fase 0. Cada item resolve uma incógnita do Technical Context do [plan.md](plan.md).

## R1. Versão do Node e gerenciador de pacotes

- **Decisão:** Node.js 24 LTS (imagem `node:24-alpine` no build) e npm com `package-lock.json`.
- **Justificativa:** o ADR-012 fixa o Next.js 16.x e delega a versão do Node a esta spec. Em outubro de 2026, a 24 é a LTS ativa mais madura suportada pelo Next.js 16; a 26 acaba de entrar em LTS. O npm já vem com o Node, e a constituição pede simplicidade.
- **Alternativas:** Node 26 (LTS muito recente; pouco ganho); pnpm (mais rápido, mas é mais uma ferramenta para a equipe instalar).

## R2. Next.js somente cliente: exportação estática

- **Decisão:** `output: 'export'` no `next.config`. O build gera HTML, CSS e JS estáticos, servidos por um Nginx dentro do contêiner `frontend` na porta 3000. Usa o App Router com todas as páginas marcadas `'use client'`.
- **Justificativa:** o ADR-010 proíbe NextAuth, BFF e Route Handlers que guardem segredo. Com a exportação estática não existe servidor Node em produção, então essas peças ficam impossíveis por construção, não só por disciplina. A imagem fica pequena e sem processo Node em execução.
- **Consequência:** rotas dinâmicas (`/events/[id]`) exigem `generateStaticParams`, que não serve para dados criados em tempo de execução. Por isso os identificadores vão na query string (`/organizer/event?id=…`); ver [contracts/ui-routes.md](contracts/ui-routes.md). O Nginx do contêiner faz fallback para `index.html` e resolve `/rota` para `/rota.html`.
- **Alternativas:** `next start` (servidor Node que ninguém usa, além de deixar a porta aberta para Route Handlers); SPA com Vite (descartada pelo ADR-010).

## R3. Biblioteca OIDC no navegador

- **Decisão:** `oidc-client-ts` com `react-oidc-context`.
- **Justificativa:** biblioteca certificada pela OpenID Foundation para clientes públicos no navegador. Implementa Authorization Code + PKCE (S256), renovação automática por refresh token, `signoutRedirect` com `id_token_hint` (o logout termina a sessão no Keycloak, FR-002) e a volta à página de destino via `state` (FR-005, cenário 1.3). O `react-oidc-context` é um invólucro fino com `AuthProvider` e `useAuth`.
- **Armazenamento do token:** `sessionStorage` (padrão da biblioteca). Um recarregamento da aba não pede login de novo e o token não sobrevive ao fechamento da aba. Não há cookie nem servidor, de acordo com o ADR-010.
- **Configuração sem segredo nem build por ambiente:** `authority = ${window.location.origin}/auth/realms/eventhub` e `client_id = eventhub-web`. Atrás do Nginx a origem é a mesma da aplicação, então a imagem não precisa de variável de build. Em desenvolvimento (R7) a autoridade vem de `NEXT_PUBLIC_OIDC_AUTHORITY`.
- **Alternativas:** `keycloak-js` (preso a um fornecedor); implementar PKCE à mão (risco de segurança sem ganho); NextAuth (proibido pelo ADR-010).

## R4. Papéis na interface

- **Decisão:** ler `realm_access.roles` do **access token** decodificado (sem validar a assinatura, que é trabalho do backend) e liberar a área do organizador quando houver `ORGANIZER`. As telas tratam 401 (renovar a sessão ou ir ao login) e 403 (acesso negado) em qualquer resposta.
- **Justificativa:** é o mesmo claim que o Gateway e os serviços usam (ADR-004). A verificação na interface só evita oferecer o que será recusado (FR-006, FR-007).
- **Alternativa:** chamar uma rota `/api/me` para obter papéis. Seria um endpoint só para a UI, contra o FR-019.

## R5. Contrato HTTP do Núcleo

- **Decisão:** OpenAPI 3.1 em `contracts/http/core.openapi.yaml`, ao lado de `contracts/events/` (ADR-008). Os erros seguem o RFC 9457 (Problem Details, `application/problem+json`), com a extensão `errors: [{ field, message }]` para validação por campo. O Spring Boot 4 tem suporte nativo a `ProblemDetail`, o que facilita a S1.
- **Rotas propostas** (detalhe no arquivo):
  - `GET /api/me/organizations`: organizações do usuário autenticado (via `organization_member`).
  - `GET /api/organizations/{organizationId}/events` e `POST /api/organizations/{organizationId}/events`: a autorização pela organização fica explícita no caminho (RN07).
  - `GET /api/events/{eventId}`, `POST /api/events/{eventId}/publish`.
  - `GET /api/events/{eventId}/activities`, `POST /api/events/{eventId}/activities`.
  - `GET /api/activities/{activityId}`, `POST /api/activities/{activityId}/publish`.
- **Roteamento no Gateway:** `/api/me/**`, `/api/organizations/**` e `/api/events/**` vão para o Núcleo. `/api/activities/{id}/publish` também, coerente com o ADR-004 (só `/availability` é de Inscrições). Nenhuma rota nova precisa de exceção no Gateway.
- **Nomes de campos:** os mesmos do catálogo do PRD §9 (`startsAt`, `endsAt`, `capacity`, `price`, `registrationOpensAt`, `registrationClosesAt`, `waitlistEnabled`, `organizationId`, `eventId`, `activityId`), para que a S1 não tenha dois vocabulários.
- **Preço:** string decimal com duas casas (`"0.00"`, `"25.50"`, padrão `^\d{1,7}\.\d{2}$`), para não haver erro de ponto flutuante e manter o nome `price` do catálogo. A interface aceita vírgula na digitação e envia com ponto.
- **Datas:** RFC 3339 com fuso explícito (`date-time`).
- **Estados:** `DRAFT`, `PUBLISHED` e `CANCELLED` (o último reservado ao RF02 e RF03, sem tela nesta spec).
- **Publicar:** é idempotente. Publicar algo já publicado responde 200 com o recurso, o que cobre o caso de borda "publicado em outra aba". Publicar uma atividade de evento não publicado responde 409 com `type` próprio. Publicar algo `CANCELLED` responde 409.
- **Alternativas:** um `PATCH` com `status` (mistura edição e transição, e a máquina de estados fica implícita); erros em formato próprio (a S1 teria de escrevê-lo do zero).

## R6. Dublê do Núcleo

- **Decisão:** MSW 2.x com os mesmos handlers em dois modos: no navegador (service worker, em `npm run dev` com `NEXT_PUBLIC_API_MOCKING=enabled`) e no Node (testes de componente com Vitest). Os handlers guardam estado em memória e reproduzem as regras de validação e de autorização do contrato, com seed fixo (uma organização para o organizador de seed).
- **Fidelidade ao contrato:** um teste de contrato valida cada resposta de exemplo dos handlers contra os schemas do OpenAPI com Ajv (JSON Schema 2020-12, compatível com OpenAPI 3.1). O mesmo validador é usado no teste de ponta a ponta integrado para checar as respostas reais do Núcleo (SC-004).
- **Garantia de que o dublê não vai para o ambiente integrado (FR-020):** o código do MSW só é importado dinamicamente quando `process.env.NEXT_PUBLIC_API_MOCKING === 'enabled'`, que o Dockerfile não define. O `mockServiceWorker.js` não é copiado para `public/` no build da imagem. Um teste no CI verifica que o `out/` não contém `mockServiceWorker.js`.
- **Alternativas:** Prism (dublê gerado direto do OpenAPI, mas sem estado: não dá para criar e depois listar); json-server (sem validação de contrato); WireMock (mais um contêiner Java só para a UI).

## R7. Desenvolvimento local com login real

- **Decisão:** em desenvolvimento, `next dev` roda no host em `http://localhost:3000`, com `NEXT_PUBLIC_OIDC_AUTHORITY=http://localhost:8080/auth/realms/eventhub` e o MSW ligado. O realm ganha `http://localhost:3000/*` em `redirectUris` e `http://localhost:3000` em `webOrigins` do cliente `eventhub-web`.
- **Justificativa:** permite desenvolver as histórias 1 e 2 com o Keycloak real e as histórias 3 e 4 com o dublê, sem o Núcleo. O Keycloak já emite o `iss` com a URL pública (`localhost:8080/auth`), igual ao que o `oidc-client-ts` recebe na descoberta.
- **Risco aceito:** um redirect a mais no realm local. O realm é só de desenvolvimento e o endereço é `localhost`.
- **Alternativa:** rodar `next dev` em contêiner atrás do Nginx com bind mount. O hot reload é lento no Docker Desktop do Windows.

## R8. Componentes e formulários (HeroUI v3)

- **Decisão:** HeroUI v3 (`@heroui/react` e `@heroui/styles`, série 3.2.x), sobre Tailwind CSS v4 e React Aria. Componentes usados: `Form`, `TextField`, `NumberField`, `DatePicker` (granularidade de minuto), `Switch`, `FieldError`, `Label`, `Button`, `AlertDialog` (confirmar a publicação), `Table`, `Alert`, `Toast` e `Spinner`. Consultar `https://heroui.com/react/llms-components.txt` na implementação; não usar APIs da v2.
- **Erros do servidor por campo (FR-016):** o `Form` do HeroUI v3 se apoia no `Form` do React Aria, que aceita `validationErrors` (mapa campo → mensagem). O `errors[]` do Problem Details vira esse mapa. As checagens do FR-015 usam `isRequired`, `minValue` e `validate` dos campos. Não há biblioteca de formulário nem de schema a mais.
- **Datas:** `@internationalized/date` (já dependência do React Aria) para converter entre o fuso do navegador e RFC 3339.
- **Busca de dados:** um `apiFetch` próprio de cerca de 40 linhas, que injeta o `Authorization`, trata o 401 (uma tentativa de renovação silenciosa) e converte Problem Details em erro tipado, mais estados de carregando, erro e tentar de novo em cada tela. Sem TanStack Query: são seis chamadas e nenhum cache compartilhado.
- **Alternativas:** React Hook Form + Zod (duplicaria a validação que o React Aria já faz); TanStack Query (cache e invalidação desnecessários neste volume).

## R9. Testes

- **Decisão:**
  - **Vitest + Testing Library + MSW (Node):** formulários (validação local, mapeamento dos erros do servidor), guarda de papel e `apiFetch` (401, 403, Problem Details).
  - **Teste de contrato (Vitest + Ajv):** exemplos e respostas do dublê contra `contracts/http/core.openapi.yaml`.
  - **Playwright, projeto `mocked`:** `next dev` com MSW e Keycloak real. Roda o roteiro do T33 durante o desenvolvimento. Evidência de desenvolvimento, **não** de aceite.
  - **Playwright, projeto `integrated` (T33, aceite):** `http://localhost:8080` com o stack completo e sem dublê, usando os usuários de seed. Também valida as respostas de `/api/` contra o contrato. Fica bloqueado até a S1 entregar o Gateway e o Núcleo.
- **Test-first (constituição V):** os testes de componente e de contrato são escritos antes das telas e vistos falhando. O T33 integrado é escrito na S12 e falha (502 em `/api/`) até a S1 existir; esse é o "vermelho" esperado.
- **Alternativas:** Cypress (mais pesado e menos adequado a múltiplas origens no fluxo OIDC); só testes com mocks (proibido como aceite pela constituição V).

## R10. Seed da organização e `sub` estável (ponto de integração com a S1)

- **Problema:** os usuários de seed do realm não têm `id` fixo, então o `sub` muda a cada import. O seed do Núcleo (S1) não teria como vincular o organizador de seed a uma organização, e o T33 integrado não teria organização para criar eventos.
- **Decisão:** fixar o `id` (UUID) dos três usuários de seed em `infra/keycloak/eventhub-realm.json`. A S1 usa o `id` do organizador no seed de `organization` e `organization_member` (migração Flyway de desenvolvimento ou script de seed). O dublê usa os mesmos UUIDs.
- **Valores:**
  - `participant@eventhub.local`: `00000000-0000-4000-8000-000000000001`
  - `organizer@eventhub.local`: `00000000-0000-4000-8000-000000000002`
  - `admin@eventhub.local`: `00000000-0000-4000-8000-000000000003`
  - Organização de seed: `10000000-0000-4000-8000-000000000001`, "Organização Demo"
- **Alternativa:** um endpoint de ADMIN para vincular membros, chamado pelo teste. É escopo de RF01/RF02 da S1, e o teste ficaria dependente de mais uma operação.

## R11. Documentação a atualizar no mesmo PR (constituição, PRD §15)

- **PRD:** RF02 e RF03 passam a citar as rotas e os estados `DRAFT`, `PUBLISHED` e `CANCELLED` de evento e atividade (nova subseção em §8 ou §9). §5.2 ganha os `id` fixos dos usuários de seed. A matriz (§15) e o RI01 recebem a referência ao contrato `contracts/http/`.
- **ADR-008** (ou ADR-010): registrar que os contratos HTTP ficam em `contracts/http/` como OpenAPI 3.1, com erros RFC 9457. **ADR-012:** fixar o Node 24 LTS.
- **Diagrama:** sem mudança de contêineres (o `frontend` já existe nele). Conferir só o rótulo da seta Nginx → Frontend.
- **README:** como subir o frontend e rodar os testes (RQ08).
