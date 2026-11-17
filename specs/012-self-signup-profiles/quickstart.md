# Quickstart: validar o cadastro com escolha de perfil (S11)

Guia de validação, sem código de implementação. Contratos: [contracts/README.md](contracts/README.md) e [contracts/registration-form.md](contracts/registration-form.md). Modelo: [data-model.md](data-model.md).

## 0. Pré-requisitos

- `.env` copiado de `.env.example`, com `ASAAS_*` no stub (o Sandbox não serve para os E2E).
- Docker com disco livre (o build do Keycloak agora compila a SPI): confira com `docker system df`.
- Realm só é reimportado do zero: `docker compose down -v && docker compose up -d --build --wait`.

## 1. Testes de unidade da SPI

```bash
./mvnw -pl keycloak-spi verify
```

Esperado: `CpfCnpjTest` e `SignupProfileTest` verdes (CPF e CNPJ válidos e inválidos, sequências repetidas, perfil ausente, desconhecido ou `ADMIN`, nome da organização vazio, só com espaços e com mais de 120 caracteres).

## 2. Núcleo com Keycloak real

```bash
docker compose down        # libera memória antes do verify
./mvnw -pl core -am verify
```

Esperado: `ProvisionOrganizationIT` verde: criação única, repetição sem duplicar, 10 chamadas concorrentes com uma só organização, organizador do seed sem organização nova, participante com claim sem criação, nome inválido sem criação, claim alterado sem efeito, RN07 entre dois organizadores novos, atomicidade (falha na outbox não deixa linha parcial) e a mensagem `organization.member-added.v1` válida contra o contrato e sem dado pessoal. Conferir a outbox e o vínculo (e, depois de um cadastro de organizador pelo E2E, a réplica em Inscrições: `select count(*) from organization_member` no banco `registrations`):

```bash
docker compose exec postgres psql -U postgres -d core -c \
  "select type, aggregate_version from outbox where type='organization.member-added.v1' order by occurred_at desc limit 3"
```

## 3. Stack e SPI carregada

```bash
docker compose down -v && docker compose up -d --build --wait
docker compose ps                       # todos saudáveis (o nginx não tem healthcheck)
docker compose logs keycloak | grep -iE "error|exception" | head
```

Esperado: serviços saudáveis, sem erro de importação do realm nem de carregamento da SPI. A SPI também aparece em "Server info" → "Providers" no console de administração (validador de CPF/CNPJ e ação de formulário do cadastro); a grafia exata dos identificadores sai da implementação.

## 4. Ponta a ponta no navegador (T36)

```bash
cd frontend && npm run test:e2e:integrated
```

`signup-participant.spec.ts`, `signup-organizer.spec.ts` e `signup-validation.spec.ts` cobrem, contra o stack real e o stub do Asaas:

1. Cadastro de **participante** com dados válidos; entra; sem acesso à área do organizador; inscreve-se numa atividade gratuita.
2. Cadastro de **organizador** com nome de organização; entra; cria e publica um evento com atividade paga; outro organizador (seed) não vê os rascunhos dele.
3. Participante novo inscreve-se na atividade paga do organizador novo e chega a "Aguardando pagamento" com o link da fatura.
4. Recusas por campo: CPF com dígito errado, endereço em branco, organizador sem nome de organização; nenhuma conta criada; campos mantidos.
5. Adulteração do campo de perfil (valor `ADMIN` injetado na lista): a conta nasce só com `PARTICIPANT`.
6. Suíte anterior (T33, T34, T35 e demais) segue verde sem alteração (SC-007).

Critério: 3 execuções seguidas verdes a partir de `down -v`, como nas specs 008 e 010.

## 5. Mesmos fluxos pela API (RI01)

Depois do cadastro de um organizador novo, com o token dele:

```bash
curl -s localhost:8080/api/me/organizations -H "Authorization: Bearer $TOKEN"   # cria e devolve a organização
curl -s localhost:8080/api/me/organizations -H "Authorization: Bearer $TOKEN"   # mesma organização, sem duplicar
```

## 6. Segredos

```bash
scripts/check-secrets.sh
```

Esperado: "OK: nenhuma ocorrência", inclusive depois dos cadastros de teste (nenhum e-mail, CPF/CNPJ ou endereço em log).

## 7. Limites conhecidos

- Qualquer pessoa pode se cadastrar como organizador, sem aprovação (decisão do usuário, registrada na spec).
- Sem verificação de e-mail nem recuperação de senha (realm sem SMTP).
- O nome da organização só vale na criação; renomear não faz parte desta spec.
