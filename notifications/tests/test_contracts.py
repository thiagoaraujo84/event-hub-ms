import copy
import json
from pathlib import Path

import pytest
import yaml
from jsonschema import Draft202012Validator, FormatChecker
from pydantic import ValidationError

from eventhub_notifications.schemas import Confirmation

ROOT = Path(__file__).resolve().parents[2]
SCHEMA = json.loads((ROOT / "contracts/events/registration.confirmed.v1.json").read_text())


def test_accepts_producer_contract_and_compatible_fields(event):
    event["future"] = True
    event["payload"]["future"] = "ignored"
    Draft202012Validator(SCHEMA, format_checker=FormatChecker()).validate(event)
    parsed = Confirmation.model_validate_json(json.dumps(event))
    assert str(parsed.messageId) == event["messageId"]
    assert parsed.payload.registrationId == parsed.aggregateId


@pytest.mark.parametrize(
    "field,value",
    [
        ("type", "registration.created.v1"),
        ("messageId", "invalid"),
        ("aggregateVersion", 0),
        ("aggregateVersion", "2"),
        ("occurredAt", "2026-01-01T00:00:00"),
    ],
)
def test_rejects_invalid_contract(event, field, value):
    event[field] = value
    with pytest.raises(ValidationError):
        Confirmation.model_validate(event)


def test_rejects_malformed_and_missing_payload(event):
    with pytest.raises(ValidationError):
        Confirmation.model_validate_json("{bad")
    missing = copy.deepcopy(event)
    del missing["payload"]["participantId"]
    with pytest.raises(ValidationError):
        Confirmation.model_validate(missing)


def test_health_contract_is_valid_schema():
    spec = yaml.safe_load((ROOT / "contracts/http/notifications.openapi.yaml").read_text())
    assert set(spec["paths"]) == {"/health"}
    for name, status in [("Healthy", "UP"), ("Unhealthy", "DOWN")]:
        schema = spec["components"]["schemas"][name]
        Draft202012Validator.check_schema(schema)
        Draft202012Validator(schema).validate({"status": status})


def test_timestamp_is_rfc3339_not_epoch(event):
    event["occurredAt"] = 1_800_000_000
    with pytest.raises(ValidationError):
        Confirmation.model_validate(event)
