#!/usr/bin/env bash
# T13: aceite Java -> RabbitMQ -> Python -> Keycloak -> PostgreSQL, com stack real já iniciada.
# Cria recursos fictícios e cliente OIDC exclusivo de teste; não apaga arquivos ou volumes.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a
# .env may use Windows line endings; do not pass trailing CR characters as credentials.
source <(sed 's/\r$//' .env)
set +a
docker compose exec -T \
  -e KEYCLOAK_ADMIN_USER -e KEYCLOAK_ADMIN_PASSWORD -e SEED_USER_PASSWORD \
  notifications python -m eventhub_notifications.smoke "$@"
