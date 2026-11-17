#!/usr/bin/env bash
# T03/T04/T05/T26/T11/T12: executa o roteiro do quickstart da S4 (passos 3 e 4) contra o Compose já no ar, com o stub do
# Asaas, e depois as regressões da S2 e da S3.
set -euo pipefail
# grep -q em pipeline sai no primeiro acerto e o pipefail transforma o SIGPIPE de quem escreve em falha: use grep >/dev/null

cd "$(dirname "$0")/.."
set -a; source "${ENV_FILE:-.env}"; set +a

BASE="http://localhost:${PUBLIC_PORT:-8080}"
KC="http://localhost:${PUBLIC_PORT:-8080}/auth"
PAY="http://localhost:${PAYMENTS_PORT:-8083}"
STUB="http://localhost:${ASAAS_STUB_PORT:-8090}"
RABBIT="http://localhost:15672"
DEMO=10000000-0000-4000-8000-000000000001
P1_ID=00000000-0000-4000-8000-000000000001
CORR=44444444-4444-4444-8444-444444444444
fails=0

check() { # descrição esperado obtido
  if [ "$2" = "$3" ]; then echo "ok   $1 ($3)"; else echo "FALHA $1: esperado $2, obtido $3"; fails=$((fails+1)); fi
}
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }
iso() { jq -nr "now+$1|todate"; }
wait_for() { # descrição esperado comando...: repete o comando por até 30 s
  local desc="$1" want="$2" got=""; shift 2
  for _ in $(seq 1 30); do got=$("$@"); [ "$got" = "$want" ] && break; sleep 1; done
  check "$desc" "$want" "$got"
}

admin_token=$(curl -s "$KC/realms/master/protocol/openid-connect/token" -d grant_type=password -d client_id=admin-cli \
  -d "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
kc_admin() { curl -s -H "Authorization: Bearer $admin_token" -H 'content-type: application/json' "$@"; }
kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/clients" \
  -d '{"clientId":"smoke-client","publicClient":true,"directAccessGrantsEnabled":true,"standardFlowEnabled":false}' || true

ensure_participant() { # nome (idempotente, com cadastro completo para a cobrança)
  local user="$1@eventhub.local" id
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users" -d "{\"username\":\"$user\",\"email\":\"$user\",\"emailVerified\":true,\"enabled\":true,\"firstName\":\"S\",\"lastName\":\"Smoke\",\"attributes\":{\"cpfCnpj\":[\"52998224725\"],\"postalCode\":[\"01310100\"],\"address\":[\"Rua A\"],\"addressNumber\":[\"1\"],\"province\":[\"Centro\"],\"cityName\":[\"Sao Paulo\"],\"state\":[\"SP\"]},\"credentials\":[{\"type\":\"password\",\"value\":\"$SEED_USER_PASSWORD\",\"temporary\":false}]}" || true
  id=$(kc_admin "$KC/admin/realms/eventhub/users?exact=true&username=$user" | jq -r '.[0].id')
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users/$id/role-mappings/realm" \
    -d "[$(kc_admin "$KC/admin/realms/eventhub/roles/PARTICIPANT")]"
}
for p in smoke-p2 smoke-p3 smoke-p4 smoke-p5; do ensure_participant "$p"; done

tok() {
  curl -s "$KC/realms/eventhub/protocol/openid-connect/token" -d grant_type=password -d client_id=smoke-client \
    -d "username=$1@eventhub.local" --data-urlencode "password=$SEED_USER_PASSWORD" | jq -r .access_token
}
P1=$(tok participant); P2=$(tok smoke-p2); P3=$(tok smoke-p3); P4=$(tok smoke-p4); P5=$(tok smoke-p5); O=$(tok organizer)
auth() { echo "Authorization: Bearer $1"; }
json='content-type: application/json'
reg() { # token atividade chave [cabeçalhos extras...]
  local t="$1" a="$2" k="$3"; shift 3
  curl -s -w '\n%{http_code}' -X POST "$BASE/api/registrations" -H "$(auth "$t")" -H "$json" -H "Idempotency-Key: $k" "$@" \
    -d "{\"activityId\":\"$a\"}"
}
cancel() { curl -s -w '\n%{http_code}' -X POST "$BASE/api/registrations/$2/cancel" -H "$(auth "$1")"; }
status_of() { tail -n1 <<<"$1"; }
json_of() { sed '$d' <<<"$1"; }
reserved() { body "$BASE/api/activities/$1/availability" -H "$(auth "$P1")" | jq -r .reserved; }
state() { body "$BASE/api/registrations/$2" -H "$(auth "$1")" | jq -r .status; }
payment() { body "$BASE/api/registrations/$2/payment" -H "$(auth "$1")"; }
payment_status() { payment "$1" "$2" | jq -r '.status // "none"'; }
type_is() { json_of "$1" | jq -r --arg t "$2" '(.type|endswith("/" + $t)) // false | if . then "yes" else "no" end'; }
stub_state() { body "$STUB/__stub/state"; }
charge_of() { stub_state | jq -c --arg r "$1" '[.payments[]|select(.externalReference==$r)]'; }

# filas de inspeção: só para ler as mensagens (quickstart, passo 2)
for ex in registrations payments; do
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H "$json" "$RABBIT/api/queues/%2F/debug.$ex-events" -d '{"durable":false}' >/dev/null
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/bindings/%2F/e/$ex.events/q/debug.$ex-events" \
    -d '{"routing_key":"#"}' >/dev/null
done
messages() { # fila agregado: envelopes do agregado (ou de payload.registrationId), na ordem da fila
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/queues/%2F/debug.$1-events/get" \
    -d '{"count":2000,"ackmode":"ack_requeue_true","encoding":"auto"}' \
    | jq -c --arg id "$2" '[.[].payload|fromjson|select(.aggregateId==$id or .payload.registrationId==$id)]'
}
count_type() { messages "$1" "$2" | jq --arg t "$3" '[.[]|select(.type==$t)]|length'; }

echo "1) organizer cria e publica evento e atividades pagas (50.00)"
ev="{\"title\":\"Evento S4\",\"description\":\"Descrição\",\"startsAt\":\"$(iso 10)\",\"endsAt\":\"$(iso 432000)\"}"
EID=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev" | jq -r .eventId)
check "publicar evento" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")")"
new_activity() { # título capacidade fila
  local id
  id=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "{\"title\":\"$1\",\"startsAt\":\"$(iso 172800)\",\"endsAt\":\"$(iso 180000)\",\"price\":\"50.00\",\"capacity\":$2,\"registrationOpensAt\":\"$(iso -3600)\",\"registrationClosesAt\":\"$(iso 86400)\",\"waitlistEnabled\":$3}" | jq -r .activityId)
  [ "$(code -X POST "$BASE/api/activities/$id/publish" -H "$(auth "$O")")" = 200 ] || echo "FALHA publicar $1" >&2
  echo "$id"
}
A=$(new_activity "Paga A" 5 false); A2=$(new_activity "Paga A2" 5 false)
B=$(new_activity "Paga B" 1 true); C=$(new_activity "Paga C" 1 false)
for a in "$A" "$A2" "$B" "$C"; do
  wait_for "réplica de $a" 200 code "$BASE/api/activities/$a/availability" -H "$(auth "$P1")"
