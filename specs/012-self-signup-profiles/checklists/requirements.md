# Specification Quality Checklist: Cadastro com escolha de perfil (S11)

**Purpose**: Validar a completude e a qualidade da spec antes do planejamento
**Created**: 2026-11-17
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

- **Detalhes de implementação (itens 1 e 16):** os requisitos e os critérios de sucesso não citam linguagem, biblioteca nem API. Há duas exceções deliberadas, ambas já praticadas nas specs anteriores deste repositório: o nome do evento `organization.member-added.v1` no FR-014 (contrato público do PRD) e a hipótese de trabalho sobre o caminho da criação da organização e a SPI do Keycloak, confinadas à seção Assumptions e marcadas como decisão do plano.
- **Sem marcadores de clarificação:** as duas decisões abertas (concessão imediata do papel e criação da organização no cadastro) foram dadas pelo usuário e entram como fatos. Nenhuma outra tinha impacto de escopo sem padrão razoável.
- **Pontos para o `/speckit-plan` (não resolvidos pela spec):** versão de Java do contêiner do Keycloak para compilar a SPI; importação do perfil de usuário e do fluxo de cadastro pelo JSON do realm (só na criação do banco); como o formulário padrão esconde ou exige o nome da organização conforme o perfil; permissão de edição do atributo da organização depois do cadastro; ADR novo ou emenda à ADR-004 (que rejeitou "vínculo como claim"); inconsistência de prioridade RF01 (P1) × S11 (P2).
- **Hipótese não verificada:** que o provisionamento da organização na primeira consulta de `/me/organizations` cobre todos os casos (SC-005 e a borda "falha do Núcleo no primeiro acesso"). O plano precisa confirmar que é o único meio de o organizador obter o identificador da organização.
