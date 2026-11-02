# event-hub-ms

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** a S1 (Núcleo: eventos e atividades publicáveis, e Gateway) e a S2 (Inscrições: inscrição gratuita com reserva atômica) estão implementadas; os demais serviços ainda estão em especificação. Os documentos abaixo são a especificação normativa do sistema.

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
docker compose up -d --build --wait            # PostgreSQL, RabbitMQ, Keycloak, Núcleo, Inscrições, Gateway e Nginx
scripts/s1-smoke.sh                            # roteiro do quickstart da S1 (precisa de curl e jq)
scripts/s2-smoke.sh                            # roteiro do quickstart da S2
./mvnw verify                                  # testes (Testcontainers: PostgreSQL, RabbitMQ, Keycloak); JDK 25
scripts/check-secrets.sh                       # gitleaks no histórico e busca de segredos nos logs
docker compose down -v                         # derruba e apaga os dados locais
```

O JDK 25 pode ser instalado com o SDKMAN: `sdk env install` (lê `.sdkmanrc`). O `./mvnw` baixa o Maven sozinho.

Mensagem sem fila ligada (por exemplo `event.published.v1`, sem consumidor até as próximas specs) fica pendente na outbox e registra ERROR, sem travar as seguintes. Para ler os eventos, crie as filas de inspeção descritas em [specs/003-free-registration-atomic/quickstart.md](specs/003-free-registration-atomic/quickstart.md), passo 2; o fluxo não depende delas.

| O quê | Onde |
|---|---|
| Entrada pública (Nginx) | http://localhost:8080 (`PUBLIC_PORT`) |
| Keycloak (realm `eventhub`) | http://localhost:8080/auth |
| RabbitMQ (gerenciamento) | http://localhost:15672 |
| PostgreSQL | `localhost:5432`; um banco e um usuário por serviço |

Usuários de seed do realm, todos com a senha `SEED_USER_PASSWORD` do `.env`: `participant@eventhub.local`, `organizer@eventhub.local`, `organizer2@eventhub.local` (outra organização) e `admin@eventhub.local`. O administrador do Keycloak (realm `master`) usa `KEYCLOAK_ADMIN_USER` e `KEYCLOAK_ADMIN_PASSWORD`.

Enquanto o Frontend não existir no Compose, `/` responde 502 no Nginx; `/api/` (Gateway) e `/auth/` funcionam.
