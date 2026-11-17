# Data Model: Interface web C — pagamento e cancelamento pelo participante (S14)

A S14 não cria tabela, migração, evento nem campo de contrato. Todo dado é de Núcleo, Inscrições ou Pagamentos, lido pelos contratos HTTP e mantido só na memória da tela (ADR-010). Este documento acrescenta ao [data-model da S13](../008-participant-web-ui/data-model.md) o que muda.

## Representações consumidas (novas ou com campos novos)

| Representação | Contrato | Campos usados |
|---|---|---|
| `Registration` | `registrations.openapi.yaml` | os da S13 + `expiresAt` (exibido em `PENDING_PAYMENT`) |
| `Payment` | `payments.openapi.yaml` | `registrationId`, `status` (PRD §8.2), `invoiceUrl` (só em `CHARGE_CREATED` e `APPROVED`); `amount`, `expiresAt` e `reason` (S5) não são lidos |
| `Activity` | `core.openapi.yaml` | os da S13; `startsAt` também orienta a oferta do cancelamento |

## Visões compostas na UI

### ParticipationView (alterada, research R2)

O ramo `paid` sai, e a visão ganha `paid: boolean` (`price ≠ 0.00`). Atividade paga e gratuita passam pela mesma ordem: `ended` → `registered(status)` → `loading`/`pending`/`unavailable` → `notOpen`/`closed` → `register` / `waitlist` / `full`.

### PaymentView (nova, research R3)

Entrada: uma `Registration` e o resultado de `GET /registrations/{id}/payment` (`Payment`, 404, erro ou não consultado). Saída:

| Valor | Quando | Exibição |
|---|---|---|
| `none` | inscrição não é `PENDING_PAYMENT` nem `CONFIRMED` paga, ou é `CONFIRMED` sem link | nada |
| `creating(expiresAt)` | `PENDING_PAYMENT` e (404, `PENDING_CREATION` ou estado sem link) | "Gerando cobrança…" e "Pagar até {data e hora}" |
| `payable(url, expiresAt)` | `PENDING_PAYMENT`, `CHARGE_CREATED` com `invoiceUrl` | link "Pagar fatura" (nova aba) e "Pagar até {data e hora}" |
| `overdue` | `PENDING_PAYMENT` e `agora > expiresAt` | "Prazo encerrado; aguardando o sistema", sem link |
| `unavailable(expiresAt)` | `PENDING_PAYMENT` e erro de rede ou 5xx em Pagamentos | "Link de pagamento indisponível no momento", "Tentar de novo" e o prazo |
| `receipt(url)` | `CONFIRMED`, atividade paga, `APPROVED` com `invoiceUrl` | link "Ver fatura" |
| `forbidden` | 403 de Pagamentos, em qualquer estado | "Acesso negado" (FR-016) |

`forbidden` tem precedência sobre todas as outras. Em seguida, `overdue` tem precedência sobre `creating`, `payable` e `unavailable`. Um 401 não gera visão: o `useApi` renova a sessão ou leva ao login.

### Cancelamento (novo, research R5)

- **`canCancel(registration, activity | undefined, now)`** = `status ∈ {CONFIRMED, PENDING_PAYMENT, WAITLISTED}` e (`activity` desconhecida ou `now < activity.startsAt`). Só orienta; o backend decide (FR-022).
- **Efeito exibido:** `WAITLISTED` → sair da fila; `CONFIRMED` gratuita → liberar a vaga; `CONFIRMED` paga → liberar a vaga, sem estorno; `PENDING_PAYMENT` → liberar a vaga, fatura sem valor.
- **Depois do 200:** a `Registration` devolvida substitui a local, e a disponibilidade da atividade é recarregada.

### Consulta periódica (nova, research R4)

- **Ativa** quando a tela exibe ao menos uma inscrição `PENDING_PAYMENT` ou `WAITLISTED` e a aba está visível.
- **Ciclo (3 s):** `GET /api/registrations`; `GET /registrations/{id}/payment` para cada `PENDING_PAYMENT`; na página do evento, a disponibilidade das atividades cuja inscrição mudou de estado desde o ciclo anterior.
- **Falha:** mantém o último dado. Na terceira falha seguida, mostra o aviso "Não foi possível atualizar; tentando de novo".

## Transições visíveis na tela

As transições são todas do backend (PRD §8.1). A UI só as reflete:

| De | Para | Como a UI percebe |
|---|---|---|
| (nenhuma) | `PENDING_PAYMENT` / `WAITLISTED` / `CONFIRMED` | resposta do `POST /registrations` |
| `PENDING_PAYMENT` | `CONFIRMED`, `EXPIRED`, `PAYMENT_REJECTED` | consulta periódica |
| `WAITLISTED` | `CONFIRMED`, `PENDING_PAYMENT` (promoção) | consulta periódica |
| `CONFIRMED` / `PENDING_PAYMENT` / `WAITLISTED` | `CANCELLED` | resposta do `POST /registrations/{id}/cancel` (ou consulta, se cancelada noutra aba) |

## Página de fatura do stub (infraestrutura de teste, research R6)

Estado já existente no stub, exibido por `GET /i/{id}`: `id`, `value`, `dueDate`, `status` (`PENDING`, `CONFIRMED`) e `deleted`. Removida ou desconhecida → "Fatura inexistente" (404). `CONFIRMED` → "Fatura paga". Senão, o botão "Pagar". Nenhum dado pessoal (o `customer` não aparece).
