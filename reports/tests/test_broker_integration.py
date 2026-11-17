import asyncio
import io
import json
import os
import subprocess
import sys
import tarfile
import time
from contextlib import asynccontextmanager
from functools import partial
from pathlib import Path
from types import SimpleNamespace

import aio_pika
import httpx
import pytest
from aiormq.exceptions import ChannelAccessRefused
from pydantic import SecretStr
from sqlalchemy import func, select
from sqlalchemy.engine import make_url
from sqlalchemy.ext.asyncio import create_async_engine

from eventhub_reports.app import create_app
from eventhub_reports.db import Repository
from eventhub_reports.events import EventDecoder
from eventhub_reports.messaging import DLQ, QUEUE, RETRY_EXCHANGE, Consumer, Worker, declare_topology
from eventhub_reports.models import processed_events, registrations
from eventhub_reports.projections import apply_event

pytestmark = pytest.mark.integration
ROOT = Path(__file__).resolve().parents[2]


@pytest.fixture(scope="module")
def broker():
    from testcontainers.community.rabbitmq import RabbitMqContainer

    with RabbitMqContainer("rabbitmq:4.1-management") as rabbit:
        # Copy through the Docker API so the same fixture also works with a remote daemon.
        script = (ROOT / "infra/rabbitmq/provision.sh").read_bytes()
        with io.BytesIO() as buffer:
            with tarfile.open(fileobj=buffer, mode="w") as archive:
                entry = tarfile.TarInfo("provision.sh")
                entry.size = len(script)
                entry.mode = 0o444
                archive.addfile(entry, io.BytesIO(script))
            rabbit.get_wrapped_container().put_archive("/", buffer.getvalue())
        credentials = rabbit.get_connection_params().credentials
        command = (
            f"RABBITMQ_USER={credentials.username} RABBITMQ_PASSWORD={credentials.password} "
            "CORE_RABBITMQ_PASSWORD=c REGISTRATIONS_RABBITMQ_PASSWORD=r PAYMENTS_RABBITMQ_PASSWORD=p "
            "NOTIFICATIONS_RABBITMQ_PASSWORD=n REPORTS_RABBITMQ_PASSWORD=reports-test sh /provision.sh"
        )
        for _ in range(40):
            code, _ = rabbit.exec(["sh", "-c", command])
            if code == 0:
                break
            time.sleep(1)
        assert code == 0, "Broker provisioning failed"
        yield rabbit


async def connect(broker, admin=False):
    params = broker.get_connection_params()
    return await aio_pika.connect(
        host=params.host,
        port=params.port,
        login=params.credentials.username if admin else "reports",
        password=params.credentials.password if admin else "reports-test",
    )


async def publish(broker, event, body=None):
    async with await connect(broker, admin=True) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        exchange = await channel.get_exchange("registrations.events", ensure=False)
        await exchange.publish(
            aio_pika.Message(
                body=body if body is not None else json.dumps(event).encode(),
                message_id=event["messageId"],
                delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            ),
            routing_key=event["type"],
            mandatory=True,
        )


async def receive(queue):
    for _ in range(150):
        message = await queue.get(fail=False)
        if message is not None:
            return message
        await asyncio.sleep(0.02)
    pytest.fail("Expected broker delivery")


def worker(broker, engine):
    params = broker.get_connection_params()
    settings = SimpleNamespace(
        rabbitmq_host=params.host,
        rabbitmq_port=params.port,
        rabbitmq_user="reports",
        rabbitmq_password=SecretStr("reports-test"),
        consumer_prefetch=10,
        retry_delays_ms=(50, 100, 150),
        publish_timeout=3,
    )
    return Worker(settings, engine, EventDecoder(ROOT / "contracts/events"))


async def test_real_worker_commits_duplicate_once(broker, engine, make_event, monkeypatch):
    drained = asyncio.Event()
    seen = 0
    original_handle = Consumer.handle

    async def observed_handle(self, incoming):
        nonlocal seen
        await original_handle(self, incoming)
        seen += 1
        if seen == 2:
            drained.set()

    monkeypatch.setattr(Consumer, "handle", observed_handle)
    instance = worker(broker, engine)
    task = asyncio.create_task(instance.run())
    try:
        for _ in range(150):
            if instance.healthy():
                break
            await asyncio.sleep(0.02)
        assert instance.healthy()
        event = make_event()
        await publish(broker, event)
        await publish(broker, event)
        await asyncio.wait_for(drained.wait(), timeout=5)
        for _ in range(150):
            async with engine.connect() as connection:
                status = await connection.scalar(
                    select(registrations.c.status).where(
                        registrations.c.registration_id == event["aggregateId"]
                    )
                )
            if status == "CONFIRMED":
                break
            await asyncio.sleep(0.02)
        assert status == "CONFIRMED"
        app = create_app()
        app.state.repository, app.state.worker = Repository(engine), instance
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://reports"
        ) as http:
            response = await http.get("/health")
            assert response.status_code == 200
            assert response.json() == {"status": "UP"}
    finally:
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task
    assert not instance.healthy()


