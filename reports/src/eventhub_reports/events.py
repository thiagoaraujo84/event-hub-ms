import json
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from uuid import UUID

from jsonschema import Draft202012Validator, FormatChecker, ValidationError

BINDINGS = {
    "core.events": (
        "event.published.v1",
        "activity.published.v1",
        "activity.updated.v1",
        "organization.member-added.v1",
        "organization.member-removed.v1",
    ),
    "registrations.events": (
        "registration.created.v1",
        "registration.promoted.v1",
        "registration.confirmed.v1",
        "registration.cancelled.v1",
        "registration.expired.v1",
        "activity.capacity-conflict.v1",
    ),
    "payments.events": ("payment.approved.v1", "payment.rejected.v1"),
}


class InvalidEvent(ValueError):
    def __init__(self):
        super().__init__("INVALID_EVENT")


@dataclass(frozen=True)
class Event:
    message_id: str
    event_type: str
    correlation_id: str
    aggregate_id: str
    version: int
    occurred_at: datetime
    payload: dict


class EventDecoder:
    def __init__(self, contracts_dir: Path):
        self.validators = {}
        for event_types in BINDINGS.values():
            for event_type in event_types:
                schema = json.loads((contracts_dir / f"{event_type}.json").read_text(encoding="utf-8"))
                Draft202012Validator.check_schema(schema)
                self.validators[event_type] = Draft202012Validator(schema, format_checker=FormatChecker())

    def decode(self, body: bytes) -> Event:
        try:
            document = json.loads(body)
            if not isinstance(document, dict):
                raise InvalidEvent()
            event_type = document.get("type")
            if not isinstance(event_type, str) or event_type not in self.validators:
                raise InvalidEvent()
            self.validators[event_type].validate(document)
            if document["aggregateVersion"] > 9223372036854775807:
                raise InvalidEvent()
            payload = dict(document["payload"])
            for key in ("eventId", "activityId", "organizationId", "userId", "registrationId", "paymentId"):
                if key in payload:
                    payload[key] = str(UUID(payload[key]))
            if event_type.startswith("organization."):
                aggregate_id = ":".join(str(UUID(part)) for part in document["aggregateId"].split(":"))
                expected_id = f"{payload['organizationId']}:{payload['userId']}"
            else:
                aggregate_id = str(UUID(document["aggregateId"]))
                identity_field = {
                    "event": "eventId",
                    "activity": "activityId",
                    "registration": "registrationId",
                    "payment": "paymentId",
                }[event_type.split(".")[0]]
                expected_id = payload[identity_field]
            if aggregate_id != expected_id:
                raise InvalidEvent()
            return Event(
                message_id=str(UUID(document["messageId"])),
                event_type=event_type,
                correlation_id=str(UUID(document["correlationId"])),
                aggregate_id=aggregate_id,
                version=document["aggregateVersion"],
                occurred_at=datetime.fromisoformat(document["occurredAt"].replace("Z", "+00:00")),
                payload=payload,
            )
        except (ValueError, TypeError, KeyError, ValidationError, RecursionError):
            raise InvalidEvent() from None
