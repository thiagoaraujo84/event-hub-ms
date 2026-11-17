# Event Hub - Grandes encontros começam aqui!

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** a S1 (Núcleo: eventos e atividades publicáveis, e Gateway), a S2 (Inscrições: inscrição gratuita com reserva atômica), a S3 (cancelamento e lista de espera), a S4 (inscrição paga: Pagamentos, cobrança no Asaas, webhook e cancelamento da cobrança) e a S12 (Frontend Web: login, logout e área do organizador) estão implementadas. A S6 tem uma primeira entrega de confirmação simulada validada; os demais avisos e serviços continuam pendentes. Os documentos abaixo são a especificação normativa do sistema.

## Documentação

| Documento | Conteúdo |
|---|---|
| [docs/PRD.md](docs/PRD.md) | Requisitos funcionais e de qualidade, regras de negócio, máquinas de estado, catálogo de eventos, testes e matriz de rastreabilidade |
| [docs/ADR.md](docs/ADR.md) | Decisões de arquitetura (ADR-001 a ADR-012) |
| [docs/Arquitetura-Diagrama-C4-N2.mmd](docs/Arquitetura-Diagrama-C4-N2.mmd) | Diagrama de contêineres (Mermaid) |
| [docs/Trabalho_2_EventHub_Microsservicos.docx](docs/Trabalho_2_EventHub_Microsservicos.docx) | Enunciado original |

Em caso de divergência entre documentos, o PRD define *o quê* o sistema faz e os ADRs definem *como* e *por quê*; o enunciado é a origem dos requisitos.

## Serviços

**S10 em implementação:** a spec de indicadores do organizador está em
[specs/009-organizer-reports/spec.md](specs/009-organizer-reports/spec.md), com plano,
modelo de projeções e tarefas. O contrato HTTP é
[contracts/http/reports.openapi.yaml](contracts/http/reports.openapi.yaml).
O serviço Python em `reports/` já possui projeções, consumidor RabbitMQ e API
com JWT e autorização por organização, validados com dependências reais.
Compose e rota do Gateway estão configurados. A imagem foi validada com banco
e broker reais. A tela de relatórios possui tipos gerados e testes locais.
O fluxo Java–Python com inscrição, fila, promoção, pagamento e interface foi
validado em stack isolada. O CI está preparado e validado localmente. Cenários
complementares e execução no GitHub seguem nas tarefas.

**Segundo incremento da S6 em desenvolvimento:** na branch
`feature/007-waitlist-cancellation-notifications`, os avisos simulados abrangem
também entrada na lista de espera (`created` com `WAITLISTED`) e cancelamento.
Escopo, política de ordenação e validação em
[specs/007-waitlist-cancellation-notifications/spec.md](specs/007-waitlist-cancellation-notifications/spec.md).
Aceite integrado dos novos avisos na raiz:
`uv run --project notifications --frozen python scripts/s6-contract-check.py --notices`.

**S6 parcial:** `notifications/` contém a primeira entrega Python, limitada a
`registration.confirmed.v1`, com canal simulado. O fluxo Java–Python, recuperação, duplicatas
e retry/DLQ foram verificados com serviços reais. Não representa conclusão integral de RF08. Plano e evidências:
[specs/006-registration-notifications/quickstart.md](specs/006-registration-notifications/quickstart.md).

| Serviço | Tecnologia |
|---|---|
| Núcleo, Inscrições, Pagamentos | Java / Spring Boot |
| Notificações, Certificados, Relatórios | Python / FastAPI |
| Frontend Web | Next.js |

Infraestrutura local: Nginx, Spring Cloud Gateway, Keycloak, RabbitMQ (um usuário por serviço, criado pelo `rabbitmq-init`) e PostgreSQL, via Docker Compose. Pagamentos fala com um stub do Asaas (`asaas-stub`) por padrão; o Sandbox real só na demonstração (PRD §16.3).

