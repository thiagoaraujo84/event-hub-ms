#!/usr/bin/env bash
# T18/T27/T11/T12: executa o roteiro do quickstart da S3 (passo 3) contra o Compose já no ar.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a

BASE="http://localhost:${PUBLIC_PORT:-8080}"
KC="http://localhost:${PUBLIC_PORT:-8080}/auth"
REG="http://localhost:${REGISTRATIONS_PORT:-8082}"
RABBIT="http://localhost:15672"
DEMO=10000000-0000-4000-8000-000000000001
fails=0

check() { # descrição esperado obtido
  if [ "$2" = "$3" ]; then echo "ok   $1 ($3)"; else echo "FALHA $1: esperado $2, obtido $3"; fails=$((fails+1)); fi
}
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }
iso() { jq -nr "now+$1|todate"; }

admin_token=$(curl -s "$KC/realms/master/protocol/openid-connect/token" -d grant_type=password -d client_id=admin-cli \
  -d "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
kc_admin() { curl -s -H "Authorization: Bearer $admin_token" -H 'content-type: application/json' "$@"; }
kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/clients" \
  -d '{"clientId":"smoke-client","publicClient":true,"directAccessGrantsEnabled":true,"standardFlowEnabled":false}' || true

# o seed só tem um participante: os do s2-smoke.sh e mais dois, com o papel PARTICIPANT (idempotente)
ensure_participant() { # nome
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
reg() { # token atividade chave
  curl -s -w '\n%{http_code}' -X POST "$BASE/api/registrations" -H "$(auth "$1")" -H "$json" -H "Idempotency-Key: $3" -d "{\"activityId\":\"$2\"}"
}
cancel() { # token inscrição
  curl -s -w '\n%{http_code}' -X POST "$BASE/api/registrations/$2/cancel" -H "$(auth "$1")"
}
status_of() { tail -n1 <<<"$1"; }
json_of() { sed '$d' <<<"$1"; }
reserved() { body "$BASE/api/activities/$1/availability" -H "$(auth "$P1")" | jq -r .reserved; }
state() { body "$BASE/api/registrations/$2" -H "$(auth "$1")" | jq -r .status; }
type_is() { json_of "$1" | jq -r --arg t "$2" '(.type|endswith("/" + $t)) // false | if . then "yes" else "no" end'; }

# a fila de inspeção só serve para ler as mensagens; o fluxo não depende dela
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H "$json" "$RABBIT/api/queues/%2F/debug.registrations-events" -d '{"durable":false}' >/dev/null
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/bindings/%2F/e/registrations.events/q/debug.registrations-events" -d '{"routing_key":"#"}' >/dev/null
messages() { # envelopes de uma inscrição, na ordem da fila
  curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/queues/%2F/debug.registrations-events/get" \
    -d '{"count":1000,"ackmode":"ack_requeue_true","encoding":"auto"}' \
    | jq -c --arg id "$1" '[.[].payload|fromjson|select(.aggregateId==$id)]'
}
await_messages() { # inscrição quantidade: espera até 30 s pelos envelopes publicados
  local m
  for _ in $(seq 1 30); do
    m=$(messages "$1"); [ "$(jq length <<<"$m")" -ge "$2" ] && break; sleep 1
  done
  echo "$m"
}

echo "1) organizer cria e publica evento, uma atividade com fila (capacidade 2) e outra sem fila (capacidade 1)"
ev="{\"title\":\"Evento S3\",\"description\":\"Descrição\",\"startsAt\":\"$(iso 10)\",\"endsAt\":\"$(iso 432000)\"}"
EID=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev" | jq -r .eventId)
check "publicar evento" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")")"
act() { # título capacidade fila início encerramento-das-inscrições
  echo "{\"title\":\"$1\",\"startsAt\":\"$(iso "$4")\",\"endsAt\":\"$(iso $(($4 + 7200)))\",\"price\":\"0.00\",\"capacity\":$2,\"registrationOpensAt\":\"$(iso -3600)\",\"registrationClosesAt\":\"$(iso "$5")\",\"waitlistEnabled\":$3}"
}
new_activity() { # título capacidade fila início encerramento
  local id
  id=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "$(act "$@")" | jq -r .activityId)
  [ "$(code -X POST "$BASE/api/activities/$id/publish" -H "$(auth "$O")")" = 200 ] || echo "FALHA publicar $1" >&2
  echo "$id"
}
AW=$(new_activity "Com fila" 2 true 172800 86400)
AN=$(new_activity "Sem fila" 1 false 172800 86400)
for a in "$AW" "$AN"; do
  ok=no
  for _ in $(seq 1 30); do
    [ "$(code "$BASE/api/activities/$a/availability" -H "$(auth "$P1")")" = 200 ] && { ok=yes; break; }
    sleep 1
  done
  check "réplica de $a" yes "$ok"
done

echo "2) P1 e P2 confirmam"
r1=$(reg "$P1" "$AW" "s3-p1-$$"); R1=$(json_of "$r1" | jq -r .id)
check "P1" CONFIRMED "$(json_of "$r1" | jq -r .status)"
r2=$(reg "$P2" "$AW" "s3-p2-$$"); R2=$(json_of "$r2" | jq -r .id)
check "P2" CONFIRMED "$(json_of "$r2" | jq -r .status)"
check "reserved = 2" 2 "$(reserved "$AW")"

