import asyncio
import json
import os
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path
from uuid import UUID

import aio_pika
import pytest
import sqlalchemy as sa
from conftest import NOTIFICATIONS_BROKER_PASSWORD, NOTIFICATIONS_BROKER_USER, provision, provisioned_rabbit

from eventhub_notifications.config import Settings
from eventhub_notifications.db import Repository, make_engine
from eventhub_notifications.delivery import DeliveryService
from eventhub_notifications.messaging import EXCHANGE, ROUTING_KEY, Consumer, Worker, declare_topology
from eventhub_notifications.models import attempt, delivery, processed

pytestmark = pytest.mark.integration


@pytest.fixture(scope="module")
def stack():
    from testcontainers.community.postgres import PostgresContainer

    # One isolated pair for this module, reducing disk use. Every event uses different UUIDs.
    with (
        PostgresContainer("postgres:17-alpine") as pg,
        provisioned_rabbit() as rabbit,
    ):
        provision(rabbit)
        params = rabbit.get_connection_params()
        env = {
            **os.environ,
            "DB_HOST": pg.get_container_host_ip(),
            "DB_PORT": str(pg.get_exposed_port(5432)),
            "DB_NAME": pg.dbname,
            "DB_USER": pg.username,
            "DB_PASSWORD": pg.password,
            "RABBITMQ_HOST": params.host,
            "RABBITMQ_PORT": str(params.port),
            # o serviço conecta com o usuário restrito; o teste publica como administrador (Inscrições)
            "RABBITMQ_USER": NOTIFICATIONS_BROKER_USER,
            "RABBITMQ_PASSWORD": NOTIFICATIONS_BROKER_PASSWORD,
            "TEST_ADMIN_RABBITMQ_USER": params.credentials.username,
            "TEST_ADMIN_RABBITMQ_PASSWORD": params.credentials.password,
            "KEYCLOAK_CLIENT_SECRET": pg.password,
            "RETRY_DELAYS_MS": "50,100,150",
            "PYTHONIOENCODING": "utf-8",
        }
        result = subprocess.run(
            [sys.executable, "-m", "alembic", "upgrade", "head"],
            env=env,
            cwd=Path(__file__).parents[1],
            capture_output=True,
            timeout=60,
        )
        assert result.returncode == 0, "isolated migration must succeed"
        yield env


def config(env):
    values = {name: env[name.upper()] for name in Settings.model_fields if name.upper() in env}
    values["retry_delays_ms"] = tuple(int(v) for v in env["RETRY_DELAYS_MS"].split(","))
    return Settings(**values)


class Resolver:
    async def resolve(self, _participant_id):
        # Only recipient lookup is controlled in these fault-window tests; PostgreSQL and RabbitMQ are real.
        return "recipient@example.invalid"


@contextmanager
def child_at_window(env, phase, event):
    process = subprocess.Popen(
        [sys.executable, str(Path(__file__).with_name("process_probe.py")), phase],
        env=env,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        creationflags=subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0,
    )
    process.stdin.write(json.dumps(event))
    process.stdin.close()
    try:
        yield process
    finally:
        if process.poll() is None:
            if sys.platform == "win32":
                # venv python may be a launcher: kill only this explicitly created child's process tree.
                subprocess.run(
                    ["taskkill", "/PID", str(process.pid), "/T", "/F"], capture_output=True, timeout=15
                )
            else:
                process.kill()
        process.wait(timeout=15)
        process.stdout.close()
        process.stderr.close()


async def connect(settings):
    return await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=settings.rabbitmq_user,
        password=settings.rabbitmq_password.get_secret_value(),
        timeout=5,
    )


async def publish_as_registrations(stack, settings, body, message_id, persistent=False):
    """Publica em registrations.events com a credencial de administração, no papel de Inscrições."""
    connection = await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=stack["TEST_ADMIN_RABBITMQ_USER"],
        password=stack["TEST_ADMIN_RABBITMQ_PASSWORD"],
        timeout=5,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True)
        exchange = await channel.get_exchange(EXCHANGE)
        mode = aio_pika.DeliveryMode.PERSISTENT if persistent else None
        await exchange.publish(aio_pika.Message(body, message_id=message_id, delivery_mode=mode), ROUTING_KEY)


async def recover(queue, channel, repo, settings, message_id):
    worker = Worker(settings, None)

    async def transfer(message, destination, retry_index):
        await worker.transfer(channel, message, destination, retry_index)

    consumer = Consumer(DeliveryService(repo, Resolver()), transfer)
    quiet_since = None
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        message = await queue.get(fail=False)
        if message is not None:
            quiet_since = None
            await consumer.handle(message)
        else:
            quiet_since = quiet_since or time.monotonic()
            async with repo.engine.connect() as conn:
                done = await conn.scalar(
                    sa.select(processed.c.message_id).where(processed.c.message_id == message_id)
                )
            if done and time.monotonic() - quiet_since > 0.3:
                return
            await asyncio.sleep(0.03)
    raise AssertionError("recovery did not converge")