## Execução e testes

Requisito: Docker com Compose. Cerca de 4 GB livres no disco virtual do Docker.

```sh
cp .env.example .env                           # ajuste se necessário; o .env não é versionado
docker compose up -d --build --wait            # PostgreSQL, RabbitMQ (+ rabbitmq-init), Keycloak, Núcleo, Inscrições, Pagamentos, stub do Asaas, Gateway, Frontend e Nginx
scripts/s1-smoke.sh                            # roteiro do quickstart da S1 (precisa de curl e jq)
scripts/s2-smoke.sh                            # roteiro do quickstart da S2
scripts/s4-smoke.sh                            # roteiro do quickstart da S4 (inscrição paga), seguido de s2 e s3; Compose recém-criado
./mvnw verify                                  # testes (Testcontainers: PostgreSQL, RabbitMQ, Keycloak); JDK 25
scripts/check-secrets.sh                       # gitleaks no histórico e busca de segredos nos logs
docker compose down -v                         # derruba e apaga os dados locais
```

O JDK 25 pode ser instalado com o SDKMAN: `sdk env install` (lê `.sdkmanrc`). O `./mvnw` baixa o Maven sozinho.

### Notificações (`notifications/`, Python 3.13)

```sh
cd notifications
uv sync --frozen
uv run --frozen pytest                      # testes locais; integração aparece como skipped
uv run --frozen ruff check .
uv run --frozen pytest --integration        # exige Docker; dependências reais em contêineres isolados
```

A automação [Notifications CI](.github/workflows/notifications-ci.yml) executa Ruff,
verificação de formatação e a suíte Python com PostgreSQL, RabbitMQ e Keycloak de
teste em um runner Ubuntu 24.04 do GitHub. Roda em PRs com alterações no serviço,
nos contratos, no roteiro de contratos, no provisionamento do RabbitMQ ou no próprio workflow, e após pushes
relevantes em `develop` e `main`. Usa Python 3.13, uv 0.13.6 e o lockfile do serviço.
Cada execução tem limite de 15 minutos, e uma atualização do mesmo PR cancela a
execução anterior. As credenciais fictícias são criadas pelos testes. O resultado
fica na aba Checks do PR e na aba Actions do repositório. Esta automação cobre a
suíte Python e a verificação de estilo do roteiro de contratos. O aceite Java–Python
pelo Compose continua sendo executado pelos comandos abaixo.

O Compose constrói Notificações de forma independente, aplica Alembic e inicia o consumidor.
O serviço não publica porta no host; saúde: `GET /health` na rede interna. A indisponibilidade
do Keycloak provoca retry e DLQ; Inscrições e Gateway não dependem de Notificações.
Com a stack iniciada, `bash scripts/s6-smoke.sh` demonstra uma confirmação Java até a entrega
simulada Python. O roteiro cria recursos fictícios e um cliente OIDC de teste, sem excluir dados.
Para validar indisponibilidade, repetição e recuperação de DLQ, execute na raiz
`uv run --project notifications --frozen python scripts/s6-recovery-check.py`.
Esse aceite pausa somente Notificações, usa os atrasos reais (5 s, 30 s, 120 s), restaura o
consumidor e deixa o contêiner de falha parado para inspeção; não apaga arquivos ou volumes.
O contrato das mensagens reais e a promoção são verificados com
`uv run --project notifications --frozen python scripts/s6-contract-check.py`.
`scripts/s6-routing-check.py` testa falta de rota com backup/restauração do binding,
preservando a fila. Os comandos e resultados completos estão no quickstart da S6.
Não use `docker compose down -v` para simplesmente atualizar: esse comando apaga os volumes.

Mensagem sem fila ligada (por exemplo `event.published.v1`, sem consumidor até as próximas specs) fica pendente na outbox e registra ERROR, sem travar as seguintes. Para ler os eventos, crie as filas de inspeção descritas em [specs/003-free-registration-atomic/quickstart.md](specs/003-free-registration-atomic/quickstart.md), passo 2; o fluxo não depende delas.

