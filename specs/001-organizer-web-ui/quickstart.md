# Quickstart: validar a S12

Roteiros para provar a S12 de ponta a ponta. Os comandos de `npm` passam a existir com a implementação, em `frontend/`.

## Pré-requisitos

- Docker com Compose; Node.js 24 LTS (só para desenvolvimento e testes fora do contêiner).
- `.env` criado a partir do `.env.example`.
- Como o realm muda nesta spec (ids fixos e redirect de desenvolvimento, R7 e R10), recrie o Keycloak: `docker compose down -v`.

## A. Desenvolvimento independente da S1 (dublê ligado)

```sh
docker compose up -d --wait keycloak nginx      # Keycloak real em http://localhost:8080/auth
cd frontend
npm ci
npm run dev                                      # http://localhost:3000, MSW ligado (.env.development)
```

Validar manualmente:

1. Abrir `http://localhost:3000`, clicar em **Entrar** e usar `organizer@eventhub.local` com a `SEED_USER_PASSWORD`. Esperado: identificação visível e atalho **Área do organizador**.
2. Em **Área do organizador**: aparece "Organização Demo" (seed do dublê). **Novo evento** → salvar com término antes do início → erro junto ao campo; corrigir → evento "Rascunho" → **Publicar** → **Confirmar publicação** → "Publicado".
3. No evento: **Nova atividade** com preço `0` e capacidade `30` → "Rascunho", gratuita → **Publicar** → "Publicado". Repetir com capacidade `0` e preço `-1`: erros nos campos, nada criado.
4. **Sair**, depois abrir `http://localhost:3000/organizer`. Esperado: tela de login do Keycloak.
5. Entrar com `participant@eventhub.local` e com `admin@eventhub.local`: sem atalho; `/organizer` mostra **Acesso negado**.

Testes automatizados nesse modo:

```sh
npm test                         # Vitest: componentes, apiFetch, guarda de papel, contrato do dublê
npm run test:e2e:mocked          # Playwright contra next dev + MSW + Keycloak real (evidência de desenvolvimento)
```

## B. Imagem do frontend no Compose (sem a S1)

```sh
docker compose up -d --wait --build              # inclui o serviço frontend
```

Esperado: `http://localhost:8080/` serve a aplicação; login e logout funcionam (história 1); a área do organizador abre, e as chamadas a `/api/` falham com 502 e mostram estado de erro com "tentar de novo" (o dublê **não** está na imagem, FR-020). `npm run check:no-mock` confirma que o `out/` não contém `mockServiceWorker.js`.

## C. Aceite (T33): stack real, depois da S1

Pré-condição: a S1 entregou o Gateway e o Núcleo no Compose, com o seed da "Organização Demo" vinculada ao organizador `00000000-0000-4000-8000-000000000002`.

```sh
docker compose down -v && docker compose up -d --wait --build
cd frontend && npm run test:e2e:integrated       # Playwright em http://localhost:8080, sem dublê
```

Esperado: o T33 passa (login e logout; organizador cria e publica evento e atividade; participante e admin recebem acesso negado) e todas as respostas de `/api/` são válidas segundo `contracts/http/core.openapi.yaml`. Rodar 3 vezes seguidas a partir de `down -v` (SC-001).

## D. Os mesmos fluxos sem a UI (FR-019)

```sh
# token do organizador (o fluxo password é só para este roteiro; o cliente eventhub-web não o permite)
TOKEN=...   # obter pelo navegador (DevTools → sessionStorage) ou por um cliente de teste do realm
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/me/organizations
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"title":"Semana de TI","description":"Aberta ao público","startsAt":"2026-12-01T09:00:00-03:00","endsAt":"2026-12-03T18:00:00-03:00"}' \
  http://localhost:8080/api/organizations/10000000-0000-4000-8000-000000000001/events
curl -s -X POST -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/events/<eventId>/publish
```

O detalhe de cada operação está em [`contracts/http/core.openapi.yaml`](../../contracts/http/core.openapi.yaml).
