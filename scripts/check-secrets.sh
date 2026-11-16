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
host_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s\n' "$1"; fi
}
repo_host="$(host_path "$PWD")"
git_host="$(host_path "$(git rev-parse --path-format=absolute --git-common-dir)")"
# Worktrees have a .git file pointing outside this directory. Mount shared metadata read-only,
# and disable Git Bash's rewriting of container paths on Windows.
MSYS_NO_PATHCONV=1 docker run --rm \
  --mount "type=bind,src=$repo_host,dst=/repo,readonly" \
  --mount "type=bind,src=$git_host,dst=/repo_git,readonly" \
  -e GIT_DIR=/repo_git -e GIT_WORK_TREE=/repo \
  -e GIT_CONFIG_COUNT=1 -e GIT_CONFIG_KEY_0=safe.directory -e GIT_CONFIG_VALUE_0=/repo \
  zricethezav/gitleaks:latest git /repo --config /repo/.gitleaks.toml \
  --log-opts='--all --full-history' --redact --no-banner || fail=1

echo "== gitleaks (arquivos atuais, incluindo novos não ignorados pelo Git) =="
# Keep a non-destructive snapshot; .env, virtualenv and other ignored files are not copied.
scan_dir="$(mktemp -d)"
while IFS= read -r -d '' path; do
  [ -f "$path" ] || continue
  mkdir -p "$scan_dir/$(dirname "$path")"
  cp -- "$path" "$scan_dir/$path"
done < <(git ls-files --cached --others --exclude-standard -z)
MSYS_NO_PATHCONV=1 docker run --rm \
  --mount "type=bind,src=$(host_path "$scan_dir"),dst=/scan,readonly" \
  zricethezav/gitleaks:latest dir /scan --config /scan/.gitleaks.toml --redact --no-banner || fail=1
echo "Cópia de inspeção preservada em: $scan_dir"

echo "== logs do Compose =="
if ! logs="$(docker compose logs --no-color 2>/dev/null)"; then
  echo "ERRO: não foi possível verificar os logs do Compose" >&2
  fail=1
fi
# CPFs e endereço dos usuários de seed e do smoke; segredos do .env (inclui ASAAS_*, PAYMENTS_CLIENT_SECRET e
# as senhas do broker por serviço, *_RABBITMQ_PASSWORD)
patterns=("@eventhub.local" "52998224725" "11144477735" "39053344705" "12345678909" "98765432100" "Avenida Paulista" "Rua A")
if [ -f .env ]; then
  while IFS='=' read -r key value; do
    value="${value%$'\r'}"
    case "$key" in
      *PASSWORD*|*SECRET*|*TOKEN*|*API_KEY*) [ -n "$value" ] && patterns+=("$value") ;;
    esac
  done < <(grep -E '^[A-Z_]+=' .env)
fi
for p in "${patterns[@]}"; do
  if grep -qF -- "$p" <<<"$logs"; then
    echo "ERRO: valor sensível encontrado nos logs (conteúdo omitido)" >&2
    fail=1
  fi
done

[ "$fail" -eq 0 ] && echo "OK: nenhuma ocorrência" || exit 1
