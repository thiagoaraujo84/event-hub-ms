import json
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from sqlalchemy.exc import OperationalError

from eventhub_reports.events import EventDecoder
from eventhub_reports.messaging import DLQ, QUEUE, Consumer, next_destination


@pytest.mark.parametrize(
    "attempt,destination",
    [(0, QUEUE + ".retry.1"), (1, QUEUE + ".retry.2"), (2, QUEUE + ".retry.3"), (3, DLQ)],
)
def test_retry_budget(attempt, destination):
    assert next_destination(attempt) == destination


@pytest.mark.parametrize("attempt", [-1, 4, "1", True, None])
def test_invalid_retry_index(attempt):
    with pytest.raises(ValueError):
        next_destination(attempt)


def message(event):
    return SimpleNamespace(
        body=json.dumps(event).encode(),
        headers={},
        message_id=event["messageId"],
        routing_key=event["type"],
        exchange="registrations.events",
        ack=AsyncMock(),
    )


def consumer(process, transfer):
    return Consumer(EventDecoder(Path(__file__).resolve().parents[2] / "contracts/events"), process, transfer)


async def test_commit_precedes_ack(make_event):
    incoming = message(make_event())
    operations = []

    async def process(event):
        operations.append("committed")

    async def ack():
        operations.append("acked")

    incoming.ack.side_effect = ack
    await consumer(process, AsyncMock()).handle(incoming)
    assert operations == ["committed", "acked"]


async def test_amqp_uuid_case_does_not_change_identity(make_event):
    incoming = message(make_event())
    incoming.message_id = incoming.message_id.upper()
    process = AsyncMock()
    transfer = AsyncMock()
    await consumer(process, transfer).handle(incoming)
    process.assert_awaited_once()
    transfer.assert_not_awaited()


async def test_database_failure_retries_before_ack(make_event):
    incoming = message(make_event())
    process = AsyncMock(side_effect=OperationalError("query", {}, Exception("private-details")))
    transfer = AsyncMock()
    await consumer(process, transfer).handle(incoming)
    transfer.assert_awaited_once_with(incoming, QUEUE + ".retry.1", 1)
    incoming.ack.assert_awaited_once()


async def test_transfer_failure_leaves_original_unacked(make_event):
    incoming = message(make_event())
    transfer = AsyncMock(side_effect=TimeoutError())
    process = AsyncMock(side_effect=OperationalError("query", {}, Exception()))
    with pytest.raises(TimeoutError):
        await consumer(process, transfer).handle(incoming)
    incoming.ack.assert_not_awaited()


@pytest.mark.parametrize("change", ["body", "id", "routing", "exchange"])
async def test_invalid_delivery_goes_directly_to_dlq(make_event, change):
    incoming = message(make_event())
    if change == "body":
        incoming.body = b"{}"
    elif change == "id":
        incoming.message_id = "wrong"
    elif change == "routing":
        incoming.routing_key = "payment.requested.v1"
    else:
        incoming.exchange = "core.events"
    process, transfer = AsyncMock(), AsyncMock()
    await consumer(process, transfer).handle(incoming)
    transfer.assert_awaited_once_with(incoming, DLQ, 3)
    process.assert_not_awaited()
    incoming.ack.assert_awaited_once()