async def test_real_retry_budget_and_confirmed_transfer(broker, database_url, make_event):
    instance = worker(broker, None)
    attempts = []
    broken_engine = create_async_engine(
        database_url, connect_args={"options": "-c search_path=missing_reports"}
    )

    async def unavailable(event):
        attempts.append(event.message_id)
        await apply_event(broken_engine, event)

    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, instance.settings.retry_delays_ms)
        consumer = Consumer(instance.decoder, unavailable, partial(instance.transfer, channel))
        event = make_event()
        await publish(broker, event)
        for _ in range(4):
            await consumer.handle(await receive(queue))
        failed = await receive(await channel.get_queue(DLQ))
        assert failed.message_id == event["messageId"]
        assert failed.headers["x-attempt"] == 3
        assert len(attempts) == 4
        await failed.ack()
        with pytest.raises(aio_pika.exceptions.DeliveryError):
            await instance.transfer(channel, failed, "reports.missing.destination", 3)
    await broken_engine.dispose()


async def test_invalid_body_is_retained_in_dlq(broker, make_event):
    instance = worker(broker, None)
    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, instance.settings.retry_delays_ms)
        consumer = Consumer(instance.decoder, None, partial(instance.transfer, channel))
        event = make_event()
        await publish(broker, event, body=b"invalid-json-private-details")
        await consumer.handle(await receive(queue))
        failed = await receive(await channel.get_queue(DLQ))
        assert failed.body == b"invalid-json-private-details"
        await failed.ack()


async def test_commit_before_connection_loss_is_safe_to_redeliver(broker, engine, make_event):
    instance = worker(broker, engine)
    connection = await connect(broker)
    channel = await connection.channel()
    queue = await declare_topology(channel, instance.settings.retry_delays_ms)
    event = make_event()
    await publish(broker, event)
    incoming = await receive(queue)
    await apply_event(engine, instance.decoder.decode(incoming.body))
    # Closing the consumer connection before ACK forces a real broker redelivery.
    await connection.close()
    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await channel.get_queue(QUEUE)
        incoming = await receive(queue)
        assert incoming.redelivered
        consumer = Consumer(
            instance.decoder, partial(apply_event, engine), partial(instance.transfer, channel)
        )
        await consumer.handle(incoming)
        assert await queue.get(fail=False) is None


@pytest.mark.parametrize("exchange", ["core.events", "registrations.events", "payments.events", ""])
async def test_service_cannot_publish_to_other_exchanges(broker, exchange):
    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        destination = await channel.get_exchange(exchange, ensure=False)
        with pytest.raises(ChannelAccessRefused):
            await destination.publish(aio_pika.Message(b"test"), routing_key=QUEUE, timeout=3)


async def test_real_nack_preserves_original_unacked(broker, make_event):
    instance = worker(broker, None)
    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, instance.settings.retry_delays_ms)
        full = await channel.declare_queue(
            "reports.full",
            arguments={
                "x-max-length": 1,
                "x-overflow": "reject-publish",
            },
        )
        await full.bind(RETRY_EXCHANGE, "reports.full")
        exchange = await channel.get_exchange(RETRY_EXCHANGE, ensure=False)
        await exchange.publish(aio_pika.Message(b"occupied"), routing_key="reports.full", mandatory=True)
        await publish(broker, make_event())
        incoming = await receive(queue)
        with pytest.raises(aio_pika.exceptions.DeliveryError):
            await instance.transfer(channel, incoming, "reports.full", 1)
        assert not incoming.processed
        await incoming.ack()


async def test_application_lifespan_connects_and_shuts_down_cleanly(
    broker,
    database_url,
    monkeypatch,
):
    params = broker.get_connection_params()
    environment = {
        "REPORTS_DATABASE_URL": database_url,
        "RABBITMQ_HOST": params.host,
        "RABBITMQ_PORT": str(params.port),
        "RABBITMQ_USER": "reports",
        "RABBITMQ_PASSWORD": "reports-test",
        "RETRY_DELAYS_MS": "50,100,150",
        "JWT_ISSUER": "https://issuer.example.invalid/realm",
        "JWT_JWK_SET_URI": "https://keys.example.invalid/jwks",
    }
    for name, value in environment.items():
        monkeypatch.setenv(name, value)
    app = create_app()
    async with app.router.lifespan_context(app):
        for _ in range(150):
            if app.state.worker.healthy():
                break
            await asyncio.sleep(0.02)
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app),
            base_url="http://reports",
        ) as http:
            response = await http.get("/health")
            assert response.status_code == 200
    assert not app.state.worker.healthy()


