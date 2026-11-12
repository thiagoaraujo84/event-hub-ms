import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator, FormatChecker
from test_messaging import setup

from eventhub_notifications.messaging import QUEUE

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts/events"


@pytest.mark.parametrize(
    "event_type,field,value,delivers",
    [
        ("registration.created.v1", "status", "WAITLISTED", True),
        ("registration.created.v1", "status", "CONFIRMED", False),
        ("registration.created.v1", "status", "PENDING_PAYMENT", False),
        ("registration.cancelled.v1", "reason", "PARTICIPANT_REQUEST", True),
        ("registration.cancelled.v1", "reason", "ACTIVITY_CANCELLED", True),
    ],
)
@pytest.mark.parametrize("via_queue", [False, True])
async def test_contract_and_delivery_policy(event, event_type, field, value, delivers, via_queue):
    event["type"] = event_type
    event["payload"][field] = value
    event["payload"]["future"] = True
    schema = json.loads((CONTRACTS / (event_type + ".json")).read_text())
    Draft202012Validator(schema, format_checker=FormatChecker()).validate(event)
    message, service, transfer, consumer = setup(event)
    message.routing_key = QUEUE if via_queue else event_type
    await consumer.handle(message)
    assert service.process.await_count == int(delivers)
    if delivers:
        assert service.process.await_args.args[0].type == event_type
    transfer.assert_not_awaited()
    message.ack.assert_awaited_once()


@pytest.mark.parametrize(
    "event_type,field",
    [
        ("registration.created.v1", "status"),
        ("registration.cancelled.v1", "reason"),
    ],
)
@pytest.mark.parametrize("invalid", [None, "UNKNOWN", 1])
async def test_invalid_new_payload_is_quarantined(event, event_type, field, invalid):
    event["type"] = event_type
    if invalid is not None:
        event["payload"][field] = invalid
    message, service, transfer, consumer = setup(event)
    message.routing_key = event_type
    await consumer.handle(message)
    service.process.assert_not_awaited()
    assert transfer.await_args.args[1] == "notifications.registrations.dlq"
    message.ack.assert_awaited_once()


async def test_type_must_match_direct_routing_key(event):
    event["type"] = "registration.cancelled.v1"
    event["payload"]["reason"] = "PARTICIPANT_REQUEST"
    message, service, transfer, consumer = setup(event)
    await consumer.handle(message)
    service.process.assert_not_awaited()
    assert transfer.await_args.args[1] == "notifications.registrations.dlq"