@pytest.mark.parametrize("phase", ["before_commit", "after_commit_before_ack", "after_publish_before_ack"])
async def test_real_process_death_at_transaction_and_ack_windows(stack, event, phase):
    settings = config(stack)
    engine = make_engine(settings)
    repo = Repository(engine)
    message_id = UUID(event["messageId"])
    connection = await connect(settings)
    try:
        async with connection:
            channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
            queue = await declare_topology(channel, settings.retry_delays_ms)
            await publish_as_registrations(
                stack, settings, json.dumps(event).encode(), event["messageId"], persistent=True
            )
            with child_at_window(stack, phase, event) as process:
                marker = await asyncio.wait_for(asyncio.to_thread(process.stdout.readline), timeout=30)
                assert marker.strip() == "FAULT_WINDOW", "child must reach the actual crash window"
            # The process is now dead: real sockets close, transactions roll back and AMQP requeues.
            async with engine.connect() as conn:
                state = await conn.scalar(
                    sa.select(delivery.c.state).where(delivery.c.message_id == message_id)
                )
                assert (
                    state
                    == {
                        "before_commit": "PENDING",
                        "after_commit_before_ack": "DELIVERED",
                        "after_publish_before_ack": "RETRY_PENDING",
                    }[phase]
                )
            await recover(queue, channel, repo, settings, message_id)
            async with engine.connect() as conn:
                assert (
                    await conn.scalar(
                        sa.select(sa.func.count())
                        .select_from(processed)
                        .where(processed.c.message_id == message_id)
                    )
                    == 1
                )
                assert (
                    await conn.scalar(
                        sa.select(sa.func.count())
                        .select_from(attempt)
                        .where(attempt.c.message_id == message_id, attempt.c.result == "SUCCEEDED")
                    )
                    == 1
                )
                assert (
                    await conn.scalar(sa.select(delivery.c.state).where(delivery.c.message_id == message_id))
                    == "DELIVERED"
                )
    finally:
        await engine.dispose()


async def test_real_database_connection_failure_does_not_ack_message(stack, event):
    settings = config(stack)
    engine = make_engine(settings)
    broken_engine = make_engine(settings.model_copy(update={"db_port": 1}))
    repo = Repository(engine)
    connection = await connect(settings)
    try:
        async with connection:
            channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
            queue = await declare_topology(channel, settings.retry_delays_ms)
            await publish_as_registrations(stack, settings, json.dumps(event).encode(), event["messageId"])
            message = await queue.get(timeout=5)
            consumer = Consumer(DeliveryService(Repository(broken_engine), Resolver()), None)
            with pytest.raises(sa.exc.OperationalError):
                await consumer.handle(message)
            assert not message.processed
            await channel.close()
            restored_channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
            restored_queue = await declare_topology(restored_channel, settings.retry_delays_ms)
            await recover(restored_queue, restored_channel, repo, settings, UUID(event["messageId"]))
    finally:
        await engine.dispose()
        await broken_engine.dispose()


@pytest.mark.parametrize("other_result", ["success", "failure"])
async def test_concurrent_finalizers_preserve_single_terminal_delivery(stack, event, other_result):
    from eventhub_notifications.schemas import Confirmation

    engine = make_engine(config(stack))
    repo = Repository(engine)
    parsed = Confirmation.model_validate(event)
    try:
        first, second = await asyncio.gather(repo.begin(parsed, 0), repo.begin(parsed, 0))
        concurrent = (
            repo.complete(parsed.messageId, second)
            if other_result == "success"
            else repo.fail(parsed.messageId, second, "KEYCLOAK_UNAVAILABLE", False)
        )
        await asyncio.gather(repo.complete(parsed.messageId, first), concurrent)
        async with engine.connect() as conn:
            assert (
                await conn.scalar(
                    sa.select(delivery.c.state).where(delivery.c.message_id == parsed.messageId)
                )
                == "DELIVERED"
            )
            assert (
                await conn.scalar(
                    sa.select(sa.func.count())
                    .select_from(processed)
                    .where(processed.c.message_id == parsed.messageId)
                )
                == 1
            )
            assert (
                await conn.scalar(
                    sa.select(sa.func.count())
                    .select_from(attempt)
                    .where(attempt.c.message_id == parsed.messageId, attempt.c.result == "SUCCEEDED")
                )
                == 1
            )
    finally:
        await engine.dispose()