| O quê | Onde |
|---|---|
| Entrada pública (Nginx) e Frontend Web | http://localhost:8080 (`PUBLIC_PORT`) |
| Keycloak (realm `eventhub`) | http://localhost:8080/auth |
| RabbitMQ (gerenciamento) | http://localhost:15672 |
| PostgreSQL | `localhost:${POSTGRES_PORT:-5432}`; um banco e um usuário por serviço |
| Pagamentos direto, sem Gateway | http://localhost:8083 (`PAYMENTS_PORT`) |
| Stub do Asaas (controles `/__stub/state`, `/__stub/payments/{id}/pay`; página de fatura `/i/{id}`, S14) | http://localhost:8090 (`ASAAS_STUB_PORT`) |

Usuários de seed do realm, todos com a senha `SEED_USER_PASSWORD` do `.env`: `participant@eventhub.local`, `participant2@eventhub.local` (segundo participante, usado no T34), `organizer@eventhub.local`, `organizer2@eventhub.local` (outra organização) e `admin@eventhub.local`. O administrador do Keycloak (realm `master`) usa `KEYCLOAK_ADMIN_USER` e `KEYCLOAK_ADMIN_PASSWORD`.

O realm do Keycloak é importado só na criação do banco. Depois de mudar `infra/keycloak/eventhub-realm.json` (por exemplo, ao atualizar a branch), recrie com `docker compose down -v`.

Vindo da S3, a S4 exige `docker compose down -v` e um `.env` refeito a partir do `.env.example`: há variáveis novas (`*_RABBITMQ_PASSWORD`, `PAYMENTS_PORT`, `ASAAS_STUB_PORT`, `REGISTRATION_TTL`, `ASAAS_*` apontando para o stub), usuários do broker por serviço e argumentos novos nas filas de retry.

### Frontend Web (`frontend/`)

Next.js 16 em exportação estática, HeroUI v3, login OIDC com PKCE (ADR-010). Requer Node.js 24 LTS para desenvolver e testar fora do contêiner.

```sh
cd frontend
npm ci
npm run dev                    # http://localhost:3000, com o dublê do Núcleo (MSW) e o Keycloak do Compose
npm test                       # unitários, componentes e contrato (Vitest)
npm run lint
npm run check:types            # tipos do cliente = contracts/http/core.openapi.yaml e registrations.openapi.yaml
npx playwright install chromium
npm run test:e2e:mocked        # E2E contra next dev + dublê (evidência de desenvolvimento)
npm run test:e2e:integrated    # E2E (T33, T34, T35) contra http://localhost:8080, stack real, sem dublê
```

Os testes de ponta a ponta usam os usuários de seed e leem `SEED_USER_PASSWORD` do ambiente ou do `.env` da raiz. O aceite do T33 (área do organizador) e do T34 (jornada do participante) é o projeto `integrated`; ele usa o Gateway, o Núcleo e Inscrições do Compose. O T34 precisa do `participant2@eventhub.local`: se o Compose já existia antes da S13, recrie com `docker compose down -v`. O aceite do T35 (pagamento e cancelamento pelo participante, S14) e o `cancel-waitlist.spec.ts` usam também Pagamentos e o stub do Asaas: o link "Pagar fatura" abre a página de fatura local do stub (`http://localhost:${ASAAS_STUB_PORT}/i/{id}`, formada a partir de `STUB_PUBLIC_URL` no Compose), e o botão "Pagar" dela dispara o webhook. Para isso, `ASAAS_BASE_URL` no `.env` precisa apontar para o stub, como no `.env.example`. Roteiros completos em `specs/001-organizer-web-ui/quickstart.md`, `specs/008-participant-web-ui/quickstart.md` e `specs/010-participant-payment-cancel-ui/quickstart.md`.
