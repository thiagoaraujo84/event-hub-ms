# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Estado do repositório

A S1 a S5 estão implementadas: `gateway/` (Spring Cloud Gateway WebMVC), `core/` (Núcleo), `registrations/` (Inscrições, com cancelamento, lista de espera, inscrição paga e expiração), `payments/` (Pagamentos: cobrança no Asaas, webhook, cancelamento da cobrança, recusa, vencimento, falha e aprovação tardia), `common/` (outbox, web/JWT e consumo com retry, compartilhados pelos três serviços Java) e `asaas-stub/` (stub do Asaas para os testes e o Compose), Maven multimódulo na raiz (`pom.xml`, `./mvnw`, JDK 25 via SDKMAN: `.sdkmanrc`). A S12, a S13 e a S14 também: Frontend Web em `frontend/` (área do organizador e jornada do participante: programação, disponibilidade, inscrição gratuita e paga, prazo e link da fatura, lista de espera, cancelamento e "Minhas inscrições", com consulta periódica enquanto há inscrição pendente ou na fila). O stub do Asaas serve a página de fatura `/i/{id}`, que o T35 paga no navegador. Os demais serviços ainda são só especificação (`docs/`, `.specify/`, `.claude/skills/speckit-*`).

Comandos: `./mvnw verify` (testes de integração com Testcontainers: PostgreSQL, RabbitMQ e Keycloak reais; os `*IT` rodam junto com os `*Test`), `scripts/s1-smoke.sh` a `scripts/s5-smoke.sh` (roteiros dos quickstarts contra o Compose no ar; o da S4 roda também os da S2 e da S3, e o da S5 roda antes o da S4) e `scripts/check-secrets.sh` (gitleaks + logs). O `./mvnw verify` sobe PostgreSQL, RabbitMQ e Keycloak em contêiner: derrube o Compose antes (`docker compose down`), senão a memória do Docker pode não bastar. Filas de inspeção da outbox: `specs/003-free-registration-atomic/quickstart.md`, passo 2 (só servem para ler as mensagens).

Frontend (em `frontend/`, Node 24): `npm test` (Vitest: unitários, componentes e contrato), `npm run lint`, `npm run check:types` (tipos gerados = contratos do Núcleo e de Inscrições; regenere com `npm run gen:types`), `npm run build && npm run check:no-mock`, `npm run test:e2e:mocked` e `npm run test:e2e:integrated` (Playwright; o integrado é o aceite do T33 ao T35 e precisa do stack real, com `ASAAS_BASE_URL` no stub). O dublê MSW do Núcleo só roda em `next dev`; nunca vale como aceite.

Infraestrutura local: `cp .env.example .env && docker compose up -d --build --wait`; `docker compose down -v` apaga os dados. O Compose tem PostgreSQL, RabbitMQ (com o `rabbitmq-init` de uma execução), Keycloak, Núcleo, Inscrições, Pagamentos, o stub do Asaas, Gateway, Frontend (Nginx servindo a exportação estática) e Nginx de entrada. O `.env.example` aponta `ASAAS_*` para o stub; a demonstração com o Sandbox troca as três variáveis (PRD §16.3). O realm do Keycloak (`infra/keycloak/eventhub-realm.json`) é importado só na criação do banco; para reimportar após editar, use `down -v`. Os placeholders `${...}` do realm vêm do ambiente do contêiner do Keycloak. Bancos: `infra/postgres/init/01-databases.sh` roda apenas com o volume vazio.

## Fonte de verdade

Segundo incremento S6 em `feature/007-waitlist-cancellation-notifications`, sobre
o código do PR #27. Consome também `registration.created.v1` (aviso somente em
WAITLISTED) e `registration.cancelled.v1`. Criações nos demais estados válidos
recebem ACK sem entrega. Avisos históricos são independentes por messageId,
inclusive fora de ordem. Spec e evidências em `specs/007-waitlist-cancellation-notifications/`.
Aceite Java–Python dos três avisos: `python scripts/s6-contract-check.py --notices`
no ambiente Python de notifications, com stack Compose atualizada.

