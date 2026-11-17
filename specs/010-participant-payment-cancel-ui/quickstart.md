# Quickstart: Interface web C — pagamento e cancelamento pelo participante (S14)

Roteiros para validar a S14. Não há migração nesta spec, então não há conferência de `flyway_schema_history` nem de `alembic_version`. O realm não muda.

## 0. Pré-requisitos

- Docker com o Compose do repositório, Node 24 em `frontend/` (`npm ci`) e JDK 25 (`.sdkmanrc`).
- `.env` criado a partir do `.env.example`, com `ASAAS_*` apontando para o stub (padrão). `SEED_USER_PASSWORD` é usado pelos testes.
- O stub mudou (página de fatura), então suba o Compose reconstruindo as imagens:

  ```bash
  docker compose up -d --build --wait
  ```

## 1. Verificações locais (sem stack)

Na raiz:

```bash
./mvnw -pl asaas-stub verify   # AsaasStubTest: página de fatura, pagamento pelo formulário, fatura removida, STUB_PUBLIC_URL
```

Em `frontend/`:

```bash
npm run check:types        # core, registrations e payments conferem com os contratos
npm run lint
npm test                   # paymentView, canCancel, usePolling (timers falsos), CancelDialog, RegisterDialog pago, dublê vs. contratos
npm run build && npm run check:no-mock
```

Resultado esperado: tudo verde. O teste de contrato valida os handlers de cancelamento e de pagamento do dublê contra `registrations.openapi.yaml` e `payments.openapi.yaml`.

## 2. Página de fatura do stub (manual)

Com o Compose no ar, crie uma inscrição paga pela UI ou pela API (passo 5) e pegue o `invoiceUrl` em `GET /api/registrations/{id}/payment`:

1. Abra o `invoiceUrl` (`http://localhost:8090/i/pay_…`) no navegador → "Fatura pay_…", valor, vencimento e o botão "Pagar".
2. Clique em "Pagar" → "Fatura paga". Em até 30 s, a inscrição fica `CONFIRMED` e o pagamento `APPROVED`.
3. Cancele outra inscrição paga pendente e reabra o link dela → "Fatura inexistente" (404), em até 30 s.

## 3. Desenvolvimento com dublê (não é aceite)

```bash
cd frontend && npm run dev   # NEXT_PUBLIC_API_MOCKING=enabled; Keycloak real do Compose
```

Entre como `participant@eventhub.local` e inscreva-se numa atividade paga do seed do dublê. Você vê "Gerando cobrança…" e, em seguida, "Pagar fatura". O controle do dublê aprova o pagamento, e a tela passa a "Confirmada" sem recarregar. "Cancelar inscrição" funciona nas três situações.

## 4. Aceite T35 (stack real)

Com o Compose no ar (passo 0):

```bash
cd frontend && npm run test:e2e:integrated
```

O T35 (`tests/e2e/t35.spec.ts`) executa:

1. Como `organizer@`, pela API dentro do navegador: cria e publica um evento com P (paga, R$ 25,00, 5 vagas) e Q (paga, R$ 30,00, 1 vaga). Espera a disponibilidade das duas responder 200 (até 30 s).
2. Como `participant@`, na atividade P:
   - "Inscrever-se" → o diálogo mostra "R$ 25,00" e o aviso de reserva → "Confirmar inscrição" → "Aguardando pagamento" com "Pagar até …".
   - O link "Pagar fatura" aparece (até 30 s). Ao abri-lo, a aba do stub mostra a fatura, e a aba da interface continua "Aguardando pagamento".
   - "Pagar" na aba do stub → "Fatura paga" → na aba da interface, sem recarregar, "Confirmada" (até 30 s) e "Ver fatura".
3. Na atividade Q: inscrever-se → "Aguardando pagamento", com o link guardado. Em "Minhas inscrições": "Cancelar inscrição" → "Sua vaga será liberada e a fatura deixará de valer." → "Confirmar cancelamento" → "Cancelada".
4. Na página do evento, Q mostra "1 de 1 vagas livres" e P continua "Confirmada".
5. Reabrir o link guardado de Q → "Fatura inexistente" (até 30 s).
6. Toda resposta `/api/*` observada é validada contra o contrato do serviço que a serve.

O `cancel-waitlist.spec.ts` (também `integrated`) cobre o seguinte:

- sair da lista de espera (US3);
- a promoção de `participant@` a "Aguardando pagamento" com o link, sem recarregar, quando `participant2@` cancela a vaga de uma atividade paga (US4).

