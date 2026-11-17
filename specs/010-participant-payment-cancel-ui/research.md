# Research: Interface web C — pagamento e cancelamento pelo participante (S14)

Decisões da Fase 0. Cada item resolve uma incógnita do Technical Context do [plan.md](plan.md). As decisões da S12 e da S13 valem sem mudança: exportação estática, sessão OIDC, cliente `apiFetch` com tipos gerados, chave de idempotência por intenção, `participationView`, mapeamento de recusas e dublê MSW. Ver [`specs/001-organizer-web-ui/research.md`](../001-organizer-web-ui/research.md) e [`specs/008-participant-web-ui/research.md`](../008-participant-web-ui/research.md).

## R1. Contratos usados e tipos gerados

- **Decisão:** a UI passa a consumir também `contracts/http/payments.openapi.yaml`. O `openapi-typescript` gera `src/api/payments.schema.d.ts`; `gen:types` e `check:types` passam a tratar os três arquivos. O tipo `Paths` do `apiFetch` vira `CorePaths & RegistrationsPaths & PaymentsPaths` (os caminhos não colidem). Operações novas para a UI:

| Operação | Contrato | Uso |
|---|---|---|
| `POST /api/registrations/{registrationId}/cancel` | Inscrições | cancelar (FR-011 a FR-014) |
| `GET /api/registrations/{registrationId}/payment` | Pagamentos | prazo, estado da cobrança e link da fatura (FR-004 a FR-007) |

  `POST /api/registrations` (agora também para atividade paga), `GET /api/registrations` e a disponibilidade continuam como na S13.
