#!/usr/bin/env bash
# T14/T11/T12/T16: executa o roteiro do quickstart da S2 (passo 3) contra o Compose já no ar.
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

# o seed só tem um participante: cria mais dois, com o papel PARTICIPANT (idempotente)
ensure_participant() { # nome
  local user="$1@eventhub.local" id
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users" -d "{\"username\":\"$user\",\"email\":\"$user\",\"emailVerified\":true,\"enabled\":true,\"firstName\":\"S\",\"lastName\":\"Smoke\",\"attributes\":{\"cpfCnpj\":[\"52998224725\"],\"postalCode\":[\"01310100\"],\"address\":[\"Rua A\"],\"addressNumber\":[\"1\"],\"province\":[\"Centro\"],\"cityName\":[\"Sao Paulo\"],\"state\":[\"SP\"]},\"credentials\":[{\"type\":\"password\",\"value\":\"$SEED_USER_PASSWORD\",\"temporary\":false}]}" || true
  id=$(kc_admin "$KC/admin/realms/eventhub/users?exact=true&username=$user" | jq -r '.[0].id')
  kc_admin -o /dev/null -X POST "$KC/admin/realms/eventhub/users/$id/role-mappings/realm" \
    -d "[$(kc_admin "$KC/admin/realms/eventhub/roles/PARTICIPANT")]"
}
ensure_participant smoke-p2
ensure_participant smoke-p3

tok() {
  curl -s "$KC/realms/eventhub/protocol/openid-connect/token" -d grant_type=password -d client_id=smoke-client \
    -d "username=$1@eventhub.local" --data-urlencode "password=$SEED_USER_PASSWORD" | jq -r .access_token
}
P=$(tok participant); P2=$(tok smoke-p2); P3=$(tok smoke-p3); O=$(tok organizer); A=$(tok admin)
auth() { echo "Authorization: Bearer $1"; }
json='content-type: application/json'
reg() { # token atividade chave [cabeçalhos extras...]
  local t="$1" a="$2" k="$3"; shift 3
  curl -s -w '\n%{http_code}' -X POST "$BASE/api/registrations" -H "$(auth "$t")" -H "$json" -H "Idempotency-Key: $k" "$@" -d "{\"activityId\":\"$a\"}"
}
status_of() { tail -n1 <<<"$1"; }
json_of() { sed '$d' <<<"$1"; }
reserved() { body "$BASE/api/activities/$1/availability" -H "$(auth "$P")" | jq -r .reserved; }

# a fila de inspeção só serve para ler as mensagens; o fluxo não depende dela (FR-020a)
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X PUT -H "$json" "$RABBIT/api/queues/%2F/debug.registrations-events" -d '{"durable":false}' >/dev/null
curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/bindings/%2F/e/registrations.events/q/debug.registrations-events" -d '{"routing_key":"#"}' >/dev/null

echo "1) sem token / token inválido"
check "sem token" 401 "$(code -X POST "$BASE/api/registrations" -H "$json" -H 'Idempotency-Key: x' -d '{}')"
check "token inválido" 401 "$(code -X POST "$BASE/api/registrations" -H 'Authorization: Bearer lixo' -H "$json" -H 'Idempotency-Key: x' -d '{}')"

echo "2) organizer cria e publica evento e duas atividades gratuitas de capacidade 2, janela aberta agora"
ev="{\"title\":\"Evento S2\",\"description\":\"Descrição\",\"startsAt\":\"$(iso 43200)\",\"endsAt\":\"$(iso 432000)\"}"
EID=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev" | jq -r .eventId)
check "publicar evento" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")")"
act() { echo "{\"title\":\"$1\",\"startsAt\":\"$(iso 172800)\",\"endsAt\":\"$(iso 180000)\",\"price\":\"0.00\",\"capacity\":$2,\"registrationOpensAt\":\"$(iso -3600)\",\"registrationClosesAt\":\"$(iso 86400)\",\"waitlistEnabled\":false}"; }
A1=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "$(act "Atividade 1" 2)" | jq -r .activityId)
A2=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "$(act "Atividade 2" 2)" | jq -r .activityId)
check "publicar atividade 1" 200 "$(code -X POST "$BASE/api/activities/$A1/publish" -H "$(auth "$O")")"
check "publicar atividade 2" 200 "$(code -X POST "$BASE/api/activities/$A2/publish" -H "$(auth "$O")")"

echo "3) a réplica chega em até 30 s (SC-004)"
for a in "$A1" "$A2"; do
  ok=no
  for _ in $(seq 1 30); do
    [ "$(code "$BASE/api/activities/$a/availability" -H "$(auth "$P")")" = 200 ] && { ok=yes; break; }
    sleep 1
  done
  check "réplica de $a" yes "$ok"
done

echo "4) participant se inscreve (T02)"
CID=22222222-2222-4222-8222-222222222222
r=$(reg "$P" "$A1" "smoke-k1-$$" -H "X-Correlation-Id: $CID")
check "inscrição" 201 "$(status_of "$r")"
check "estado CONFIRMED" CONFIRMED "$(json_of "$r" | jq -r .status)"
RID=$(json_of "$r" | jq -r .id)
check "reserved = 1" 1 "$(reserved "$A1")"

