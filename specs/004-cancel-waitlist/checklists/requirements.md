# Specification Quality Checklist: Cancelamento e lista de espera (S3)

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

- Seguindo a convenção da S1 e da S2, o spec cita códigos HTTP, o caminho `POST /api/registrations/{id}/cancel` (PRD §8.5), nomes de eventos e IDs de ADR/teste, porque são contratos normativos do PRD e não escolhas de implementação.
- Esclarecido em 2026-11-04: a promoção publica `registration.promoted.v1` e `registration.confirmed.v1` (FR-020).
- Decisões tomadas por padrão (em Assumptions, sem marcador) e que valem confirmação em `/speckit-clarify`:
  1. Cancelar é idempotente por estado: repetir devolve 200, sem `Idempotency-Key`.
  2. O cancelamento depois de `startsAt` é recusado com 422 `cancellation-closed`.
  3. A promoção ignora a janela de inscrição, mas não ocorre depois do início da atividade.
  4. `waitlistEnabled` desligado depois não esvazia a fila.
  5. A posição na fila não é exposta.
  6. Só `PARTICIPANT` cancela; `ORGANIZER` e `ADMIN` recebem 403.
