from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, StrictInt, TypeAdapter, field_validator


class Payload(BaseModel):
    model_config = ConfigDict(extra="ignore")
    registrationId: UUID
    activityId: UUID
    participantId: UUID


class RegistrationEvent(BaseModel):
    model_config = ConfigDict(extra="ignore")
    messageId: UUID
    occurredAt: AwareDatetime
    correlationId: UUID
    aggregateId: UUID
    aggregateVersion: Annotated[StrictInt, Field(ge=1)]
    payload: Payload

    @field_validator("occurredAt", mode="before")
    @classmethod
    def timestamp_not_epoch(cls, value):
        if not isinstance(value, (str, datetime)):
            raise ValueError("occurredAt must be an RFC3339 timestamp")
        return value


class Confirmation(RegistrationEvent):
    type: Literal["registration.confirmed.v1"]


class CreatedPayload(Payload):
    status: Literal["WAITLISTED", "PENDING_PAYMENT", "CONFIRMED"]


class Created(RegistrationEvent):
    type: Literal["registration.created.v1"]
    payload: CreatedPayload


class CancelledPayload(Payload):
    reason: Literal["PARTICIPANT_REQUEST", "ACTIVITY_CANCELLED"]


class Cancelled(RegistrationEvent):
    type: Literal["registration.cancelled.v1"]
    payload: CancelledPayload


registration_event = TypeAdapter(Annotated[Confirmation | Created | Cancelled, Field(discriminator="type")])
