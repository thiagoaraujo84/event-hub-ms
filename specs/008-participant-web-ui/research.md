# Research: Interface web B — jornada do participante (S13)

Decisões da Fase 0. Cada item resolve uma incógnita do Technical Context do [plan.md](plan.md). As decisões da S12 (exportação estática, `oidc-client-ts`, papéis lidos do access token, HeroUI v3, Nginx no contêiner) valem sem mudança: ver [`specs/001-organizer-web-ui/research.md`](../001-organizer-web-ui/research.md).

## R1. Contratos usados e tipos gerados

- **Decisão:** a UI passa a consumir dois contratos, `contracts/http/core.openapi.yaml` (já usado) e `contracts/http/registrations.openapi.yaml` (S2/S3/S4, sem mudança). O `openapi-typescript` gera `src/api/registrations.schema.d.ts` ao lado de `core.schema.d.ts`; `npm run gen:types` e `npm run check:types` passam a tratar os dois arquivos.
- **Justificativa:** mantém o mesmo mecanismo da S12, em que só compila chamada que existe no contrato (SC-004 / FR-020). Nenhuma operação nova é necessária: as cinco operações abaixo bastam.

| Operação | Contrato | Uso |
|---|---|---|
| `GET /api/events` | Núcleo | programação |
| `GET /api/activities?eventId=` | Núcleo | atividades de um evento; sem filtro, todas (para compor "Minhas inscrições") |
| `GET /api/activities/{activityId}/availability` | Inscrições | vagas e janela |
| `POST /api/registrations` (com `Idempotency-Key`) | Inscrições | inscrever-se e entrar na fila |
| `GET /api/registrations` | Inscrições | estado da pessoa por atividade e "Minhas inscrições" |

- **Alternativas:** um endpoint agregado no backend ("atividades com disponibilidade e minha inscrição"). Rejeitado: exigiria HTTP entre serviços ou uma projeção nova, contra o ADR-003 e o RF04, que manda o cliente compor as respostas.

## R2. Cliente HTTP: query string e cabeçalho de idempotência

- **Decisão:** generalizar o `apiFetch` da S12 para (a) aceitar caminhos dos dois contratos (`keyof CorePaths | keyof RegistrationsPaths`), (b) aceitar `query` (para `eventId`) e (c) aceitar `headers` restritos a `Idempotency-Key`. Um módulo `src/api/registrations.ts` espelha o `core.ts`, com `REGISTRATIONS_ROUTES` conferido pelo teste de contrato. O `useApi` passa a devolver `{ core, registrations }` sobre o mesmo `fetcher` (mesma renovação de sessão e mesmo redirecionamento ao login em 401).
- **Justificativa:** reaproveita a renovação silenciosa e o tratamento 401/403/404 já testados; o cliente continua sem enviar cabeçalhos de identidade (FR-004 da S12).
- **Alternativa:** um segundo cliente independente para Inscrições. Rejeitado por duplicar a lógica de sessão.

## R3. Chave de idempotência por intenção

- **Decisão:** a chave é um `crypto.randomUUID()` gerado quando a pessoa abre a confirmação de inscrição de uma atividade. Fica no estado do componente e é reutilizada em toda nova tentativa do mesmo pedido (erro de rede, 5xx, clique repetido). Ela é descartada no sucesso ou em recusa definitiva (409, 422, 404), e a próxima intenção gera outra chave. O botão fica desabilitado enquanto o pedido está em andamento.
- **Justificativa:** o contrato de Inscrições devolve 201 com a mesma inscrição para mesma chave e mesma atividade, então reenviar é seguro (FR-009, SC-003). Recarregar a página perde a chave, mas a nova tentativa recebe 409 `already-registered`, e a UI mostra o estado existente (FR-011), sem criar uma segunda inscrição.
- **Alternativa:** guardar a chave em `sessionStorage` por atividade. Rejeitado: sem ganho de correção (a unicidade é garantida pelo índice parcial, ADR-007) e com estado a mais no cliente (ADR-010, FR-017 da S12).

## R4. Decisão de qual ação mostrar

