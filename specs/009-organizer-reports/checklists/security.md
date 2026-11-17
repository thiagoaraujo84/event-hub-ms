# Checklist de qualidade dos requisitos de segurança — Relatórios (S10)

Criado em 2026-11-14. Referências [spec](../spec.md), [plano](../plan.md),
ADR-003/004/008 e os critérios T11/T12/T21/T28.

As marcações registram revisão dos requisitos de segurança. A comprovação da
implementação exige os testes e as evidências previstos em tasks.md.

## Identidade e autorização

- [x] SEC001 Gateway e serviço revalidam JWT, com algoritmo permitido, assinatura, expiração, emissor e sub definidos.
- [x] SEC002 Endereço interno de JWKS, emissor público, cache e política de audience seguem ADR-004.
- [x] SEC003 Falha de obtenção das chaves e token inválido têm comportamento fechado e sanitizado.
- [x] SEC004 ORGANIZER é exigida e ADMIN isoladamente tem resultado especificado.
- [x] SEC005 Identidade vem de sub e cabeçalhos forjados não concedem acesso.
- [x] SEC006 Vínculo ativo local restringe o acesso à organização e eventos alheios/desconhecidos recebem o mesmo 404.
- [x] SEC007 Remoção conserva tombstone e versões antigas não restauram autorização.
- [x] SEC008 Autorização e dados usam o mesmo snapshot e a janela de efeito da revogação está documentada.

## Dados, mensageria e operação

- [x] SEC009 Banco próprio e consultas locais preservam o isolamento entre serviços.
- [x] SEC010 Usuário reports possui privilégio mínimo e não declara exchanges de outros serviços.
- [x] SEC011 Contratos e logs excluem dados pessoais, tokens, credenciais e corpos sensíveis.
- [x] SEC012 Configuração usa ambiente e os exemplos e arquivos versionados não contêm segredos.
- [x] SEC013 CorrelationId e códigos de erro têm tratamento seguro e verificável.
- [x] SEC014 ACK após commit/transferência confirmada, deduplicação e atualização por versão preservam a integridade sob falhas.
- [x] SEC015 Testes reais cobrem acesso cruzado, JWT inválido, role insuficiente, revogação, headers forjados e ACLs do broker.
- [x] SEC016 Migrações e validação local preservam dados existentes, com backup e autorização específica para exclusões.

## Referências da revisão técnica local

Revisado em 2026-11-14. SEC001–008 correspondem a FR-001/002, ADR-004 e à seção
Consulta e segurança do plano. SEC009–014 correspondem a FR-003/004/010/011,
à topologia e às regras de propriedade dos dados. SEC015 corresponde a I05
e aos testes reais de API, JWT e ACLs. SEC016 corresponde à preparação local
do plano e aos backups externos registrados no quickstart. As janelas de
encerramento real de processo permanecem em I04, e o aceite completo em I10/I11.
