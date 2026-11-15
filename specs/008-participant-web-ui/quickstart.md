# Quickstart: Interface web B — jornada do participante (S13)

Roteiros para validar a S13. Não há migração nesta spec, então não há conferência de `flyway_schema_history`.

## 0. Pré-requisitos

- Docker com o Compose do repositório; Node 24 em `frontend/` (`npm ci`).
- `.env` criado a partir do `.env.example` (`SEED_USER_PASSWORD` é usado pelos testes).
- **Realm atualizado:** a S13 acrescenta `participant2@eventhub.local` ao seed. O realm só é importado na criação do banco, então, se o Compose já estava no ar antes desta branch:

  ```bash
  docker compose down -v
  docker compose up -d --build --wait
  ```

## 1. Verificações locais (sem stack)

Em `frontend/`:

```bash
npm run check:types        # core.schema.d.ts e registrations.schema.d.ts conferem com os contratos
npm run lint
npm test                   # unitários (participationView, rótulos, recusas), componentes e contrato do dublê
npm run build && npm run check:no-mock
```

Esperado: tudo verde; o teste de contrato valida as respostas do dublê de Inscrições contra `registrations.openapi.yaml`.

## 2. Desenvolvimento com dublê (não é aceite)

```bash
cd frontend && npm run dev   # NEXT_PUBLIC_API_MOCKING=enabled; Keycloak real do Compose
```

Entrar como `participant@eventhub.local`. A página inicial mostra a programação do seed do dublê, e é possível inscrever-se em atividade gratuita.

## 3. Aceite T34 (stack real)

Com o Compose no ar (passo 0):

```bash
cd frontend && npm run test:e2e:integrated
```

O T34 (`tests/e2e/t34.spec.ts`) executa:

1. Como `organizer@`, pela API dentro do navegador: cria e publica um evento com as atividades A (gratuita, 5 vagas), B (gratuita, 1 vaga, sem fila), C (gratuita, 1 vaga, com fila) e D (paga, R$ 25,00). Espera a disponibilidade das quatro responder 200 (até 30 s).
2. Como `participant2@`, pela UI: inscreve-se em B e em C → "Confirmada".
3. Como `participant@`, pela UI:
   - A programação lista o evento, e a página do evento mostra as quatro atividades com horário, preço e vagas.
   - A: "Inscrever-se" → "Confirmar inscrição" → "Confirmada", e as vagas livres passam de 5 para 4.
   - B: "Lotada", sem ação (T34: atividade lotada exibe indisponibilidade).
   - C: "Entrar na lista de espera" → "Na lista de espera".
   - D: "R$ 25,00", sem ação.
   - "Minhas inscrições" mostra A "Confirmada" e C "Na lista de espera", e nenhuma inscrição de `participant2@`.
4. Como `organizer@`: não vê "Minhas inscrições" nem "Inscrever-se".
5. Toda resposta `/api/*` observada é validada contra o contrato do serviço que a serve.

Critério (SC-001): 3 execuções seguidas verdes a partir de `docker compose down -v && docker compose up -d --build --wait`.

Também é preciso que a suíte integrada da S12 (T33 e demais) continue verde: a página inicial mudou para quem está autenticado.

## 4. Os mesmos fluxos pela API (RI01)

Com um token de participante (como nos smokes, `scripts/s2-smoke.sh`):

```bash
curl -s localhost:8080/api/events -H "Authorization: Bearer $P1"
curl -s "localhost:8080/api/activities?eventId=$EVENT" -H "Authorization: Bearer $P1"
curl -s localhost:8080/api/activities/$ACT/availability -H "Authorization: Bearer $P1"
curl -s -X POST localhost:8080/api/registrations -H "Authorization: Bearer $P1" \
  -H 'content-type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"activityId\":\"$ACT\"}"
curl -s localhost:8080/api/registrations -H "Authorization: Bearer $P1"
```

Esperado: os mesmos dados e estados exibidos pela UI.

## 5. Segredos

```bash
scripts/check-secrets.sh
```

Esperado: nenhum segredo no repositório nem no bundle (o realm usa `${SEED_USER_PASSWORD}`).
