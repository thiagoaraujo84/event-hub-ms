import asyncio
import shutil
import sys
import time
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

import pytest


def pytest_asyncio_loop_factories():
    # Psycopg needs Selector on Windows. Explicit factories also work for targeted test runs.
    if sys.platform == "win32":
        return {"selector": asyncio.SelectorEventLoop}
    return {"default": asyncio.new_event_loop}


def pytest_addoption(parser):
    parser.addoption("--integration", action="store_true", help="Run real-container integration tests")


def pytest_collection_modifyitems(config, items):
    if config.getoption("--integration"):
        if shutil.which("docker") is None:
            raise pytest.UsageError(
                "--integration requires Docker; integration acceptance cannot be proven here"
            )
        return
    for item in items:
        if "integration" in item.keywords:
            item.add_marker(pytest.mark.skip(reason="requires --integration and Docker (real dependencies)"))


@pytest.fixture
def event():
    registration_id = str(uuid4())
    return {
        "messageId": str(uuid4()),
        "type": "registration.confirmed.v1",
        "occurredAt": datetime.now(UTC).isoformat(),
        "correlationId": str(uuid4()),
        "aggregateId": registration_id,
        "aggregateVersion": 2,
        "payload": {
            "registrationId": registration_id,
            "activityId": str(uuid4()),
            "participantId": str(uuid4()),
        },
    }


# Usuário restrito de Notificações no broker (FR-034 da S4); o teste publica como administrador,
# no papel de Inscrições.
NOTIFICATIONS_BROKER_USER = "notifications"
NOTIFICATIONS_BROKER_PASSWORD = "test-notifications-broker"
PROVISION = Path(__file__).resolve().parents[2] / "infra" / "rabbitmq" / "provision.sh"


def provisioned_rabbit():
    """RabbitMQ de teste com o provisionamento versionado montado; chame provision() depois de subir."""
    from testcontainers.community.rabbitmq import RabbitMqContainer

    return RabbitMqContainer("rabbitmq:4.1-management").with_volume_mapping(
        str(PROVISION), "/provision.sh", "ro"
    )


def provision(rabbit):
    """Roda infra/rabbitmq/provision.sh no contêiner: exchanges de eventos e um usuário por serviço."""
    admin = rabbit.get_connection_params().credentials
    command = (
        f"RABBITMQ_USER={admin.username} RABBITMQ_PASSWORD={admin.password} CORE_RABBITMQ_PASSWORD=c "
        f"REGISTRATIONS_RABBITMQ_PASSWORD=r PAYMENTS_RABBITMQ_PASSWORD=p "
        f"NOTIFICATIONS_RABBITMQ_PASSWORD={NOTIFICATIONS_BROKER_PASSWORD} sh /provision.sh"
    )
    output = b""
    for _ in range(30):
        # a API de gerenciamento pode subir alguns segundos depois do AMQP
        code, output = rabbit.exec(["sh", "-c", command])
        if code == 0:
            return
        time.sleep(1)
    raise RuntimeError("provision.sh falhou: " + output.decode(errors="replace"))