done

echo "2) P1 se inscreve em A: PENDING_PAYMENT com prazo, sem confirmação"
r1=$(reg "$P1" "$A" "s4-p1-$$" -H "X-Correlation-Id: $CORR"); R1=$(json_of "$r1" | jq -r .id)
check "201" 201 "$(status_of "$r1")"
check "PENDING_PAYMENT" PENDING_PAYMENT "$(json_of "$r1" | jq -r .status)"
check "expiresAt presente" yes "$(json_of "$r1" | jq -r 'if .expiresAt then "yes" else "no" end')"
check "reserved = 1" 1 "$(reserved "$A")"
wait_for "payment.requested.v1 de P1" 1 count_type registrations "$R1" payment.requested.v1
check "amount 50.00" 50.00 "$(messages registrations "$R1" | jq -r '[.[]|select(.type=="payment.requested.v1")][0].payload.amount')"
check "created.v1 com PENDING_PAYMENT" PENDING_PAYMENT \
  "$(messages registrations "$R1" | jq -r '[.[]|select(.type=="registration.created.v1")][0].payload.status')"
check "sem confirmed.v1" 0 "$(count_type registrations "$R1" registration.confirmed.v1)"

echo "3) a cobrança é criada e o participante obtém o link (T03)"
wait_for "pagamento CHARGE_CREATED em até 30 s" CHARGE_CREATED payment_status "$P1" "$R1"
check "invoiceUrl presente" yes "$(payment "$P1" "$R1" | jq -r 'if .invoiceUrl then "yes" else "no" end')"
check "inscrição continua PENDING_PAYMENT" PENDING_PAYMENT "$(state "$P1" "$R1")"
check "cobrança UNDEFINED com a inscrição como referência" UNDEFINED "$(charge_of "$R1" | jq -r '.[0].billingType')"
# vencimento = data de expiresAt em America/Sao_Paulo (UTC-3, sem horário de verão desde 2019; RN08)
due=$(json_of "$r1" | jq -r '.expiresAt | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601 - 10800 | strftime("%Y-%m-%d")')
check "dueDate = data de expiresAt em São Paulo" "$due" "$(charge_of "$R1" | jq -r '.[0].dueDate')"
check "um cliente de P1 no stub" 1 "$(stub_state | jq --arg p "$P1_ID" '[.customers[]|select(.externalReference==$p)]|length')"
ASAAS1=$(charge_of "$R1" | jq -r '.[0].id')

