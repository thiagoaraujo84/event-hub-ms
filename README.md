# event-hub-ms

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** a S1 (Núcleo: eventos e atividades publicáveis, e Gateway) está implementada; os demais serviços ainda estão em especificação. Os documentos abaixo são a especificação normativa do sistema.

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
cp .env.example .env                           # ajuste se necessário; o .env não é versionado
docker compose up -d --build --wait            # PostgreSQL, RabbitMQ, Keycloak, Núcleo, Gateway e Nginx
scripts/s1-smoke.sh                            # roteiro do quickstart da S1 (precisa de curl e jq)
./mvnw verify                                  # testes (Testcontainers: PostgreSQL, RabbitMQ, Keycloak); JDK 25
scripts/check-secrets.sh                       # gitleaks no histórico e busca de segredos nos logs
docker compose down -v                         # derruba e apaga os dados locais
```

O JDK 25 pode ser instalado com o SDKMAN: `sdk env install` (lê `.sdkmanrc`). O `./mvnw` baixa o Maven sozinho.

Sem consumidores (S2 em diante), a outbox do Núcleo fica pendente e registra ERROR por mensagem não roteável. Para ver os eventos, crie a fila de inspeção descrita em [specs/002-core-events-activities/quickstart.md](specs/002-core-events-activities/quickstart.md).

| O quê | Onde |
|---|---|
| Entrada pública (Nginx) | http://localhost:8080 (`PUBLIC_PORT`) |
| Keycloak (realm `eventhub`) | http://localhost:8080/auth |
| RabbitMQ (gerenciamento) | http://localhost:15672 |
| PostgreSQL | `localhost:5432`; um banco e um usuário por serviço |

Usuários de seed do realm, todos com a senha `SEED_USER_PASSWORD` do `.env`: `participant@eventhub.local`, `organizer@eventhub.local`, `organizer2@eventhub.local` (outra organização) e `admin@eventhub.local`. O administrador do Keycloak (realm `master`) usa `KEYCLOAK_ADMIN_USER` e `KEYCLOAK_ADMIN_PASSWORD`.

Enquanto o Frontend não existir no Compose, `/` responde 502 no Nginx; `/api/` (Gateway) e `/auth/` funcionam.
