import asyncio
import json
import logging
from unittest.mock import AsyncMock

import aio_pika
import pytest

from eventhub_notifications.keycloak import ResolutionError
from eventhub_notifications.messaging import (
    DLQ,
    EXCHANGE,
    QUEUE,
    ROUTING_KEY,
    Consumer,
    Worker,
    declare_topology,
)

pytestmark = pytest.mark.integration


@pytest.fixture
def broker():
    from testcontainers.community.rabbitmq import RabbitMqContainer

    with RabbitMqContainer("rabbitmq:4.1-management") as rabbit:
        yield rabbit


async def test_real_ttl_budget_and_mandatory_return(broker, event):
    params = broker.get_connection_params()
    connection = await aio_pika.connect(
        host=params.host,
        port=params.port,
        login=params.credentials.username,
        password=params.credentials.password,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, (50, 100, 150))
        dlq = await channel.get_queue(DLQ)
        settings = type("Limits", (), {"publish_timeout": 5})()
        worker = Worker(settings, None)
        service = AsyncMock()
        service.process.side_effect = ResolutionError("KEYCLOAK_UNAVAILABLE")
        consumer = Consumer(service, lambda msg, dest, idx: worker.transfer(channel, msg, dest, idx))
        exchange = await channel.get_exchange(EXCHANGE)
        await exchange.publish(
            aio_pika.Message(
                json.dumps(event).encode(),
                message_id=event["messageId"],
                delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            ),
            ROUTING_KEY,
            mandatory=True,
        )
        for _ in range(4):
            # Retry queues return with the main queue's name as routing key.
            message = None
            for _poll in range(100):
                message = await queue.get(fail=False)
                if message is not None:
                    break
                await asyncio.sleep(0.02)
            assert message is not None
            await consumer.handle(message)
        assert service.process.await_count == 4
        failed = await dlq.get(timeout=5)
        assert failed.headers["x-attempt"] == 3
        assert failed.message_id == event["messageId"]
        # Leave message unacked; container is isolated and disposable.
        with pytest.raises(aio_pika.exceptions.DeliveryError):
            await worker.transfer(channel, failed, "nonexistent.destination", 3)


async def test_queue_survives_consumer_connection_and_duplicate_recovery(broker, event):
    params = broker.get_connection_params()

    async def connect():
        return await aio_pika.connect(
            host=params.host,
            port=params.port,
            login=params.credentials.username,
            password=params.credentials.password,
        )

    connection = await connect()
    channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
    await declare_topology(channel, (50, 100, 150))
    await connection.close()
    connection = await connect()
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        exchange = await channel.get_exchange(EXCHANGE)
        await exchange.publish(
            aio_pika.Message(
                json.dumps(event).encode(),
                message_id=event["messageId"],
                delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            ),
            ROUTING_KEY,
        )
        queue = await channel.get_queue(QUEUE)
        message = await queue.get(timeout=5)
        assert message.message_id == event["messageId"]
        # Disconnect with no ACK and recover the same durable message.
    recovered = await connect()
    async with recovered:
        channel = await recovered.channel()
        queue = await channel.get_queue(QUEUE)
        message = await queue.get(timeout=5)
        assert message.redelivered
        assert message.message_id == event["messageId"]
        await message.ack()


@pytest.mark.parametrize("failure", ["nack", "timeout"])
async def test_real_publish_failure_keeps_original_unacked(broker, event, failure):
    params = broker.get_connection_params()
    connection = await aio_pika.connect(
        host=params.host,
        port=params.port,
        login=params.credentials.username,
        password=params.credentials.password,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, (50, 100, 150))
        target = await channel.declare_queue(
            "full-target", durable=True, arguments={"x-max-length": 1, "x-overflow": "reject-publish"}
        )
        if failure == "nack":
            await channel.default_exchange.publish(aio_pika.Message(b"occupies-slot"), target.name)
        exchange = await channel.get_exchange(EXCHANGE)
        await exchange.publish(
            aio_pika.Message(json.dumps(event).encode(), message_id=event["messageId"]), ROUTING_KEY
        )
        message = await queue.get(timeout=5)
        settings = type("Limits", (), {"publish_timeout": 1e-9 if failure == "timeout" else 5})()
        worker = Worker(settings, None)
        service = AsyncMock()
        service.process.side_effect = ResolutionError("KEYCLOAK_UNAVAILABLE")

        async def transfer(original, _destination, retry_index):
            await worker.transfer(channel, original, target.name, retry_index)

        consumer = Consumer(service, transfer)
        expected = TimeoutError if failure == "timeout" else aio_pika.exceptions.DeliveryError
        with pytest.raises(expected):
            await consumer.handle(message)
        assert not message.processed
        # Closing this channel simulates recovery after the failed handoff; original must return.
        await channel.close()
        recovered_channel = await connection.channel()
        recovered_queue = await recovered_channel.get_queue(QUEUE)
        recovered = await recovered_queue.get(timeout=5)
        assert recovered.message_id == event["messageId"] and recovered.redelivered
        await recovered.ack()


async def test_real_malformed_message_is_quarantined_without_logging_body(broker, event, caplog, monkeypatch):
    # Capture the actual eventhub logger even if the app disabled propagation for JSON output.
    monkeypatch.setattr(logging.getLogger("eventhub.notifications"), "propagate", True)
    caplog.set_level(logging.WARNING, logger="eventhub.notifications")
    params = broker.get_connection_params()
    connection = await aio_pika.connect(
        host=params.host,
        port=params.port,
        login=params.credentials.username,
        password=params.credentials.password,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, (50, 100, 150))
        body = b'{"sensitive-marker-do-not-log":'
        exchange = await channel.get_exchange(EXCHANGE)
        await exchange.publish(aio_pika.Message(body, message_id=event["messageId"]), ROUTING_KEY)
        original = await queue.get(timeout=5)
        service = AsyncMock()
        worker = Worker(type("Limits", (), {"publish_timeout": 5})(), None)

        async def transfer(message, destination, retry_index):
            assert not original.processed
            await worker.transfer(channel, message, destination, retry_index)

        await Consumer(service, transfer).handle(original)
        assert original.processed
        service.process.assert_not_awaited()
        quarantined = await (await channel.get_queue(DLQ)).get(timeout=5)
        assert quarantined.body == body and quarantined.message_id == original.message_id
        assert "Mensagem inválida" in caplog.text
        assert "sensitive-marker-do-not-log" not in caplog.text
        await quarantined.ack()