echo "4) consulta do pagamento: só o dono"
check "outro participante 404" 404 "$(code "$BASE/api/registrations/$R1/payment" -H "$(auth "$P2")")"
check "organizer 403" 403 "$(code "$BASE/api/registrations/$R1/payment" -H "$(auth "$O")")"
check "sem token 401" 401 "$(code "$BASE/api/registrations/$R1/payment")"

echo "5) webhook sem token ou com token errado: 401 sem efeito"
evt() { echo "{\"id\":\"$1\",\"event\":\"$2\",\"payment\":{\"id\":\"$3\"}}"; }
check "sem token" 401 "$(code -X POST "$BASE/api/webhooks/asaas" -H "$json" -d "$(evt evt-forged PAYMENT_CONFIRMED "$ASAAS1")")"
check "token errado" 401 "$(code -X POST "$BASE/api/webhooks/asaas" -H "$json" -H 'asaas-access-token: errado' \
  -d "$(evt evt-forged PAYMENT_CONFIRMED "$ASAAS1")")"
check "nada muda" CHARGE_CREATED "$(payment_status "$P1" "$R1")"

echo "6) o stub paga e o webhook aprova (T04)"
check "pagar no stub" 200 "$(body -X POST "$STUB/__stub/payments/$ASAAS1/pay" | jq -r .webhookStatus)"
wait_for "pagamento APPROVED" APPROVED payment_status "$P1" "$R1"
wait_for "inscrição CONFIRMED em até 30 s" CONFIRMED state "$P1" "$R1"
check "reserved continua 1" 1 "$(reserved "$A")"
wait_for "payment.approved.v1" 1 count_type payments "$R1" payment.approved.v1
wait_for "registration.confirmed.v1" 1 count_type registrations "$R1" registration.confirmed.v1
check "comprovante (link) em APPROVED" yes "$(payment "$P1" "$R1" | jq -r 'if .invoiceUrl then "yes" else "no" end')"

echo "7) repetição e tipo não tratado: 200 sem efeito (T05)"
hook() { code -X POST "$BASE/api/webhooks/asaas" -H "$json" -H "asaas-access-token: $ASAAS_WEBHOOK_TOKEN" -d "$1"; }
check "evento" 200 "$(hook "$(evt "evt-s4-$$" PAYMENT_CONFIRMED "$ASAAS1")")"
check "mesmo evento de novo" 200 "$(hook "$(evt "evt-s4-$$" PAYMENT_CONFIRMED "$ASAAS1")")"
check "PAYMENT_OVERDUE" 200 "$(hook "$(evt "evt-overdue-$$" PAYMENT_OVERDUE "$ASAAS1")")"
sleep 2
check "um único payment.approved.v1" 1 "$(count_type payments "$R1" payment.approved.v1)"

echo "8) segunda inscrição paga de P1 reutiliza o cliente (T26)"
R12=$(json_of "$(reg "$P1" "$A2" "s4-p1b-$$")" | jq -r .id)
wait_for "segunda cobrança criada" CHARGE_CREATED payment_status "$P1" "$R12"
check "ainda um cliente de P1" 1 "$(stub_state | jq --arg p "$P1_ID" '[.customers[]|select(.externalReference==$p)]|length')"

echo "9) P3 cancela uma inscrição paga: vaga liberada e cobrança removida"
R3=$(json_of "$(reg "$P3" "$A" "s4-p3-$$")" | jq -r .id)
wait_for "cobrança de P3 criada" CHARGE_CREATED payment_status "$P3" "$R3"
before=$(reserved "$A")
c3=$(cancel "$P3" "$R3")
check "cancelar 200" 200 "$(status_of "$c3")"
check "CANCELLED" CANCELLED "$(json_of "$c3" | jq -r .status)"
check "reserved cai em 1" $((before - 1)) "$(reserved "$A")"
wait_for "pagamento CANCELLED em até 30 s" CANCELLED payment_status "$P3" "$R3"
check "cobrança removida no stub" true "$(charge_of "$R3" | jq -r '.[0].deleted')"
check "sem link depois do cancelamento" no "$(payment "$P3" "$R3" | jq -r 'if .invoiceUrl then "yes" else "no" end')"