- **Decisão:** uma função pura `participationView(activity, availability, myRegistration, isParticipant, now)` devolve uma de: `register`, `waitlist`, `registered` (com o estado), `paid` (sem ação, FR-012), `full`, `notOpen` (com a data), `closed`, `ended`, `pending` (disponibilidade em atualização), `none` (sem o papel `PARTICIPANT`). A janela usada é a da disponibilidade (a réplica de Inscrições, que é quem decide). A função é testada isoladamente em todos os ramos.
- **Ordem:** `ended` (término no passado) → `registered` (há inscrição ativa) → `paid` → sem disponibilidade: `pending` → `notOpen` / `closed` → vagas (`capacity − reserved > 0`): `register`; sem vagas: `waitlist` se `waitlistEnabled`, senão `full`. Sem o papel `PARTICIPANT` a informação de situação (lotada, encerrada etc.) aparece igual, mas a ação é suprimida.
- **Justificativa:** concentra num único ponto a orientação ao usuário; a decisão final continua em Inscrições (FR-023), e toda recusa do backend é exibida.

## R5. Disponibilidade em atualização e falhas parciais

- **Decisão:** a disponibilidade é buscada por atividade, em paralelo, depois da lista de atividades. 404 em `availability` vira o estado `pending` ("Disponibilidade em atualização", com o botão "Recarregar"); outros erros viram "Disponibilidade indisponível no momento", com "Tentar de novo" na própria atividade. A lista de atividades e o evento continuam visíveis (Edge Cases da spec).
- **Justificativa:** o contrato de Inscrições declara até 30 s de atraso da réplica e 404 para atividade ainda não replicada (FR-005). Isolar a falha por atividade evita que um erro pontual esconda a programação.
- **Alternativa:** polling automático até a disponibilidade aparecer. Adiado: a atualização automática por consulta é escopo da S14 (FR-017).

## R6. Rotas e navegação

- **Decisão:** três rotas novas e uma alterada, com ids na query string (exportação estática, R2 da S12):
  - `/`: sem sessão, boas-vindas e "Entrar" (como hoje); com sessão, a programação (eventos publicados, futuros e em andamento, mais a seção recolhida "Encerradas").
  - `/event?id=`: evento com suas atividades, disponibilidade, estado da pessoa e ações. Protegida por `RequireAuth`.
  - `/registrations`: "Minhas inscrições". Protegida por `RequireAuth` e por `RequireRole("PARTICIPANT")`.
  - O cabeçalho ganha o atalho "Minhas inscrições" só com o papel `PARTICIPANT`.
- **Justificativa:** decisão 3 da clarificação. `/event` é distinto de `/organizer/event`, que mostra rascunhos e ações de organizador.
- **Pessoa só com `ORGANIZER` ou `ADMIN`:** vê a programação sem ações e não vê "Minhas inscrições" (FR-007, FR-014).

## R7. "Encerradas"

- **Decisão:** um evento ou uma atividade com `endsAt < agora` (relógio do navegador) vai para a seção "Encerradas", que usa o `Accordion` do HeroUI v3 recolhido por padrão. A separação é só de exibição (FR-001a).
- **Alternativa:** filtrar no backend. Rejeitado: exigiria mudar o contrato do Núcleo sem necessidade.

## R8. Composição de "Minhas inscrições"

- **Decisão:** três chamadas em paralelo: `GET /api/registrations`, `GET /api/activities` (todas as publicadas) e `GET /api/events`. A junção é feita em memória, por `activityId` e `eventId`. Uma inscrição cuja atividade não aparece mais (cancelada ou despublicada) é exibida com "Atividade não disponível" e o estado (FR-016).
- **Justificativa:** o volume do protótipo é pequeno (dezenas de atividades), e o contrato não tem paginação. Não há leitura de `GET /api/activities/{id}` por inscrição, o que evitaria N chamadas e também 404 para atividades canceladas.
- **Rótulos dos estados** (FR-015; contrato dos testes, ver [contracts/ui-routes.md](contracts/ui-routes.md)): `CONFIRMED` "Confirmada", `WAITLISTED` "Na lista de espera", `PENDING_PAYMENT` "Aguardando pagamento", `PAYMENT_REJECTED` "Pagamento recusado", `EXPIRED` "Expirada", `CANCELLED` "Cancelada".

## R9. Mapeamento das recusas

