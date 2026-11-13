# Contratos da S5

Os contratos ficam na raiz do repositório, não nesta pasta (ADR-008, PRD §9.1). Escritos nesta fase de plano.

## Eventos (`contracts/events/`)

| Schema | Situação | Produtor → consumidor na S5 |
|---|---|---|
| `registration.expired.v1.json` | novo | Inscrições (job) → Pagamentos |
| `payment.rejected.v1.json` | novo; `reason` em `REFUSED`, `EXPIRED`, `PROVIDER_UNAVAILABLE`, `PROFILE_INCOMPLETE` | Pagamentos → Inscrições |
| `payment.approved.v1.json` | sem mudança de forma; passa a ser produzido também na aprovação tardia | Pagamentos → Inscrições |

Validados nos testes do produtor e do consumidor, como os da S4.

## HTTP: `contracts/http/payments.openapi.yaml` (v0.1.0 → v0.2.0)

Mudança compatível (sobe o minor).

| Operação | Mudança |
|---|---|
| `getRegistrationPayment` | `Payment.reason` (opcional), só em `REJECTED`, `EXPIRED` e `FAILED`; sem `invoiceUrl` nesses estados nem em `APPROVED` com a cobrança removida (aprovação tardia) |
| `receiveAsaasWebhook` | `PAYMENT_OVERDUE` e `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` tratados (consulta, remoção da cobrança, `payment.rejected.v1`); aprovação aceita também `CANCELLED`, `REJECTED` e `EXPIRED` (tardia); `PAYMENT_DELETED` sempre 200 sem efeito; 400 também para vencimento e recusa sem `payment.id`; 502 também quando a remoção falha |

## HTTP: `contracts/http/registrations.openapi.yaml` (v0.3.0 → v0.4.0)

`PAYMENT_REJECTED` e `EXPIRED` já estavam no enum de `Registration.status`, e `expiresAt` já é mostrado só em `PENDING_PAYMENT`. A S5 passa a produzi-los e acrescenta ao `cancelRegistration` o 409 `registration-not-cancellable` para esses dois estados terminais (FR-023, decidido na implementação).
