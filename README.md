# event-hub-ms

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** implementação por specs (PRD §12.1). O Frontend Web (spec S12: login, logout e área do organizador) já existe em `frontend/`; os serviços de backend ainda não. A infraestrutura local (PostgreSQL, RabbitMQ, Keycloak, Nginx e o Frontend) sobe com Docker Compose.

## Documentação

| Documento | Conteúdo |
|---|---|
| [docs/PRD.md](docs/PRD.md) | Requisitos funcionais e de qualidade, regras de negócio, máquinas de estado, catálogo de eventos, testes e matriz de rastreabilidade |
| [docs/ADR.md](docs/ADR.md) | Decisões de arquitetura (ADR-001 a ADR-012) |
| [docs/Arquitetura-Diagrama-C4-N2.mmd](docs/Arquitetura-Diagrama-C4-N2.mmd) | Diagrama de contêineres (Mermaid) |
| [docs/Trabalho_2_EventHub_Microsservicos.docx](docs/Trabalho_2_EventHub_Microsservicos.docx) | Enunciado original |

Em caso de divergência entre documentos, o PRD define *o quê* o sistema faz e os ADRs definem *como* e *por quê*; o enunciado é a origem dos requisitos.

## Serviços

| Serviço | Tecnologia |
|---|---|
| Núcleo, Inscrições, Pagamentos | Java / Spring Boot |
| Notificações, Certificados, Relatórios | Python / FastAPI |
| Frontend Web | Next.js |

Infraestrutura local: Nginx, Spring Cloud Gateway, Keycloak, RabbitMQ e PostgreSQL, via Docker Compose.

## Execução e testes

Requisito: Docker com Compose. Cerca de 4 GB livres no disco virtual do Docker.

```sh
cp .env.example .env          # ajuste se necessário; o .env não é versionado
docker compose up -d --wait --build   # sobe PostgreSQL, RabbitMQ, Keycloak, Frontend e Nginx
docker compose down -v        # derruba e apaga os dados locais
```

| O quê | Onde |
|---|---|
| Entrada pública (Nginx) e Frontend Web | http://localhost:8080 (`PUBLIC_PORT`) |
| Keycloak (realm `eventhub`) | http://localhost:8080/auth |
| RabbitMQ (gerenciamento) | http://localhost:15672 |
| PostgreSQL | `localhost:5432`; um banco e um usuário por serviço |

Usuários de seed do realm, todos com a senha `SEED_USER_PASSWORD` do `.env`: `participant@eventhub.local`, `organizer@eventhub.local` e `admin@eventhub.local`. O administrador do Keycloak (realm `master`) usa `KEYCLOAK_ADMIN_USER` e `KEYCLOAK_ADMIN_PASSWORD`.

O realm do Keycloak é importado só na criação do banco. Depois de mudar `infra/keycloak/eventhub-realm.json` (por exemplo, ao atualizar a branch), recrie com `docker compose down -v`.

Enquanto o Gateway não existir no Compose (spec S1), `/api/` responde 502 no Nginx; `/` e `/auth/` funcionam.

### Frontend Web (`frontend/`)

Next.js 16 em exportação estática, HeroUI v3, login OIDC com PKCE (ADR-010). Requer Node.js 24 LTS para desenvolver e testar fora do contêiner.

```sh
cd frontend
npm ci
npm run dev                    # http://localhost:3000, com o dublê do Núcleo (MSW) e o Keycloak do Compose
npm test                       # unitários, componentes e contrato (Vitest)
npm run lint
npm run check:types            # tipos do cliente = contracts/http/core.openapi.yaml
npx playwright install chromium
npm run test:e2e:mocked        # E2E contra next dev + dublê (evidência de desenvolvimento)
npm run test:e2e:integrated    # E2E (T33) contra http://localhost:8080, stack real, sem dublê
```

Os testes de ponta a ponta usam os usuários de seed e leem `SEED_USER_PASSWORD` do ambiente ou do `.env` da raiz. O aceite do T33 é o projeto `integrated`; ele depende do Gateway e do Núcleo (spec S1). Roteiros completos em `specs/001-organizer-web-ui/quickstart.md`.
