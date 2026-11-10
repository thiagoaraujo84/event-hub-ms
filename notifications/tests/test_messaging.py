import json
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from eventhub_notifications.keycloak import ResolutionError
from eventhub_notifications.messaging import Consumer, next_destination


@pytest.mark.parametrize(
    "attempt,target",
    [
        (0, "notifications.registrations.retry.1"),
        (1, "notifications.registrations.retry.2"),
        (2, "notifications.registrations.retry.3"),
        (3, "notifications.registrations.dlq"),
    ],
)
def test_retry_budget(attempt, target):
    assert next_destination(attempt) == target


@pytest.mark.parametrize("attempt", [-1, "1", True, 4, 1.5])
def test_invalid_attempt_is_not_coerced(attempt):
    with pytest.raises(ValueError):
        next_destination(attempt)


def setup(event, attempt=0):
    message = SimpleNamespace(
        body=json.dumps(event).encode(),
        headers={"x-attempt": attempt},
        message_id=event["messageId"],
        routing_key="registration.confirmed.v1",
        ack=AsyncMock(),
    )
    service = SimpleNamespace(process=AsyncMock(return_value=True), mark_dead=AsyncMock())
    transfer = AsyncMock()
    return message, service, transfer, Consumer(service, transfer)


async def test_success_acks_only_after_processing(event):
    msg, service, transfer, consumer = setup(event)
    await consumer.handle(msg)
    service.process.assert_awaited_once()
    msg.ack.assert_awaited_once()
    transfer.assert_not_awaited()


@pytest.mark.parametrize("attempt", [0, 1, 2, 3])
async def test_resolution_failure_is_transferred_before_ack(event, attempt):
    msg, service, transfer, consumer = setup(event, attempt)
    service.process.side_effect = ResolutionError("KEYCLOAK_UNAVAILABLE")

    async def publish(message, destination, new_attempt):
        msg.ack.assert_not_awaited()
        assert destination == next_destination(attempt)
        assert new_attempt == min(attempt + 1, 3)

    transfer.side_effect = publish
    await consumer.handle(msg)
    msg.ack.assert_awaited_once()


async def test_transfer_failure_never_acks(event):
    msg, service, transfer, consumer = setup(event)
    service.process.side_effect = ResolutionError("KEYCLOAK_UNAVAILABLE")
    transfer.side_effect = TimeoutError()
    with pytest.raises(TimeoutError):
        await consumer.handle(msg)
    msg.ack.assert_not_awaited()


async def test_database_failure_never_acks_or_transfers(event):
    msg, service, transfer, consumer = setup(event)
    service.process.side_effect = RuntimeError("database failure")
    with pytest.raises(RuntimeError):
        await consumer.handle(msg)
    msg.ack.assert_not_awaited()
    transfer.assert_not_awaited()


@pytest.mark.parametrize("kind", ["json", "header", "type", "id"])
async def test_poison_message_goes_to_dlq_without_business_side_effects(event, kind):
    msg, service, transfer, consumer = setup(event)
    if kind == "json":
        msg.body = b"{invalid"
    elif kind == "header":
        msg.headers = {"x-attempt": -1}
    elif kind == "id":
        msg.message_id = "different"
    else:
        event["type"] = "registration.created.v1"
        msg.body = json.dumps(event).encode()
    await consumer.handle(msg)
    service.process.assert_not_awaited()
    assert transfer.await_args.args[1] == "notifications.registrations.dlq"
    msg.ack.assert_awaited_once()