echo "5) repetir a mesma chave (T16)"
r2=$(reg "$P" "$A1" "smoke-k1-$$")
check "repetição" 201 "$(status_of "$r2")"
check "mesma inscrição" "$RID" "$(json_of "$r2" | jq -r .id)"
check "reserved continua 1" 1 "$(reserved "$A1")"

echo "6) chave reutilizada, ausente e malformada"
check "mesma chave, outra atividade" 422 "$(status_of "$(reg "$P" "$A2" "smoke-k1-$$")")"
check "sem chave" 400 "$(code -X POST "$BASE/api/registrations" -H "$(auth "$P")" -H "$json" -d "{\"activityId\":\"$A1\"}")"
check "chave malformada" 400 "$(status_of "$(reg "$P" "$A1" "chave com espaço")")"

echo "7) nova chave para a mesma atividade"
r3=$(reg "$P" "$A1" "smoke-k2-$$")
check "já inscrito" 409 "$(status_of "$r3")"
check "tipo already-registered" yes "$(json_of "$r3" | jq -r '(.type|endswith("/already-registered")) // false | if . then "yes" else "no" end')"

echo "8) papéis (T12)"
check "organizer não se inscreve" 403 "$(status_of "$(reg "$O" "$A1" "smoke-o-$$")")"
check "admin não se inscreve" 403 "$(status_of "$(reg "$A" "$A1" "smoke-a-$$")")"

echo "9) lotação"
check "segundo participante" 201 "$(status_of "$(reg "$P2" "$A1" "smoke-p2-$$")")"
check "reserved = 2" 2 "$(reserved "$A1")"
r4=$(reg "$P3" "$A1" "smoke-p3-$$")
check "terceiro participante" 409 "$(status_of "$r4")"
check "tipo activity-full" yes "$(json_of "$r4" | jq -r '(.type|endswith("/activity-full")) // false | if . then "yes" else "no" end')"

echo "10) reduzir a capacidade abaixo das vagas ocupadas (T27, parte da S2)"
cur=$(curl -s "$BASE/api/activities/$A1" -H "$(auth "$O")")
put=$(jq '.capacity=1 | {title,startsAt,endsAt,price,capacity,registrationOpensAt,registrationClosesAt,waitlistEnabled}' <<<"$cur")
check "alterar capacidade" 200 "$(code -X PUT "$BASE/api/activities/$A1" -H "$(auth "$O")" -H "$json" -d "$put")"
conflict=no
for _ in $(seq 1 30); do
  n=$(curl -su "$RABBITMQ_USER:$RABBITMQ_PASSWORD" -X POST -H "$json" "$RABBIT/api/queues/%2F/debug.registrations-events/get" \
        -d '{"count":200,"ackmode":"ack_requeue_true","encoding":"auto"}' \
      | jq --arg a "$A1" '[.[].payload|fromjson|select(.type=="activity.capacity-conflict.v1" and .aggregateId==$a)]|length')
  [ "$n" -ge 1 ] && { conflict=yes; break; }
  sleep 1
done
check "capacity-conflict publicado" yes "$conflict"
check "capacidade efetiva = ocupação" 2 "$(body "$BASE/api/activities/$A1/availability" -H "$(auth "$P")" | jq -r .capacity)"

echo "11) consulta das inscrições"
check "dono lê" 200 "$(code "$BASE/api/registrations/$RID" -H "$(auth "$P")")"
for who in "$P2" "$O" "$A"; do
  check "alheia é 404" 404 "$(code "$BASE/api/registrations/$RID" -H "$(auth "$who")")"
done
check "lista própria" 1 "$(body "$BASE/api/registrations" -H "$(auth "$P")" | jq --arg a "$A1" '[.[] | select(.activityId == $a)] | length')"

echo "12) Inscrições direto, sem Gateway"
check "cabeçalho forjado sem token" 401 "$(code "$REG/api/registrations" -H 'X-User-Id: 00000000-0000-4000-8000-000000000001' -H 'X-Roles: PARTICIPANT')"

echo "13) o Nginx não encaminha o actuator (FR-027)"
# desde a S12, rotas desconhecidas caem no app web (200 com HTML); o que não pode sair é o JSON do actuator
check "actuator não exposto pelo Nginx" no "$(body "$BASE/actuator/health" | grep '"status"' >/dev/null && echo yes || echo no)"

echo "correlationId ponta a ponta"
sleep 1
for svc in gateway registrations; do
  n=$(docker compose logs --no-color "$svc" 2>/dev/null | grep -c "$CID" || true)
  [ "$n" -ge 1 ] && echo "ok   correlationId nos logs de $svc ($n linhas)" || { echo "FALHA correlationId nos logs de $svc ($n)"; fails=$((fails+1)); }
done
n=$(docker compose logs --no-color registrations 2>/dev/null | grep -c "$RID" || true)
check "registrationId nos logs de registrations" yes "$([ "$n" -ge 1 ] && echo yes || echo no)"

[ "$fails" -eq 0 ] && echo "TUDO OK" || { echo "$fails falha(s)"; exit 1; }