- **Justificativa:** nenhuma operação nova de backend é necessária (Assumptions da spec). O Gateway já roteia `/api/registrations/*/payment` para Pagamentos antes da rota de Inscrições (research R14 da S4).
- **Compatibilidade com a S5 (PR #35):** ela sobe os contratos para `payments` v0.2.0 (campo opcional `reason`, estados `REJECTED`, `EXPIRED` e `FAILED` produzidos) e `registrations` v0.4.0, mudanças compatíveis. A UI não lê `reason`. O PR #35 entrou em `develop` antes desta spec; a mesclagem regenerou os tipos (`npm run gen:types`), e o `check:types` acusa a divergência se isso faltar.
- **Alternativa:** um campo `invoiceUrl` em `Registration`. Rejeitado: o link é dado de Pagamentos, e Inscrições não o conhece (ADR-002, ADR-005).

## R2. Inscrição paga: o que muda em `participationView`

- **Decisão:** o ramo `paid` (sem ação) sai. Atividade paga segue a mesma árvore da gratuita: `register` com vaga, `waitlist` se lotada com fila, `full`, `notOpen`, `closed` e `pending`. A visão passa a carregar `paid: boolean`, que o `RegisterDialog` usa para mostrar o preço e o aviso de reserva por tempo limitado (FR-002). O texto "Inscrição paga em breve pela interface" deixa de existir.
- **Justificativa:** as regras de vaga, janela e fila são as mesmas para atividade gratuita e paga (RF05, RF06); a única diferença visível é o desfecho `PENDING_PAYMENT`, que vem do backend.
- **Consequência:** o T34 conferia que a atividade D (paga) não tinha ação; o passo muda para conferir o preço e o botão "Inscrever-se" (sem clicar). O teste unitário do ramo `paid` é substituído.

## R3. Estado do pagamento exibido

- **Decisão:** para cada inscrição `PENDING_PAYMENT` e para cada `CONFIRMED` de atividade paga, a UI consulta `GET /registrations/{id}/payment`. A exibição é decidida por uma função pura `paymentView(registration, paymentResult)`:

| Inscrição | Resposta de Pagamentos | Exibição |
|---|---|---|
| `PENDING_PAYMENT` | 404 (ainda sem notícia) ou `PENDING_CREATION` | "Gerando cobrança…" + "Pagar até {expiresAt}" |
| `PENDING_PAYMENT` | `CHARGE_CREATED` com `invoiceUrl` | link "Pagar fatura" (nova aba) + "Pagar até {expiresAt}" |
| `PENDING_PAYMENT` | outro estado sem link (`FAILED`, `CANCELLED`…) | "Gerando cobrança…"; o desfecho vem de Inscrições |
| `PENDING_PAYMENT` | rede, 5xx | "Link de pagamento indisponível no momento" + "Tentar de novo" (FR-017) |
| qualquer | 403 | "Acesso negado" (padrão da S12, FR-016), sem link e sem "Tentar de novo" |
| qualquer | 401 | não chega à tela: o `useApi` renova a sessão ou leva ao login (S12) |
| `CONFIRMED` (paga) | `APPROVED` com `invoiceUrl` | link "Ver fatura" |
| `CONFIRMED` (paga) | qualquer outra resposta ou erro | nada (sem mensagem de erro: o estado já é o final) |
| terminais | — | nenhuma consulta |

- **Justificativa:** 404 é o estado normal dos primeiros instantes, antes de Pagamentos consumir `payment.requested.v1` (quickstart da S4, passo 3), e não erro (FR-005). O prazo exibido é o `expiresAt` da inscrição (Inscrições é dona do prazo, RN08); o `expiresAt` de Pagamentos é igual e não é lido. O link vem só de Pagamentos (FR-006), em `<a target="_blank" rel="noopener noreferrer">`.
- **Prazo vencido com a tela aberta:** se `agora > expiresAt` e a inscrição continua `PENDING_PAYMENT`, a UI mostra "Prazo encerrado; aguardando o sistema", esconde o link e continua consultando (Edge Cases). A UI não muda o estado (FR-022).

## R4. Atualização automática por consulta

- **Decisão:** um hook `usePolling(refresh, active, intervalMs = 3000)` chama `refresh` a cada 3 s enquanto `active` for verdadeiro e a aba estiver visível (`document.visibilityState`), e também ao voltar a ela. Ele para ao desmontar. `active` é "há na tela inscrição `PENDING_PAYMENT` ou `WAITLISTED`". A consulta entra em duas etapas: na US1, só com `PENDING_PAYMENT`, para que o link apareça sem recarregar; na US2, também com `WAITLISTED`, junto com a recarga da disponibilidade. Cada ciclo consulta `GET /api/registrations` e, só para as inscrições `PENDING_PAYMENT`, o pagamento. Na página do evento, o ciclo também recarrega a disponibilidade das atividades cuja inscrição mudou de estado.
- **Erros no ciclo:** são ignorados enquanto houver dado exibido (Edge Cases: não apagam o estado). Depois de 3 falhas seguidas, aparece o aviso discreto "Não foi possível atualizar; tentando de novo".
- **Justificativa:** 3 s cumpre com folga os 30 s do FR-009 e do SC-003, mesmo com a latência da Saga (Outbox, broker e webhook). É uma chamada por inscrição pendente, num protótipo com poucas inscrições por pessoa. Uma única chamada de lista cobre a fila e a promoção.
- **Alternativas:** SSE ou WebSocket (fora de escopo pela spec, e o Gateway e o Nginx teriam de expor um canal novo, ADR-010); `refetchInterval` de uma biblioteca de dados (dependência nova sem necessidade, YAGNI).

## R5. Cancelamento

- **Decisão:** um `CancelDialog` (HeroUI v3 `AlertDialog`) é usado em "Minhas inscrições" e na página do evento. Ele aparece em inscrições `CONFIRMED`, `PENDING_PAYMENT` e `WAITLISTED` cujo `activity.startsAt` (Núcleo) ainda está no futuro. Se a atividade não estiver mais na programação (FR-016), a ação aparece mesmo assim e o backend decide (FR-022). O texto do efeito depende do estado e do preço:

| Situação | Texto do efeito |
|---|---|
| `WAITLISTED` | "Você sairá da lista de espera." |
| `CONFIRMED` gratuita | "Sua vaga será liberada." |
| `CONFIRMED` paga | "Sua vaga será liberada. Não há estorno pelo sistema." |
| `PENDING_PAYMENT` | "Sua vaga será liberada e a fatura deixará de valer." |

  Botões: "Confirmar cancelamento" e "Voltar". Enquanto o pedido está em andamento, a ação fica bloqueada; não há chave de idempotência porque a operação já é idempotente (200 em inscrição já `CANCELLED`).
- **Recusas** (FR-014), pelo `type` do Problem, no mesmo módulo `registration-errors.ts`:

| Status / type | Mensagem | Depois |
|---|---|---|
| 422 `cancellation-closed` | "A atividade já começou; não é mais possível cancelar." | recarrega as inscrições |
| 404 | "Inscrição não encontrada." | recarrega as inscrições |
| 403 / 401 | padrão da S12 | — |
| rede / 5xx | "Não foi possível cancelar. Tente de novo." | mantém o diálogo aberto |

- **Depois do 200:** a inscrição devolvida (`CANCELLED`) substitui a local, e a disponibilidade da atividade é recarregada (FR-013). Uma nova inscrição na mesma atividade usa uma nova intenção e uma nova chave (FR-015; o índice parcial de Inscrições só considera inscrições ativas).

## R6. Página de fatura do stub do Asaas (FR-021a)

- **Decisão:** o `asaas-stub` ganha duas rotas fora de `/v3` e de `/__stub`, sem `access_token`, como o link público de fatura do Asaas:
  - `GET /i/{id}`: HTML mínimo, com o título "Fatura {id}", o valor em reais, o vencimento (`dueDate`) e o estado. Cobrança pendente: botão "Pagar" (formulário `POST /i/{id}/pay`). Cobrança paga: "Fatura paga". Cobrança desconhecida ou removida (`DELETE /v3/payments/{id}`): status 404 e "Fatura inexistente".
  - `POST /i/{id}/pay`: chama o mesmo `pay(id)` do controle `/__stub/payments/{id}/pay`, que marca a cobrança `CONFIRMED` e entrega `PAYMENT_CONFIRMED` ao webhook com o token, e responde 303 para `GET /i/{id}`. Cobrança já paga: 303, sem novo webhook (um segundo clique ou o reenvio do formulário não duplica o aviso). Cobrança removida: 404 "Fatura inexistente", sem webhook.
- **Endereço público do link:** hoje `invoiceUrl = rootUrl() + "/i/" + id`, com `rootUrl()` = `http://localhost:{porta interna}`. Isso só funciona no navegador porque a porta publicada no Compose coincide com a interna (8090). Uma variável `STUB_PUBLIC_URL` (padrão: o `rootUrl()` atual) passa a formar o link. No Compose ela é `http://localhost:${ASAAS_STUB_PORT:-8090}`, então mudar a porta publicada não quebra o link. Os testes Java continuam com o padrão.
- **Escopo:** o HTML escapa os valores, tem estilo inline, não usa script e não tem dependência nova. A página é infraestrutura de teste, não contrato (FR-021a); por isso é descrita só no PRD §16.3, no README e no quickstart, sem OpenAPI.
- **Test-first:** casos novos em `AsaasStubTest`: a página mostra o valor e "Pagar"; o POST entrega o webhook e a página passa a "Fatura paga"; a cobrança removida mostra "Fatura inexistente" com 404; `STUB_PUBLIC_URL` aparece no `invoiceUrl`.
- **Alternativas:** controle por `/__stub/payments/{id}/pay` fora do navegador (opção B da clarificação, rejeitada). Redirecionar o link para uma página do frontend (rejeitado: misturaria dublê e build, contra o FR-020).

## R7. Dados e roteiro do T35

- **Decisão:** como no T34 (R11 da S13), o teste cria os dados pela API, de dentro do navegador autenticado como organizador: um evento publicado com duas atividades pagas abertas, `registrationOpensAt` no passado e `startsAt` daqui a alguns dias.

| Atividade | Preço | Capacidade | Uso |
|---|---|---|---|
| P "Paga" | 25.00 | 5 | `participant@` inscreve-se, abre a fatura, paga no stub → "Confirmada" |
| Q "Paga para cancelar" | 30.00 | 1 | `participant@` inscreve-se e cancela aguardando pagamento → "Cancelada"; a vaga volta (0 → 1 livre) e o link antigo mostra "Fatura inexistente" |

  Passos da P: "Aguardando pagamento" com prazo → link "Pagar fatura" (até 30 s) → `context.waitForEvent('page')` abre a aba do stub → a aba da interface continua "Aguardando pagamento" → "Pagar" na aba do stub → "Fatura paga" → na aba da interface, sem `reload`, "Confirmada" (até 30 s) e o link "Ver fatura". Passos da Q: guardar o `href` do link, cancelar por "Minhas inscrições", ver "Cancelada" e "1 de 1 vagas livres" na página do evento, e abrir o `href` guardado: "Fatura inexistente" (até 30 s, o tempo de Pagamentos consumir `registration.cancelled.v1`).
- **Contrato no E2E:** toda resposta `/api/*` é validada contra o contrato de quem a serve; a regra de roteamento ganha `/registrations/*/payment` → Pagamentos. As respostas do stub não são `/api/*` e não entram nessa validação.
- **Cobertura complementar no stack real** (`cancel-waitlist.spec.ts`, também `integrated`, fora do T35): uma atividade paga de capacidade 1 é lotada por `participant2@`, e `participant@` entra na fila. Ele cancela a fila de outra atividade gratuita (US3, "sair da fila"). Quando `participant2@` cancela, `participant@` vê, sem recarregar, "Aguardando pagamento" com o link (US4).

## R8. Dublê MSW e testes de componente

- **Decisão:** o dublê ganha os handlers `POST /registrations/{id}/cancel` (com 422 `cancellation-closed` depois de `startsAt` e liberação da vaga com promoção do primeiro da fila) e `GET /registrations/{id}/payment`. A inscrição paga nasce `PENDING_PAYMENT`. O pagamento começa em 404, passa a `CHARGE_CREATED` com `invoiceUrl` depois de alguns segundos, e é aprovado por um controle do dublê (só em teste e em `next dev`). O teste de contrato valida esses handlers contra `registrations.openapi.yaml` e `payments.openapi.yaml`.
- **Testes de componente** com timers falsos do Vitest: polling (para quando não há pendência; não apaga o estado em erro), `paymentView` em todos os ramos, `CancelDialog` (textos por situação, recusas e bloqueio durante o pedido) e o `RegisterDialog` com preço.
- **Justificativa:** a S13 já valida o dublê contra os contratos; o T35 e o `cancel-waitlist` continuam sendo o aceite, só no projeto `integrated` (FR-020, FR-021).

## R9. Documentação

- **Decisão:** a S14 não muda backend, eventos nem contratos públicos. O PR atualiza:
  - PRD §15: RI01, RF05 a RF07 e RN02/RN04 ganham T35 e S14;
  - PRD §9.1: a UI consome também o contrato de Pagamentos;
  - PRD §16.3 (modos de execução) e README: a página de fatura local do stub;
  - `README.md` e `CLAUDE.md`: estado do repositório e o aceite do T35.
- ADR e diagrama C4 não mudam: Frontend → Nginx → Gateway → Pagamentos já está no C4, e o stub não é contêiner de produção.
