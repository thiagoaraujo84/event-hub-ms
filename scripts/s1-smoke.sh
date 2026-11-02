#!/usr/bin/env bash
# T14/T11/T12: executa o roteiro do quickstart contra o Compose já no ar.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a

BASE="http://localhost:${PUBLIC_PORT:-8080}"
KC="http://localhost:${PUBLIC_PORT:-8080}/auth"
CORE="http://localhost:${CORE_PORT:-8081}"
DEMO=10000000-0000-4000-8000-000000000001
fails=0

check() { # descrição esperado obtido
  if [ "$2" = "$3" ]; then echo "ok   $1 ($3)"; else echo "FALHA $1: esperado $2, obtido $3"; fails=$((fails+1)); fi
}
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }

admin_token=$(curl -s "$KC/realms/master/protocol/openid-connect/token" -d grant_type=password -d client_id=admin-cli \
  -d "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
curl -s -o /dev/null -X POST "$KC/admin/realms/eventhub/clients" -H "Authorization: Bearer $admin_token" \
  -H 'content-type: application/json' \
  -d '{"clientId":"smoke-client","publicClient":true,"directAccessGrantsEnabled":true,"standardFlowEnabled":false}' || true

tok() {
  curl -s "$KC/realms/eventhub/protocol/openid-connect/token" -d grant_type=password -d client_id=smoke-client \
    -d "username=$1@eventhub.local" --data-urlencode "password=$SEED_USER_PASSWORD" | jq -r .access_token
}
P=$(tok participant); O=$(tok organizer); O2=$(tok organizer2); A=$(tok admin)
auth() { echo "Authorization: Bearer $1"; }
json='content-type: application/json'
ev='{"title":"Evento smoke","description":"Descrição","startsAt":"2027-03-10T09:00:00Z","endsAt":"2027-03-12T18:00:00Z"}'
act() { # capacidade
  echo "{\"title\":\"Atividade\",\"startsAt\":\"2027-03-11T10:00:00Z\",\"endsAt\":\"2027-03-11T12:00:00Z\",\"price\":\"0.00\",\"capacity\":$1,\"registrationOpensAt\":\"2027-01-01T00:00:00Z\",\"registrationClosesAt\":\"2027-03-10T00:00:00Z\",\"waitlistEnabled\":false}"
}

echo "1) sem token / token inválido"
check "sem token" 401 "$(code "$BASE/api/events")"
check "token inválido" 401 "$(code "$BASE/api/events" -H 'Authorization: Bearer lixo')"

echo "2) organizações do organizer"
check "só Demo" "Organização Demo" "$(body "$BASE/api/me/organizations" -H "$(auth "$O")" | jq -r 'if length==1 then .[0].name else "?" end')"

echo "3) criar evento (DRAFT) e ocultá-lo"
CID=11111111-1111-4111-8111-111111111111
created=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -H "X-Correlation-Id: $CID" -d "$ev")
EID=$(jq -r .eventId <<<"$created")
check "status DRAFT" DRAFT "$(jq -r .status <<<"$created")"
check "participant não vê rascunho" 404 "$(code "$BASE/api/events/$EID" -H "$(auth "$P")")"
check "fora da listagem" "0" "$(body "$BASE/api/events" -H "$(auth "$P")" | jq --arg id "$EID" '[.[]|select(.eventId==$id)]|length')"

echo "4) publicar (e republicar)"
check "publicar" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")" -H "X-Correlation-Id: $CID")"
check "republicar" 200 "$(code -X POST "$BASE/api/events/$EID/publish" -H "$(auth "$O")")"

echo "5) atividade inválida"
check "capacidade 0" 400 "$(code -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "$(act 0)")"
check "participant em rascunho alheio" 404 "$(code -X POST "$BASE/api/events/$(jq -r .eventId <<<"$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev")")/activities" -H "$(auth "$P")" -H "$json" -d "$(act 5)")"

echo "6) criar e publicar atividade"
AID=$(curl -s -X POST "$BASE/api/events/$EID/activities" -H "$(auth "$O")" -H "$json" -d "$(act 30)" | jq -r .activityId)
check "publicar atividade" 200 "$(code -X POST "$BASE/api/activities/$AID/publish" -H "$(auth "$O")")"

echo "7) alterar capacidade"
check "alterar capacidade" 200 "$(code -X PUT "$BASE/api/activities/$AID" -H "$(auth "$O")" -H "$json" -d "$(act 10)")"

echo "8) idempotência"
k="smoke-$(date +%s)"
a=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -H "Idempotency-Key: $k" -d "$ev")
b=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -H "Idempotency-Key: $k" -d "$ev")
check "mesma resposta" "$(jq -S -c . <<<"$a")" "$(jq -S -c . <<<"$b")"
check "corpo diferente" 422 "$(code -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -H "Idempotency-Key: $k" -d "${ev/smoke/outro}")"

echo "9) papéis e organização alheia"
check "participant cria evento" 403 "$(code -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$P")" -H "$json" -d "$ev")"
check "organizer2 cria evento na Demo" 403 "$(code -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O2")" -H "$json" -d "$ev")"
check "organizer2 altera atividade publicada" 403 "$(code -X PUT "$BASE/api/activities/$AID" -H "$(auth "$O2")" -H "$json" -d "$(act 10)")"
draft=$(curl -s -X POST "$BASE/api/organizations/$DEMO/events" -H "$(auth "$O")" -H "$json" -d "$ev" | jq -r .eventId)
for who in "$P" "$A" "$O2"; do
  check "rascunho alheio" 404 "$(code -X POST "$BASE/api/events/$draft/publish" -H "$(auth "$who")")"
done

echo "10) Núcleo direto, sem Gateway"
check "cabeçalho forjado sem token" 401 "$(code "$CORE/api/events" -H 'X-User-Id: 00000000-0000-4000-8000-000000000002' -H 'X-Roles: ORGANIZER')"

echo "correlationId ponta a ponta"
sleep 1
n=$(docker compose logs --no-color gateway core 2>/dev/null | grep -c "$CID" || true)
[ "$n" -ge 2 ] && echo "ok   correlationId nos logs ($n linhas)" || { echo "FALHA correlationId nos logs ($n)"; fails=$((fails+1)); }

[ "$fails" -eq 0 ] && echo "TUDO OK" || { echo "$fails falha(s)"; exit 1; }
