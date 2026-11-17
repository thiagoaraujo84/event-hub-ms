#!/bin/sh
# Provisiona o broker (FR-034, research R17): as três exchanges de eventos e um usuário por serviço, com privilégio
# mínimo. Usa o rabbitmqadmin da própria imagem do RabbitMQ, pela API de gerenciamento, com a credencial de
# administração. Idempotente: rodar de novo só reafirma o mesmo estado.
#
# Ambiente: RABBITMQ_USER e RABBITMQ_PASSWORD (administração), RABBITMQ_MGMT_HOST (padrão localhost),
# CORE_RABBITMQ_PASSWORD, REGISTRATIONS_RABBITMQ_PASSWORD, PAYMENTS_RABBITMQ_PASSWORD e NOTIFICATIONS_RABBITMQ_PASSWORD.
set -eu

: "${RABBITMQ_USER:?}" "${RABBITMQ_PASSWORD:?}"
: "${CORE_RABBITMQ_PASSWORD:?}" "${REGISTRATIONS_RABBITMQ_PASSWORD:?}" "${PAYMENTS_RABBITMQ_PASSWORD:?}"
: "${NOTIFICATIONS_RABBITMQ_PASSWORD:?}"

export RABBITMQADMIN_TARGET_HOST="${RABBITMQ_MGMT_HOST:-localhost}"
export RABBITMQADMIN_TARGET_PORT=15672
export RABBITMQADMIN_USERNAME="$RABBITMQ_USER"
export RABBITMQADMIN_PASSWORD="$RABBITMQ_PASSWORD"
export RABBITMQADMIN_NON_INTERACTIVE_MODE=true

for exchange in core.events registrations.events payments.events; do
  rabbitmqadmin declare exchange --name "$exchange" --type topic --durable true --auto-delete false
done

# Usuário sem tag (sem acesso à administração). Ligar uma fila a uma exchange exige `write` na fila e `read` na
# exchange: cada serviço liga as próprias filas às exchanges alheias sem poder publicar nelas. Ninguém recebe
# `amq.default`, que deixaria entregar em qualquer fila pelo nome.
user() {
  rabbitmqadmin declare user --name "$1" --password "$2" --tags ""
  rabbitmqadmin declare permissions --username "$1" --configure "$3" --write "$4" --read "$5"
}

user core "$CORE_RABBITMQ_PASSWORD" '^core\.events$' '^core\.events$' '^$'
user registrations "$REGISTRATIONS_RABBITMQ_PASSWORD" '^registrations\..*' '^registrations\..*' \
  '^registrations\..*|^core\.events$|^payments\.events$'
user payments "$PAYMENTS_RABBITMQ_PASSWORD" '^payments\..*' '^payments\..*' '^payments\..*|^registrations\.events$'
user notifications "$NOTIFICATIONS_RABBITMQ_PASSWORD" '^notifications\..*' '^notifications\..*' \
  '^notifications\..*|^registrations\.events$'

# Permite rodar testes dos serviços existentes sem provisionar Relatórios.
# O Compose de Relatórios deve fornecer esta variável obrigatoriamente.
if [ -n "${REPORTS_RABBITMQ_PASSWORD:-}" ]; then
  user reports "$REPORTS_RABBITMQ_PASSWORD" '^reports\..*' '^reports\..*' \
    '^reports\..*|^core\.events$|^registrations\.events$|^payments\.events$'
fi

echo "broker provisionado: exchanges e usuários core, registrations, payments e notifications"
