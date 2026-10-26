#!/bin/sh
# Um banco e um usuário por serviço (ADR-002). Cada usuário só conecta no próprio banco.
set -eu

create_database() {
  name="$1"
  password="$2"
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${name} LOGIN PASSWORD '${password}';
CREATE DATABASE ${name} OWNER ${name};
REVOKE CONNECT ON DATABASE ${name} FROM PUBLIC;
SQL
}

create_database core "$CORE_DB_PASSWORD"
create_database registrations "$REGISTRATIONS_DB_PASSWORD"
create_database payments "$PAYMENTS_DB_PASSWORD"
create_database notifications "$NOTIFICATIONS_DB_PASSWORD"
create_database certificates "$CERTIFICATES_DB_PASSWORD"
create_database reports "$REPORTS_DB_PASSWORD"
create_database keycloak "$KEYCLOAK_DB_PASSWORD"
