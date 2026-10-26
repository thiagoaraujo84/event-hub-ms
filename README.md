# event-hub-ms

EventHub — plataforma de gerenciamento de eventos acadêmicos e profissionais, baseada em microsserviços. Projeto da disciplina Arquitetura de Software (Trabalho 2, Wave 4).

**Status:** fase de especificação. Ainda não há código; os documentos abaixo são a especificação normativa do sistema.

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

As instruções de execução, a configuração (`.env.example`) e os testes serão adicionados junto com a implementação (RQ08).
