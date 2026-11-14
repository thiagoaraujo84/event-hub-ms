#!/usr/bin/env bash
# T06/T07/T17/T31/T32: roteiro do quickstart da S5 (passo 3) contra o Compose já no ar, com o stub do Asaas. Roda antes
# a regressão da S4 (que roda a da S2 e da S3), porque o passo 4 reinicia o stub, que perde o estado em memória.
# A aprovação tardia não entra: o stub, como o Asaas, não deixa pagar cobrança removida; ela fica provada nos testes.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source "${ENV_FILE:-.env}"; set +a

scripts/s4-smoke.sh
echo "== S5 =="

BASE="http://localhost:${PUBLIC_PORT:-8080}"
KC="http://localhost:${PUBLIC_PORT:-8080}/auth"
STUB="http://localhost:${ASAAS_STUB_PORT:-8090}"
RABBIT="http://localhost:15672"
DEMO=10000000-0000-4000-8000-000000000001
CORR=55555555-5555-4555-8555-$(printf '%012d' $$)
fails=0

check() { # descrição esperado obtido
  if [ "$2" = "$3" ]; then echo "ok   $1 ($3)"; else echo "FALHA $1: esperado $2, obtido $3"; fails=$((fails+1)); fi
}
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }
iso() { jq -nr "now+$1|todate"; }
wait_for() { # descrição segundos esperado comando...: repete o comando até obter o esperado
  local desc="$1" secs="$2" want="$3" got=""; shift 3
  for _ in $(seq 1 "$secs"); do got=$("$@" || true); [ "$got" = "$want" ] && break; sleep 1; done
  check "$desc" "$want" "$got"
}

admin_token=$(curl -s "$KC/realms/master/protocol/openid-connect/token" -d grant_type=password -d client_id=admin-cli \
  -d "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
kc_admin() { curl -s -H "Authorization: Bearer $admin_token" -H 'content-type: application/json' "$@"; }
ensure_participant() { # nome (idempotente, com cadastro completo para a cobrança)
  local user="$1@eventhub.local" id
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users" -d "{\"username\":\"$user\",\"email\":\"$user\",\"emailVerified\":true,\"enabled\":true,\"firstName\":\"S\",\"lastName\":\"Smoke\",\"attributes\":{\"cpfCnpj\":[\"52998224725\"],\"postalCode\":[\"01310100\"],\"address\":[\"Rua A\"],\"addressNumber\":[\"1\"],\"province\":[\"Centro\"],\"cityName\":[\"Sao Paulo\"],\"state\":[\"SP\"]},\"credentials\":[{\"type\":\"password\",\"value\":\"$SEED_USER_PASSWORD\",\"temporary\":false}]}" || true
  id=$(kc_admin "$KC/admin/realms/eventhub/users?exact=true&username=$user" | jq -r '.[0].id')
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users/$id/role-mappings/realm" \
    -d "[$(kc_admin "$KC/admin/realms/eventhub/roles/PARTICIPANT")]"
}
for p in smoke-s5-a smoke-s5-b smoke-s5-c smoke-s5-d smoke-s5-e; do ensure_participant "$p"; done
tok() {
  curl -s "$KC/realms/eventhub/protocol/openid-connect/token" -d grant_type=password -d client_id=smoke-client \
    -d "username=$1@eventhub.local" --data-urlencode "password=$SEED_USER_PASSWORD" | jq -r .access_token
}
PA=$(tok smoke-s5-a); PB=$(tok smoke-s5-b); PC=$(tok smoke-s5-c); PD=$(tok smoke-s5-d); PE=$(tok smoke-s5-e)
O=$(tok organizer)
auth() { echo "Authorization: Bearer $1"; }
json='content-type: application/json'
reg() { # token atividade [cabeçalhos extras...]: devolve o id
  local t="$1" a="$2"; shift 2
  curl -s -X POST "$BASE/api/registrations" -H "$(auth "$t")" -H "$json" -H "Idempotency-Key: s5-$RANDOM-$$" "$@" \
    -d "{\"activityId\":\"$a\"}" | jq -r .id
}
reserved() { body "$BASE/api/activities/$1/availability" -H "$(auth "$PA")" | jq -r .reserved; }
state() { body "$BASE/api/registrations/$2" -H "$(auth "$1")" | jq -r .status; }
payment() { body "$BASE/api/registrations/$2/payment" -H "$(auth "$1")"; }
payment_status() { payment "$1" "$2" | jq -r '.status // "none"'; }
charge_of() { body "$STUB/__stub/state" | jq -c --arg r "$1" '[.payments[]|select(.externalReference==$r)]'; }
dlq_size() {
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" "$RABBIT/api/queues/%2F/payments.registrations.dlq" | jq -r '.messages // 0'
}
expired_events() {
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/queues/%2F/debug.registrations-events/get" \
    -d '{"count":5000,"ackmode":"ack_requeue_true","encoding":"auto"}' \
    | jq --arg id "$1" '[.[].payload|fromjson|select(.aggregateId==$id and .type=="registration.expired.v1")]|length'
}

ev="{\"title\":\"Evento S5\",\"description\":\"Descrição\",\"startsAt\":\"$(iso 10)\",\"endsAt\":\"$(iso 432000)\"}"
EID=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev" | jq -r .eventId)
check "publicar evento" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")")"
new_activity() { # título capacidade fila encerramento(segundos a partir de agora)
  local id
  id=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "{\"title\":\"$1\",\"startsAt\":\"$(iso 172800)\",\"endsAt\":\"$(iso 180000)\",\"price\":\"50.00\",\"capacity\":$2,\"registrationOpensAt\":\"$(iso -3600)\",\"registrationClosesAt\":\"$(iso "$4")\",\"waitlistEnabled\":$3}" | jq -r .activityId)
  [ "$(code -X POST "$BASE/api/activities/$id/publish" -H "$(auth "$O")")" = 200 ] || echo "FALHA publicar $1" >&2
  echo "$id"
}
X=$(new_activity "Expira" 1 true 70); D=$(new_activity "Recusa" 5 false 86400)
for a in "$X" "$D"; do
  wait_for "réplica de $a" 30 200 code "$BASE/api/activities/$a/availability" -H "$(auth "$PA")"
