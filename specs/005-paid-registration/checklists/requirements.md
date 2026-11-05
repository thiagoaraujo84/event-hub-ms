# Specification Quality Checklist: Inscrição paga: cobrança e confirmação (S4)

**Purpose**: Validate specification completeness and quality before proceeding to planning
**Created**: 2026-11-04
**Feature**: [spec.md](../spec.md)

## Content Quality

- [x] No implementation details (languages, frameworks, APIs)
- [x] Focused on user value and business needs
- [x] Written for non-technical stakeholders
- [x] All mandatory sections completed

## Requirement Completeness

- [x] No [NEEDS CLARIFICATION] markers remain
- [x] Requirements are testable and unambiguous
- [x] Success criteria are measurable
- [x] Success criteria are technology-agnostic (no implementation details)
- [x] All acceptance scenarios are defined
- [x] Edge cases are identified
- [x] Scope is clearly bounded
- [x] Dependencies and assumptions identified

## Feature Readiness

- [x] All functional requirements have clear acceptance criteria
- [x] User scenarios cover primary flows
- [x] Feature meets measurable outcomes defined in Success Criteria
- [x] No implementation details leak into specification

## Notes

- Seguindo a convenção das specs anteriores, o spec cita códigos HTTP, rotas (`GET /api/registrations/{id}/payment`, `POST /api/webhooks/asaas`), o cabeçalho `asaas-access-token`, nomes de eventos, o Keycloak e o Asaas, porque são contratos normativos do PRD (§8.4, §16) e não escolhas de implementação.
- Esclarecido em 2026-11-04 (opção A): depois de `registrationClosesAt`, atividade paga não promove da fila; a vaga fica livre, única exceção ao invariante da S3 (FR-013).
- Decisões tomadas por padrão (em Assumptions e Edge Cases, sem marcador) e que valem confirmação em `/speckit-clarify`:
  1. A divisão com a S5: recusa, expiração por job, `FAILED` (provedor fora e cadastro incompleto) e a corrida `CANCELLED` → `APPROVED` em Pagamentos ficam na S5; até lá, uma reserva paga não expira.
  2. A aprovação recebida a partir de `expiresAt` com a inscrição ainda `PENDING_PAYMENT` não confirma (`late_payment_ignored`).
  3. A promoção segue o preço atual da atividade (gratuita → `CONFIRMED`, paga → `PENDING_PAYMENT` com o valor atual).
  4. A consulta do pagamento de uma inscrição que Pagamentos ainda não conhece responde 404.
  5. Já na S4, Pagamentos consulta o provedor por referência externa antes de criar cliente e cobrança (sem duplicar em reentrega); o teste de timeout T17 fica na S5.
