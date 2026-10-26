# event-hub-ms

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** fase de especificação. Ainda não há código dos serviços; os documentos abaixo são a especificação normativa do sistema. A infraestrutura local (PostgreSQL, RabbitMQ, Keycloak e Nginx) já sobe com Docker Compose.

## Documentação

| Documento | Conteúdo |
|---|---|
| [docs/PRD.md](docs/PRD.md) | Requisitos funcionais e de qualidade, regras de negócio, máquinas de estado, catálogo de eventos, testes e matriz de rastreabilidade |
| [docs/ADR.md](docs/ADR.md) | Decisões de arquitetura (ADR-001 a ADR-011) |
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
docker compose up -d --wait   # sobe PostgreSQL, RabbitMQ, Keycloak e Nginx
docker compose down -v        # derruba e apaga os dados locais
```

| O quê | Onde |
|---|---|
| Entrada pública (Nginx) | http://localhost:8080 (`PUBLIC_PORT`) |
| Keycloak (realm `eventhub`) | http://localhost:8080/auth |
| RabbitMQ (gerenciamento) | http://localhost:15672 |
| PostgreSQL | `localhost:5432`; um banco e um usuário por serviço |

Usuários de seed do realm, todos com a senha `SEED_USER_PASSWORD` do `.env`: `participant@eventhub.local`, `organizer@eventhub.local` e `admin@eventhub.local`. O administrador do Keycloak (realm `master`) usa `KEYCLOAK_ADMIN_USER` e `KEYCLOAK_ADMIN_PASSWORD`.

Enquanto Gateway e Frontend não existirem no Compose, `/` e `/api/` respondem 502 no Nginx; `/auth/` funciona.

As instruções de teste serão adicionadas junto com a implementação (RQ08).