echo "3) P3 e P4 entram na fila (T18, entrada)"
r3=$(reg "$P3" "$AW" "s3-p3-$$"); R3=$(json_of "$r3" | jq -r .id)
check "P3 201" 201 "$(status_of "$r3")"
check "P3 WAITLISTED" WAITLISTED "$(json_of "$r3" | jq -r .status)"
r4=$(reg "$P4" "$AW" "s3-p4-$$"); R4=$(json_of "$r4" | jq -r .id)
check "P4 WAITLISTED" WAITLISTED "$(json_of "$r4" | jq -r .status)"
check "reserved continua 2" 2 "$(reserved "$AW")"
m3=$(await_messages "$R3" 1)
check "created.v1 de P3 com WAITLISTED" WAITLISTED "$(jq -r '.[0].payload.status' <<<"$m3")"
check "sem confirmed.v1 de P3" 0 "$(jq '[.[]|select(.type=="registration.confirmed.v1")]|length' <<<"$m3")"

echo "4) repetição e outra chave"
rr=$(reg "$P3" "$AW" "s3-p3-$$")
check "repetição 201" 201 "$(status_of "$rr")"
check "mesma inscrição" "$R3" "$(json_of "$rr" | jq -r .id)"
check "ainda WAITLISTED" WAITLISTED "$(json_of "$rr" | jq -r .status)"
ro=$(reg "$P3" "$AW" "s3-p3b-$$")
check "outra chave 409" 409 "$(status_of "$ro")"
check "tipo already-registered" yes "$(type_is "$ro" already-registered)"

echo "5) atividade sem fila lotada"
check "primeiro" 201 "$(status_of "$(reg "$P1" "$AN" "s3-n1-$$")")"
rn=$(reg "$P2" "$AN" "s3-n2-$$")
check "segundo 409" 409 "$(status_of "$rn")"
check "tipo activity-full" yes "$(type_is "$rn" activity-full)"

echo "6) P1 cancela e P3 é promovido (T18)"
c1=$(cancel "$P1" "$R1")
check "cancelar 200" 200 "$(status_of "$c1")"
check "CANCELLED" CANCELLED "$(json_of "$c1" | jq -r .status)"
check "P3 promovido" CONFIRMED "$(state "$P3" "$R3")"
check "P4 na fila" WAITLISTED "$(state "$P4" "$R4")"
check "reserved = 2" 2 "$(reserved "$AW")"
m1=$(await_messages "$R1" 3)
check "cancelled.v1 de P1 (PARTICIPANT_REQUEST)" PARTICIPANT_REQUEST \
  "$(jq -r '[.[]|select(.type=="registration.cancelled.v1")][0].payload.reason' <<<"$m1")"
m3=$(await_messages "$R3" 3)
check "eventos de P3 em ordem" "registration.created.v1:1 registration.promoted.v1:2 registration.confirmed.v1:3" \
  "$(jq -r '[.[]|"\(.type):\(.aggregateVersion)"]|join(" ")' <<<"$m3")"

echo "7) repetição, papéis e dono"
check "repetir 200" 200 "$(status_of "$(cancel "$P1" "$R1")")"
sleep 2
check "sem novo cancelled.v1" 1 "$(messages "$R1" | jq '[.[]|select(.type=="registration.cancelled.v1")]|length')"
check "organizer 403" 403 "$(status_of "$(cancel "$O" "$R2")")"
check "outro participante 404" 404 "$(status_of "$(cancel "$P5" "$R2")")"
check "sem token 401" 401 "$(code -X POST "$BASE/api/registrations/$R2/cancel")"

echo "8) P4 sai da fila"
check "P4 cancela" CANCELLED "$(json_of "$(cancel "$P4" "$R4")" | jq -r .status)"
check "reserved continua 2" 2 "$(reserved "$AW")"

echo "9) aumento de capacidade promove (T27, aumento)"
r5=$(reg "$P5" "$AW" "s3-p5-$$"); R5=$(json_of "$r5" | jq -r .id)
check "P5 WAITLISTED" WAITLISTED "$(json_of "$r5" | jq -r .status)"
cur=$(curl -s "$BASE/api/activities/$AW" -H "$(auth "$O")")
put=$(jq '.capacity=3 | {title,startsAt,endsAt,price,capacity,registrationOpensAt,registrationClosesAt,waitlistEnabled}' <<<"$cur")
check "alterar capacidade" 200 "$(code -X PUT "$BASE/api/activities/$AW" -H "$(auth "$O")" -H "$json" -d "$put")"
promoted=no
for _ in $(seq 1 30); do
  [ "$(state "$P5" "$R5")" = CONFIRMED ] && { promoted=yes; break; }
  sleep 1
done
check "P5 promovido em até 30 s" yes "$promoted"
check "reserved = 3" 3 "$(reserved "$AW")"

echo "10) atividade que já começou: 422"
starts=$(( $(date +%s) + 30 ))
AS=$(new_activity "Começa logo" 5 false 30 25)
for _ in $(seq 1 20); do [ "$(code "$BASE/api/activities/$AS/availability" -H "$(auth "$P1")")" = 200 ] && break; sleep 1; done
rs=$(reg "$P1" "$AS" "s3-s1-$$"); RS=$(json_of "$rs" | jq -r .id)
check "inscrição antes do início" 201 "$(status_of "$rs")"
while [ "$(date +%s)" -le $((starts + 1)) ]; do sleep 1; done
cs=$(cancel "$P1" "$RS")
check "cancelar depois do início" 422 "$(status_of "$cs")"
check "tipo cancellation-closed" yes "$(type_is "$cs" cancellation-closed)"

echo "11) Inscrições direto, sem Gateway"
check "cabeçalho forjado sem token" 401 "$(code -X POST "$REG/api/registrations/$R2/cancel" -H 'X-User-Id: 00000000-0000-4000-8000-000000000001' -H 'X-Roles: PARTICIPANT')"

[ "$fails" -eq 0 ] && echo "TUDO OK" || { echo "$fails falha(s)"; exit 1; }
