import json
from pathlib import Path
from uuid import uuid4

import pytest

from eventhub_reports.events import EventDecoder, InvalidEvent

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "events"


@pytest.fixture
def decoder():
    return EventDecoder(CONTRACTS)


def decode(decoder, event):
    return decoder.decode(json.dumps(event).encode())


def test_shared_contract_accepts_unknown_fields(decoder, make_event):
    event = make_event()
    event["futureField"] = True
    event["payload"]["futureField"] = "compatible"
    assert decode(decoder, event).message_id == event["messageId"]


@pytest.mark.parametrize(
    "field,value",
    [
        ("messageId", "invalid"),
        ("aggregateVersion", 0),
        ("aggregateVersion", True),
        ("occurredAt", "yesterday"),
        ("aggregateId", str(uuid4())),
    ],
)
def test_invalid_envelope_is_rejected_without_exposing_body(decoder, make_event, field, value):
    event = make_event()
    event[field] = value
    event["privateField"] = "never-expose-this"
    with pytest.raises(InvalidEvent, match="^INVALID_EVENT$"):
        decode(decoder, event)


@pytest.mark.parametrize("body", [b"null", b"[]", b"{", b"\xff", b'"text"'])
def test_malformed_json_is_rejected(decoder, body):
    with pytest.raises(InvalidEvent, match="^INVALID_EVENT$"):
        decoder.decode(body)


def test_missing_payload_identifier_is_rejected(decoder, make_event):
    event = make_event()
    del event["payload"]["activityId"]
    with pytest.raises(InvalidEvent):
        decode(decoder, event)


def test_command_reserved_for_payments_is_unsupported(decoder, make_event):
    event = make_event()
    event["type"] = "payment.requested.v1"
    with pytest.raises(InvalidEvent):
        decode(decoder, event)


def test_member_aggregate_must_match_the_pair(decoder, make_event):
    event = make_event(
        "organization.member-removed.v1",
        payload={
            "organizationId": str(uuid4()),
            "userId": str(uuid4()),
        },
    )
    assert decode(decoder, event).aggregate_id == event["aggregateId"]
    event["aggregateId"] = str(uuid4())
    with pytest.raises(InvalidEvent):
        decode(decoder, event)


@pytest.mark.parametrize(
    "event_type",
    [
        "event.published.v1",
        "activity.published.v1",
        "activity.updated.v1",
        "organization.member-added.v1",
        "organization.member-removed.v1",
        "registration.created.v1",
        "registration.promoted.v1",
        "registration.confirmed.v1",
        "registration.cancelled.v1",
        "activity.capacity-conflict.v1",
        "payment.approved.v1",
    ],
)
def test_all_supported_types_use_the_shared_contract(decoder, make_event, event_type):
    payload = {
        "eventId": str(uuid4()),
        "activityId": str(uuid4()),
        "organizationId": str(uuid4()),
        "userId": str(uuid4()),
        "registrationId": str(uuid4()),
        "participantId": str(uuid4()),
        "paymentId": str(uuid4()),
        "status": "CONFIRMED",
        "amount": "10.00",
        "capacity": 2,
        "price": "0.00",
        "startsAt": "2027-01-01T12:00:00Z",
        "endsAt": "2027-01-01T13:00:00Z",
        "registrationOpensAt": "2026-12-01T12:00:00Z",
        "registrationClosesAt": "2026-12-31T12:00:00Z",
        "waitlistEnabled": True,
        "reason": "PARTICIPANT_REQUEST",
        "requestedCapacity": 2,
        "appliedCapacity": 3,
        "reserved": 3,
    }
    event = make_event(event_type, payload=payload)
    assert decode(decoder, event).event_type == event_type


def test_version_must_fit_the_postgres_bigint(decoder, make_event):
    with pytest.raises(InvalidEvent):
        decode(decoder, make_event(version=9223372036854775808))


def test_non_string_type_is_rejected(decoder, make_event):
    event = make_event()
    event["type"] = ["registration.confirmed.v1"]
    with pytest.raises(InvalidEvent):
        decode(decoder, event)


def test_s5_outcomes_are_bound_and_decoded(decoder, make_event):
    from eventhub_reports.events import BINDINGS

    assert "registration.expired.v1" in BINDINGS["registrations.events"]
    assert "payment.rejected.v1" in BINDINGS["payments.events"]
    registration_id = str(uuid4())
    expired = make_event(
        "registration.expired.v1",
        3,
        {"registrationId": registration_id, "activityId": str(uuid4()), "participantId": str(uuid4())},
    )
    assert decode(decoder, expired).aggregate_id == registration_id
    payment_id = str(uuid4())
    rejected = make_event(
        "payment.rejected.v1",
        2,
        {"paymentId": payment_id, "registrationId": registration_id, "reason": "REFUSED"},
    )
    assert decode(decoder, rejected).aggregate_id == payment_id