- **Decisão:** pelo `type` do Problem (sufixo após `/problems/`):

| Status / type | Mensagem | Depois |
|---|---|---|
| 409 `activity-full` | "Esta atividade lotou." | recarrega a disponibilidade |
| 409 `already-registered` | "Você já tem inscrição nesta atividade." | recarrega as inscrições da pessoa |
| 422 `registration-not-open` | "As inscrições ainda não abriram." | recarrega a disponibilidade |
| 422 `registration-closed` | "As inscrições foram encerradas." | recarrega a disponibilidade |
| 404 | "Esta atividade não está mais disponível." | recarrega o evento |
| 403 | página/aviso "Acesso negado" (padrão da S12) | — |
| 401 | renovação silenciosa ou login (padrão da S12) | — |
| rede / 5xx | "Não foi possível concluir. Tente de novo." | mantém a mesma chave (R3) |

- **Justificativa:** FR-011 e SC-005. `idempotency-key-reuse` (422) não ocorre com a regra de R3; se ocorrer, vira a mensagem genérica e uma nova chave.

## R10. Segundo participante de seed

- **Decisão:** `participant2@eventhub.local`, `id` `00000000-0000-4000-8000-000000000005`, papel `PARTICIPANT`, com nome e atributos obrigatórios de perfil fictícios (CPF válido de teste, endereço fictício), senha `${SEED_USER_PASSWORD}`. Entra em `infra/keycloak/eventhub-realm.json`, no PRD §5.2 e nos `USERS` do suporte E2E.
- **Consequência operacional:** o realm só é importado na criação do banco; quem já tem o Compose no ar precisa de `docker compose down -v` (CLAUDE.md). O quickstart registra isso.
- **Alternativas:** criar o usuário pela Admin API no teste, como fazem os smokes (rejeitado na clarificação: exigiria credencial de administrador no E2E).

## R11. Preparação de dados do T34

- **Decisão:** o teste cria os dados pela API, de dentro do navegador autenticado como organizador (`page.evaluate` com `fetch('/api/...')` e o access token da sessão OIDC em `sessionStorage`). Ele cria um evento publicado com quatro atividades publicadas, todas com `registrationOpensAt` no passado:

| Atividade | Preço | Capacidade | Lista de espera | Uso |
|---|---|---|---|---|
| A "Gratuita" | 0.00 | 5 | não | `participant@` inscreve-se pela UI → "Confirmada" |
| B "Lotada" | 0.00 | 1 | não | `participant2@` ocupa a vaga pela UI; `participant@` vê "Lotada" |
| C "Com fila" | 0.00 | 1 | sim | `participant2@` ocupa; `participant@` entra na fila → "Na lista de espera" (US3) |
| D "Paga" | 25.00 | 5 | não | aparece com preço, sem ação (FR-012) |

  Antes das telas, o teste espera a disponibilidade das quatro ficar 200 (até 30 s, R5). Depois verifica o isolamento: cada participante vê só as próprias inscrições (SC-006).
- **Justificativa:** criar pela UI do organizador já está coberto pelo T33. Pela API o teste é mais rápido e determinístico, e prova o RI01 ("exercitável pela API"). Não precisa de credencial administrativa nem de cliente com *direct grant*.
- **Contrato no E2E integrado:** como no T33, toda resposta `/api/*` é validada contra o contrato do serviço que a serve. O roteamento segue o Gateway: `/registrations/**` e `/activities/*/availability` vão para Inscrições, o resto para o Núcleo.

## R12. Dublê para desenvolvimento e testes de componente

- **Decisão:** estender o dublê MSW com handlers de Inscrições (disponibilidade derivada das atividades do dublê, inscrição com idempotência, fila e recusas) e validá-los contra `registrations.openapi.yaml` no teste de contrato, como já é feito com o Núcleo. O `check:no-mock` continua garantindo que o MSW não entra no build. O T34 roda só no projeto `integrated`: no `mocked` ele é ignorado (`test.skip`), porque o dublê não é aceite (FR-021, FR-022).
- **Justificativa:** os testes de componente (Vitest + MSW node) precisam das respostas de Inscrições, e o `next dev` com dublê continua útil para desenvolver sem o stack.
