# Contratos da S4

Os contratos ficam na raiz do repositório, não nesta pasta: são compartilhados entre specs e linguagens (ADR-008, PRD §9.1).

## HTTP: `contracts/http/registrations.openapi.yaml` (v0.3.0)

Acréscimo compatível sobre a v0.2.0 (sobe o minor).

| Operação | Mudança |
|---|---|
| `createRegistration` | atividade paga deixa de ser recusada (o tipo `paid-activity-not-supported` sai do contrato); com vaga, 201 `PENDING_PAYMENT` com `expiresAt`; sem vaga, como a gratuita |
| `cancelRegistration` | também cancela `PENDING_PAYMENT`, liberando a vaga e promovendo; mesmas recusas da S3 |
| `getRegistration`, `listMyRegistrations` | `Registration.expiresAt` (opcional), presente só em `PENDING_PAYMENT` |
| `getActivityAvailability` | sem mudança (`reserved` já contava `PENDING_PAYMENT`) |

Precedência de `createRegistration` na S4: 404 → 422 (janela) → 409 `already-registered` → sem vaga (fila ou 409 `activity-full`).

## HTTP: `contracts/http/payments.openapi.yaml` (v0.1.0, novo)

| Operação | Rota | Notas |
|---|---|---|
| `getRegistrationPayment` | `GET /api/registrations/{registrationId}/payment` | papel `PARTICIPANT`; só o dono; `invoiceUrl` só em `CHARGE_CREATED` e `APPROVED`; desconhecida ou alheia: 404 sem distinguir |
| `receiveAsaasWebhook` | `POST /api/webhooks/asaas` | sem JWT; cabeçalho `asaas-access-token`; aprova só depois de conferir a cobrança no Asaas (estado e valor); 200 para processado, repetido, ignorado, desconhecido e não confirmado no Asaas; 400 para corpo ilegível; 401 para token ausente, vazio ou errado (verificado antes do corpo); 500 em falha interna; 502 se a consulta ao Asaas falhar |

Erros de `getRegistrationPayment`, na ordem:

| Situação | Status | `type` |
|---|---|---|
| Sem token ou token inválido | 401 | `unauthorized` |
| Sem o papel `PARTICIPANT` | 403 | `forbidden` |
| Identificador não UUID | 400 | `validation` |
| Desconhecida de Pagamentos ou de outro participante | 404 | `not-found` |

O Gateway roteia esses dois caminhos para Pagamentos, antes da rota `/api/registrations/**` de Inscrições (research R14).

## Eventos: `contracts/events/*.json` (JSON Schema 2020-12)

| Arquivo | Produtor → consumidores na S4 | Mudança |
|---|---|---|
| `payment.requested.v1.json` | Inscrições → Pagamentos | **novo.** `registrationId`, `participantId`, `amount` (texto, 2 casas), `expiresAt`; `aggregateId` = `registrationId`, versão do evento de estado que o acompanha |
| `payment.approved.v1.json` | Pagamentos → Inscrições | **novo.** `registrationId`, `paymentId`, `amount`; `aggregateId` = `paymentId`; `correlationId` do pedido original |
| `registration.created.v1.json` | Inscrições | só a descrição: `PENDING_PAYMENT` (o enum já previa) |
| `registration.promoted.v1.json` | Inscrições | só a descrição: `PENDING_PAYMENT` acompanhado de `payment.requested.v1`, sem `confirmed` |
| `registration.cancelled.v1.json` | Inscrições → Pagamentos | só a descrição: Pagamentos passa a consumir |

`payment.rejected.v1` é da S5.

## Stub do Asaas (não é contrato público)

As rotas que Pagamentos usa do Asaas (`/customers`, `/payments`, `DELETE /payments/{id}`) e os controles do stub (`/__stub/state`, `/__stub/payments/{id}/pay`, injeção de falhas) estão em research R11 e R12. O stub segue a documentação do Asaas, não um schema versionado no repositório.
