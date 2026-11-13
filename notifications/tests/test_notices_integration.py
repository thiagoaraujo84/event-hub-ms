import asyncio
import json
from uuid import uuid4

import aio_pika
import pytest
import sqlalchemy as sa
from test_crash_windows_integration import config, stack  # noqa: F401

from eventhub_notifications.db import Repository, make_engine
from eventhub_notifications.delivery import DeliveryService
from eventhub_notifications.keycloak import ResolutionError
from eventhub_notifications.messaging import (
    DLQ,
    EXCHANGE,
    QUEUE,
    RETRY_EXCHANGE,
    Consumer,
    Worker,
    declare_topology,
)
from eventhub_notifications.models import attempt, delivery

pytestmark = pytest.mark.integration


class Resolver:
    def __init__(self):
        self.calls = 0
        self.unavailable = False

    async def resolve(self, _participant_id):
        self.calls += 1
        if self.unavailable:
            raise ResolutionError("KEYCLOAK_UNAVAILABLE")
        return "fictional@example.invalid"


async def test_notices_bindings_dedupe_order_and_recovery(stack, event):  # noqa: F811
    settings = config(stack)
    engine = make_engine(settings)
    resolver = Resolver()
    service = DeliveryService(Repository(engine), resolver)
    connection = await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=settings.rabbitmq_user,
        password=settings.rabbitmq_password.get_secret_value(),
    )
    # Inscrições publica com a credencial de administração; o serviço conecta com o usuário restrito.
    admin = await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=stack["TEST_ADMIN_RABBITMQ_USER"],
        password=stack["TEST_ADMIN_RABBITMQ_PASSWORD"],
    )
    try:
        async with connection, admin:
            channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
            queue = await declare_topology(channel, settings.retry_delays_ms)
            admin_channel = await admin.channel(publisher_confirms=True, on_return_raises=True)
            exchange = await admin_channel.get_exchange(EXCHANGE)
            worker = Worker(settings, service)
            consumer = Consumer(service, lambda msg, dest, idx: worker.transfer(channel, msg, dest, idx))

            async def publish(event_type, **payload):
                outgoing = {
                    **event,
                    "messageId": str(uuid4()),
                    "type": event_type,
                    "payload": {**event["payload"], **payload},
                }
                await exchange.publish(
                    aio_pika.Message(json.dumps(outgoing).encode(), message_id=outgoing["messageId"]),
                    event_type,
                    mandatory=True,
                )
                return outgoing

            async def consume():
                for _ in range(100):
                    message = await queue.get(fail=False)
                    if message is not None:
                        await consumer.handle(message)
                        return
                    await asyncio.sleep(0.02)
                pytest.fail("expected message must reach the durable queue")

            # Cancellation may arrive before the older waiting event. Both historical notices survive.
            cancelled = await publish("registration.cancelled.v1", reason="PARTICIPANT_REQUEST")
            await consume()
            await publish("registration.created.v1", status="WAITLISTED")
            await consume()
            await publish("registration.confirmed.v1")
            await consume()
            for status in ("CONFIRMED", "PENDING_PAYMENT"):
                await publish("registration.created.v1", status=status)
                await consume()
            assert resolver.calls == 3
            retry = await channel.get_exchange(RETRY_EXCHANGE)
            await retry.publish(
                aio_pika.Message(json.dumps(cancelled).encode(), message_id=cancelled["messageId"]), QUEUE
            )
            await consume()
            assert resolver.calls == 3
            async with engine.connect() as conn:
                assert await conn.scalar(sa.select(sa.func.count()).select_from(delivery)) == 3
                assert await conn.scalar(sa.select(sa.func.count()).select_from(attempt)) == 3

            # A waiting notice exhausts actual TTL queues, then recovers from DLQ with the same ID.
            resolver.unavailable = True
            waiting = await publish("registration.created.v1", status="WAITLISTED")
            for _ in range(4):
                await consume()
            dlq = await channel.get_queue(DLQ)
            failed = await dlq.get(timeout=5)
            assert failed.message_id == waiting["messageId"]
            assert failed.headers["x-attempt"] == 3
            resolver.unavailable = False
            await worker.transfer(channel, failed, QUEUE, 0)
            await failed.ack()
            await consume()
            async with engine.connect() as conn:
                assert await conn.scalar(sa.select(sa.func.count()).select_from(delivery)) == 4
                assert set((await conn.execute(sa.select(delivery.c.state))).scalars()) == {"DELIVERED"}
    finally:
        await engine.dispose()
