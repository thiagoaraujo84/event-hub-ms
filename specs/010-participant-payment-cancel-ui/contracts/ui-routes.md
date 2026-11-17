# Contratos da S14

## 1. HTTP (sem mudança de contrato)

A S14 não altera nenhum contrato HTTP de serviço. Ela passa a consumir, além do que a S13 já consome ([ui-routes da S13](../../008-participant-web-ui/contracts/ui-routes.md)):

| Operação | Contrato | Usada em |
|---|---|---|
| `POST /api/registrations` (atividade paga) | [`registrations.openapi.yaml`](../../../contracts/http/registrations.openapi.yaml) | `/event` |
| `POST /api/registrations/{registrationId}/cancel` | `registrations.openapi.yaml` | `/event`, `/registrations` |
| `GET /api/registrations/{registrationId}/payment` | [`payments.openapi.yaml`](../../../contracts/http/payments.openapi.yaml) | `/event`, `/registrations` |

Toda operação é exercitável por `curl` com um token do Keycloak (FR-019; ver [quickstart.md](../quickstart.md), passo 5). No E2E integrado, `/api/registrations/{id}/payment` é validado contra o contrato de Pagamentos e o restante de `/api/registrations/**` contra o de Inscrições, seguindo o roteamento do Gateway.

## 2. Rotas da interface

As rotas não mudam (`/`, `/event?id=`, `/registrations`). O que muda:

- **`/event?id=`:** atividade paga oferece "Inscrever-se" e "Entrar na lista de espera" como a gratuita. Cada inscrição exibida mostra o pagamento (quando houver) e "Cancelar inscrição" (quando couber).
- **`/registrations`:** cada inscrição mostra o pagamento e "Cancelar inscrição" (quando couber).
- **Ambas:** consulta periódica enquanto houver inscrição `PENDING_PAYMENT` ou `WAITLISTED` na tela.

## 3. Textos estáveis para os testes de ponta a ponta

Acrescentam-se aos textos da S13. O texto "Inscrição paga em breve pela interface" deixa de existir.

- **Inscrição paga:** no diálogo de confirmação, o preço (ex.: "R$ 25,00") e "A vaga fica reservada até o prazo de pagamento e só é confirmada após o pagamento aprovado."
- **Pagamento:** "Gerando cobrança…", "Pagar até {data e hora}", link "Pagar fatura" (abre em nova aba), link "Ver fatura", "Prazo encerrado; aguardando o sistema", "Link de pagamento indisponível no momento".
- **Cancelamento:** botão "Cancelar inscrição"; diálogo com nome acessível que inclui o título da atividade; botões "Confirmar cancelamento" e "Voltar". Textos de efeito:
  - "Você sairá da lista de espera."
  - "Sua vaga será liberada."
  - "Sua vaga será liberada. Não há estorno pelo sistema."
  - "Sua vaga será liberada e a fatura deixará de valer."
- **Recusas do cancelamento:** "A atividade já começou; não é mais possível cancelar.", "Inscrição não encontrada.", "Não foi possível cancelar. Tente de novo."
- **Consulta:** "Não foi possível atualizar; tentando de novo".
- **Escopo das asserções:** em "Minhas inscrições", cada inscrição é um `article` com nome acessível igual ao título da atividade, como as atividades em `/event`.

## 4. Página de fatura do stub do Asaas (infraestrutura de teste, FR-021a)

Não é contrato público e não tem OpenAPI. Ela existe só no `asaas-stub` (Compose local e testes), no endereço que o stub põe em `invoiceUrl`: `{STUB_PUBLIC_URL}/i/{id}`.

| Rota | Resposta |
|---|---|
| `GET /i/{id}` cobrança pendente | 200, HTML com o título "Fatura {id}", o valor em reais, o vencimento e o botão "Pagar" |
| `GET /i/{id}` cobrança paga | 200, HTML com "Fatura paga" |
| `GET /i/{id}` desconhecida ou removida | 404, HTML com "Fatura inexistente" |
| `POST /i/{id}/pay` pendente | marca paga, entrega `PAYMENT_CONFIRMED` ao webhook (como `/__stub/payments/{id}/pay`) e responde 303 para `/i/{id}` |
| `POST /i/{id}/pay` paga | 303 para `/i/{id}`, sem novo webhook |
| `POST /i/{id}/pay` desconhecida ou removida | 404, "Fatura inexistente", sem webhook |

Sem `access_token` (o link de fatura do Asaas também é público). Sem script nem recurso externo. Sem dado pessoal.
