# Data Model: Interface web B — jornada do participante (S13)

A S13 não cria tabela, migração nem evento. Todo dado é de Núcleo ou de Inscrições, lido pelos contratos HTTP e mantido só na memória da tela (ADR-010). Este documento descreve as representações que a UI consome e as visões que ela compõe.

## Representações consumidas (dos contratos)

| Representação | Contrato | Campos usados |
|---|---|---|
| `Event` | `core.openapi.yaml` | `eventId`, `title`, `description`, `startsAt`, `endsAt` |
| `Activity` | `core.openapi.yaml` | `activityId`, `eventId`, `title`, `startsAt`, `endsAt`, `price`, `capacity`, `waitlistEnabled` |
| `Availability` | `registrations.openapi.yaml` | `activityId`, `capacity` (efetiva), `reserved`, `registrationOpensAt`, `registrationClosesAt` |
| `Registration` | `registrations.openapi.yaml` | `id`, `activityId`, `status`, `createdAt`, `expiresAt` (não exibido na S13) |
| `Problem` | ambos | `type`, `status`, `title`, `detail`, `errors` |

A `capacity` exibida é a da disponibilidade (efetiva, que pode ser maior que a pedida pelo organizador, ADR-007). A da atividade só é usada enquanto a disponibilidade não chega.

## Visões compostas na UI

### ActivityCard (tela `/event`)

`Activity` + `Availability | pending | error` + `Registration ativa da pessoa nesta atividade | none` → `ParticipationView` (research R4).

- **Vagas livres** = `max(0, availability.capacity − availability.reserved)`.
- **Inscrição ativa** = a inscrição da pessoa na atividade com estado `WAITLISTED`, `PENDING_PAYMENT` ou `CONFIRMED` (RF05). No máximo uma, pelo índice parcial de Inscrições.

### ParticipationView

| Valor | Condição (na ordem) | Exibição | Ação |
|---|---|---|---|
| `ended` | `activity.endsAt < agora` | seção "Encerradas" | — |
| `registered(status)` | há inscrição ativa | rótulo do estado | — |
| `paid` | `price ≠ 0.00` | preço; "Inscrição paga em breve pela interface" | — |
| `pending` | disponibilidade 404 | "Disponibilidade em atualização" | "Recarregar" |
| `unavailable` | disponibilidade com outro erro | "Disponibilidade indisponível no momento" | "Tentar de novo" |
| `notOpen(opensAt)` | `agora < registrationOpensAt` | "Inscrições abrem em {data}" | — |
| `closed` | `agora ≥ registrationClosesAt` | "Inscrições encerradas" | — |
| `register` | vagas livres > 0 | "{n} de {capacidade} vagas livres" | "Inscrever-se" (só `PARTICIPANT`) |
| `waitlist` | sem vagas e `waitlistEnabled` | "Lotada — lista de espera aberta" | "Entrar na lista de espera" (só `PARTICIPANT`) |
| `full` | sem vagas, sem lista de espera | "Lotada" | — |

A janela comparada com o relógio do navegador só orienta. Se o relógio divergir do servidor, o backend recusa e a UI mostra a recusa (R9).

### MyRegistrationRow (tela `/registrations`)

`Registration` + `Activity?` + `Event?`, juntados por `activityId` e `eventId` (research R8). Ordem: `createdAt` decrescente, que é a ordem do contrato. Sem a atividade: "Atividade não disponível" e o estado.

### Programação (tela `/`)

`Event[]` (já ordenados por `startsAt` no contrato), divididos em ativos (`endsAt ≥ agora`) e "Encerradas".

## Estados da inscrição (PRD §8.1, só exibição)

A S13 produz `CONFIRMED` e `WAITLISTED`. Exibe todos os estados, mas não executa nenhuma transição além da criação.

| Estado | Rótulo | Cor do chip |
|---|---|---|
| `CONFIRMED` | Confirmada | success |
| `WAITLISTED` | Na lista de espera | accent |
| `PENDING_PAYMENT` | Aguardando pagamento | warning |
| `PAYMENT_REJECTED` | Pagamento recusado | danger |
| `EXPIRED` | Expirada | default |
| `CANCELLED` | Cancelada | default |

## Estado local efêmero

- **Intenção de inscrição:** `{ activityId, idempotencyKey, inFlight }`, criada ao abrir a confirmação e descartada no sucesso ou em recusa definitiva (research R3). Não é persistida.
- **Sessão OIDC:** inalterada desde a S12 (`sessionStorage`).

## Seed (Keycloak)

| Usuário | `id` (`sub`) | Papel |
|---|---|---|
| `participant2@eventhub.local` (novo) | `00000000-0000-4000-8000-000000000005` | `PARTICIPANT` |

Os atributos de perfil são fictícios, como os dos demais usuários de seed.