echo "10) fila paga: a promoção vai a PENDING_PAYMENT com novo pedido de cobrança"
R4=$(json_of "$(reg "$P4" "$B" "s4-p4-$$")" | jq -r .id)
r5=$(reg "$P5" "$B" "s4-p5-$$"); R5=$(json_of "$r5" | jq -r .id)
check "P5 WAITLISTED" WAITLISTED "$(json_of "$r5" | jq -r .status)"
sleep 2
check "sem payment.requested.v1 de P5" 0 "$(count_type registrations "$R5" payment.requested.v1)"
check "P4 cancela" 200 "$(status_of "$(cancel "$P4" "$R4")")"
check "P5 promovido a PENDING_PAYMENT" PENDING_PAYMENT "$(state "$P5" "$R5")"
check "prazo novo de P5" yes "$(body "$BASE/api/registrations/$R5" -H "$(auth "$P5")" | jq -r 'if .expiresAt then "yes" else "no" end')"
wait_for "promoted.v1 de P5 com PENDING_PAYMENT" PENDING_PAYMENT \
  sh -c "curl -su '$RABBITMQ_USER:$RABBITMQ_PASSWORD' -X POST -H '$json' '$RABBIT/api/queues/%2F/debug.registrations-events/get' \
    -d '{\"count\":2000,\"ackmode\":\"ack_requeue_true\",\"encoding\":\"auto\"}' \
    | jq -r --arg id '$R5' '[.[].payload|fromjson|select(.aggregateId==\$id and .type==\"registration.promoted.v1\")][0].payload.status'"
check "payment.requested.v1 de P5" 1 "$(count_type registrations "$R5" payment.requested.v1)"
check "sem confirmed.v1 de P5" 0 "$(count_type registrations "$R5" registration.confirmed.v1)"

echo "11) lotada sem fila e repetição da inscrição de P1"
check "C primeiro" 201 "$(status_of "$(reg "$P2" "$C" "s4-c1-$$")")"
rc=$(reg "$P3" "$C" "s4-c2-$$")
check "C lotada 409" 409 "$(status_of "$rc")"
check "tipo activity-full" yes "$(type_is "$rc" activity-full)"
rr=$(reg "$P1" "$A" "s4-p1-$$")
check "repetição 201" 201 "$(status_of "$rr")"
check "mesma inscrição" "$R1" "$(json_of "$rr" | jq -r .id)"
check "agora CONFIRMED" CONFIRMED "$(json_of "$rr" | jq -r .status)"

echo "12) Pagamentos direto, sem Gateway"
check "sem token e cabeçalho forjado" 401 "$(code "$PAY/api/registrations/$R1/payment" -H "X-User-Id: $P1_ID")"

echo "13) correlação e dados pessoais (quickstart, passo 4)"
logs=$(docker compose logs --no-color gateway registrations payments 2>/dev/null)
for svc in gateway registrations payments; do
  check "correlationId nos logs de $svc" yes "$(grep -F "$CORR" <<<"$logs" | grep "\"service\":\"$svc\"" >/dev/null && echo yes || echo no)"
done
check "mesmo correlationId em payment.requested, approved e confirmed" "$CORR $CORR $CORR" \
  "$(echo $(messages registrations "$R1" | jq -r '[.[]|select(.type=="payment.requested.v1")][0].correlationId') \
    $(messages payments "$R1" | jq -r '[.[]|select(.type=="payment.approved.v1")][0].correlationId') \
    $(messages registrations "$R1" | jq -r '[.[]|select(.type=="registration.confirmed.v1")][0].correlationId'))"
dump=$(docker compose exec -T postgres pg_dump -U postgres payments 2>/dev/null)
check "banco de Pagamentos sem dado pessoal" nenhum "$(grep -Eiq '52998224725|Rua A|Paulista|Smoke|@eventhub' <<<"$dump" && echo achou || echo nenhum)"
check "logs sem CPF nem endereço" nenhum \
  "$(docker compose logs --no-color 2>/dev/null | grep -Ei '52998224725|Rua A|Avenida Paulista' >/dev/null && echo achou || echo nenhum)"
check "mensagens sem dado pessoal" nenhum "$( (messages registrations "$R1"; messages payments "$R1") \
  | grep -Ei '52998224725|Rua A|Paulista|@eventhub' >/dev/null && echo achou || echo nenhum)"

[ "$fails" -eq 0 ] || { echo "$fails falha(s)"; exit 1; }
echo "S4 OK; regressão da S2 e da S3"
scripts/s2-smoke.sh
scripts/s3-smoke.sh
echo "TUDO OK"