Primeira entrega da S6 (spec 006): `notifications/` (Python 3.13, FastAPI, aio-pika,
SQLAlchemy/Alembic). Seu escopo inicial consumia apenas `registration.confirmed.v1`, com entrega simulada,
tentativas e deduplicação no banco próprio; `/health` é interno. Comandos em `notifications/`:
`uv sync --frozen`, `uv run --frozen pytest`, `uv run --frozen ruff check .`,
`uv run --frozen pytest --integration` (Docker obrigatório). Smoke Java–Python e recuperação
T09/T10/T24 executados; consulte `specs/006-registration-notifications/quickstart.md` para
evidências e limites da primeira entrega. Não declarar RF08 completo. Aceite de recuperação na raiz:
`uv run --project notifications --frozen python scripts/s6-recovery-check.py`.

Leia nesta ordem antes de qualquer mudança:

1. `.specify/memory/constitution.md` — regras permanentes (propriedade de dados, idempotência, invariantes de consistência, test-first, Gitflow). Prevalece sobre as demais práticas.
2. `docs/PRD.md` — requisitos (RF, RI, RN, RQ), máquinas de estado, catálogo de eventos, cenários de teste T01–T35, plano de specs (§12.1) e matriz de rastreabilidade (com a coluna "Spec").
3. `docs/ADR.md` — ADR-001 a ADR-012.
4. `docs/Arquitetura-Diagrama-C4-N2.mmd` — diagrama de contêineres; DEVE refletir PRD e ADR.

`docs/Trabalho_2_EventHub_Microsservicos.docx` é o enunciado original (origem dos requisitos; não editar).

Mudar um comportamento exige atualizar, no mesmo PR, PRD + ADR + diagrama + matriz de rastreabilidade (PRD §15). Nomes de serviços, eventos e estados DEVEM ser idênticos nos três arquivos.

## Arquitetura (visão geral)

Seis microsserviços por capacidade de negócio: Núcleo, Inscrições, Pagamentos (Java/Spring Boot); Notificações, Certificados, Relatórios (Python/FastAPI). Mais Next.js, Keycloak, Nginx → Spring Cloud Gateway, RabbitMQ e PostgreSQL (um banco por serviço).

Versões e bibliotecas (ADR-012): Java 25, Spring Boot 4.1 e Spring Cloud 2025.1, com Maven Wrapper, `JdbcClient` (sem JPA) e Flyway; Python 3.13 com uv, FastAPI, SQLAlchemy 2 + Alembic e `aio-pika` (sem FastStream). Spring MVC com virtual threads, inclusive no Gateway (variante WebMVC).

Frontend: componentes com HeroUI v3 (React, sobre Tailwind CSS v4 e React Aria). Consulte a documentação em https://heroui.com/react/llms.txt (índice); para detalhes de componentes, https://heroui.com/react/llms-components.txt, e para padrões, https://heroui.com/react/llms-patterns.txt. Não use APIs da v2.

Pontos que só aparecem lendo vários documentos:

