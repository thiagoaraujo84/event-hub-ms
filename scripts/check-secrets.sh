#!/usr/bin/env bash
# T21: busca de segredos no repositório (gitleaks em contêiner, histórico completo) e nos logs do Compose.
set -euo pipefail
cd "$(dirname "$0")/.."

fail=0

if [ -f .env ] && git ls-files --error-unmatch .env >/dev/null 2>&1; then
  echo "ERRO: .env está versionado" >&2
  fail=1
fi

echo "== gitleaks (histórico completo) =="
docker run --rm -v "$PWD:/repo" zricethezav/gitleaks:latest git /repo --config /repo/.gitleaks.toml --redact --no-banner || fail=1

echo "== logs do Compose =="
logs="$(docker compose logs --no-color core gateway registrations payments asaas-stub rabbitmq-init 2>/dev/null || true)"
# CPFs e endereço dos usuários de seed e do smoke; segredos do .env (inclui ASAAS_*, PAYMENTS_CLIENT_SECRET e
# as senhas do broker por serviço, *_RABBITMQ_PASSWORD)
patterns=("@eventhub.local" "52998224725" "11144477735" "39053344705" "12345678909" "Avenida Paulista" "Rua A")
if [ -f .env ]; then
  while IFS='=' read -r key value; do
    case "$key" in
      *PASSWORD*|*SECRET*|*TOKEN*|*API_KEY*) [ -n "$value" ] && patterns+=("$value") ;;
    esac
  done < <(grep -E '^[A-Z_]+=' .env)
fi
for p in "${patterns[@]}"; do
  if grep -qF -- "$p" <<<"$logs"; then
    echo "ERRO: valor sensível encontrado nos logs: ${p:0:4}..." >&2
    fail=1
  fi
done

[ "$fail" -eq 0 ] && echo "OK: nenhuma ocorrência" || exit 1