done

echo "1) expiração: a janela fecha em cerca de 70 s, então expiresAt = registrationClosesAt (T07, T31, T32)"
RA=$(reg "$PA" "$X" -H "X-Correlation-Id: $CORR")
RB=$(reg "$PB" "$X")
check "A PENDING_PAYMENT" PENDING_PAYMENT "$(state "$PA" "$RA")"
check "B na fila" WAITLISTED "$(state "$PB" "$RB")"
wait_for "cobrança de A criada" 30 CHARGE_CREATED payment_status "$PA" "$RA"
wait_for "A EXPIRED em até 60 s depois do prazo" 150 EXPIRED state "$PA" "$RA"
check "vaga liberada" 0 "$(reserved "$X")"
check "B continua na fila (paga, janela fechada)" WAITLISTED "$(state "$PB" "$RB")"
wait_for "registration.expired.v1" 10 1 expired_events "$RA"
wait_for "pagamento de A CANCELLED" 30 CANCELLED payment_status "$PA" "$RA"
check "cobrança de A removida no stub" true "$(charge_of "$RA" | jq -r '.[0].deleted')"
check "cancelar EXPIRED: 409" 409 "$(code -X POST "$BASE/api/registrations/$RA/cancel" -H "$(auth "$PA")")"
logs=$(docker compose logs --no-color registrations payments 2>/dev/null)
check "correlationId na expiração (Inscrições)" yes \
  "$(grep -F "$CORR" <<<"$logs" | grep -F 'Inscrição expirada' | grep '"service":"registrations"' >/dev/null && echo yes || echo no)"
check "correlationId no cancelamento da cobrança (Pagamentos)" yes \
  "$(grep -F "$CORR" <<<"$logs" | grep -F 'Pagamento cancelado' | grep '"service":"payments"' >/dev/null && echo yes || echo no)"

echo "2) recusa e vencimento pelo webhook (T06)"
RC=$(reg "$PC" "$D")
wait_for "cobrança de C criada" 30 CHARGE_CREATED payment_status "$PC" "$RC"
check "reserved = 1" 1 "$(reserved "$D")"
CHARGE_C=$(charge_of "$RC" | jq -r '.[0].id')
check "recusa entregue" 200 \
  "$(body -X POST "$STUB/__stub/payments/$CHARGE_C/events/PAYMENT_CREDIT_CARD_CAPTURE_REFUSED" | jq -r .webhookStatus)"
wait_for "pagamento de C REJECTED" 30 REJECTED payment_status "$PC" "$RC"
check "reason REFUSED" REFUSED "$(payment "$PC" "$RC" | jq -r .reason)"
check "sem link" no "$(payment "$PC" "$RC" | jq -r 'if .invoiceUrl then "yes" else "no" end')"
wait_for "C PAYMENT_REJECTED em até 30 s" 30 PAYMENT_REJECTED state "$PC" "$RC"
check "vaga liberada" 0 "$(reserved "$D")"
check "cobrança de C removida no stub" true "$(charge_of "$RC" | jq -r '.[0].deleted')"
RD=$(reg "$PD" "$D")
wait_for "cobrança de D criada" 30 CHARGE_CREATED payment_status "$PD" "$RD"
CHARGE_D=$(charge_of "$RD" | jq -r '.[0].id')
check "vencimento entregue" 200 "$(body -X POST "$STUB/__stub/payments/$CHARGE_D/events/PAYMENT_OVERDUE" | jq -r .webhookStatus)"
wait_for "pagamento de D EXPIRED" 30 EXPIRED payment_status "$PD" "$RD"
check "reason EXPIRED" EXPIRED "$(payment "$PD" "$RD" | jq -r .reason)"
wait_for "D PAYMENT_REJECTED" 30 PAYMENT_REJECTED state "$PD" "$RD"

echo "3) provedor fora durante todas as tentativas (T17)"
docker compose stop asaas-stub >/dev/null 2>&1
RE=$(reg "$PE" "$D")
check "E PENDING_PAYMENT" PENDING_PAYMENT "$(state "$PE" "$RE")"
wait_for "pagamento de E FAILED em até 3 min" 200 FAILED payment_status "$PE" "$RE"
check "reason PROVIDER_UNAVAILABLE" PROVIDER_UNAVAILABLE "$(payment "$PE" "$RE" | jq -r .reason)"
wait_for "E PAYMENT_REJECTED" 30 PAYMENT_REJECTED state "$PE" "$RE"
check "vaga liberada" 0 "$(reserved "$D")"
check "DLQ de Pagamentos vazia" 0 "$(dlq_size)"
docker compose start asaas-stub >/dev/null 2>&1
wait_for "stub de volta" 60 200 code "$STUB/__stub/state"
# o stub perdeu os clientes (estado em memória); Pagamentos os reaproveitaria do banco e o roteiro da S4 não os acharia
docker compose exec -T postgres psql -U payments -d payments -q -c "delete from asaas_customer"

[ "$fails" -eq 0 ] || { echo "$fails falha(s)"; exit 1; }
echo "S5 OK"
