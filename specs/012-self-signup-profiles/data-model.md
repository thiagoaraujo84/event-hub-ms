# Data Model: Cadastro com escolha de perfil (S11)

Nenhuma tabela nova e nenhuma migração: o Núcleo já tem `organization`, `organization_member` e `outbox`. As mudanças são no perfil de usuário do Keycloak (declarativo, no JSON do realm) e numa regra de criação no Núcleo.

## Perfil de usuário do Keycloak (atributos novos)

| Atributo | Tipo | Obrigatório | Regras | Observação |
|---|---|---|---|---|
| `accountType` | lista (`PARTICIPANT`, `ORGANIZER`) | não | só as duas opções; ausente ou desconhecido vale `PARTICIPANT` | Gravado no usuário, mas o papel vem da ação do cadastro, não do atributo. Editar depois não concede nem retira papel. |
| `organizationName` | texto | só para `accountType = ORGANIZER` (validado pela ação) | 1 a 120 caracteres após remover espaços das pontas | Vira o claim `organization_name`. Para participante é ignorado. |

Atributos existentes que passam a ter validação extra:

| Atributo | Mudança |
|---|---|
| `cpfCnpj` | Além do padrão de 11 ou 14 dígitos, valida os dígitos verificadores (CPF ou CNPJ) e recusa sequências repetidas. |

## Token (access token de qualquer cliente do realm, pelo client scope padrão `eventhub-organization`)

| Claim | Origem | Presença |
|---|---|---|
| `organization_name` | atributo `organizationName` | só quando o atributo existe e não é vazio |
| `realm_access.roles` | papéis do usuário | já existe; passa a incluir `ORGANIZER` para quem escolheu o perfil |

## Núcleo

Nenhuma coluna nova. Regra de provisionamento (`OrganizationProvisioning`):

| Entrada | Condição | Efeito |
|---|---|---|
| `sub`, papéis, claim `organization_name` | usuário é `ORGANIZER`, **não é membro de nenhuma organização**, claim com 1 a 120 caracteres úteis | numa transação, sob trava por `sub`: reconsulta; se ainda sem vínculo, insere `organization (id, name)`, `organization_member (organization_id, user_id, version = 1)` e a linha da outbox `organization.member-added.v1` |
| qualquer outra combinação | participante, já membro, claim ausente, vazio ou longo demais | nada é criado; a listagem segue como hoje |

Invariantes:

- Quem tem qualquer vínculo (inclusive de seed) nunca ganha outra organização por este caminho (FR-013).
- A trava por `sub` torna a criação única sob concorrência (FR-012, SC-005).
- Depois de criada, a organização não é alterada por mudança do claim (clarificação, FR-013).
- Evento: `aggregateId = "<organizationId>:<userId>"`, `aggregateVersion = 1`, payload `{organizationId, userId}`, sem dado pessoal; Inscrições o aplica em `MemberReplica` (versão maior vence), como no seed.

## Estados e transições

Não há máquina de estados nova. O cadastro é: dados inválidos → recusa sem criar nada; dados válidos → usuário criado com papel(éis) → (se organizador) organização criada na primeira consulta.
