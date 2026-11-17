# Contratos: Cadastro com escolha de perfil (S11)

Esta spec não cria rota HTTP nem evento novo. Ela muda o **comportamento** de uma rota e a **descrição** de um evento, e acrescenta um contrato de formulário e de token ([registration-form.md](registration-form.md)). O contrato HTTP do repositório (`contracts/http/core.openapi.yaml`) e o do evento são editados na implementação; aqui fica o que muda.

## `GET /me/organizations` (`core.openapi.yaml`, `listMyOrganizations`)

**Versão do contrato:** `0.3.0` → `0.4.0` (mudança compatível: mesmo formato de resposta, novo efeito).

**Descrição nova da operação** (substitui o `summary` e acrescenta `description`):

```yaml
summary: Organizações das quais o usuário autenticado é membro
description: |
  Na primeira chamada de um usuário com o papel ORGANIZER que ainda não é membro de nenhuma
  organização e cujo token traz o claim `organization_name` (1 a 120 caracteres úteis), o Núcleo cria
  a organização com esse nome e o vínculo do usuário, na mesma transação, e registra
  `organization.member-added.v1` na outbox. A criação é única por usuário, mesmo com chamadas
  simultâneas. Quem já é membro de alguma organização nunca ganha outra por esta operação, e mudar o
  claim depois não renomeia nem cria organização. O formato da resposta não muda.
```

**Respostas:** inalteradas (`200` com a lista, `401`). Claim ausente, vazio, longo demais ou usuário sem o papel: nenhuma organização é criada e a lista é a de hoje (vazia, se não houver vínculo); não há erro novo.

**Segurança:** o claim só vale como entrada de criação; o Núcleo valida o JWT como hoje (ADR-004) e não lê nenhum cabeçalho de identidade.

## Evento `organization.member-added.v1` (`contracts/events/organization.member-added.v1.json`)

**Sem nova versão do tipo** (payload e envelope idênticos). Só a `description` muda:

- hoje: "Vínculo organizador↔organização criado (no protótipo, só pelo seed); …"
- depois: "Vínculo organizador↔organização criado (pelo seed e pelo provisionamento da organização no cadastro de organizador); …"

Inscrições continua a consumir sem mudança (`MemberReplica`, versão maior vence).

## Rastreabilidade com o PRD

| Mudança | Onde no PRD |
|---|---|
| Comportamento de `GET /me/organizations` | §4 (gestão de organizações, hoje diz que não há operação de criação), §9.1 |
| Descrição do evento | §9 (catálogo, linha de `organization.member-added.v1`) |
| Cadastro e claim | §5.2, RF01, T25, novo T36, matriz §15 |
