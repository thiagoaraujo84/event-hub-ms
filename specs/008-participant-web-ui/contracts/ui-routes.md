# Contratos da S13

## 1. HTTP (sem mudança)

A S13 não altera nenhum contrato HTTP. Consome:

- [`contracts/http/core.openapi.yaml`](../../../contracts/http/core.openapi.yaml): `GET /api/events`, `GET /api/activities` (com `eventId` opcional).
- [`contracts/http/registrations.openapi.yaml`](../../../contracts/http/registrations.openapi.yaml): `GET /api/activities/{activityId}/availability`, `POST /api/registrations` (com `Idempotency-Key`), `GET /api/registrations`.

| Operação | Usada em |
|---|---|
| `GET /api/events` | `/`, `/registrations` |
| `GET /api/activities?eventId=` | `/event` |
| `GET /api/activities` | `/registrations` |
| `GET /api/activities/{activityId}/availability` | `/event` |
| `POST /api/registrations` | `/event` |
| `GET /api/registrations` | `/event`, `/registrations` |

Toda operação é exercitável por `curl` com um token do Keycloak (FR-020; ver [quickstart.md](../quickstart.md)). O título e a data do evento em `/event` vêm de `GET /api/events` (filtrado pelo `id`), e não de `GET /api/events/{eventId}`. Assim a tela não depende de regras de visibilidade de rascunho.

## 2. Rotas da interface

Os identificadores vão na query string (exportação estática).

| Rota | Acesso | Conteúdo |
|---|---|---|
| `/` | público / autenticado | sem sessão: boas-vindas e "Entrar". Com sessão: título "Programação", eventos publicados ativos (cada um com link para `/event?id=`) e a seção recolhida "Encerradas" |
| `/event?id=` | autenticado | título, período e descrição do evento; atividades ativas com horário, preço, vagas e janela, estado da pessoa e ação; seção recolhida "Encerradas" |
| `/registrations` | `PARTICIPANT` | título "Minhas inscrições"; lista com atividade, evento, início e estado; vazio: "Você ainda não tem inscrições" com link "Ver programação" |

Comportamento comum (herdado da S12):

- Rota protegida sem sessão inicia o login e volta à mesma URL.
- Um 403 do backend mostra "Acesso negado".
- `/registrations` sem o papel `PARTICIPANT` também mostra "Acesso negado", sem chamar a API.

## 3. Textos estáveis para os testes de ponta a ponta

O Playwright localiza por papel e nome acessível, então estes textos fazem parte do contrato do T34:

- **Cabeçalho:** link "Minhas inscrições" (só `PARTICIPANT`).
- **Títulos:** "Programação", "Minhas inscrições", "Encerradas".
- **Ações por atividade:** botões "Inscrever-se" e "Entrar na lista de espera". Na confirmação, botões "Confirmar inscrição" e "Cancelar"; o nome acessível do diálogo inclui o título da atividade. Também os botões "Recarregar" (disponibilidade em atualização) e "Tentar de novo".
- **Situação da atividade:** "Lotada", "Lotada — lista de espera aberta", "Inscrições encerradas", "Inscrições abrem em …", "Disponibilidade em atualização", "{n} de {capacidade} vagas livres", "Gratuita", preço em reais (ex. "R$ 25,00"), "Inscrição paga em breve pela interface".
- **Estados da inscrição:** "Confirmada", "Na lista de espera", "Aguardando pagamento", "Pagamento recusado", "Expirada", "Cancelada".
- **Recusas:** "Esta atividade lotou.", "Você já tem inscrição nesta atividade.", "As inscrições ainda não abriram.", "As inscrições foram encerradas.", "Esta atividade não está mais disponível.".
- Cada atividade é um `article` com nome acessível igual ao título, para que o teste delimite as asserções a uma atividade (`getByRole('article', { name: título })`).