@pytest.mark.skipif(not os.environ.get("REPORTS_TEST_IMAGE"), reason="requires a locally built Reports image")
async def test_packaged_service_starts_with_real_database_and_broker(broker, database_url):
    from testcontainers.core.container import DockerContainer

    database = make_url(database_url)
    rabbit = broker.get_connection_params()
    image = DockerContainer(os.environ["REPORTS_TEST_IMAGE"]).with_exposed_ports(8080)
    if sys.platform != "win32":
        image.with_kwargs(extra_hosts={"host.docker.internal": "host-gateway"})
    environment = {
        "DB_HOST": "host.docker.internal",
        "DB_PORT": str(database.port),
        "DB_NAME": database.database,
        "DB_USER": database.username,
        "DB_PASSWORD": database.password,
        "RABBITMQ_HOST": "host.docker.internal",
        "RABBITMQ_PORT": str(rabbit.port),
        "RABBITMQ_USER": "reports",
        "RABBITMQ_PASSWORD": "reports-test",
        "RETRY_DELAYS_MS": "50,100,150",
        "JWT_ISSUER": "https://issuer.example.invalid/realm",
        "JWT_JWK_SET_URI": "https://keys.example.invalid/jwks",
    }
    for key, value in environment.items():
        image.with_env(key, value)
    with image:
        base = f"http://{image.get_container_host_ip()}:{image.get_exposed_port(8080)}"
        async with httpx.AsyncClient(base_url=base, timeout=3) as http:
            for _ in range(100):
                try:
                    response = await http.get("/health")
                    if response.status_code == 200:
                        break
                except httpx.HTTPError:
                    pass
                await asyncio.sleep(0.2)
            else:
                pytest.fail("Packaged Reports service did not become ready")
            assert (
                await http.get("/api/reports/events/20000000-0000-4000-8000-000000000001")
            ).status_code == 401
        code, output = image.exec(["id", "-u"])
        assert code == 0 and output.strip() == b"10002"


@asynccontextmanager
async def child_at_fault_window(broker, database_url, phase):
    params = broker.get_connection_params()
    environment = {
        **os.environ,
        "REPORTS_DATABASE_URL": database_url,
        "RABBITMQ_HOST": params.host,
        "RABBITMQ_PORT": str(params.port),
        "RABBITMQ_USER": "reports",
        "RABBITMQ_PASSWORD": "reports-test",
        "PYTHONPATH": str(ROOT / "reports/src"),
        "PYTHONIOENCODING": "utf-8",
    }
    process = await asyncio.to_thread(
        subprocess.Popen,
        [sys.executable, str(Path(__file__).with_name("process_probe.py")), phase],
        env=environment,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        creationflags=subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0,
    )
    try:

        async def reach_window():
            while True:
                line = await asyncio.to_thread(process.stdout.readline)
                if not line:
                    raise AssertionError("Fault probe exited before reaching its target window")
                if line.strip() == "FAULT_WINDOW":
                    return

        await asyncio.wait_for(reach_window(), timeout=30)
        yield process
    finally:
        if process.poll() is None:
            if sys.platform == "win32":
                await asyncio.to_thread(
                    subprocess.run,
                    ["taskkill", "/PID", str(process.pid), "/T", "/F"],
                    capture_output=True,
                    timeout=15,
                )
            else:
                process.kill()
        await asyncio.to_thread(process.wait, timeout=15)
        process.stdout.close()
        process.stderr.close()


@pytest.mark.parametrize("phase", ["before_commit", "after_commit_before_ack", "after_publish_before_ack"])
async def test_process_crash_preserves_one_projection(broker, engine, database_url, make_event, phase):
    instance = worker(broker, engine)
    event = make_event()
    async with await connect(broker) as connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, instance.settings.retry_delays_ms)
        await publish(broker, event)
        async with child_at_fault_window(broker, database_url, phase):
            async with engine.connect() as database:
                before = await database.scalar(
                    select(registrations.c.updated_at).where(
                        registrations.c.registration_id == event["aggregateId"]
                    )
                )
            assert (before is not None) == (phase == "after_commit_before_ack")
        consumer = Consumer(
            instance.decoder, partial(apply_event, engine), partial(instance.transfer, channel)
        )
        for _ in range(2 if phase == "after_publish_before_ack" else 1):
            await consumer.handle(await receive(queue))
        async with engine.connect() as database:
            row = (
                (
                    await database.execute(
                        select(registrations).where(registrations.c.registration_id == event["aggregateId"])
                    )
                )
                .mappings()
                .one()
            )
            processed = await database.scalar(
                select(func.count())
                .select_from(processed_events)
                .where(processed_events.c.message_id == event["messageId"])
            )
        assert row["status"] == "CONFIRMED"
        assert processed == 1
        if before is not None:
            assert row["updated_at"] == before
        assert await queue.get(fail=False) is None