- **Migrações são roll-forward** (constituição, Restrições Técnicas): migração aplicada é imutável e a correção é uma nova migração, sem undo. Para ver o que foi aplicado: `flyway_schema_history` (Java) ou `alembic_version` (Python); comando no `quickstart.md`, passo 1.
- **Serviços não se chamam por HTTP.** HTTP é só cliente → Nginx → Gateway → serviço. Toda integração entre serviços é por eventos RabbitMQ (envelope versionado, ADR-008). Por isso não há Circuit Breaker.
- **Saga orquestrada por Inscrições** (ADR-005): `payment.requested` → Pagamentos → `payment.approved/rejected` → Inscrições. Inscrições é dona do estado final; Pagamentos é dono da cobrança e do vínculo com o Asaas. Outbox em Núcleo, Inscrições e Pagamentos, com publisher confirms (ADR-006).
- **Fila e vagas se decidem com a linha da atividade bloqueada** (ADR-007, S3): toda mudança de fila ou de vagas bloqueia `activity_capacity` com `FOR NO KEY UPDATE` (nunca `FOR UPDATE`: o `INSERT` em `registration` toma `KEY SHARE` pela chave estrangeira), sempre antes das linhas de `registration`. Liberar vaga e promover o primeiro da fila (`WaitlistPromotion`) acontecem na mesma transação do cancelamento ou do consumo de `activity.updated.v1`; fila não vazia nunca coexiste com vaga livre, exceto em atividade paga a partir de `registrationClosesAt`, que não promove (S4, ADR-007).
- **Um usuário do broker por serviço** (ADR-003, FR-034 da S4): `core`, `registrations`, `payments` e `notifications`, criados com as exchanges por `infra/rabbitmq/provision.sh` (o `rabbitmq-init` no Compose e os testes de integração rodam o mesmo script). Cada serviço só publica na própria exchange e só lê as próprias filas; consumidor não declara exchange alheia, só liga a fila a ela; retry e DLQ passam pela exchange própria `<fila>.retry`, nunca pela exchange padrão. A credencial `RABBITMQ_USER` é só de administração (provisionamento e filas de inspeção); nos testes, publique e leia com `ADMIN_RABBIT`/`rabbit` da base, nunca com o `RabbitTemplate` da aplicação.
- **`registrations.core` é a fila de entrada de Inscrições**: recebe os eventos do Núcleo e também `payment.approved.v1` de `payments.events`.
- **A criação da cobrança segura o bloqueio da linha do pagamento** durante as chamadas ao Asaas (research R7 da S4): o cancelamento e o webhook da mesma inscrição esperam e veem o resultado. Webhook só aprova depois de consultar a cobrança no Asaas (estado e valor).
- **Desfechos negativos da Saga (S5):** um job em Inscrições expira `PENDING_PAYMENT` vencida (uma transação por inscrição, mesma ordem de bloqueio do cancelamento) e publica `registration.expired.v1`, que Pagamentos trata como o cancelamento. Vencimento e recusa pelo webhook consultam a cobrança no Asaas e a removem na mesma transação que grava `payment.rejected.v1`; Inscrições leva a `PAYMENT_REJECTED`. Na criação da cobrança, indisponibilidade esgotada vira `FAILED` (`PROVIDER_UNAVAILABLE`) em vez de DLQ (`ConsumerRetry.lastAttempt`), e cadastro incompleto vira `FAILED` na primeira tentativa; erro de configuração continua na DLQ. Remoção recusada de cobrança já paga deixa o pagamento `CHARGE_CREATED` (`charge_already_paid`) à espera do webhook.
- **Check-in pertence a Inscrições** (ADR-009), não ao Núcleo.
- **Réplicas locais por evento**: Inscrições replica `activity_capacity` e `organization_member`; Certificados replica presenças e horários. Ninguém lê banco alheio. A ordem de consumo não é garantida (o retry por filas TTL reordena), então réplicas e projeções aplicam um evento só se `aggregateVersion` for maior que o local; o identificador da mensagem no envelope é `messageId` (`eventId` nos payloads `event.*` é o evento acadêmico).
- **Reserva de vaga** é um `UPDATE` condicional em contador (ADR-007); `expiresAt = min(agora + TTL, limite da atividade)` e o `dueDate` da cobrança Asaas é a data de `expiresAt` (RN08). O `dueDate` do Asaas só tem precisão de dia, então Pagamentos vai a `CANCELLED` ao receber `registration.expired/cancelled` (aborta a criação da cobrança ou a remove no Asaas).
- **Dados pessoais** (nome, CPF/CNPJ, endereço, e-mail) ficam só no Keycloak. Notificações e Pagamentos os leem por `sub` com service accounts próprias e somente leitura; nunca circulam em eventos nem em logs. Por isso o realm desliga os listeners de eventos do Keycloak (`eventsListeners: []`); o `jboss-logging` padrão escreveria o e-mail de cada login falho no log.
- **Webhook do Asaas** (`/api/webhooks/asaas`) é a única rota sem JWT, autenticada pelo cabeçalho `asaas-access-token`. Testes automatizados usam um stub do Asaas; túnel público só na demonstração.

## Spec Kit

As skills `/speckit-*` estão em `.claude/skills/`; templates e scripts em `.specify/`. A constituição já está ratificada (v1.0.0). Não edite templates versionados em `.specify/templates/` ao rodar `/speckit-constitution`.

A extensão oficial `git` está instalada: o hook `before_specify` cria a branch `feature/NNN-nome` (prefixo em `.specify/extensions/git/git-config.yml`, `branch_prefix: "feature"`). Ela cria a branch a partir da branch atual, então rode `/speckit-specify` com `develop` atualizada e checada. A pasta da spec (`specs/NNN-nome`) é independente da branch e não leva o prefixo.

## Fluxo de Git

Gitflow: `main`, `develop`, `feature/*`, `chore/*`, `release/*`, `hotfix/*`. PRs vão para `develop` (exceto `release/*` e `hotfix/*`, que também vão para `main`). Commits convencionais (`docs:`, `chore:`, `feat:`, `fix:`, `test:`).