Critério (SC-001): 3 execuções seguidas verdes a partir de `docker compose down -v && docker compose up -d --build --wait`. A suíte integrada inteira (T33, T34 ajustado, T35 e demais) precisa ficar verde.

## 5. Os mesmos fluxos pela API (RI01)

Com um token de participante (como nos smokes, `scripts/s4-smoke.sh`):

```bash
# inscrição paga
curl -s -X POST localhost:8080/api/registrations -H "Authorization: Bearer $P1" \
  -H 'content-type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"activityId\":\"$PAID\"}"
# prazo e link (404 ou PENDING_CREATION nos primeiros segundos)
curl -s localhost:8080/api/registrations/$REG/payment -H "Authorization: Bearer $P1"
# estado
curl -s localhost:8080/api/registrations/$REG -H "Authorization: Bearer $P1"
# cancelamento
curl -s -X POST localhost:8080/api/registrations/$REG/cancel -H "Authorization: Bearer $P1"
```

Resultado esperado: os mesmos dados e estados exibidos pela UI.

## 6. Segredos

```bash
scripts/check-secrets.sh
```

Resultado esperado: nenhum segredo no repositório nem no bundle. `STUB_PUBLIC_URL` não é segredo.

## 7. Evidências (2026-11-14)

- `./mvnw -pl asaas-stub verify`: 14 testes verdes (página de fatura, pagamento pelo formulário com um único webhook, fatura removida, `STUB_PUBLIC_URL`, escape de HTML).
- `npm run check:types`, `npm run lint`, `npm test` (29 arquivos, 291 testes), `npm run build && npm run check:no-mock`: verdes.
- Aceite (SC-001): `docker compose down -v && docker compose up -d --build --wait` seguido de 3 execuções seguidas de `npm run test:e2e:integrated`, com 19/19 verdes em cada uma (T33, T34 ajustado, T35, `cancel-waitlist`, layout em 360 px e os demais). O T35 levou de 15 a 19 s por execução, e o `cancel-waitlist` cerca de 10 s (SC-003, SC-004).
- `scripts/check-secrets.sh`: nenhum vazamento no histórico, nos arquivos atuais nem nos logs do Compose.
- Fluxos pela API (§5): exercitados nos próprios E2E por `apiAs`, com o token da sessão: inscrição paga, `GET /registrations/{id}/payment`, cancelamento, e 404 para pagamento e cancelamento alheios.
- Observação de ambiente: na primeira subida após `down -v`, o `rabbitmq-init` falhou uma vez (`exit 65`, API de gerenciamento ainda indisponível); um segundo `docker compose up -d --wait` concluiu. A falha é anterior à S14.
- Observação de ambiente: o `.env` local tinha `ASAAS_BASE_URL` apontando para o Sandbox com a chave do stub, e as cobranças falhavam. Voltou ao padrão do `.env.example` (`http://asaas-stub:8090/v3`).

### Revalidação após o merge com a `develop` (S5 e S10 já nela), 2026-11-17

- `./mvnw -pl asaas-stub verify`: 15 testes verdes.
- `npm run check:types` (quatro contratos), `npm run lint`, `npm test` (297 testes), `npm run build && npm run check:no-mock`: verdes.
- Aceite (SC-001): `docker compose down -v && docker compose up -d --build --wait` (13 serviços saudáveis, incluindo `reports`), seguido de 3 execuções seguidas de `npm run test:e2e:integrated`: 19/19 verdes em cada uma, com `ASAAS_BASE_URL` no stub.
- `scripts/check-secrets.sh`: a primeira rodada **falhou nos logs do Compose**: o `jboss-logging` padrão do Keycloak registrava `LOGIN_ERROR` com `username="organizer@eventhub.local"` (3 linhas, uma por execução do teste "credenciais inválidas"). Correção na origem: `"eventsListeners": []` em `infra/keycloak/eventhub-realm.json` (PRD §5.2 e CLAUDE.md atualizados). Após `down -v` e 3 execuções seguidas de `test:e2e:integrated` (19/19 cada), 0 linhas com `@eventhub.local` e 0 `LOGIN_ERROR` nos logs do Keycloak, e o script termina com "OK: nenhuma ocorrência".
- Observação de ambiente: o primeiro `docker compose up --build` falhou por disco virtual do Docker cheio (9,7 GB; `Bus error` no `next build`, `EOF` do builder); resolvido liberando o cache de build.
